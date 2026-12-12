package com.xeniaxclipse.emu.driver

import android.os.Build
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipInputStream

object DriverPackagePipeline {
    const val MAX_PACKAGE_BYTES: Long = 128L * 1024L * 1024L
    private const val ELF_HEADER_PROBE_BYTES = 20
    private const val ELF_CLASS_64 = 2
    private const val ELF_DATA_LSB = 1
    private const val ELF_TYPE_DYN = 3
    private const val ELF_MACHINE_AARCH64 = 183

    private val json = Json { ignoreUnknownKeys = true }

    fun installFromStream(
        input: InputStream,
        driversDir: File,
        source: DriverSource,
        sourceTag: String = "",
        currentApi: Int = Build.VERSION.SDK_INT,
        existingBySha: Map<String, InstalledDriver> = emptyMap(),
    ): Result<InstalledDriver> {
        driversDir.mkdirs()
        val tempZip = File(driversDir, "import-${UUID.randomUUID()}.zip.tmp")
        return try {
            copyStreamWithSizeLimit(input, tempZip)
            installFromZipFile(
                zipFile = tempZip,
                driversDir = driversDir,
                source = source,
                sourceTag = sourceTag,
                currentApi = currentApi,
                existingBySha = existingBySha,
            )
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            tempZip.delete()
        }
    }

    fun installFromZipFile(
        zipFile: File,
        driversDir: File,
        source: DriverSource,
        sourceTag: String = "",
        currentApi: Int = Build.VERSION.SDK_INT,
        existingBySha: Map<String, InstalledDriver> = emptyMap(),
    ): Result<InstalledDriver> = runCatching {
        require(zipFile.exists() && zipFile.isFile) { "Arquivo .zip não encontrado." }
        val fileLen = zipFile.length()
        require(fileLen in 1L..MAX_PACKAGE_BYTES) {
            "Tamanho do .zip inválido (${fileLen / (1024 * 1024)} MB; máximo 128 MB)."
        }

        val sha256 = sha256Hex(zipFile)
        existingBySha[sha256]?.let { existing ->
            if (File(existing.libraryPath).exists()) return@runCatching existing
        }

        driversDir.mkdirs()
        val stageDir = File(driversDir, "stage-${UUID.randomUUID()}")
        try {
            unzipSafely(zipFile, stageDir)
            val metaFile = findShallowestFile(stageDir, "meta.json")
            val meta = parseDriverMeta(metaFile, zipFile.nameWithoutExtension)
            require(meta.minApi <= currentApi) {
                "Driver exige Android API ${meta.minApi}, dispositivo está na API $currentApi."
            }

            val soFile = resolveSharedLibrary(stageDir, metaFile?.parentFile, meta.libraryName)
            val elfError = validateElf64Aarch64SharedObject(soFile)
            require(elfError == null) { elfError ?: "Biblioteca .so inválida." }

            val targetDir = File(driversDir, sha256.take(12))
            replaceDirectoryAtomically(stageDir, targetDir)

            val installedSo = locateMovedFile(stageDir, targetDir, soFile)
            applyExecutablePermissions(targetDir, installedSo)

            InstalledDriver(
                id = sha256.take(12),
                sha256 = sha256,
                displayName = meta.name.ifBlank { zipFile.nameWithoutExtension },
                driverVersion = meta.driverVersion.ifBlank { meta.packageVersion }.ifBlank { "1.0" },
                author = meta.author.ifBlank { meta.vendor }.ifBlank { "Custom" },
                libraryPath = installedSo.absolutePath,
                installDir = targetDir.absolutePath,
                source = source,
                sourceTag = sourceTag,
                installedAtEpochMs = System.currentTimeMillis(),
                minApi = meta.minApi,
            )
        } finally {
            stageDir.deleteRecursively()
        }
    }

