package com.xeniaxclipse.emu.ui.emulation

import android.content.Context
import android.content.Intent
import android.hardware.input.InputManager
import android.os.Bundle
import android.os.Process
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.xeniaxclipse.emu.config.SettingRegistry
import com.xeniaxclipse.emu.config.SettingSpec
import com.xeniaxclipse.emu.core.XeniaXclipseApp
import com.xeniaxclipse.emu.emulation.EmulationSessionController
import com.xeniaxclipse.emu.emulation.TelemetrySnapshot
import com.xeniaxclipse.emu.emulation.XboxInputMap
import com.xeniaxclipse.emu.ui.components.SectionHeader
import com.xeniaxclipse.emu.ui.components.SettingControlRow
import com.xeniaxclipse.emu.ui.emulation.gamepad.ControlStyle
import com.xeniaxclipse.emu.ui.emulation.gamepad.GamepadOverlay
import com.xeniaxclipse.emu.ui.emulation.gamepad.defaultLayout
import com.xeniaxclipse.emu.ui.theme.XeniaXclipseTheme
import java.util.Locale

class EmulationActivity : ComponentActivity() {
    private lateinit var controller: EmulationSessionController
    private var menuOpen by mutableStateOf(false)
    private var hardwareControllerConnected by mutableStateOf(false)
    @Volatile
    private var systemDialogOpen: Boolean = false
    private var gamePath: String = ""
    private var titleId: String = ""

    private val inputManager by lazy {
        getSystemService(Context.INPUT_SERVICE) as InputManager
    }

