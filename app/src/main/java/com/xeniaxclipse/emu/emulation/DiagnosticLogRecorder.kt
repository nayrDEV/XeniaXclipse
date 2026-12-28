package com.xeniaxclipse.emu.emulation

import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import com.xeniaxclipse.emu.config.RadvOverrides
import com.xeniaxclipse.emu.core.DeviceSummary
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ThreadCpuSample(
    val tid: Int,
    val name: String,
    val cpuPercent: Double,
)

data class ProcessCpuSnapshot(
    val totalCpuPercent: Double,
    val topThreads: List<ThreadCpuSample>,
    val cpuClocksMhz: List<Int>,
)

/**
 * Pure parser and delta tracker for Linux `/proc/self/task/{tid}/stat` +
 * `/sys/devices/system/cpu/cpuN/cpufreq/scaling_cur_freq`, giving real
 * per-thread CPU% (`Guest CPU 0..5`, `GPU Commands`, `GPU Submit`, etc.) and
 * live cluster frequencies inside the `:emu` process without root or ADB.
 */
class ProcCpuMonitor(
    private val clockTicksPerSec: Long = resolveClockTicksPerSec(),
    private val taskDir: File = File("/proc/self/task"),
    private val cpuSysfsRoot: File = File("/sys/devices/system/cpu"),
) {
    private var lastWallNs: Long = 0L
    private val lastThreadTicks = HashMap<Int, Long>()

    fun sample(nowNs: Long = SystemClock.elapsedRealtimeNanos()): ProcessCpuSnapshot {
        val currentTicks = HashMap<Int, Pair<String, Long>>()
        val taskEntries = runCatching { taskDir.listFiles() }.getOrNull().orEmpty()
        for (entry in taskEntries) {
            val tid = entry.name.toIntOrNull() ?: continue
            val statText = runCatching { File(entry, "stat").readText() }.getOrNull() ?: continue
            val parsed = parseProcStat(statText) ?: continue
            val comm = runCatching { File(entry, "comm").readText().trim() }.getOrNull()
                ?.takeIf { it.isNotBlank() } ?: parsed.first
            currentTicks[tid] = comm to parsed.second
        }

        val clocks = readCpuClocksMhz(cpuSysfsRoot)
        if (lastWallNs == 0L || nowNs <= lastWallNs) {
            lastWallNs = nowNs
            lastThreadTicks.clear()
            currentTicks.forEach { (tid, pair) -> lastThreadTicks[tid] = pair.second }
            return ProcessCpuSnapshot(0.0, emptyList(), clocks)
        }

        val elapsedSec = (nowNs - lastWallNs) / 1_000_000_000.0
        val ticksPerWindow = (elapsedSec * clockTicksPerSec).coerceAtLeast(1e-6)
        var totalPct = 0.0
        val active = ArrayList<ThreadCpuSample>(currentTicks.size)

        for ((tid, pair) in currentTicks) {
            val prev = lastThreadTicks[tid]
            if (prev != null && pair.second >= prev) {
                val deltaTicks = pair.second - prev
                val pct = (deltaTicks / ticksPerWindow) * 100.0
                totalPct += pct
                if (pct >= 0.5) {
                    active.add(ThreadCpuSample(tid, pair.first, pct))
                }
            }
        }

        lastWallNs = nowNs
        lastThreadTicks.clear()
        currentTicks.forEach { (tid, pair) -> lastThreadTicks[tid] = pair.second }

        active.sortByDescending { it.cpuPercent }
        return ProcessCpuSnapshot(
            totalCpuPercent = totalPct,
            topThreads = active.take(8),
            cpuClocksMhz = clocks,
        )
    }

    companion object {
        private fun resolveClockTicksPerSec(): Long =
            runCatching { Os.sysconf(OsConstants._SC_CLK_TCK) }
                .getOrNull()
                ?.takeIf { it > 0L }
                ?: 100L

        /**
         * Extracts `(comm, utime + stime)` from a Linux `/proc/<pid>/task/<tid>/stat` line.
         * Safely handles thread names containing spaces or parentheses (e.g. `Guest CPU 0`).
         */
        fun parseProcStat(statLine: String): Pair<String, Long>? {
            val openParen = statLine.indexOf('(')
            val closeParen = statLine.lastIndexOf(')')
            if (openParen < 0 || closeParen <= openParen) return null
            val comm = statLine.substring(openParen + 1, closeParen).trim()
            val after = statLine.substring(closeParen + 1).trim()
            if (after.isEmpty()) return null
            val fields = after.split(Regex("\\s+"))
            // After ") ", field[0] = state (3), field[11] = utime (14), field[12] = stime (15).
            if (fields.size <= 12) return null
            val utime = fields[11].toLongOrNull() ?: return null
            val stime = fields[12].toLongOrNull() ?: return null
            return comm to (utime + stime)
        }

        fun readCpuClocksMhz(cpuSysfsRoot: File = File("/sys/devices/system/cpu")): List<Int> {
            val result = ArrayList<Int>(8)
            for (cpu in 0 until 16) {
                val f = File(cpuSysfsRoot, "cpu$cpu/cpufreq/scaling_cur_freq")
                val khz = runCatching { f.takeIf { it.canRead() }?.readText()?.trim()?.toIntOrNull() }
                    .getOrNull() ?: break
                result.add(khz / 1000)
            }
            return result
        }

        fun formatClusterClocks(clocksMhz: List<Int>): String {
            if (clocksMhz.isEmpty()) return "-"
            // Group contiguous identical-clock cores into compact ranges (e.g. "0-3:1824 4-7:2400").
            val sb = StringBuilder()
            var i = 0
            while (i < clocksMhz.size) {
                var j = i
                while (j + 1 < clocksMhz.size && clocksMhz[j + 1] == clocksMhz[i]) {
                    j++
                }
                if (sb.isNotEmpty()) sb.append(' ')
                if (i == j) {
                    sb.append("c$i:${clocksMhz[i]}")
                } else {
                    sb.append("c$i-$j:${clocksMhz[i]}")
                }
                i = j + 1
            }
            return sb.toString()
        }
    }
}

