package com.xeniaxclipse.emu.driver

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

class BootCanary(
    private val canaryFile: File,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun arm(
        activeDriverId: String,
        activeDriverName: String,
        activeDriverPath: String,
        fallbackDriverPath: String = "",
    ) {
        if (activeDriverPath.isBlank()) return
        val record = BootCanaryRecord(
            armedAtEpochMs = System.currentTimeMillis(),
            activeDriverId = activeDriverId,
            activeDriverName = activeDriverName,
            activeDriverPath = activeDriverPath,
            fallbackDriverPath = fallbackDriverPath,
        )
        canaryFile.parentFile?.mkdirs()
        canaryFile.writeText(json.encodeToString(record))
    }

    fun disarm() {
        if (canaryFile.exists()) {
            canaryFile.delete()
        }
    }

    fun consumeCrashRollback(): BootCanaryRecord? {
        if (!canaryFile.exists()) return null
        val record = runCatching {
            json.decodeFromString<BootCanaryRecord>(canaryFile.readText())
        }.getOrNull()
        canaryFile.delete()
        return record
    }

    companion object {
        // Mirrors android.app.ApplicationExitInfo.REASON_* constants so unit
        // tests on the JVM can exercise the policy without Android framework stubs.
        const val EXIT_REASON_EXIT_SELF = 1
        const val EXIT_REASON_SIGNALED = 2
        const val EXIT_REASON_LOW_MEMORY = 3
        const val EXIT_REASON_CRASH = 4
        const val EXIT_REASON_CRASH_NATIVE = 5
        const val EXIT_REASON_ANR = 6
        const val EXIT_REASON_INITIALIZATION_FAILURE = 7
        const val EXIT_REASON_USER_REQUESTED = 10
        const val EXIT_REASON_USER_STOPPED = 11

        /**
         * Returns true only when the previous `:emu` process exit indicates a
         * real crash / native abort / Vulkan init failure (or when no exit
         * reason is available on older APIs). Closing, force-stopping, or
         * SIGKILLing a hung guest must NOT silently wipe the user's selected
         * RADV driver. (Native driver SIGSEGV/SIGABRT/SIGBUS are reported as
         * REASON_CRASH_NATIVE on Android 11+, not REASON_SIGNALED.)
         */
        fun shouldRollbackForExitReason(exitReason: Int?): Boolean = when (exitReason) {
            null,
            EXIT_REASON_CRASH,
            EXIT_REASON_CRASH_NATIVE,
            EXIT_REASON_INITIALIZATION_FAILURE -> true
            else -> false
        }
    }
}
