package com.xeniaxclipse.emu.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.xeniaxclipse.emu.config.Presets
import com.xeniaxclipse.emu.config.SettingRegistry
import com.xeniaxclipse.emu.core.StoragePermissions
import com.xeniaxclipse.emu.core.XeniaXclipseApp
import com.xeniaxclipse.emu.driver.DriverProbeActivity
import com.xeniaxclipse.emu.library.GameEntry
import com.xeniaxclipse.emu.ui.drivers.DriversScreen
import com.xeniaxclipse.emu.ui.emulation.EmulationActivity
import com.xeniaxclipse.emu.ui.library.LibraryScreen
import com.xeniaxclipse.emu.ui.settings.SettingsScreen
import com.xeniaxclipse.emu.ui.theme.XeniaXclipseTheme
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()
    private var handledDirectLaunch = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleDirectLaunchIntent(intent)

        setContent {
            XeniaXclipseTheme {
                MainShell(
                    viewModel = viewModel,
                    hasAllFilesPermission = { StoragePermissions.hasAllFilesAccess(this) },
                    onLaunchGame = { game ->
                        viewModel.markGamePlayed(game)
                        startActivity(EmulationActivity.createIntent(this, game.path, game.titleId))
                    },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handledDirectLaunch = false
        handleDirectLaunchIntent(intent)
    }

    /** Supports reproducible headless/ADB benchmarking launches (`--es game_path ...`). */
    private fun handleDirectLaunchIntent(launchIntent: Intent?) {
        val gamePath = launchIntent?.getStringExtra(EXTRA_GAME_PATH)?.trim().orEmpty()
        if (gamePath.isEmpty() || handledDirectLaunch) return
        handledDirectLaunch = true

        val presetId = launchIntent?.getStringExtra(EXTRA_PRESET)?.trim().orEmpty()
        val radvZip = launchIntent?.getStringExtra(EXTRA_RADV_ZIP)?.trim().orEmpty()
        val explicitTitleId = launchIntent?.getStringExtra(EXTRA_TITLE_ID)?.trim().orEmpty()
        val container = (application as XeniaXclipseApp).container

        lifecycleScope.launch {
            if (presetId.isNotEmpty()) {
                Presets.all.firstOrNull { it.id == presetId }?.let { preset ->
                    container.configRepository.applyPreset(preset)
                }
            }
            if (radvZip.equals("system", ignoreCase = true)) {
                container.driverRepository.useSystemDriver()
            } else if (radvZip.isNotEmpty() && File(radvZip).exists()) {
                container.driverRepository.importLocalZipFile(File(radvZip))
            }
            val titleId = explicitTitleId.ifBlank {
                container.gameLibraryRepository.games.value
                    .firstOrNull { it.path == gamePath }?.titleId.orEmpty()
            }
            startActivity(EmulationActivity.createIntent(this@MainActivity, gamePath, titleId))
        }
    }

    companion object {
        const val EXTRA_GAME_PATH = "game_path"
        const val EXTRA_RADV_ZIP = "radv_zip"
        const val EXTRA_PRESET = "preset"
        const val EXTRA_TITLE_ID = "title_id"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainShell(
    viewModel: MainViewModel,
    hasAllFilesPermission: () -> Boolean,
    onLaunchGame: (GameEntry) -> Unit,
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var hasStoragePerm by remember { mutableStateOf(hasAllFilesPermission()) }
    val snackbarHostState = remember { SnackbarHostState() }
    val lifecycleOwner = LocalLifecycleOwner.current

    val games by viewModel.games.collectAsState()
    val folders by viewModel.folders.collectAsState()
    val isScanning by viewModel.isScanningLibrary.collectAsState()
    val installedDrivers by viewModel.installedDrivers.collectAsState()
    val activeDriverPath by viewModel.activeDriverPath.collectAsState()
    val remoteReleases by viewModel.remoteReleases.collectAsState()
    val localDriverZips by viewModel.localDriverZips.collectAsState()
    val rollbackNotice by viewModel.rollbackNotice.collectAsState()
    val isRefreshingCatalog by viewModel.isRefreshingCatalog.collectAsState()
    val downloadProgress by viewModel.downloadProgress.collectAsState()
    val configRevision by viewModel.configRevision.collectAsState()
    val statusMessage by viewModel.statusMessage.collectAsState()
    val diagnosticLogsStatus by viewModel.diagnosticLogsStatus.collectAsState()
    val isExportingLogs by viewModel.isExportingLogs.collectAsState()
    val appUpdateResult by viewModel.appUpdateResult.collectAsState()
    val isCheckingAppUpdate by viewModel.isCheckingAppUpdate.collectAsState()
    val appUpdateDownloadProgress by viewModel.appUpdateDownloadProgress.collectAsState()
    val dismissedUpdateTag by viewModel.dismissedUpdateTag.collectAsState()
    val vaultStatus by viewModel.vaultStatus.collectAsState()
    val isBackupBusy by viewModel.isBackupBusy.collectAsState()
    val dismissedRestoreBanner by viewModel.dismissedRestoreBanner.collectAsState()

    val legacyPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        hasStoragePerm = hasAllFilesPermission()
        if (hasStoragePerm) {
            viewModel.refreshLocalDriverZips()
            viewModel.rescanLibrary()
            viewModel.syncBackupVault()
        }
    }

    val allFilesLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        hasStoragePerm = hasAllFilesPermission()
        if (hasStoragePerm) {
            viewModel.refreshLocalDriverZips()
            viewModel.rescanLibrary()
            viewModel.syncBackupVault()
        }
    }

    val zipPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importLocalZipUri(uri)
        }
    }

    val backupPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importBackupUri(uri)
        }
    }

    val probeLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { activityResult ->
        if (activityResult.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val data = activityResult.data ?: return@rememberLauncherForActivityResult
        val driverId = data.getStringExtra(DriverProbeActivity.EXTRA_DRIVER_ID).orEmpty()
        val parsed = DriverProbeActivity.parseProbeResult(data.getStringExtra(DriverProbeActivity.EXTRA_PROBE_RAW))
        if (driverId.isNotBlank()) {
            viewModel.recordProbeResult(driverId, parsed)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.syncExternalConfigChanges()
                viewModel.refreshDiagnosticLogsStatus()
                viewModel.syncBackupVault()
                val nowGranted = hasAllFilesPermission()
                if (nowGranted != hasStoragePerm) {
                    hasStoragePerm = nowGranted
                    if (nowGranted) {
                        viewModel.refreshLocalDriverZips()
                        viewModel.rescanLibrary()
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(statusMessage) {
        val msg = statusMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearStatusMessage()
    }

    val context = androidx.compose.ui.platform.LocalContext.current
    val availableUpdate = appUpdateResult?.takeIf { it.hasUpdate }?.latestRelease
        ?.takeIf { it.tagName != dismissedUpdateTag }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("XeniaXclipse") },
                actions = {
                    Text(
                        text = "v${viewModel.appVersionName.substringBefore('-')}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = 16.dp),
                    )
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Text("🎮") },
                    label = { Text("Jogos") },
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Text("⚡") },
                    label = { Text("Drivers") },
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Text("⚙") },
                    label = { Text("Ajustes") },
                )
            }
        },
    ) { innerPadding ->
        Column(modifier = Modifier.padding(innerPadding)) {
            if (availableUpdate != null) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "Nova atualização no GitHub: ${availableUpdate.tagName}",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "Seus saves e configs são salvos automaticamente antes de atualizar.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    if (availableUpdate.hasApkAsset) {
                                        viewModel.downloadAppUpdate(availableUpdate) { apk ->
                                            launchApkInstaller(context, apk) { msg ->
                                                viewModel.showStatusMessage(msg)
                                            }
                                        }
                                    } else {
                                        openUrl(context, availableUpdate.htmlUrl)
                                    }
                                },
                                enabled = appUpdateDownloadProgress == null,
                            ) {
                                Text(
                                    if (appUpdateDownloadProgress != null) {
                                        "Baixando ${(appUpdateDownloadProgress!! * 100).toInt()}%"
                                    } else {
                                        "Atualizar"
                                    }
                                )
                            }
                            TextButton(onClick = { viewModel.dismissUpdateBanner(availableUpdate.tagName) }) {
                                Text("Depois")
                            }
                        }
                    }
                }
            }

            if (vaultStatus.needsAutoRestoreOffer && !dismissedRestoreBanner) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "Backup externo encontrado!",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "Encontramos seus dados salvos (${vaultStatus.latestExternalSummary}). Deseja restaurar agora?",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = viewModel::restoreLatestExternalBackup,
                                enabled = !isBackupBusy,
                            ) {
                                Text(if (isBackupBusy) "Restaurando..." else "Restaurar Agora")
                            }
                            OutlinedButton(onClick = viewModel::dismissRestoreBanner) {
                                Text("Ignorar")
                            }
                        }
                    }
                }
            }

            Box(modifier = Modifier.weight(1f)) {
                when (selectedTab) {
                    0 -> LibraryScreen(
                        games = games,
                        folders = folders,
                        isScanning = isScanning,
                        hasStoragePermission = hasStoragePerm,
                        configRevision = configRevision,
                        onRequestStoragePermission = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                allFilesLauncher.launch(StoragePermissions.createAllFilesAccessIntent(context))
                            } else {
                                legacyPermLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.READ_EXTERNAL_STORAGE,
                                        Manifest.permission.WRITE_EXTERNAL_STORAGE,
                                    )
                                )
                            }
                        },
                        onRescan = viewModel::rescanLibrary,
                        onAddFolder = viewModel::addGameFolder,
                        onLaunchGame = onLaunchGame,
                        getGameSettingsSnapshot = { specs, titleId -> viewModel.settingsSnapshot(specs, titleId) },
                        onUpdateGameSetting = { spec, v, titleId -> viewModel.updateSetting(spec, v, titleId) },
                        onClearGameOverride = { spec, titleId -> viewModel.clearGameOverride(spec, titleId) },
                        onClearAllGameOverrides = { titleId -> viewModel.clearAllGameOverrides(titleId) },
                    )
                    1 -> DriversScreen(
                        deviceSummary = viewModel.deviceSummary,
                        activeDriverPath = activeDriverPath,
                        installedDrivers = installedDrivers,
                        remoteReleases = remoteReleases,
                        localZipFiles = localDriverZips,
                        rollbackNotice = rollbackNotice,
                        isRefreshingCatalog = isRefreshingCatalog,
                        downloadProgress = downloadProgress,
                        onDismissRollback = viewModel::dismissRollbackNotice,
                        onUseSystemDriver = viewModel::useSystemDriver,
                        onPickLocalZip = {
                            zipPickerLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                        },
                        onImportLocalZipFile = viewModel::importLocalZipFile,
                        onRefreshGitHub = viewModel::refreshGitHubDrivers,
                        onDownloadRelease = viewModel::downloadAndInstallRelease,
                        onProbeDriver = { driver ->
                            probeLauncher.launch(DriverProbeActivity.createIntent(context, driver))
                        },
                        onActivateDriver = viewModel::activateDriver,
                        onDeleteDriver = viewModel::deleteDriver,
                    )
                    else -> {
                        val globalSnapshot = remember(configRevision) {
                            viewModel.settingsSnapshot(SettingRegistry.all)
                        }
                        SettingsScreen(
                            settingsSnapshot = globalSnapshot,
                            onUpdateSetting = { spec, v -> viewModel.updateSetting(spec, v) },
                            onApplyPreset = { preset -> viewModel.applyPreset(preset) },
                            onResetDefaults = viewModel::resetGlobalDefaults,
                            appVersionName = viewModel.appVersionName,
                            appUpdateResult = appUpdateResult,
                            isCheckingAppUpdate = isCheckingAppUpdate,
                            appUpdateDownloadProgress = appUpdateDownloadProgress,
                            onCheckAppUpdate = { viewModel.checkForAppUpdate(silent = false) },
                            onDownloadAppUpdate = { release ->
                                viewModel.downloadAppUpdate(release) { apk ->
                                    launchApkInstaller(context, apk) { msg ->
                                        viewModel.showStatusMessage(msg)
                                    }
                                }
                            },
                            onOpenReleasesPage = { url -> openUrl(context, url) },
                            vaultStatus = vaultStatus,
                            isBackupBusy = isBackupBusy,
                            onExportFullBackup = {
                                viewModel.exportFullBackup { zipFile ->
                                    shareZipFile(
                                        context = context,
                                        zipFile = zipFile,
                                        subject = "XeniaXclipse Backup — ${zipFile.name}",
                                        chooserTitle = "Exportar saves, profiles e configs",
                                    )
                                }
                            },
                            onImportFullBackup = {
                                backupPickerLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                            },
                            onCreateBackupSnapshotNow = viewModel::createBackupSnapshotNow,
                            onRestoreLatestExternalBackup = viewModel::restoreLatestExternalBackup,
                            diagnosticLogsStatus = diagnosticLogsStatus,
                            isExportingLogs = isExportingLogs,
                            onExportDiagnosticLogs = {
                                viewModel.exportDiagnosticLogs { zipFile ->
                                    shareZipFile(
                                        context = context,
                                        zipFile = zipFile,
                                        subject = "XeniaXclipse Modo Log — ${zipFile.name}",
                                        chooserTitle = "Enviar logs do XeniaXclipse",
                                    )
                                }
                            },
                            onClearDiagnosticLogs = viewModel::clearDiagnosticLogs,
                        )
                    }
                }
            }
        }
    }
}

private fun shareZipFile(
    context: Context,
    zipFile: File,
    subject: String,
    chooserTitle: String,
) {
    runCatching {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            zipFile,
        )
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, subject)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(share, chooserTitle))
    }
}

private fun openUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
}

private fun launchApkInstaller(
    context: Context,
    apkFile: File,
    onFeedback: (String) -> Unit,
) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
        onFeedback("Autorize 'Instalar apps desconhecidos' para concluir a atualização.")
        runCatching {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
        return
    }
    runCatching {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile,
        )
        val install = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(install)
    }.onFailure { err ->
        onFeedback("Não foi possível abrir o instalador: ${err.message}")
    }
}
