package com.xeniaxclipse.emu.backup

import android.os.Environment
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@Serializable
data class BackupFileRecord(
    val path: String,
    val sizeBytes: Long,
    val sha256: String,
)

@Serializable
data class BackupManifest(
    val schemaVersion: Int = 1,
    val appVersion: String,
    val appVersionCode: Long,
    val createdAtIso: String,
    val reason: String,
    val profileCount: Int,
    val saveTitleCount: Int,
    val gameConfigCount: Int,
    val patchCount: Int,
    val hasGlobalConfig: Boolean,
    val files: List<BackupFileRecord>,
)

@Serializable
private data class VaultVersionStamp(
    val lastVersionName: String = "",
    val lastVersionCode: Long = 0L,
    val lastFingerprint: String = "",
    val lastBackupIso: String = "",
)

data class VaultStatus(
    val profileCount: Int = 0,
    val saveTitleCount: Int = 0,
    val gameConfigCount: Int = 0,
    val patchCount: Int = 0,
    val hasGlobalConfig: Boolean = false,
    val totalDataBytes: Long = 0L,
    val internalSnapshotCount: Int = 0,
    val externalSnapshotCount: Int = 0,
    val externalMirrorAvailable: Boolean = false,
    val externalDirPath: String = "",
    val latestBackupIso: String = "",
    val latestExternalBackup: File? = null,
    val latestExternalSummary: String = "",
    val needsAutoRestoreOffer: Boolean = false,
) {
    val hasLocalUserData: Boolean
        get() = profileCount > 0 || saveTitleCount > 0 || gameConfigCount > 0 || patchCount > 0 || hasGlobalConfig
}

data class BackupExportResult(
    val zipFile: File,
    val externalMirrorFile: File?,
    val manifest: BackupManifest,
    val sizeBytes: Long,
)

data class BackupRestoreResult(
    val restoredFileCount: Int,
    val safetySnapshotFile: File?,
    val manifest: BackupManifest?,
)

/**
 * Redundant 3-layer backup vault protecting user saves, Xbox 360 profiles, global/per-game
 * configs, custom patches, and library folders across app upgrades and clean reinstalls:
 *
 * 1. Primary live storage (`<storageRoot>`): `content/`, `xenia-canary.config.toml`, `config/`,
 *    `patches/`, `library_index.json`.
 * 2. Internal rolling vault (`<storageRoot>/backups/auto/`): up to 5 atomic SHA-256-verified
 *    snapshots triggered automatically on version upgrades, pre-update, pre-restore, and
 *    when saves/configs change.
 * 3. External mirror vault (`/sdcard/Documents/XeniaXclipse/Backups/`): survives full app
 *    uninstalls and enables 1-tap automatic recovery on clean reinstalls.
 */
