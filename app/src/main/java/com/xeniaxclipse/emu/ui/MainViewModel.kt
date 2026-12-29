package com.xeniaxclipse.emu.ui

import android.app.Application
import android.net.Uri
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.xeniaxclipse.emu.backup.VaultStatus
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
import com.xeniaxclipse.emu.update.AppReleaseInfo
import com.xeniaxclipse.emu.update.AppUpdateCheckResult
import com.xeniaxclipse.emu.update.GitHubAppUpdater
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
    private val backupVault = container.backupVaultManager

    val appVersionName: String = runCatching {
        app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty()
    }.getOrDefault("0.3.0-xclipse").ifBlank { "0.3.0-xclipse" }

    val appVersionCode: Long = runCatching {
        val info = app.packageManager.getPackageInfo(app.packageName, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
    }.getOrDefault(3L)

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

    private val _appUpdateResult = MutableStateFlow<AppUpdateCheckResult?>(null)
    val appUpdateResult: StateFlow<AppUpdateCheckResult?> = _appUpdateResult.asStateFlow()

    private val _isCheckingAppUpdate = MutableStateFlow(false)
    val isCheckingAppUpdate: StateFlow<Boolean> = _isCheckingAppUpdate.asStateFlow()

    private val _appUpdateDownloadProgress = MutableStateFlow<Float?>(null)
    val appUpdateDownloadProgress: StateFlow<Float?> = _appUpdateDownloadProgress.asStateFlow()

    private val _dismissedUpdateTag = MutableStateFlow<String?>(null)
    val dismissedUpdateTag: StateFlow<String?> = _dismissedUpdateTag.asStateFlow()

    private val _vaultStatus = MutableStateFlow(VaultStatus())
    val vaultStatus: StateFlow<VaultStatus> = _vaultStatus.asStateFlow()

    private val _isBackupBusy = MutableStateFlow(false)
    val isBackupBusy: StateFlow<Boolean> = _isBackupBusy.asStateFlow()

    private val _dismissedRestoreBanner = MutableStateFlow(false)
    val dismissedRestoreBanner: StateFlow<Boolean> = _dismissedRestoreBanner.asStateFlow()

    private val diagnosticExporter: DiagnosticLogExporter by lazy {
        DiagnosticLogExporter(
            configRepository = configRepo,
            deviceSummary = deviceSummary,
            appVersion = appVersionName,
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
        syncBackupVault()
        checkForAppUpdate(silent = true)
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }

    fun showStatusMessage(message: String) {
        _statusMessage.value = message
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

    // --- GitHub App Auto-Updater ---

    fun checkForAppUpdate(silent: Boolean = false) {
        if (_isCheckingAppUpdate.value) return
        viewModelScope.launch {
            _isCheckingAppUpdate.value = true
            val cacheDir = File(getApplication<Application>().cacheDir, "app_updates")
            val result = withContext(Dispatchers.IO) {
                GitHubAppUpdater.checkForUpdate(currentVersion = appVersionName, cacheDir = cacheDir)
            }
            _isCheckingAppUpdate.value = false
            result.onSuccess { info ->
                _appUpdateResult.value = info
                if (!silent) {
                    _statusMessage.value = if (info.hasUpdate && info.latestRelease != null) {
                        "Nova versão disponível: ${info.latestRelease.tagName}"
                    } else {
                        "Você já está na versão mais recente ($appVersionName)."
                    }
                }
            }.onFailure { err ->
                if (!silent) {
                    _statusMessage.value = "Falha ao verificar atualizações: ${err.message}"
                }
            }
        }
    }

    fun dismissUpdateBanner(tagName: String) {
        _dismissedUpdateTag.value = tagName
    }

    fun downloadAppUpdate(release: AppReleaseInfo, onApkReady: (File) -> Unit) {
        if (_appUpdateDownloadProgress.value != null) return
        viewModelScope.launch {
            _appUpdateDownloadProgress.value = 0f
            // Always take a redundant safety snapshot of saves/configs before updating.
            withContext(Dispatchers.IO) {
                runCatching {
                    backupVault.createManualSnapshot(
                        appVersion = appVersionName,
                        appVersionCode = appVersionCode,
                        reason = "pre_update_${release.tagName}",
                    )
                }
                _vaultStatus.value = backupVault.inspectStatus()
            }

            val destDir = File(getApplication<Application>().cacheDir, "updates")
            val result = withContext(Dispatchers.IO) {
                GitHubAppUpdater.downloadApk(release, destDir) { p ->
                    _appUpdateDownloadProgress.value = p
                }
            }
            _appUpdateDownloadProgress.value = null
            result.onSuccess { apk ->
                _statusMessage.value = "Backup salvo e APK ${release.tagName} pronto para instalar."
                onApkReady(apk)
            }.onFailure { err ->
                _statusMessage.value = "Falha ao baixar atualização: ${err.message}"
            }
        }
    }

    // --- Redundant Saves, Profiles & Configs Vault ---

    fun syncBackupVault() {
        viewModelScope.launch(Dispatchers.IO) {
            _vaultStatus.value = runCatching {
                backupVault.syncAutomaticVault(appVersionName, appVersionCode)
            }.getOrElse { backupVault.inspectStatus() }
        }
    }

    fun createBackupSnapshotNow() {
        if (_isBackupBusy.value) return
        viewModelScope.launch {
            _isBackupBusy.value = true
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    backupVault.createManualSnapshot(appVersionName, appVersionCode, reason = "manual")
                }
            }
            _vaultStatus.value = withContext(Dispatchers.IO) { backupVault.inspectStatus() }
            _isBackupBusy.value = false
            result.onSuccess { res ->
                val kb = res.sizeBytes / 1024.0
                val mirrorNote = if (res.externalMirrorFile != null) " + cópia externa OK" else " (interno)"
                _statusMessage.value = String.format(
                    Locale.US,
                    "Snapshot salvo: %d arquivo(s), %.1f KB%s",
                    res.manifest.files.size,
                    kb,
                    mirrorNote,
                )
            }.onFailure { err ->
                _statusMessage.value = "Backup não criado: ${err.message}"
            }
        }
    }

    fun exportFullBackup(onZipReady: (File) -> Unit) {
        if (_isBackupBusy.value) return
        viewModelScope.launch {
            _isBackupBusy.value = true
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    backupVault.exportFullBackup(appVersionName, appVersionCode)
                }
            }
            _vaultStatus.value = withContext(Dispatchers.IO) { backupVault.inspectStatus() }
            _isBackupBusy.value = false
            result.onSuccess { exported ->
                val kb = exported.sizeBytes / 1024.0
                val mirrorHint = if (exported.externalMirrorFile != null) {
                    " (cópia em Documents/XeniaXclipse/Backups)"
                } else {
                    ""
                }
                _statusMessage.value = String.format(
                    Locale.US,
                    "Backup pronto: %s (%.1f KB, %d arquivo(s))%s",
                    exported.zipFile.name,
                    kb,
                    exported.manifest.files.size,
                    mirrorHint,
                )
                onZipReady(exported.zipFile)
            }.onFailure { err ->
                _statusMessage.value = "Falha ao exportar backup: ${err.message}"
            }
        }
    }

    fun importBackupUri(uri: Uri) {
        if (_isBackupBusy.value) return
        viewModelScope.launch {
            _isBackupBusy.value = true
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val stream = getApplication<Application>().contentResolver.openInputStream(uri)
                        ?: error("Não foi possível abrir o arquivo selecionado.")
                    stream.use { input ->
                        backupVault.restoreFromInputStream(input, appVersionName, appVersionCode)
                    }
                }
            }
            finalizeRestore(result)
        }
    }

    fun restoreLatestExternalBackup() {
        if (_isBackupBusy.value) return
        viewModelScope.launch {
            _isBackupBusy.value = true
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    backupVault.restoreLatestExternalBackup(appVersionName, appVersionCode)
                }
            }
            finalizeRestore(result)
        }
    }

    fun dismissRestoreBanner() {
        _dismissedRestoreBanner.value = true
    }

    private suspend fun finalizeRestore(result: Result<com.xeniaxclipse.emu.backup.BackupRestoreResult>) {
        result.onSuccess { restored ->
            configRepo.reloadAllFromDisk()
            libraryRepo.reloadFromDisk()
            _dismissedRestoreBanner.value = true
            _statusMessage.value = "Restaurados ${restored.restoredFileCount} arquivo(s) com integridade SHA-256 verificada!"
        }.onFailure { err ->
            _statusMessage.value = "Falha na restauração: ${err.message}"
        }
        _vaultStatus.value = withContext(Dispatchers.IO) { backupVault.inspectStatus() }
        _isBackupBusy.value = false
    }
}