    fun validateElf64Aarch64SharedObject(file: File): String? {
        if (!file.exists() || !file.isFile || file.length() < ELF_HEADER_PROBE_BYTES) {
            return "Arquivo ${file.name} não é uma biblioteca compartilhada válida."
        }
        val hdr = ByteArray(ELF_HEADER_PROBE_BYTES)
        RandomAccessFile(file, "r").use { raf -> raf.readFully(hdr) }

        val magicOk = hdr[0] == 0x7F.toByte() &&
            hdr[1] == 'E'.code.toByte() &&
            hdr[2] == 'L'.code.toByte() &&
            hdr[3] == 'F'.code.toByte()
        if (!magicOk) return "${file.name} não possui cabeçalho ELF válido."
        if (hdr[4].toInt() != ELF_CLASS_64 || hdr[5].toInt() != ELF_DATA_LSB) {
            return "${file.name} precisa ser ELF64 Little-Endian."
        }
        val elfType = readUint16Le(hdr, 16)
        val elfMachine = readUint16Le(hdr, 18)
        if (elfType != ELF_TYPE_DYN) {
            return "${file.name} não é uma biblioteca dinâmica ET_DYN (e_type=$elfType)."
        }
        if (elfMachine != ELF_MACHINE_AARCH64) {
            return "${file.name} não é arm64/AArch64 (e_machine=$elfMachine)."
        }
        return null
    }

    private fun copyStreamWithSizeLimit(input: InputStream, dest: File) {
        var total = 0L
        val buffer = ByteArray(16 * 1024)
        dest.outputStream().use { out ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                require(total <= MAX_PACKAGE_BYTES) { "Pacote excede o limite de 128 MB." }
                out.write(buffer, 0, read)
            }
        }
        require(total > 0L) { "Arquivo .zip vazio." }
    }

    private fun unzipSafely(zipFile: File, destDir: File) {
        destDir.mkdirs()
        val destCanonical = destDir.canonicalPath
        var extractedFiles = 0
        ZipInputStream(zipFile.inputStream().buffered()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val outFile = File(destDir, entry.name)
                val outCanonical = outFile.canonicalPath
                require(outCanonical.startsWith(destCanonical + File.separator)) {
                    "Entrada inválida detectada no .zip: ${entry.name}"
                }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    outFile.outputStream().use { zis.copyTo(it) }
                    extractedFiles++
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        require(extractedFiles > 0) { "O arquivo .zip não contém arquivos." }
    }

    private fun parseDriverMeta(metaFile: File?, fallbackName: String): DriverMeta {
        if (metaFile == null || !metaFile.exists()) {
            return DriverMeta(name = fallbackName.ifBlank { "Custom RADV Driver" })
        }
        return runCatching { json.decodeFromString<DriverMeta>(metaFile.readText()) }
            .getOrElse { throw IllegalArgumentException("meta.json inválido: ${it.message}") }
    }

    private fun resolveSharedLibrary(stageDir: File, metaDir: File?, libraryName: String): File {
        if (libraryName.isNotBlank() && metaDir != null) {
            val explicit = File(metaDir, libraryName)
            if (explicit.exists() && explicit.isFile) return explicit
        }
        if (libraryName.isNotBlank()) {
            findShallowestFile(stageDir, File(libraryName).name)?.let { return it }
        }
        val soCandidates = stageDir.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".so") }
            .toList()
        val preferred = soCandidates.firstOrNull {
            it.name.contains("vulkan", ignoreCase = true) || it.name.contains("radeon", ignoreCase = true)
        }
        return preferred ?: soCandidates.firstOrNull()
            ?: throw IllegalArgumentException("Nenhuma biblioteca .so Vulkan encontrada no pacote.")
    }

    private fun findShallowestFile(root: File, fileName: String): File? =
        root.walkTopDown()
            .filter { it.isFile && it.name.equals(fileName, ignoreCase = false) }
            .minByOrNull { it.relativeTo(root).path.count { ch -> ch == File.separatorChar } }

    private fun replaceDirectoryAtomically(sourceDir: File, targetDir: File) {
        if (targetDir.exists()) targetDir.deleteRecursively()
        if (!sourceDir.renameTo(targetDir)) {
            sourceDir.copyRecursively(targetDir, overwrite = true)
            sourceDir.deleteRecursively()
        }
    }

    private fun locateMovedFile(oldRoot: File, newRoot: File, originalFile: File): File {
        val rel = originalFile.relativeTo(oldRoot).path
        return File(newRoot, rel)
    }

    private fun applyExecutablePermissions(rootDir: File, soFile: File) {
        rootDir.walkTopDown().forEach { f ->
            if (f.isFile && (f.name.endsWith(".so") || f.name.contains(".so."))) {
                f.setReadable(true, false)
                f.setExecutable(true, false)
            }
        }
        soFile.setReadable(true, false)
        soFile.setExecutable(true, false)
    }

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(16 * 1024)
        file.inputStream().use { input ->
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun readUint16Le(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)
}
