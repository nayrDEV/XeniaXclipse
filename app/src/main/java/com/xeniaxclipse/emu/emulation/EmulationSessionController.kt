package com.xeniaxclipse.emu.emulation

import android.content.Context
import android.view.Surface
import com.xeniaxclipse.emu.config.ConfigRepository
import com.xeniaxclipse.emu.config.SettingRegistry
import com.xeniaxclipse.emu.config.SettingSpec
import com.xeniaxclipse.emu.core.DeviceSummary
import com.xeniaxclipse.emu.driver.DriverRepository
import com.xeniaxclipse.emu.driver.ShaderCacheStamp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import xendroid.compose.Application
import xendroid.compose.Emulator
import xendroid.compose.Utils
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class EmulationSessionController(
    private val appContext: Context,
    private val configRepository: ConfigRepository,
    private val driverRepository: DriverRepository,
    private val deviceSummary: DeviceSummary,
) {
    val telemetryMonitor = TelemetryMonitor()
    val telemetry: StateFlow<TelemetrySnapshot> = telemetryMonitor.snapshot

    val isDiagnosticLogMode: Boolean = configRepository.isDiagnosticLogModeEnabled()
    private var diagnosticRecorder: DiagnosticLogRecorder? = null

    private val _keyboardRequest = MutableStateFlow<Emulator.KeyboardRequest?>(null)
    val keyboardRequest: StateFlow<Emulator.KeyboardRequest?> = _keyboardRequest.asStateFlow()

    private val _messageBoxRequest = MutableStateFlow<Emulator.MessageBoxRequest?>(null)
    val messageBoxRequest: StateFlow<Emulator.MessageBoxRequest?> = _messageBoxRequest.asStateFlow()

    private val _discSwapRequest = MutableStateFlow<Emulator.DiscSwapRequest?>(null)
    val discSwapRequest: StateFlow<Emulator.DiscSwapRequest?> = _discSwapRequest.asStateFlow()

    private val booted = AtomicBoolean(false)
    private val quitRequested = AtomicBoolean(false)
    private var dialogPollJob: Job? = null
    private var sessionScope: CoroutineScope? = null

    @Volatile
    private var currentTitleId: String = ""

    fun startSession(
        gamePath: String,
        titleId: String,
        surface: Surface,
        scope: CoroutineScope,
    ) {
        currentTitleId = titleId.trim().uppercase()
        ensureNativeLoaded()

        val activeDriver = driverRepository.activeInstalledDriver()
        val buildVersion = runCatching {
            appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName.orEmpty()
        }.getOrDefault("0.1.0")
        val cacheRoot = File(configRepository.storageRoot, "cache")
        ShaderCacheStamp(cacheRoot).invalidateIfChanged(
            buildVersion = buildVersion,
            activeDriverSha256 = activeDriver?.sha256 ?: "system",
        )

        val radv = configRepository.getRadvOverrides()
        val effectivePerfLog = if (isDiagnosticLogMode) 1 else radv.perfLog
        Emulator.set_xclipse_radv_overrides(radv.pbb, radv.dcc, radv.nggc, effectivePerfLog)

        if (isDiagnosticLogMode && diagnosticRecorder == null) {
            diagnosticRecorder = DiagnosticLogRecorder(
                storageRoot = configRepository.storageRoot,
                deviceSummary = deviceSummary,
                appVersion = buildVersion,
                gamePath = gamePath,
                initialTitleId = currentTitleId,
                driverDisplayName = activeDriver?.displayName ?: "System Vulkan",
                driverSha256 = activeDriver?.sha256 ?: "system",
                radvOverrides = radv.copy(perfLog = effectivePerfLog),
            ).also { it.start() }
        }

        if (activeDriver != null) {
            driverRepository.bootCanary.arm(
                activeDriverId = activeDriver.id,
                activeDriverName = activeDriver.displayName,
                activeDriverPath = activeDriver.libraryPath,
                fallbackDriverPath = "",
            )
        } else {
            driverRepository.bootCanary.disarm()
        }

        val core = Emulator.get ?: return
        core.setup_context(appContext)
        core.setup_game_path(gamePath)
        core.setup_launch_args(buildLaunchArgs())
        Application.get_uri_info_list_file()?.absolutePath?.let { uriFile ->
            core.setup_uri_info_list_file(uriFile)
        }
        core.setup_surface(surface)

        if (booted.compareAndSet(false, true)) {
            thread(name = "XeniaXclipseBoot") {
                runCatching { ProfileProvisioner.ensureDefaultProfile(configRepository) }
                runCatching { core.boot() }
            }
        }
        telemetryMonitor.start(
            scope = scope,
            onFirstFramePresented = {
                driverRepository.bootCanary.disarm()
                diagnosticRecorder?.updateRuntimeIdentity(
                    activeTitleId = runCatching { Emulator.get?.active_title_id() }.getOrNull(),
                    moduleHashes = runCatching { Emulator.get?.module_hashes() }.getOrNull(),
                )
            },
            onHeartbeat = { snap ->
                diagnosticRecorder?.recordSample(snap)
            },
        )
        startSystemDialogPoller(scope)
    }

    private fun startSystemDialogPoller(scope: CoroutineScope) {
        sessionScope = scope
        if (dialogPollJob?.isActive == true) return
        dialogPollJob = scope.launch(Dispatchers.IO) {
            while (isActive && !quitRequested.get()) {
                val core = Emulator.get
                if (core != null && booted.get()) {
                    val kb = runCatching { core.keyboard_request() }.getOrNull()
                    if (_keyboardRequest.value?.id != kb?.id) {
                        _keyboardRequest.value = kb
                    }
                    val mb = runCatching { core.msgbox_request() }.getOrNull()
                    if (_messageBoxRequest.value?.id != mb?.id) {
                        _messageBoxRequest.value = mb
                    }
                    val ds = runCatching { core.disc_request() }.getOrNull()
                    if (_discSwapRequest.value?.id != ds?.id) {
                        _discSwapRequest.value = ds
                    }
                }
                delay(100)
            }
        }
    }

    fun submitKeyboard(id: Long, accepted: Boolean, text: String) {
        if (_keyboardRequest.value?.id == id) {
            _keyboardRequest.value = null
        }
        val scope = sessionScope
        if (scope != null) {
            scope.launch(Dispatchers.IO) {
                runCatching { Emulator.get?.keyboard_submit(id, accepted, text) }
            }
        } else {
            runCatching { Emulator.get?.keyboard_submit(id, accepted, text) }
        }
    }

    fun submitMessageBox(id: Long, buttonIndex: Int) {
        if (_messageBoxRequest.value?.id == id) {
            _messageBoxRequest.value = null
        }
        val scope = sessionScope
        if (scope != null) {
            scope.launch(Dispatchers.IO) {
                runCatching { Emulator.get?.msgbox_submit(id, buttonIndex) }
            }
        } else {
            runCatching { Emulator.get?.msgbox_submit(id, buttonIndex) }
        }
    }

    fun submitDiscSwap(id: Long, accepted: Boolean, path: String) {
        if (_discSwapRequest.value?.id == id) {
            _discSwapRequest.value = null
        }
        val scope = sessionScope
        if (scope != null) {
            scope.launch(Dispatchers.IO) {
                runCatching { Emulator.get?.disc_submit(id, accepted, path) }
            }
        } else {
            runCatching { Emulator.get?.disc_submit(id, accepted, path) }
        }
    }

    fun onSurfaceChanged(width: Int, height: Int) {
        if (quitRequested.get()) return
        if (width > 0 && height > 0) {
            runCatching { Emulator.get?.change_surface(width, height) }
        }
    }

    fun onSurfaceDestroyed() {
        if (quitRequested.get()) return
        runCatching { Emulator.get?.setup_surface(null) }
    }

    fun setPaused(paused: Boolean) {
        if (quitRequested.get()) return
        val core = Emulator.get ?: return
        runCatching {
            if (paused) core.pause() else core.resume()
        }
    }

    fun isQuitting(): Boolean = quitRequested.get()

    fun isPaused(): Boolean = runCatching { Emulator.get?.is_paused() == true }.getOrDefault(false)

    fun applySettingChange(spec: SettingSpec<*>, value: Any) {
        val scopeTitleId = currentTitleId.takeIf { it.isNotBlank() && spec.perGameAllowed }
        configRepository.setValue(spec, value, scopeTitleId)

        val core = Emulator.get ?: return
        val ordinal = spec.liveOptionOrdinal
        if (ordinal != null) {
            val intVal = when (value) {
                is Boolean -> if (value) 1 else 0
                is Int -> value
                else -> return
            }
            runCatching { core.set_live_option(ordinal, intVal) }
            return
        }
        if (spec.id == "framerate_limit" && value is Int) {
            runCatching { core.set_framerate_limit(value) }
        }
    }

    fun getSettingValue(spec: SettingSpec<*>): Any =
        configRepository.getValue(spec, currentTitleId.takeIf { it.isNotBlank() })

    fun dispatchKey(keyCode: Int, pressed: Boolean, value: Int) {
        Emulator.get?.key_event(keyCode, pressed, value)
    }

    fun readBootFailure(): String? =
        runCatching { Emulator.get?.boot_failure() }.getOrNull()

    fun stopAndQuit() {
        if (!quitRequested.compareAndSet(false, true)) return
        dialogPollJob?.cancel()
        dialogPollJob = null
        _keyboardRequest.value = null
        _messageBoxRequest.value = null
        _discSwapRequest.value = null
        telemetryMonitor.stop()
        diagnosticRecorder?.stopAndFinalize()
        diagnosticRecorder = null
        driverRepository.bootCanary.disarm()
        runCatching { Emulator.get?.keyboard_cancel_all() }
        runCatching { Emulator.get?.msgbox_cancel_all() }
        runCatching { Emulator.get?.disc_cancel_all() }
        // Native shutdown waits for guest CPUs/audio/GPU teardown and may
        // block on a stuck pause barrier. Never run it on the Android UI
        // thread: signal quit from a daemon worker and let finish()/onDestroy
        // tear the isolated :emu process down without an ANR dialog.
        val core = Emulator.get
        if (core != null) {
            thread(name = "XeniaXclipseQuit", isDaemon = true) {
                runCatching { core.quit() }
            }
        }
    }

    private fun buildLaunchArgs(): Array<String> = buildList {
        add("--storage_root=${Utils.get_storage_root_path()}")
        add("--config=${configRepository.globalConfigFile.absolutePath}")
        add("--log_file=${Utils.get_log_file_path()}")
        if (isDiagnosticLogMode) {
            // Fresh per-session xe.log with complete GPU/resolve/CPU diagnostics
            // overridden on the CLI so the user's global config stays clean when disabled.
            add("--log_append=false")
            add("--log_gpu_frame_time_breakdown=true")
            add("--log_gpu_frame_time_breakdown_passes=true")
            add("--vulkan_resolve_dest_diag=true")
            add("--vulkan_replay_stats=true")
            add("--a64_log_ra_stats=true")
        } else {
            add("--log_append=true")
        }
    }.toTypedArray()

    private fun ensureNativeLoaded() {
        if (Emulator.get == null) {
            Emulator.load_library()
        }
    }
}
