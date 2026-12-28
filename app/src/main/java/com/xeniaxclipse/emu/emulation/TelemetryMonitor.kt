package com.xeniaxclipse.emu.emulation

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import xendroid.compose.Emulator
import java.util.Locale

data class TelemetrySnapshot(
    val fps: Float = 0f,
    val frameTimeMs: Float = 0f,
    val gpuBusyPct: Int = -1,
    val gpuClockMhz: Int = -1,
    val gpuMaxClockMhz: Int = -1,
    val gpuTempC: Float = -1f,
    val shaderCompilesInFlight: Int = 0,
    val hostPresents: Long = 0L,
)

class TelemetryMonitor {
    private val _snapshot = MutableStateFlow(TelemetrySnapshot())
    val snapshot: StateFlow<TelemetrySnapshot> = _snapshot.asStateFlow()

    private var pollJob: Job? = null

    fun start(
        scope: CoroutineScope,
        onFirstFramePresented: () -> Unit = {},
        onHeartbeat: (TelemetrySnapshot) -> Unit = {},
    ) {
        if (pollJob?.isActive == true) return
        pollJob = scope.launch(Dispatchers.Default) {
            var tick = 0
            var firstFrameNotified = false
            while (isActive) {
                val raw = runCatching { Emulator.xclipse_telemetry_snapshot() }.getOrNull()
                if (raw != null && raw.size >= 8) {
                    val parsed = parseSnapshot(raw)
                    _snapshot.value = parsed
                    if (!firstFrameNotified && parsed.hostPresents > 0L) {
                        firstFrameNotified = true
                        onFirstFramePresented()
                    }
                    if (tick % 2 == 0) {
                        logPerfHeartbeat(parsed)
                        onHeartbeat(parsed)
                    }
                }
                tick++
                delay(500L)
            }
        }
    }

    fun stop() {
        pollJob?.cancel()
        pollJob = null
    }

    private fun parseSnapshot(raw: LongArray): TelemetrySnapshot = TelemetrySnapshot(
        gpuBusyPct = raw[0].toInt(),
        gpuClockMhz = if (raw[1] > 0L) (raw[1] / 1000L).toInt() else -1,
        gpuMaxClockMhz = if (raw[2] > 0L) (raw[2] / 1000L).toInt() else -1,
        gpuTempC = if (raw[3] > 0L) raw[3] / 1000f else -1f,
        fps = raw[4] / 10f,
        frameTimeMs = raw[5] / 1000f,
        shaderCompilesInFlight = raw[6].toInt().coerceAtLeast(0),
        hostPresents = raw[7],
    )

    private fun logPerfHeartbeat(s: TelemetrySnapshot) {
        val line = String.format(
            Locale.US,
            "fps=%.1f frame_ms=%.2f gpu_busy=%d gpu_mhz=%d/%d temp_c=%.1f shaders=%d presents=%d",
            s.fps,
            s.frameTimeMs,
            s.gpuBusyPct,
            s.gpuClockMhz,
            s.gpuMaxClockMhz,
            s.gpuTempC,
            s.shaderCompilesInFlight,
            s.hostPresents,
        )
        Log.i(TAG, line)
    }

    private companion object {
        const val TAG = "XeniaXclipsePerf"
    }
}