    private val inputDeviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = refreshHardwareControllerState()
        override fun onInputDeviceRemoved(deviceId: Int) = refreshHardwareControllerState()
        override fun onInputDeviceChanged(deviceId: Int) = refreshHardwareControllerState()
    }

    private fun refreshHardwareControllerState() {
        val connected = runCatching {
            inputManager.inputDeviceIds.any { id ->
                val device = inputManager.getInputDevice(id)
                device != null && !device.isVirtual && XboxInputMap.isGamepadDevice(device)
            }
        }.getOrDefault(false)
        if (hardwareControllerConnected != connected) {
            hardwareControllerConnected = connected
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableImmersiveMode()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        gamePath = intent.getStringExtra(EXTRA_GAME_PATH).orEmpty()
        titleId = intent.getStringExtra(EXTRA_TITLE_ID).orEmpty()
        if (gamePath.isBlank()) {
            finish()
            return
        }

        refreshHardwareControllerState()
        runCatching { inputManager.registerInputDeviceListener(inputDeviceListener, null) }

        val container = (application as XeniaXclipseApp).container
        controller = EmulationSessionController(
            appContext = applicationContext,
            configRepository = container.configRepository,
            driverRepository = container.driverRepository,
            deviceSummary = container.deviceSummary,
        )

        val hudSpec = SettingRegistry.byId(SettingRegistry.KEY_SHOW_XCLIPSE_HUD)!!
        val touchSpec = SettingRegistry.byId(SettingRegistry.KEY_SHOW_TOUCH_CONTROLS)!!
        val styleSpec = SettingRegistry.byId(SettingRegistry.KEY_TOUCH_STYLE)!!

        setContent {
            XeniaXclipseTheme(darkTheme = true) {
                val telemetry by controller.telemetry.collectAsState()
                val keyboardReq by controller.keyboardRequest.collectAsState()
                val msgBoxReq by controller.messageBoxRequest.collectAsState()
                val discSwapReq by controller.discSwapRequest.collectAsState()
                val revision by container.configRepository.revision.collectAsState()
                var isPaused by remember { mutableStateOf(false) }

                val hasSystemDialog = keyboardReq != null || msgBoxReq != null || discSwapReq != null
                LaunchedEffect(hasSystemDialog) {
                    systemDialogOpen = hasSystemDialog
                    if (!hasSystemDialog) {
                        enableImmersiveMode()
                    }
                }

                val showHud = remember(revision) { controller.getSettingValue(hudSpec) as? Boolean ?: true }
                val showTouch = remember(revision) { controller.getSettingValue(touchSpec) as? Boolean ?: true }
                val controlStyle = remember(revision) {
                    ControlStyle.parse(controller.getSettingValue(styleSpec) as? String)
                }
                val touchLayout = remember { defaultLayout(landscape = true) }

                BackHandler(enabled = !hasSystemDialog) {
                    menuOpen = !menuOpen
                    controller.setPaused(menuOpen)
                    isPaused = menuOpen
                }

                Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
                    GameSurfaceView(
                        onSurfaceReady = { surface ->
                            controller.startSession(
                                gamePath = gamePath,
                                titleId = titleId,
                                surface = surface,
                                scope = lifecycleScope,
                            )
                        },
                        onSurfaceResize = { w, h -> controller.onSurfaceChanged(w, h) },
                        onSurfaceDestroyed = { controller.onSurfaceDestroyed() },
                    )

                    if (XboxInputMap.shouldShowTouchControls(
                            showTouch, menuOpen, hasSystemDialog, hardwareControllerConnected)) {
                        GamepadOverlay(
                            controls = touchLayout,
                            opacity = 0.65f,
                            onKeyEvent = { code, pressed, value -> controller.dispatchKey(code, pressed, value) },
                            style = controlStyle,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }

                    // Top-center compact bar keeps LT/RT upper corners completely clear.
                    Row(
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (controller.isDiagnosticLogMode) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = Color(0xCC991B1B),
                            ) {
                                Text(
                                    text = "● LOG",
                                    color = Color(0xFFFEE2E2),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                )
                            }
                        }
                        if (showHud) {
                            TelemetryHudPill(telemetry = telemetry)
                        }
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Color(0xB80E1014),
                            onClick = {
                                menuOpen = true
                                controller.setPaused(true)
                                isPaused = true
                            },
                        ) {
                            Text(
                                text = "Menu",
                                color = Color(0xFFE7EAF0),
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    }

                    keyboardReq?.let { req ->
                        XboxKeyboardDialog(
                            request = req,
                            onSubmit = { text -> controller.submitKeyboard(req.id, true, text) },
                            onCancel = { controller.submitKeyboard(req.id, false, "") },
                        )
                    } ?: msgBoxReq?.let { req ->
                        XboxMessageBoxDialog(
                            request = req,
                            onSelectButton = { idx -> controller.submitMessageBox(req.id, idx) },
                        )
                    } ?: discSwapReq?.let { req ->
                        XboxDiscSwapDialog(
                            request = req,
                            onSelectDisc = { path -> controller.submitDiscSwap(req.id, true, path) },
                            onCancel = { controller.submitDiscSwap(req.id, false, "") },
                        )
                    }

                    if (menuOpen) {
                        InGameQuickSheet(
                            telemetry = telemetry,
                            isPaused = isPaused,
                            configRevision = revision,
                            getValue = { spec -> controller.getSettingValue(spec) },
                            onUpdate = { spec, value -> controller.applySettingChange(spec, value) },
                            onTogglePause = {
                                isPaused = !isPaused
                                controller.setPaused(isPaused)
                            },
                            onResumeAndClose = {
                                isPaused = false
                                menuOpen = false
                                controller.setPaused(false)
                            },
                            onExitGame = {
                                controller.stopAndQuit()
                                finish()
                            },
                        )
                    }
                }
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (systemDialogOpen) {
            return super.dispatchKeyEvent(event)
        }
        if (event.keyCode == KeyEvent.KEYCODE_BUTTON_MODE && event.action == KeyEvent.ACTION_DOWN) {
            menuOpen = !menuOpen
            controller.setPaused(menuOpen)
            return true
        }
        if (XboxInputMap.isGamepadDevice(event.device)) {
            if (!hardwareControllerConnected) hardwareControllerConnected = true
            if (!menuOpen &&
                XboxInputMap.handleKeyEvent(event) { c, p, v -> controller.dispatchKey(c, p, v) }) {
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (XboxInputMap.isGamepadDevice(event.device)) {
            if (!hardwareControllerConnected) hardwareControllerConnected = true
            if (!menuOpen && !systemDialogOpen &&
                XboxInputMap.handleMotionEvent(event) { c, p, v -> controller.dispatchKey(c, p, v) }) {
                return true
            }
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onPause() {
        super.onPause()
        runCatching { inputManager.unregisterInputDeviceListener(inputDeviceListener) }
        if (::controller.isInitialized && !controller.isQuitting()) controller.setPaused(true)
    }

    override fun onResume() {
        super.onResume()
        enableImmersiveMode()
        refreshHardwareControllerState()
        runCatching { inputManager.registerInputDeviceListener(inputDeviceListener, null) }
        if (::controller.isInitialized && !menuOpen && !controller.isQuitting()) {
            controller.setPaused(false)
        }
    }

    override fun onDestroy() {
        runCatching { inputManager.unregisterInputDeviceListener(inputDeviceListener) }
        super.onDestroy()
        if (::controller.isInitialized) controller.stopAndQuit()
        if (isFinishing) {
            // Isolate `:emu` native lifecycle per title/driver session.
            Process.killProcess(Process.myPid())
        }
    }

    private fun enableImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    companion object {
        const val EXTRA_GAME_PATH = "game_path"
        const val EXTRA_TITLE_ID = "title_id"

        fun createIntent(context: Context, gamePath: String, titleId: String): Intent =
            Intent(context, EmulationActivity::class.java).apply {
                putExtra(EXTRA_GAME_PATH, gamePath)
                putExtra(EXTRA_TITLE_ID, titleId)
            }
    }
}

@Composable
private fun GameSurfaceView(
    onSurfaceReady: (android.view.Surface) -> Unit,
    onSurfaceResize: (Int, Int) -> Unit,
    onSurfaceDestroyed: () -> Unit,
) {
    AndroidView(
        factory = { ctx ->
            SurfaceView(ctx).apply {
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) {
                        onSurfaceReady(holder.surface)
                    }
                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                        onSurfaceResize(width, height)
                    }
                    override fun surfaceDestroyed(holder: SurfaceHolder) {
                        onSurfaceDestroyed()
                    }
                })
            }
        },
        modifier = Modifier.fillMaxSize(),
    )
}

@Composable
private fun TelemetryHudPill(
    telemetry: TelemetrySnapshot,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Color(0xB80E1014),
        modifier = modifier,
    ) {
        val text = buildString {
            append(String.format(Locale.US, "%.1f FPS", telemetry.fps))
            if (telemetry.frameTimeMs > 0f) {
                append(String.format(Locale.US, " • %.1f ms", telemetry.frameTimeMs))
            }
            if (telemetry.gpuBusyPct >= 0) {
                append(" • GPU ${telemetry.gpuBusyPct}%")
            }
            if (telemetry.gpuClockMhz > 0) {
                append(" @ ${telemetry.gpuClockMhz} MHz")
            }
            if (telemetry.gpuTempC > 0f) {
                append(String.format(Locale.US, " • %.0f°C", telemetry.gpuTempC))
            }
            if (telemetry.shaderCompilesInFlight > 0) {
                append(" • Shaders ${telemetry.shaderCompilesInFlight}")
            }
        }
        Text(
            text = text,
            color = Color(0xFFE7EAF0),
            style = MaterialTheme.typography.labelMedium,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InGameQuickSheet(
    telemetry: TelemetrySnapshot,
    isPaused: Boolean,
    configRevision: Long,
    getValue: (SettingSpec<*>) -> Any,
    onUpdate: (SettingSpec<*>, Any) -> Unit,
    onTogglePause: () -> Unit,
    onResumeAndClose: () -> Unit,
    onExitGame: () -> Unit,
) {
    val quickSpecs = remember { SettingRegistry.all.filter { it.showInQuickMenu } }
    val quickValues = remember(configRevision) {
        quickSpecs.associate { spec -> spec.id to getValue(spec) }
    }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        sheetState = sheetState,
        onDismissRequest = onResumeAndClose,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .navigationBarsPadding(),
        ) {
            SectionHeader(
                title = "Menu Rápido Xclipse",
                subtitle = String.format(Locale.US, "%.1f FPS • GPU %d%% • rev=%d", telemetry.fps, telemetry.gpuBusyPct, configRevision),
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onResumeAndClose, contentPadding = PaddingValues(horizontal = 12.dp), modifier = Modifier.weight(1f)) {
                    Text("Voltar")
                }
                OutlinedButton(onClick = onTogglePause, contentPadding = PaddingValues(horizontal = 12.dp), modifier = Modifier.weight(1f)) {
                    Text(if (isPaused) "Despausar" else "Pausar")
                }
                OutlinedButton(
                    onClick = onExitGame,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) {
                    Text("Sair")
                }
            }
            Spacer(Modifier.height(12.dp))
            quickSpecs.forEach { spec ->
                SettingControlRow(
                    spec = spec,
                    currentValue = quickValues[spec.id] ?: spec.defaultValue,
                    onValueChange = { onUpdate(spec, it) },
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
