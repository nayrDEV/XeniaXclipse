package com.xeniaxclipse.emu.emulation

import com.xeniaxclipse.emu.config.ConfigRepository
import com.xeniaxclipse.emu.core.DeviceSummary
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class DiagnosticLogsStatus(
    val xeLogBytes: Long,
    val sessionCount: Int,
    val latestSessionTitleId: String,
    val totalBytes: Long,
) {
    val hasAnyLogs: Boolean get() = xeLogBytes > 0L || sessionCount > 0
}

data class DiagnosticExportResult(
    val zipFile: File,
    val sizeBytes: Long,
    val includedEntries: List<String>,
)

/**
 * Packages everything needed to diagnose a game and author engine/title patches
 * into a single shareable `.zip` under `<storageRoot>/diagnostic_logs/`:
 * - `00_README_REPORT.txt` (hardware, driver, engine detection, active quirks & GPU/CPU highlights)
 * - `01_telemetry_cpu_gpu.txt` (latest 1 Hz GPU + per-thread CPU + cluster clock recording)
 * - `02_xe.log` (head + tail capped cleanly so large sessions still share smoothly)
 * - `03_xenia-canary.config.toml` & `04_game_configs/<TITLEID>.config.toml`
 * - `05_logcat_app.txt` (best-effort recent app logcat)
 */
