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
}
