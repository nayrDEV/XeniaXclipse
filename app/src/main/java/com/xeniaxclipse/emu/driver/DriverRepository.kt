package com.xeniaxclipse.emu.driver

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import com.xeniaxclipse.emu.config.ConfigRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import xendroid.compose.Application
import java.io.File
import java.util.UUID

class DriverRepository(
    private val context: Context,
    private val driversDir: File,
    private val cacheRoot: File,
    private val configRepository: ConfigRepository,
    val bootCanary: BootCanary,
    private val buildVersion: String,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    private val indexFile = File(driversDir, "installed_drivers.json")
    private val lock = Any()

    private val _installed = MutableStateFlow<List<InstalledDriver>>(emptyList())
    val installed: StateFlow<List<InstalledDriver>> = _installed.asStateFlow()

    private val _activeDriverPath = MutableStateFlow(configRepository.getActiveDriverPath())
    val activeDriverPath: StateFlow<String> = _activeDriverPath.asStateFlow()

    private val _remoteReleases = MutableStateFlow<List<RemoteDriverRelease>>(emptyList())
    val remoteReleases: StateFlow<List<RemoteDriverRelease>> = _remoteReleases.asStateFlow()

    private val _lastRollbackNotice = MutableStateFlow<BootCanaryRecord?>(null)
    val lastRollbackNotice: StateFlow<BootCanaryRecord?> = _lastRollbackNotice.asStateFlow()

    init {
        reloadInstalled()
    }

    fun reloadInstalled() {
        synchronized(lock) {
            val loaded = if (indexFile.exists()) {
                runCatching { json.decodeFromString<List<InstalledDriver>>(indexFile.readText()) }
                    .getOrDefault(emptyList())
            } else emptyList()
            val cleaned = loaded.filter { File(it.libraryPath).exists() }
            if (cleaned.size != loaded.size) {
                persistIndexLocked(cleaned)
            }
            _installed.value = cleaned
            _activeDriverPath.value = configRepository.getActiveDriverPath()
        }
    }

    fun checkAndApplyBootCanaryRollback(): BootCanaryRecord? {
        val rolledBack = bootCanary.consumeCrashRollback() ?: return null
        val emuExitReason = lastEmuExitReasonSince(rolledBack.armedAtEpochMs)
        if (!BootCanary.shouldRollbackForExitReason(emuExitReason)) {
            return null
        }
        val fallback = rolledBack.fallbackDriverPath.takeIf { it.isNotBlank() && File(it).exists() }.orEmpty()
        applyActiveDriverPath(fallback)
        _lastRollbackNotice.value = rolledBack
        return rolledBack
    }

    private fun lastEmuExitReasonSince(armedAtEpochMs: Long): Int? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return runCatching {
            val am = context.getSystemService(ActivityManager::class.java) ?: return null
            val emuProcess = "${context.packageName}:emu"
            am.getHistoricalProcessExitReasons(context.packageName, 0, 8)
                .firstOrNull { info ->
                    info.processName == emuProcess && info.timestamp >= armedAtEpochMs - 2_000L
                }
                ?.reason
        }.getOrNull()
    }

    fun dismissRollbackNotice() {
        _lastRollbackNotice.value = null
    }

    fun discoverLocalDriverZips(): List<File> {
        val roots = listOf(
            File(Environment.getExternalStorageDirectory(), "game"),
            File(Environment.getExternalStorageDirectory(), "game/XBOX 360"),
            File(Environment.getExternalStorageDirectory(), "Download"),
        )
        return roots
            .filter { it.exists() && it.isDirectory && it.canRead() }
            .flatMap { dir -> dir.listFiles()?.toList().orEmpty() }
            .filter { f ->
                f.isFile && GitHubDriverCatalog.isCompatibleAndroidBionicAsset(f.name)
            }
            .distinctBy { it.canonicalPath }
            .sortedBy { it.name.lowercase() }
    }

    suspend fun refreshRemoteCatalog(): Result<List<RemoteDriverRelease>> =
        withContext(Dispatchers.IO) {
            GitHubDriverCatalog.fetchReleases(File(cacheRoot, "driver_catalog")).onSuccess { list ->
                _remoteReleases.value = list
            }
        }

    suspend fun downloadAndInstallRemote(
        release: RemoteDriverRelease,
        onProgress: (Float) -> Unit,
    ): Result<InstalledDriver> = withContext(Dispatchers.IO) {
        val tempZip = File(driversDir, "dl-${UUID.randomUUID()}.zip.tmp")
        try {
            val downloadResult = GitHubDriverCatalog.downloadReleaseZip(release, tempZip, onProgress)
            val file = downloadResult.getOrElse { return@withContext Result.failure(it) }
            val result = DriverPackagePipeline.installFromZipFile(
                zipFile = file,
                driversDir = driversDir,
                source = DriverSource.GITHUB_RADV_XCLIPSE,
                sourceTag = release.tagName,
                existingBySha = currentByShaMap(),
            )
            result.onSuccess { recordInstalled(it, activate = true) }
        } finally {
            tempZip.delete()
        }
    }

    suspend fun importLocalZipUri(uri: Uri): Result<InstalledDriver> = withContext(Dispatchers.IO) {
        val stream = context.contentResolver.openInputStream(uri)
            ?: return@withContext Result.failure(IllegalArgumentException("Não foi possível abrir o arquivo selecionado."))
        stream.use { input ->
            DriverPackagePipeline.installFromStream(
                input = input,
                driversDir = driversDir,
                source = DriverSource.LOCAL_ZIP,
                sourceTag = uri.lastPathSegment.orEmpty(),
                existingBySha = currentByShaMap(),
            ).onSuccess { recordInstalled(it, activate = true) }
        }
    }

    suspend fun importLocalZipFile(file: File): Result<InstalledDriver> = withContext(Dispatchers.IO) {
        DriverPackagePipeline.installFromZipFile(
            zipFile = file,
            driversDir = driversDir,
            source = DriverSource.LOCAL_ZIP,
            sourceTag = file.name,
            existingBySha = currentByShaMap(),
        ).onSuccess { recordInstalled(it, activate = true) }
    }

    fun activateDriver(driver: InstalledDriver) {
        applyActiveDriverPath(driver.libraryPath)
    }

    fun useSystemDriver() {
        applyActiveDriverPath("")
    }

    fun updateProbeResult(driverId: String, probe: DriverProbeResult) {
        synchronized(lock) {
            val updated = _installed.value.map { item ->
                if (item.id != driverId) item
                else item.copy(
                    probeState = if (probe.passed) DriverProbeState.PASSED else DriverProbeState.FAILED,
                    probedGpuName = probe.gpuName,
                    probedVulkanApi = probe.vulkanApi,
                    probeMessage = probe.message,
                )
            }
            persistIndexLocked(updated)
            _installed.value = updated
        }
    }

    fun deleteDriver(driver: InstalledDriver) {
        synchronized(lock) {
            if (_activeDriverPath.value == driver.libraryPath) {
                applyActiveDriverPath("")
            }
            File(driver.installDir).deleteRecursively()
            val updated = _installed.value.filterNot { it.id == driver.id }
            persistIndexLocked(updated)
            _installed.value = updated
        }
    }

    fun activeInstalledDriver(): InstalledDriver? {
        val path = _activeDriverPath.value
        if (path.isBlank()) return null
        return _installed.value.firstOrNull { it.libraryPath == path }
    }

    private fun applyActiveDriverPath(path: String) {
        configRepository.setActiveDriverPath(path)
        _activeDriverPath.value = path
        val activeSha = _installed.value.firstOrNull { it.libraryPath == path }?.sha256 ?: "system"
        ShaderCacheStamp(cacheRoot).invalidateIfChanged(buildVersion, activeSha)
    }

    private fun recordInstalled(driver: InstalledDriver, activate: Boolean) {
        synchronized(lock) {
            val next = (_installed.value.filterNot { it.sha256 == driver.sha256 } + driver)
                .sortedByDescending { it.installedAtEpochMs }
            persistIndexLocked(next)
            _installed.value = next
        }
        if (activate) {
            applyActiveDriverPath(driver.libraryPath)
        }
    }

    private fun currentByShaMap(): Map<String, InstalledDriver> =
        synchronized(lock) { _installed.value.associateBy { it.sha256 } }

    private fun persistIndexLocked(list: List<InstalledDriver>) {
        driversDir.mkdirs()
        indexFile.writeText(json.encodeToString(list))
    }

    companion object {
        fun fromApp(context: Context, configRepository: ConfigRepository): DriverRepository {
            val driversDir = Application.get_custom_driver_dir()
                ?: File(context.filesDir, "driver")
            val cacheRoot = File(configRepository.storageRoot, "cache")
            val canaryFile = File(configRepository.storageRoot, "boot_canary.json")
            val version = runCatching {
                context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
            }.getOrDefault("0.1.0")
            return DriverRepository(
                context = context,
                driversDir = driversDir,
                cacheRoot = cacheRoot,
                configRepository = configRepository,
                bootCanary = BootCanary(canaryFile),
                buildVersion = version,
            )
        }
    }
}
