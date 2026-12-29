package com.xeniaxclipse.emu.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.xeniaxclipse.emu.config.ConfigPreset
import com.xeniaxclipse.emu.config.SettingSpec
import com.xeniaxclipse.emu.config.SettingsSnapshot
import com.xeniaxclipse.emu.core.XeniaXclipseApp
import com.xeniaxclipse.emu.driver.BootCanaryRecord
import com.xeniaxclipse.emu.driver.DriverProbeResult
import com.xeniaxclipse.emu.driver.InstalledDriver
import com.xeniaxclipse.emu.driver.RemoteDriverRelease
import com.xeniaxclipse.emu.emulation.DiagnosticLogExporter
import com.xeniaxclipse.emu.emulation.DiagnosticLogsStatus
import com.xeniaxclipse.emu.library.GameEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val container = (app as XeniaXclipseApp).container
    val deviceSummary = container.deviceSummary
    val configRepo = container.configRepository
    private val driverRepo = container.driverRepository
    private val libraryRepo = container.gameLibraryRepository

    val games: StateFlow<List<GameEntry>> = libraryRepo.games
    val folders: StateFlow<List<String>> = libraryRepo.folders
    val installedDrivers: StateFlow<List<InstalledDriver>> = driverRepo.installed
    val activeDriverPath: StateFlow<String> = driverRepo.activeDriverPath
    val remoteReleases: StateFlow<List<RemoteDriverRelease>> = driverRepo.remoteReleases
    val rollbackNotice: StateFlow<BootCanaryRecord?> = driverRepo.lastRollbackNotice
    val configRevision: StateFlow<Long> = configRepo.revision

    private val _localDriverZips = MutableStateFlow<List<File>>(emptyList())
    val localDriverZips: StateFlow<List<File>> = _localDriverZips.asStateFlow()

    private val _isScanningLibrary = MutableStateFlow(false)
    val isScanningLibrary: StateFlow<Boolean> = _isScanningLibrary.asStateFlow()

    private val _isRefreshingCatalog = MutableStateFlow(false)
    val isRefreshingCatalog: StateFlow<Boolean> = _isRefreshingCatalog.asStateFlow()

    private val _downloadProgress = MutableStateFlow<Float?>(null)
    val downloadProgress: StateFlow<Float?> = _downloadProgress.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _diagnosticLogsStatus = MutableStateFlow(
        DiagnosticLogsStatus(xeLogBytes = 0L, sessionCount = 0, latestSessionTitleId = "", totalBytes = 0L)
    )
    val diagnosticLogsStatus: StateFlow<DiagnosticLogsStatus> = _diagnosticLogsStatus.asStateFlow()

    private val _isExportingLogs = MutableStateFlow(false)
    val isExportingLogs: StateFlow<Boolean> = _isExportingLogs.asStateFlow()

    private val diagnosticExporter: DiagnosticLogExporter by lazy {
        val appVer = runCatching {
            app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty()
        }.getOrDefault("0.1.0")
        DiagnosticLogExporter(
            configRepository = configRepo,
            deviceSummary = deviceSummary,
            appVersion = appVer,
            activeDriverLabel = {
                driverRepo.activeInstalledDriver()?.let { "${it.displayName} (${it.sha256.take(12)})" }
                    ?: "System Vulkan"
            },
        )
    }

    val hasCustomDriverInstalled: StateFlow<Boolean> = installedDrivers
        .let { flow ->
            MutableStateFlow(false).also {
                viewModelScope.launch {
                    flow.collect { list -> it.value = list.isNotEmpty() }
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    init {
        refreshLocalDriverZips()
        rescanLibrary()
        refreshGitHubDrivers()
        refreshDiagnosticLogsStatus()
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }

    fun refreshLocalDriverZips() {
        viewModelScope.launch(Dispatchers.IO) {
            _localDriverZips.value = driverRepo.discoverLocalDriverZips()
        }
    }

    fun rescanLibrary() {
        if (_isScanningLibrary.value) return
        viewModelScope.launch {
            _isScanningLibrary.value = true
            runCatching { libraryRepo.rescan() }
                .onSuccess { list -> _statusMessage.value = "${list.size} jogo(s) encontrados." }
                .onFailure { _statusMessage.value = "Erro ao escanear jogos: ${it.message}" }
            _isScanningLibrary.value = false
        }
    }

    fun addGameFolder(path: String) {
        libraryRepo.addFolder(path)
        rescanLibrary()
    }

    fun removeGameFolder(path: String) {
        libraryRepo.removeFolder(path)
        rescanLibrary()
    }

    fun markGamePlayed(game: GameEntry) {
        libraryRepo.markPlayed(game.path)
    }

    fun refreshGitHubDrivers() {
        if (_isRefreshingCatalog.value) return
        viewModelScope.launch {
            _isRefreshingCatalog.value = true
            driverRepo.refreshRemoteCatalog()
                .onFailure { _statusMessage.value = "GitHub RADV: ${it.message}" }
            _isRefreshingCatalog.value = false
        }
    }

    fun downloadAndInstallRelease(release: RemoteDriverRelease) {
        if (_downloadProgress.value != null) return
        viewModelScope.launch {
            _downloadProgress.value = 0f
            driverRepo.downloadAndInstallRemote(release) { progress ->
                _downloadProgress.value = progress
            }.onSuccess { installed ->
                _statusMessage.value = "Driver ${installed.displayName} instalado e ativado."
            }.onFailure { err ->
                _statusMessage.value = "Falha ao baixar/instalar driver: ${err.message}"
            }
            _downloadProgress.value = null
        }
    }

    fun importLocalZipUri(uri: Uri) {
        viewModelScope.launch {
            driverRepo.importLocalZipUri(uri)
                .onSuccess { installed ->
                    _statusMessage.value = "Driver ${installed.displayName} importado e ativado."
                }
                .onFailure { err ->
                    _statusMessage.value = "Importação falhou: ${err.message}"
                }
        }
    }

    fun importLocalZipFile(file: File) {
        viewModelScope.launch {
            driverRepo.importLocalZipFile(file)
                .onSuccess { installed ->
                    _statusMessage.value = "Driver ${installed.displayName} importado e ativado."
                }
                .onFailure { err ->
                    _statusMessage.value = "Importação falhou: ${err.message}"
                }
        }
    }

    fun activateDriver(driver: InstalledDriver) {
        driverRepo.activateDriver(driver)
        _statusMessage.value = "Driver ativo: ${driver.displayName}"
    }

    fun useSystemDriver() {
        driverRepo.useSystemDriver()
        _statusMessage.value = "Driver padrão do sistema (Samsung Vulkan) selecionado."
    }

    fun deleteDriver(driver: InstalledDriver) {
        driverRepo.deleteDriver(driver)
        _statusMessage.value = "Driver ${driver.displayName} removido."
    }

    fun recordProbeResult(driverId: String, result: DriverProbeResult) {
        driverRepo.updateProbeResult(driverId, result)
        _statusMessage.value = if (result.passed) {
            "Probe OK: ${result.gpuName} (Vulkan ${result.vulkanApi})"
        } else {
            "Probe falhou: ${result.message}"
        }
    }

    fun dismissRollbackNotice() = driverRepo.dismissRollbackNotice()

    fun getSetting(spec: SettingSpec<*>, titleId: String? = null): Any =
        configRepo.getValue(spec, titleId)

    fun settingsSnapshot(specs: List<SettingSpec<*>>, titleId: String? = null): SettingsSnapshot =
        configRepo.snapshot(specs, titleId)

    fun syncExternalConfigChanges() {
        configRepo.syncFromDiskIfChanged()
    }

    fun isOverriddenForGame(spec: SettingSpec<*>, titleId: String): Boolean =
        configRepo.isOverriddenForGame(spec, titleId)

    fun hasGameOverrides(titleId: String): Boolean =
        configRepo.hasGameOverrides(titleId)

    fun updateSetting(spec: SettingSpec<*>, value: Any, titleId: String? = null) {
        configRepo.setValue(spec, value, titleId)
    }

    fun clearGameOverride(spec: SettingSpec<*>, titleId: String) {
        configRepo.clearPerGameOverride(spec, titleId)
    }

    fun clearAllGameOverrides(titleId: String) {
        configRepo.clearAllGameOverrides(titleId)
        _statusMessage.value = "Configurações do jogo restauradas para o global."
    }

    fun applyPreset(preset: ConfigPreset, titleId: String? = null) {
        configRepo.applyPreset(preset, titleId)
        _statusMessage.value = "Preset aplicado: ${preset.name}"
    }

    fun resetGlobalDefaults() {
        configRepo.resetGlobalToDefaults()
        _statusMessage.value = "Ajustes globais restaurados."
    }

    fun refreshDiagnosticLogsStatus() {
        viewModelScope.launch(Dispatchers.IO) {
            _diagnosticLogsStatus.value = diagnosticExporter.inspectStatus()
        }
    }

    fun exportDiagnosticLogs(onZipReady: (File) -> Unit) {
        if (_isExportingLogs.value) return
        viewModelScope.launch {
            _isExportingLogs.value = true
            val result = withContext(Dispatchers.IO) {
                runCatching { diagnosticExporter.exportBundle() }
            }
            _isExportingLogs.value = false
            result.onSuccess { exported ->
                val kb = exported.sizeBytes / 1024.0
                _statusMessage.value = String.format(
                    Locale.US,
                    "Pacote salvo: %s (%.1f KB, %d arquivos)",
                    exported.zipFile.name,
                    kb,
                    exported.includedEntries.size,
                )
                refreshDiagnosticLogsStatus()
                onZipReady(exported.zipFile)
            }.onFailure { err ->
                _statusMessage.value = "Falha ao exportar logs: ${err.message}"
            }
        }
    }

    fun clearDiagnosticLogs() {
        viewModelScope.launch {
            val count = withContext(Dispatchers.IO) { diagnosticExporter.clearLogs() }
            refreshDiagnosticLogsStatus()
            _statusMessage.value = if (count > 0) {
                "Logs limpos ($count arquivo(s))."
            } else {
                "Nenhum log encontrado para limpar."
            }
        }
    }
}
