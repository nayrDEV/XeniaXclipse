package com.xeniaxclipse.emu.driver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BootCanaryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `arms disarms and consumes crash rollback record`() {
        val canaryFile = File(tempFolder.root, "boot_canary.json")
        val canary = BootCanary(canaryFile)

        canary.arm(
            activeDriverId = "t27",
            activeDriverName = "RADV T27",
            activeDriverPath = "/data/driver/t27/vulkan.radeon.so",
            fallbackDriverPath = "",
        )
        val crashed = canary.consumeCrashRollback()
        assertEquals("t27", crashed?.activeDriverId)
        assertNull(canary.consumeCrashRollback())

        canary.arm("t27", "RADV T27", "/data/driver/t27/vulkan.radeon.so", "")
        canary.disarm()
        assertNull(canary.consumeCrashRollback())
    }
}