/**
 * Records a structured GPU + CPU + per-thread diagnostic log when Modo Log is enabled.
 * Periodically flushes to disk so crash/kill sessions retain full telemetry up to the last second.
 */
class DiagnosticLogRecorder(
    private val storageRoot: File,
    private val deviceSummary: DeviceSummary,
    private val appVersion: String,
    private val gamePath: String,
    private val initialTitleId: String,
    private val driverDisplayName: String,
    private val driverSha256: String,
    private val radvOverrides: RadvOverrides,
) {
    private val lock = Any()
    private val cpuMonitor = ProcCpuMonitor()
    private var writer: BufferedWriter? = null
    private var sessionFile: File? = null
    private var startedAtMs: Long = 0L
    private var resolvedTitleId: String = initialTitleId.trim().uppercase()
    private var resolvedHashes: String = ""
    private var sampleCount: Int = 0
    private var lastFlushCount: Int = 0
    private var closed: Boolean = false

    // Running summary statistics
    private val fpsSamples = ArrayList<Float>()
    private val frameMsSamples = ArrayList<Float>()
    private var gpuBusySum = 0.0
    private var gpuBusyCount = 0
    private var gpuBusyPeak = -1
    private var gpuMhzSum = 0.0
    private var gpuMhzCount = 0
    private var gpuMhzMin = Int.MAX_VALUE
    private var gpuMhzMax = -1
    private var gpuTempSum = 0.0
    private var gpuTempCount = 0
    private var gpuTempPeak = -1f
    private var cpuTotalSum = 0.0
    private var cpuTotalPeak = 0.0
    private val threadCpuSum = HashMap<String, Double>()
    private val threadCpuSamples = HashMap<String, Int>()

    fun start(): File? = synchronized(lock) {
        if (writer != null || closed) return sessionFile
        val dir = diagnosticLogsDir(storageRoot)
        dir.mkdirs()
        pruneOldSessions(dir, keepCount = 10)

        startedAtMs = System.currentTimeMillis()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(startedAtMs))
        val safeTid = resolvedTitleId.ifBlank { "UNKNOWN" }.replace(Regex("[^A-Za-z0-9_-]"), "")
        val file = File(dir, "session_${stamp}_${safeTid}.txt")
        sessionFile = file

        val bw = runCatching { BufferedWriter(FileWriter(file, false)) }.getOrNull() ?: return null
        writer = bw
        writeHeader(bw, stamp)
        bw.flush()
        writeLatestPointer(dir, file, safeTid)
        cpuMonitor.sample() // prime initial jiffies baseline
        file
    }

    fun updateRuntimeIdentity(activeTitleId: String?, moduleHashes: LongArray?) = synchronized(lock) {
        val bw = writer ?: return
        val tid = activeTitleId?.trim()?.uppercase().orEmpty()
        if (tid.isNotBlank() && tid != resolvedTitleId) {
            resolvedTitleId = tid
            bw.appendLine("# runtime_title_id=$resolvedTitleId")
            sessionFile?.let { writeLatestPointer(diagnosticLogsDir(storageRoot), it, resolvedTitleId) }
        }
        if (moduleHashes != null && moduleHashes.isNotEmpty() && resolvedHashes.isEmpty()) {
            resolvedHashes = moduleHashes.joinToString(",") { String.format(Locale.US, "%016X", it) }
            bw.appendLine("# module_hashes=$resolvedHashes")
        }
    }

    fun recordSample(telemetry: TelemetrySnapshot): Unit = synchronized(lock) {
        val bw = writer ?: return
        if (closed) return

        val cpu = cpuMonitor.sample()
        val elapsedSec = ((System.currentTimeMillis() - startedAtMs) / 1000.0).coerceAtLeast(0.0)
        sampleCount++

        if (telemetry.fps > 0.1f) fpsSamples.add(telemetry.fps)
        if (telemetry.frameTimeMs > 0.1f) frameMsSamples.add(telemetry.frameTimeMs)
        if (telemetry.gpuBusyPct >= 0) {
            gpuBusySum += telemetry.gpuBusyPct
            gpuBusyCount++
            if (telemetry.gpuBusyPct > gpuBusyPeak) gpuBusyPeak = telemetry.gpuBusyPct
        }
        if (telemetry.gpuClockMhz > 0) {
            gpuMhzSum += telemetry.gpuClockMhz
            gpuMhzCount++
            if (telemetry.gpuClockMhz < gpuMhzMin) gpuMhzMin = telemetry.gpuClockMhz
            if (telemetry.gpuClockMhz > gpuMhzMax) gpuMhzMax = telemetry.gpuClockMhz
        }
        if (telemetry.gpuTempC > 0f) {
            gpuTempSum += telemetry.gpuTempC
            gpuTempCount++
            if (telemetry.gpuTempC > gpuTempPeak) gpuTempPeak = telemetry.gpuTempC
        }
        if (cpu.totalCpuPercent > 0.0) {
            cpuTotalSum += cpu.totalCpuPercent
            if (cpu.totalCpuPercent > cpuTotalPeak) cpuTotalPeak = cpu.totalCpuPercent
            for (t in cpu.topThreads) {
                threadCpuSum[t.name] = (threadCpuSum[t.name] ?: 0.0) + t.cpuPercent
                threadCpuSamples[t.name] = (threadCpuSamples[t.name] ?: 0) + 1
            }
        }

        val topThreadsStr = if (cpu.topThreads.isEmpty()) {
            "-"
        } else {
            cpu.topThreads.take(6).joinToString(", ") {
                String.format(Locale.US, "%s:%.0f%%", it.name, it.cpuPercent)
            }
        }
        val clocksStr = ProcCpuMonitor.formatClusterClocks(cpu.cpuClocksMhz)

        val line = String.format(
            Locale.US,
            "%6.1f | %5.1f | %6.2f | %4d%% | %4d/%-4d | %5.1fC | %2d | %5.0f%% | %-22s | %s",
            elapsedSec,
            telemetry.fps,
            telemetry.frameTimeMs,
            telemetry.gpuBusyPct,
            telemetry.gpuClockMhz,
            telemetry.gpuMaxClockMhz,
            telemetry.gpuTempC,
            telemetry.shaderCompilesInFlight,
            cpu.totalCpuPercent,
            clocksStr,
            topThreadsStr,
        )
        runCatching {
            bw.appendLine(line)
            if (sampleCount - lastFlushCount >= 3) {
                bw.flush()
                lastFlushCount = sampleCount
            }
        }
    }

    fun stopAndFinalize() = synchronized(lock) {
        if (closed) return
        closed = true
        val bw = writer ?: return
        runCatching {
            writeSummary(bw)
            bw.flush()
            bw.close()
        }
        writer = null
    }

    private fun writeHeader(bw: BufferedWriter, stamp: String) {
        bw.appendLine("========================================================================")
        bw.appendLine("XeniaXclipse — Modo Log (Diagnóstico Completo GPU + CPU)")
        bw.appendLine("========================================================================")
        bw.appendLine("timestamp        : $stamp")
        bw.appendLine("app_version      : $appVersion")
        bw.appendLine("device           : ${deviceSummary.deviceName}")
        bw.appendLine("android          : ${deviceSummary.androidVersionLabel}")
        bw.appendLine("soc              : ${deviceSummary.socModel}")
        bw.appendLine("gpu_chip         : ${deviceSummary.xclipseChipLabel}")
        bw.appendLine("gpu_sysfs_model  : ${deviceSummary.sysfsGpuModel}")
        bw.appendLine("gpu_max_mhz      : ${deviceSummary.gpuMaxClockMhz ?: -1}")
        bw.appendLine("cpu_clusters     : ${deviceSummary.cpuClusterSummary}")
        bw.appendLine(String.format(Locale.US, "ram_gib          : %.1f GiB", deviceSummary.ramTotalGiB))
        bw.appendLine("vulkan_driver    : $driverDisplayName (sha256=${driverSha256.take(12)})")
        bw.appendLine("radv_overrides   : pbb=${radvOverrides.pbb} dcc=${radvOverrides.dcc} nggc=${radvOverrides.nggc} perf_log=1")
        bw.appendLine("game_path        : $gamePath")
        bw.appendLine("title_id         : ${resolvedTitleId.ifBlank { "(pending boot)" }}")
        bw.appendLine("core_diag_flags  : log_gpu_frame_time_breakdown=true, passes=true, resolve_dest_diag=true, replay_stats=true, a64_log_ra_stats=true")
        bw.appendLine("------------------------------------------------------------------------")
        bw.appendLine("  t_s  |  FPS  | frm_ms | GPU%  |  GPU MHz  |  Temp  | SH |  CPU%  | CPU Clocks (MHz)       | Top Threads (% of 1 core)")
        bw.appendLine("------------------------------------------------------------------------")
    }

    private fun writeSummary(bw: BufferedWriter) {
        val durSec = ((System.currentTimeMillis() - startedAtMs) / 1000.0).coerceAtLeast(0.0)
        bw.appendLine("========================================================================")
        bw.appendLine("RESUMO DA SESSÃO")
        bw.appendLine("========================================================================")
        bw.appendLine(String.format(Locale.US, "duration_sec     : %.1f s (%d amostras)", durSec, sampleCount))
        bw.appendLine("title_id         : ${resolvedTitleId.ifBlank { "UNKNOWN" }}")
        if (resolvedHashes.isNotEmpty()) {
            bw.appendLine("module_hashes    : $resolvedHashes")
        }
        if (fpsSamples.isNotEmpty()) {
            val sorted = fpsSamples.sorted()
            val avg = sorted.average()
            val p10 = sorted[(sorted.size * 0.10).toInt().coerceIn(0, sorted.lastIndex)]
            bw.appendLine(String.format(Locale.US, "fps              : avg=%.2f  p10=%.1f  min=%.1f  max=%.1f", avg, p10, sorted.first(), sorted.last()))
        }
        if (frameMsSamples.isNotEmpty()) {
            val sorted = frameMsSamples.sorted()
            val avg = sorted.average()
            val p95 = sorted[(sorted.size * 0.95).toInt().coerceIn(0, sorted.lastIndex)]
            bw.appendLine(String.format(Locale.US, "frame_time_ms    : avg=%.2f  p95=%.2f  max=%.2f", avg, p95, sorted.last()))
        }
        if (gpuBusyCount > 0) {
            bw.appendLine(String.format(Locale.US, "gpu_busy_pct     : avg=%.1f%%  peak=%d%%", gpuBusySum / gpuBusyCount, gpuBusyPeak))
        }
        if (gpuMhzCount > 0) {
            bw.appendLine(String.format(Locale.US, "gpu_clock_mhz    : avg=%.0f  min=%d  max=%d MHz", gpuMhzSum / gpuMhzCount, gpuMhzMin, gpuMhzMax))
        }
        if (gpuTempCount > 0) {
            bw.appendLine(String.format(Locale.US, "gpu_temp_c       : avg=%.1fC  peak=%.1fC", gpuTempSum / gpuTempCount, gpuTempPeak))
        }
        if (sampleCount > 0) {
            bw.appendLine(String.format(Locale.US, "cpu_proc_total   : avg=%.1f%%  peak=%.1f%% (100%% = 1 core)", cpuTotalSum / sampleCount, cpuTotalPeak))
        }
        if (threadCpuSum.isNotEmpty()) {
            bw.appendLine("top_threads_avg  :")
            threadCpuSum.entries
                .sortedByDescending { it.value / sampleCount.coerceAtLeast(1) }
                .take(10)
                .forEach { (name, sum) ->
                    val avg = sum / sampleCount.coerceAtLeast(1)
                    val activeCount = threadCpuSamples[name] ?: 0
                    bw.appendLine(String.format(Locale.US, "  - %-22s avg=%5.1f%%  (ativo em %d/%d amostras)", name, avg, activeCount, sampleCount))
                }
        }
    }

    private fun writeLatestPointer(dir: File, file: File, titleId: String) {
        runCatching {
            File(dir, LATEST_POINTER_FILE).writeText(
                buildString {
                    appendLine("file=${file.name}")
                    appendLine("title_id=$titleId")
                    appendLine("game_path=$gamePath")
                    appendLine("started_at=$startedAtMs")
                }
            )
        }
    }

    companion object {
        const val DIR_NAME = "diagnostic_logs"
        const val LATEST_POINTER_FILE = "latest_session.txt"

        fun diagnosticLogsDir(storageRoot: File): File = File(storageRoot, DIR_NAME)

        fun pruneOldSessions(dir: File, keepCount: Int) {
            val sessions = dir.listFiles { f -> f.isFile && f.name.startsWith("session_") && f.name.endsWith(".txt") }
                ?.sortedByDescending { it.lastModified() }
                ?: return
            sessions.drop(keepCount).forEach { runCatching { it.delete() } }

            val zips = dir.listFiles { f -> f.isFile && f.name.startsWith("XeniaXclipse_Log_") && f.name.endsWith(".zip") }
                ?.sortedByDescending { it.lastModified() }
                ?: return
            zips.drop(5).forEach { runCatching { it.delete() } }
        }
    }
}