class DiagnosticLogExporter(
    private val configRepository: ConfigRepository,
    private val deviceSummary: DeviceSummary,
    private val appVersion: String,
    private val activeDriverLabel: () -> String,
    private val logcatCollector: () -> String? = ::collectRecentAppLogcat,
) {
    private val storageRoot: File get() = configRepository.storageRoot
    private val diagDir: File get() = DiagnosticLogRecorder.diagnosticLogsDir(storageRoot)
    private val xeLogFile: File get() = File(storageRoot, "xe.log")

    fun inspectStatus(): DiagnosticLogsStatus {
        val xeBytes = xeLogFile.takeIf { it.isFile }?.length() ?: 0L
        val sessions = diagDir.listFiles { f ->
            f.isFile && f.name.startsWith("session_") && f.name.endsWith(".txt")
        }.orEmpty()
        val latestMeta = readLatestPointer()
        val sessionsBytes = sessions.sumOf { it.length() }
        return DiagnosticLogsStatus(
            xeLogBytes = xeBytes,
            sessionCount = sessions.size,
            latestSessionTitleId = latestMeta["title_id"].orEmpty(),
            totalBytes = xeBytes + sessionsBytes,
        )
    }

    fun exportBundle(): DiagnosticExportResult {
        diagDir.mkdirs()
        DiagnosticLogRecorder.pruneOldSessions(diagDir, keepCount = 10)

        val latestMeta = readLatestPointer()
        val latestSessionFile = resolveLatestSessionFile(latestMeta)
        val xeLogSlice = readBoundedXeLog(xeLogFile)
        val xeHighlights = extractXeLogHighlights(xeLogSlice)
        val titleId = latestMeta["title_id"]
            ?.takeIf { it.isNotBlank() && it != "UNKNOWN" }
            ?: xeHighlights.detectedTitleId
            ?: "SESSION"
        val safeTid = titleId.replace(Regex("[^A-Za-z0-9_-]"), "").ifBlank { "SESSION" }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val zipFile = File(diagDir, "XeniaXclipse_Log_${safeTid}_${stamp}.zip")

        val included = ArrayList<String>()
        ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { zos ->
            val readme = buildReadmeReport(
                stamp = stamp,
                titleId = safeTid,
                latestMeta = latestMeta,
                latestSessionFile = latestSessionFile,
                highlights = xeHighlights,
            )
            writeTextEntry(zos, "00_README_REPORT.txt", readme)
            included.add("00_README_REPORT.txt")

            if (latestSessionFile != null && latestSessionFile.isFile) {
                writeFileEntry(zos, "01_telemetry_cpu_gpu.txt", latestSessionFile)
                included.add("01_telemetry_cpu_gpu.txt")
            }

            if (xeLogSlice.isNotEmpty()) {
                writeTextEntry(zos, "02_xe.log", xeLogSlice)
                included.add("02_xe.log")
            }

            if (configRepository.globalConfigFile.isFile) {
                writeFileEntry(zos, "03_xenia-canary.config.toml", configRepository.globalConfigFile)
                included.add("03_xenia-canary.config.toml")
            }

            val configDir = File(storageRoot, "config")
            configDir.listFiles { f -> f.isFile && f.name.endsWith(".config.toml") }
                ?.sortedBy { it.name }
                ?.forEach { cfg ->
                    val entryName = "04_game_configs/${cfg.name}"
                    writeFileEntry(zos, entryName, cfg)
                    included.add(entryName)
                }

            val logcat = runCatching { logcatCollector() }.getOrNull()
            if (!logcat.isNullOrBlank()) {
                writeTextEntry(zos, "05_logcat_app.txt", logcat)
                included.add("05_logcat_app.txt")
            }
        }

        return DiagnosticExportResult(
            zipFile = zipFile,
            sizeBytes = zipFile.length(),
            includedEntries = included,
        )
    }

    fun clearLogs(): Int {
        var deleted = 0
        diagDir.listFiles()?.forEach { f ->
            if (f.isFile && f.delete()) deleted++
        }
        if (xeLogFile.isFile) {
            runCatching { FileOutputStream(xeLogFile, false).close() }
            deleted++
        }
        return deleted
    }

    private fun readLatestPointer(): Map<String, String> {
        val pointer = File(diagDir, DiagnosticLogRecorder.LATEST_POINTER_FILE)
        if (!pointer.isFile) return emptyMap()
        return runCatching {
            pointer.readLines()
                .mapNotNull { line ->
                    val idx = line.indexOf('=')
                    if (idx <= 0) null else line.substring(0, idx).trim() to line.substring(idx + 1).trim()
                }
                .toMap()
        }.getOrDefault(emptyMap())
    }

    private fun resolveLatestSessionFile(meta: Map<String, String>): File? {
        meta["file"]?.let { name ->
            val f = File(diagDir, name)
            if (f.isFile) return f
        }
        return diagDir.listFiles { f ->
            f.isFile && f.name.startsWith("session_") && f.name.endsWith(".txt")
        }?.maxByOrNull { it.lastModified() }
    }

    private fun buildReadmeReport(
        stamp: String,
        titleId: String,
        latestMeta: Map<String, String>,
        latestSessionFile: File?,
        highlights: XeLogHighlights,
    ): String = buildString {
        appendLine("========================================================================")
        appendLine("XeniaXclipse — Pacote de Diagnóstico (Modo Log)")
        appendLine("========================================================================")
        appendLine("export_timestamp : $stamp")
        appendLine("app_version      : $appVersion")
        appendLine("device           : ${deviceSummary.deviceName}")
        appendLine("android          : ${deviceSummary.androidVersionLabel}")
        appendLine("soc              : ${deviceSummary.socModel}")
        appendLine("gpu_chip         : ${deviceSummary.xclipseChipLabel}")
        appendLine("gpu_sysfs        : ${deviceSummary.sysfsGpuModel} (max ${deviceSummary.gpuMaxClockMhz ?: -1} MHz)")
        appendLine("cpu_clusters     : ${deviceSummary.cpuClusterSummary}")
        appendLine(String.format(Locale.US, "ram_gib          : %.1f GiB", deviceSummary.ramTotalGiB))
        appendLine("vulkan_driver    : ${activeDriverLabel()}")
        appendLine("diagnostic_mode  : ${configRepository.isDiagnosticLogModeEnabled()}")
        appendLine("title_id         : $titleId")
        latestMeta["game_path"]?.takeIf { it.isNotBlank() }?.let { appendLine("game_path        : $it") }
        latestSessionFile?.let { appendLine("telemetry_file   : ${it.name} (${it.length()} bytes)") }
        appendLine("xe_log_bytes     : ${xeLogFile.takeIf { it.isFile }?.length() ?: 0L}")
        appendLine()

        if (highlights.engineAndQuirks.isNotEmpty()) {
            appendLine("--- Engine Detectada & Quirks Ativos (xe.log) ---")
            highlights.engineAndQuirks.forEach { appendLine(it) }
            appendLine()
        }
        if (highlights.resolveDiag.isNotEmpty()) {
            appendLine("--- Diagnósticos de Resolve / Promoção / Miss (amostra) ---")
            highlights.resolveDiag.forEach { appendLine(it) }
            appendLine()
        }
        if (highlights.lastGpuBreakdown.isNotEmpty()) {
            appendLine("--- Último Breakdown GPU/CPU (xe.log) ---")
            highlights.lastGpuBreakdown.forEach { appendLine(it) }
            appendLine()
        }
    }

    private fun writeTextEntry(zos: ZipOutputStream, name: String, content: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
    }

    private fun writeFileEntry(zos: ZipOutputStream, name: String, file: File) {
        zos.putNextEntry(ZipEntry(name))
        FileInputStream(file).use { input -> input.copyTo(zos, bufferSize = 32 * 1024) }
        zos.closeEntry()
    }

    data class XeLogHighlights(
        val detectedTitleId: String?,
        val engineAndQuirks: List<String>,
        val resolveDiag: List<String>,
        val lastGpuBreakdown: List<String>,
    )

    companion object {
        private const val XE_LOG_HEAD_BYTES = 256L * 1024L
        private const val XE_LOG_TAIL_BYTES = 8L * 1024L * 1024L

        /**
         * Reads full `xe.log` if <= 8.25 MB, or keeps the first 256 KB (boot,
         * device/driver, engine detection & active quirks) + last 8 MB (gameplay
         * breakdown & crashes) so the zip stays fast and shareable on messaging apps.
         */
        fun readBoundedXeLog(file: File): String {
            if (!file.isFile || file.length() == 0L) return ""
            val len = file.length()
            if (len <= XE_LOG_HEAD_BYTES + XE_LOG_TAIL_BYTES) {
                return runCatching { file.readText(Charsets.UTF_8) }.getOrDefault("")
            }
            return runCatching {
                RandomAccessFile(file, "r").use { raf ->
                    val headBuf = ByteArray(XE_LOG_HEAD_BYTES.toInt())
                    raf.readFully(headBuf)
                    val tailBuf = ByteArray(XE_LOG_TAIL_BYTES.toInt())
                    raf.seek(len - XE_LOG_TAIL_BYTES)
                    raf.readFully(tailBuf)
                    buildString {
                        append(String(headBuf, Charsets.UTF_8))
                        appendLine()
                        appendLine("... [XeniaXclipse: ${len - XE_LOG_HEAD_BYTES - XE_LOG_TAIL_BYTES} bytes intermediários omitidos para manter o .zip compacto] ...")
                        appendLine()
                        append(String(tailBuf, Charsets.UTF_8))
                    }
                }
            }.getOrDefault("")
        }

        fun extractXeLogHighlights(xeLogText: String): XeLogHighlights {
            if (xeLogText.isBlank()) {
                return XeLogHighlights(null, emptyList(), emptyList(), emptyList())
            }
            var detectedTid: String? = null
            val engineAndQuirks = ArrayList<String>()
            val resolveDiag = ArrayList<String>()
            val breakdownWindow = ArrayDeque<String>(60)

            val tidRegex = Regex("(?:for|Title ID:?)\\s+([0-9A-Fa-f]{8})\\b")
            for (rawLine in xeLogText.lineSequence()) {
                val line = rawLine.trim()
                if (detectedTid == null &&
                    (line.contains("Engine detected for ") || line.contains("Game quirk for ") || line.contains("Title ID:"))
                ) {
                    detectedTid = tidRegex.find(line)?.groupValues?.getOrNull(1)?.uppercase()
                }
                if (engineAndQuirks.size < 40 && (
                        line.contains("Engine detected for") ||
                        line.contains("Engine quirk") ||
                        line.contains("Deferred host") ||
                        line.contains("Game quirk for") ||
                        line.contains("Host exact default") ||
                        line.contains("Vulkan device:") ||
                        line.contains("RADV")
                    )
                ) {
                    engineAndQuirks.add(line)
                }
                if (resolveDiag.size < 40 && (
                        line.contains("VkDirectRefused") ||
                        line.contains("VkDirectRectType") ||
                        line.contains("VkDirectFormatMismatch") ||
                        line.contains("VkServeMiss") ||
                        line.contains("VkPromoteDccCopy") ||
                        line.contains("VkCopyImageResolve") ||
                        line.contains("A64RA")
                    )
                ) {
                    resolveDiag.add(line)
                }
                if (line.contains("GpuFrame:") ||
                    line.contains("VkPassTime:") ||
                    line.contains("VkResolveTime:") ||
                    line.contains("VkMiscTime:") ||
                    line.contains("VkPassEndBarriers:") ||
                    line.contains("VkWatch:") ||
                    line.contains("VkReplay:") ||
                    line.contains("VkSlowSubmission:")
                ) {
                    if (breakdownWindow.size >= 45) breakdownWindow.removeFirst()
                    breakdownWindow.addLast(line)
                }
            }
            return XeLogHighlights(
                detectedTitleId = detectedTid,
                engineAndQuirks = engineAndQuirks,
                resolveDiag = resolveDiag,
                lastGpuBreakdown = breakdownWindow.toList(),
            )
        }

        private fun collectRecentAppLogcat(): String? = runCatching {
            val proc = ProcessBuilder("logcat", "-d", "-v", "time", "-t", "800")
                .redirectErrorStream(true)
                .start()
            val out = proc.inputStream.bufferedReader().use { it.readText() }
            proc.waitFor()
            out.takeIf { it.isNotBlank() }
        }.getOrNull()
    }
}