class BackupVaultManager(
    val storageRoot: File,
    val externalVaultDir: File = defaultExternalVaultDir(),
    private val maxRollingSnapshots: Int = 5,
) {
    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    val internalBackupsRoot: File get() = File(storageRoot, "backups")
    val internalAutoDir: File get() = File(internalBackupsRoot, "auto")
    val internalExportsDir: File get() = File(internalBackupsRoot, "exports")
    private val versionStampFile: File get() = File(internalBackupsRoot, "version_stamp.json")

    /**
     * Runs on startup and after returning from emulation:
     * - Never overwrites an existing external backup when local storage is empty (clean reinstall);
     *   instead flags [VaultStatus.needsAutoRestoreOffer] so the user can restore in 1 tap.
     * - Automatically snapshots on app version upgrades or whenever saves/configs changed.
     */
    fun syncAutomaticVault(appVersion: String, appVersionCode: Long): VaultStatus = synchronized(lock) {
        val localEntries = collectUserDataFiles()
        val hasLocalSavesOrConfigs = localEntries.any { rel ->
            rel.startsWith("content/") ||
                rel == GLOBAL_CONFIG_NAME ||
                rel.startsWith("config/") ||
                rel.startsWith("patches/")
        }

        if (hasLocalSavesOrConfigs) {
            val stamp = readVersionStamp()
            val fingerprint = computeFingerprint(localEntries)
            val versionChanged = stamp != null &&
                (stamp.lastVersionCode != appVersionCode || stamp.lastVersionName != appVersion)
            val contentChanged = stamp == null || stamp.lastFingerprint != fingerprint
            val externalMissing = isExternalMirrorWritable() && !File(externalVaultDir, AUTO_LATEST_NAME).isFile

            val reason = when {
                versionChanged -> "upgrade_${sanitizeTag(stamp!!.lastVersionName)}_to_${sanitizeTag(appVersion)}"
                stamp == null -> "initial_${sanitizeTag(appVersion)}"
                contentChanged -> "auto_sync"
                externalMissing -> "mirror_sync"
                else -> null
            }

            if (reason != null) {
                runCatching {
                    createSnapshotLocked(
                        appVersion = appVersion,
                        appVersionCode = appVersionCode,
                        reason = reason,
                        isManualExport = false,
                        entries = localEntries,
                        fingerprint = fingerprint,
                    )
                }
            }
        }
        inspectStatusLocked()
    }

    fun inspectStatus(): VaultStatus = synchronized(lock) {
        inspectStatusLocked()
    }

    fun createManualSnapshot(appVersion: String, appVersionCode: Long, reason: String = "manual"): BackupExportResult =
        synchronized(lock) {
            val entries = collectUserDataFiles()
            require(entries.isNotEmpty()) { "Nenhum save, profile ou configuração encontrado para fazer backup." }
            createSnapshotLocked(
                appVersion = appVersion,
                appVersionCode = appVersionCode,
                reason = reason,
                isManualExport = false,
                entries = entries,
                fingerprint = computeFingerprint(entries),
            )
        }

    fun exportFullBackup(appVersion: String, appVersionCode: Long): BackupExportResult = synchronized(lock) {
        val entries = collectUserDataFiles()
        require(entries.isNotEmpty()) { "Nenhum save, profile ou configuração encontrado para exportar." }
        createSnapshotLocked(
            appVersion = appVersion,
            appVersionCode = appVersionCode,
            reason = "export",
            isManualExport = true,
            entries = entries,
            fingerprint = computeFingerprint(entries),
        )
    }

    fun restoreFromZipFile(
        zipFile: File,
        appVersion: String,
        appVersionCode: Long,
    ): BackupRestoreResult = synchronized(lock) {
        require(zipFile.isFile && zipFile.length() > 0L) { "Arquivo de backup não encontrado ou vazio." }
        FileInputStream(zipFile).use { fis ->
            restoreFromStreamLocked(fis, appVersion, appVersionCode)
        }
    }

    fun restoreFromInputStream(
        inputStream: InputStream,
        appVersion: String,
        appVersionCode: Long,
    ): BackupRestoreResult = synchronized(lock) {
        restoreFromStreamLocked(inputStream, appVersion, appVersionCode)
    }

    fun restoreLatestExternalBackup(appVersion: String, appVersionCode: Long): BackupRestoreResult =
        synchronized(lock) {
            val latest = findLatestExternalBackup()
                ?: error("Nenhum backup externo encontrado em ${externalVaultDir.absolutePath}.")
            FileInputStream(latest).use { fis ->
                restoreFromStreamLocked(fis, appVersion, appVersionCode)
            }
        }

    fun inspectManifest(zipFile: File): BackupManifest? {
        if (!zipFile.isFile || zipFile.length() < 22L) return null
        return runCatching {
            ZipFile(zipFile).use { zf ->
                val entry = zf.getEntry(MANIFEST_ENTRY) ?: return@use null
                val text = zf.getInputStream(entry).bufferedReader().use { it.readText() }
                json.decodeFromString<BackupManifest>(text)
            }
        }.getOrNull()
    }

    private fun inspectStatusLocked(): VaultStatus {
        val entries = collectUserDataFiles()
        val stats = summarizeEntries(entries)
        val totalBytes = entries.sumOf { File(storageRoot, it).length() }
        val internalSnaps = listSnapshotZips(internalAutoDir)
        val externalWritable = isExternalMirrorWritable()
        val externalSnaps = listExternalBackups()
        val latestExternal = findLatestExternalBackup()
        val externalManifest = latestExternal?.let(::inspectManifest)
        val stamp = readVersionStamp()

        val hasLocalSavesOrProfiles = stats.profileCount > 0 || stats.saveTitleCount > 0
        val externalHasSavesOrConfigs = externalManifest != null && (
            externalManifest.profileCount > 0 ||
                externalManifest.saveTitleCount > 0 ||
                externalManifest.gameConfigCount > 0 ||
                externalManifest.hasGlobalConfig
            )
        val needsRestore = !hasLocalSavesOrProfiles &&
            stats.gameConfigCount == 0 &&
            latestExternal != null &&
            (externalHasSavesOrConfigs || externalManifest == null)

        val externalSummary = when {
            externalManifest != null -> buildString {
                append("${externalManifest.saveTitleCount} save(s), ${externalManifest.profileCount} profile(s), ")
                val cfgTotal = externalManifest.gameConfigCount + if (externalManifest.hasGlobalConfig) 1 else 0
                append("$cfgTotal config(s)")
                if (externalManifest.appVersion.isNotBlank()) append(" • v${externalManifest.appVersion}")
            }
            latestExternal != null -> latestExternal.name
            else -> ""
        }

        return VaultStatus(
            profileCount = stats.profileCount,
            saveTitleCount = stats.saveTitleCount,
            gameConfigCount = stats.gameConfigCount,
            patchCount = stats.patchCount,
            hasGlobalConfig = stats.hasGlobalConfig,
            totalDataBytes = totalBytes,
            internalSnapshotCount = internalSnaps.size,
            externalSnapshotCount = externalSnaps.size,
            externalMirrorAvailable = externalWritable,
            externalDirPath = externalVaultDir.absolutePath,
            latestBackupIso = stamp?.lastBackupIso?.ifBlank { externalManifest?.createdAtIso.orEmpty() }
                ?: externalManifest?.createdAtIso.orEmpty(),
            latestExternalBackup = latestExternal,
            latestExternalSummary = externalSummary,
            needsAutoRestoreOffer = needsRestore,
        )
    }

    private fun createSnapshotLocked(
        appVersion: String,
        appVersionCode: Long,
        reason: String,
        isManualExport: Boolean,
        entries: List<String>,
        fingerprint: String,
    ): BackupExportResult {
        val now = Date()
        val stampStr = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(now)
        val isoStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(now)
        val safeReason = sanitizeTag(reason)

        val targetDir = if (isManualExport) internalExportsDir else internalAutoDir
        targetDir.mkdirs()

        val zipName = if (isManualExport) {
            "XeniaXclipse_Backup_${stampStr}.zip"
        } else {
            "XeniaXclipse_Auto_${stampStr}_${safeReason}.zip"
        }
        val finalZip = File(targetDir, zipName)
        val tempZip = File(targetDir, "$zipName.tmp")

        val records = ArrayList<BackupFileRecord>(entries.size)
        val stats = summarizeEntries(entries)

        try {
            ZipOutputStream(BufferedOutputStream(FileOutputStream(tempZip))).use { zos ->
                for (relPath in entries) {
                    val src = File(storageRoot, relPath)
                    if (!src.isFile) continue
                    val digest = writeFileEntryWithSha256(zos, relPath, src)
                    records.add(
                        BackupFileRecord(
                            path = relPath,
                            sizeBytes = src.length(),
                            sha256 = digest,
                        )
                    )
                }

                val manifest = BackupManifest(
                    appVersion = appVersion,
                    appVersionCode = appVersionCode,
                    createdAtIso = isoStr,
                    reason = reason,
                    profileCount = stats.profileCount,
                    saveTitleCount = stats.saveTitleCount,
                    gameConfigCount = stats.gameConfigCount,
                    patchCount = stats.patchCount,
                    hasGlobalConfig = stats.hasGlobalConfig,
                    files = records,
                )
                writeTextEntry(zos, MANIFEST_ENTRY, json.encodeToString(manifest))
            }

            moveAtomically(tempZip, finalZip)
        } catch (t: Throwable) {
            tempZip.delete()
            throw t
        }

        val manifest = BackupManifest(
            appVersion = appVersion,
            appVersionCode = appVersionCode,
            createdAtIso = isoStr,
            reason = reason,
            profileCount = stats.profileCount,
            saveTitleCount = stats.saveTitleCount,
            gameConfigCount = stats.gameConfigCount,
            patchCount = stats.patchCount,
            hasGlobalConfig = stats.hasGlobalConfig,
            files = records,
        )

        if (!isManualExport) {
            pruneSnapshots(internalAutoDir, maxRollingSnapshots)
        } else {
            pruneSnapshots(internalExportsDir, maxRollingSnapshots)
        }

        val mirrored = mirrorToExternalVault(finalZip, zipName, isManualExport)

        writeVersionStamp(
            VaultVersionStamp(
                lastVersionName = appVersion,
                lastVersionCode = appVersionCode,
                lastFingerprint = fingerprint,
                lastBackupIso = isoStr,
            )
        )

        return BackupExportResult(
            zipFile = finalZip,
            externalMirrorFile = mirrored,
            manifest = manifest,
            sizeBytes = finalZip.length(),
        )
    }

    private fun restoreFromStreamLocked(
        inputStream: InputStream,
        appVersion: String,
        appVersionCode: Long,
    ): BackupRestoreResult {
        val stagingDir = File(internalBackupsRoot, "staging_restore_${System.currentTimeMillis()}")
        stagingDir.mkdirs()

        try {
            val stagingCanonical = stagingDir.canonicalPath + File.separator
            var manifest: BackupManifest? = null
            val extractedRelPaths = ArrayList<String>()
            var totalExtractedBytes = 0L

            ZipInputStream(BufferedInputStream(inputStream)).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    if (entry.isDirectory) {
                        zis.closeEntry()
                        continue
                    }
                    val normalized = entry.name.replace('\\', '/').trimStart('/')
                    if (normalized == MANIFEST_ENTRY) {
                        val manifestText = zis.readBytes().toString(Charsets.UTF_8)
                        manifest = json.decodeFromString<BackupManifest>(manifestText)
                        zis.closeEntry()
                        continue
                    }
                    require(isAllowedRestorePath(normalized)) {
                        "Entrada não permitida no backup: $normalized"
                    }
                    val outFile = File(stagingDir, normalized)
                    require(outFile.canonicalPath.startsWith(stagingCanonical)) {
                        "Caminho inválido (Zip Slip bloqueado): $normalized"
                    }
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { fos ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val n = zis.read(buf)
                            if (n < 0) break
                            totalExtractedBytes += n
                            require(totalExtractedBytes <= MAX_RESTORE_BYTES) {
                                "Backup excedeu o limite de segurança de 512 MB."
                            }
                            fos.write(buf, 0, n)
                        }
                    }
                    extractedRelPaths.add(normalized)
                    zis.closeEntry()
                }
            }

            require(extractedRelPaths.isNotEmpty()) {
                "O arquivo .zip não contém saves, profiles ou configurações do XeniaXclipse."
            }

            // Integrity verification before touching live user data.
            manifest?.let { m ->
                for (rec in m.files) {
                    if (!isAllowedRestorePath(rec.path)) continue
                    val staged = File(stagingDir, rec.path)
                    require(staged.isFile) { "Arquivo ausente no backup: ${rec.path}" }
                    if (rec.sha256.isNotBlank()) {
                        val actual = sha256OfFile(staged)
                        require(actual.equals(rec.sha256, ignoreCase = true)) {
                            "Falha de integridade (SHA-256) em ${rec.path}. Restauração abortada sem alterar seus arquivos."
                        }
                    }
                }
            }

            // Automatic safety rollback snapshot of existing live data before overwriting.
            val existingEntries = collectUserDataFiles()
            val safetySnap = if (existingEntries.isNotEmpty()) {
                runCatching {
                    createSnapshotLocked(
                        appVersion = appVersion,
                        appVersionCode = appVersionCode,
                        reason = "pre_restore",
                        isManualExport = false,
                        entries = existingEntries,
                        fingerprint = computeFingerprint(existingEntries),
                    ).zipFile
                }.getOrNull()
            } else {
                null
            }

            // Copy verified files into live storageRoot atomically per file.
            val rootCanonical = storageRoot.canonicalPath + File.separator
            for (rel in extractedRelPaths) {
                val src = File(stagingDir, rel)
                val dst = File(storageRoot, rel)
                require(dst.canonicalPath.startsWith(rootCanonical)) {
                    "Destino fora do storageRoot: $rel"
                }
                copyAtomically(src, dst)
            }

            // Update stamp so restored state matches fingerprint and doesn't immediately double-backup.
            val updatedEntries = collectUserDataFiles()
            val isoNow = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            writeVersionStamp(
                VaultVersionStamp(
                    lastVersionName = appVersion,
                    lastVersionCode = appVersionCode,
                    lastFingerprint = computeFingerprint(updatedEntries),
                    lastBackupIso = isoNow,
                )
            )

            return BackupRestoreResult(
                restoredFileCount = extractedRelPaths.size,
                safetySnapshotFile = safetySnap,
                manifest = manifest,
            )
        } finally {
            stagingDir.deleteRecursively()
        }
    }

    private fun mirrorToExternalVault(sourceZip: File, zipName: String, isManualExport: Boolean): File? {
        if (!isExternalMirrorWritable()) return null
        return runCatching {
            externalVaultDir.mkdirs()
            val namedCopy = File(externalVaultDir, zipName)
            copyAtomically(sourceZip, namedCopy)

            val latestCopy = File(externalVaultDir, AUTO_LATEST_NAME)
            copyAtomically(sourceZip, latestCopy)

            if (!isManualExport) {
                pruneExternalAutoSnapshots(maxRollingSnapshots)
            }
            namedCopy
        }.getOrNull()
    }

    private fun isExternalMirrorWritable(): Boolean {
        return runCatching {
            if (!externalVaultDir.exists()) {
                externalVaultDir.mkdirs()
            }
            if (!externalVaultDir.isDirectory) return@runCatching false
            val probe = File(externalVaultDir, ".write_probe.tmp")
            probe.writeText("ok")
            val ok = probe.isFile
            probe.delete()
            ok
        }.getOrDefault(false)
    }

    private fun listSnapshotZips(dir: File): List<File> =
        dir.listFiles { f -> f.isFile && f.name.endsWith(".zip") }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()

    private fun listExternalBackups(): List<File> =
        externalVaultDir.listFiles { f ->
            f.isFile && f.name.endsWith(".zip") && f.name != AUTO_LATEST_NAME
        }?.sortedByDescending { it.lastModified() }.orEmpty()

    private fun findLatestExternalBackup(): File? {
        val autoLatest = File(externalVaultDir, AUTO_LATEST_NAME)
        if (autoLatest.isFile && autoLatest.length() > 22L) return autoLatest
        return listExternalBackups().firstOrNull { it.length() > 22L }
    }

    private fun pruneSnapshots(dir: File, keepCount: Int) {
        val zips = listSnapshotZips(dir)
        if (zips.size <= keepCount) return
        zips.drop(keepCount).forEach { it.delete() }
    }

    private fun pruneExternalAutoSnapshots(keepCount: Int) {
        val autoZips = externalVaultDir.listFiles { f ->
            f.isFile && f.name.startsWith("XeniaXclipse_Auto_") && f.name.endsWith(".zip")
        }?.sortedByDescending { it.lastModified() }.orEmpty()
        if (autoZips.size <= keepCount) return
        autoZips.drop(keepCount).forEach { it.delete() }
    }

    internal fun collectUserDataFiles(): List<String> {
        val out = ArrayList<String>()
        if (File(storageRoot, GLOBAL_CONFIG_NAME).isFile) {
            out.add(GLOBAL_CONFIG_NAME)
        }
        if (File(storageRoot, LIBRARY_INDEX_NAME).isFile) {
            out.add(LIBRARY_INDEX_NAME)
        }
        collectTree(File(storageRoot, "config"), "config", out) { it.name.endsWith(".config.toml") }
        collectTree(File(storageRoot, "content"), "content", out) { !it.name.endsWith(".tmp") && !it.name.endsWith(".lock") }
        collectTree(File(storageRoot, "patches"), "patches", out) { !it.name.endsWith(".tmp") }
        out.sort()
        return out
    }

    private fun collectTree(
        dir: File,
        prefix: String,
        out: MutableList<String>,
        predicate: (File) -> Boolean,
    ) {
        if (!dir.isDirectory) return
        val children = dir.listFiles() ?: return
        for (child in children) {
            val rel = "$prefix/${child.name}"
            if (child.isDirectory) {
                collectTree(child, rel, out, predicate)
            } else if (child.isFile && predicate(child)) {
                out.add(rel)
            }
        }
    }

    private data class EntryStats(
        val profileCount: Int,
        val saveTitleCount: Int,
        val gameConfigCount: Int,
        val patchCount: Int,
        val hasGlobalConfig: Boolean,
    )

    private fun summarizeEntries(entries: List<String>): EntryStats {
        val profileXuids = HashSet<String>()
        val saveTitles = HashSet<String>()
        var gameConfigs = 0
        var patches = 0
        var hasGlobal = false

        for (rel in entries) {
            when {
                rel == GLOBAL_CONFIG_NAME -> hasGlobal = true
                rel.startsWith("config/") && rel.endsWith(".config.toml") -> gameConfigs++
                rel.startsWith("patches/") -> patches++
                rel.startsWith("content/") -> {
                    val parts = rel.split('/')
                    // Layout: content/<XUID>/<TITLE_ID>/<type>/<file>
                    if (parts.size >= 4) {
                        val xuid = parts[1].uppercase(Locale.US)
                        val tid = parts[2].uppercase(Locale.US)
                        if (tid == PROFILE_TITLE_ID) {
                            profileXuids.add(xuid)
                        } else if (HEX_8.matches(tid)) {
                            saveTitles.add(tid)
                        }
                    }
                }
            }
        }
        return EntryStats(
            profileCount = profileXuids.size,
            saveTitleCount = saveTitles.size,
            gameConfigCount = gameConfigs,
            patchCount = patches,
            hasGlobalConfig = hasGlobal,
        )
    }

    private fun computeFingerprint(entries: List<String>): String {
        val md = MessageDigest.getInstance("SHA-256")
        for (rel in entries) {
            val f = File(storageRoot, rel)
            val line = if (f.isFile && f.length() <= 64L * 1024L && (rel == LIBRARY_INDEX_NAME || rel.endsWith(".toml"))) {
                "$rel|${f.length()}|${sha256OfFile(f)}\n"
            } else {
                "$rel|${f.length()}|${f.lastModified()}\n"
            }
            md.update(line.toByteArray(Charsets.UTF_8))
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun readVersionStamp(): VaultVersionStamp? {
        if (!versionStampFile.isFile) return null
        return runCatching {
            json.decodeFromString<VaultVersionStamp>(versionStampFile.readText())
        }.getOrNull()
    }

    private fun writeVersionStamp(stamp: VaultVersionStamp) {
        versionStampFile.parentFile?.mkdirs()
        val tmp = File(versionStampFile.parentFile, "${versionStampFile.name}.tmp")
        tmp.writeText(json.encodeToString(stamp))
        moveAtomically(tmp, versionStampFile)
    }

    private fun isAllowedRestorePath(relPath: String): Boolean {
        if (relPath.isBlank() || relPath.contains("..") || relPath.startsWith("/")) return false
        return relPath == GLOBAL_CONFIG_NAME ||
            relPath == LIBRARY_INDEX_NAME ||
            relPath.startsWith("config/") ||
            relPath.startsWith("content/") ||
            relPath.startsWith("patches/")
    }

    private fun writeFileEntryWithSha256(zos: ZipOutputStream, entryName: String, file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        zos.putNextEntry(ZipEntry(entryName).apply { time = file.lastModified() })
        DigestInputStream(FileInputStream(file), md).use { dis ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = dis.read(buf)
                if (n < 0) break
                zos.write(buf, 0, n)
            }
        }
        zos.closeEntry()
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun writeTextEntry(zos: ZipOutputStream, entryName: String, content: String) {
        zos.putNextEntry(ZipEntry(entryName))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
    }

    private fun sha256OfFile(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = fis.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun copyAtomically(src: File, dst: File) {
        dst.parentFile?.mkdirs()
        val tmp = File(dst.parentFile, "${dst.name}.tmp")
        src.inputStream().use { input ->
            tmp.outputStream().use { output ->
                input.copyTo(output, bufferSize = 16 * 1024)
            }
        }
        moveAtomically(tmp, dst)
    }

    private fun moveAtomically(tmp: File, target: File) {
        target.parentFile?.mkdirs()
        if (target.exists() && !tmp.renameTo(target)) {
            target.delete()
        }
        if (tmp.exists() && !tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    private fun sanitizeTag(raw: String): String =
        raw.replace(Regex("[^A-Za-z0-9._-]"), "_").take(32).ifBlank { "snap" }

    companion object {
        const val MANIFEST_ENTRY = "00_manifest.json"
        const val AUTO_LATEST_NAME = "auto_latest.zip"
        const val GLOBAL_CONFIG_NAME = "xenia-canary.config.toml"
        const val LIBRARY_INDEX_NAME = "library_index.json"
        private const val PROFILE_TITLE_ID = "FFFE07D1"
        private val HEX_8 = Regex("^[0-9A-F]{8}$")
        private const val MAX_RESTORE_BYTES: Long = 512L * 1024L * 1024L

        fun defaultExternalVaultDir(): File = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
            "XeniaXclipse/Backups",
        )
    }
}
