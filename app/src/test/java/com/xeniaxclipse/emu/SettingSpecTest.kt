package com.xeniaxclipse.emu.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingSpecTest {
    @Test
    fun `all preset keys exist in registry`() {
        Presets.all.forEach { preset ->
            preset.values.keys.forEach { id ->
                assertNotNull("Missing spec for preset '${preset.id}' key '$id'", SettingRegistry.byId(id))
            }
        }
    }

    @Test
    fun `live option ordinals match core enum ordering`() {
        val ordinals = SettingRegistry.all.mapNotNull { spec ->
            spec.liveOptionOrdinal?.let { it to spec.id }
        }.toMap()
        assertEquals("vulkan_async_skip_draws", ordinals[0])
        assertEquals("msaa_4x_as_2x", ordinals[1])
        assertEquals("alpha_to_coverage_as_alpha_test", ordinals[2])
        assertEquals("vulkan_shading_rate", ordinals[3])
        assertTrue(SettingRegistry.all.any { it.showInQuickMenu })
    }

    @Test
    fun `formats values nicely for UI`() {
        val vrs = SettingRegistry.byId("vulkan_shading_rate")!!
        val asyncSkip = SettingRegistry.byId("vulkan_async_skip_draws")!!
        val midFrame = SettingRegistry.byId("vulkan_mid_frame_submission_draws")!!
        assertEquals("2x1 (VRS Leve)", SettingRegistry.formatValue(vrs, 1))
        assertEquals("Ligado", SettingRegistry.formatValue(asyncSkip, true))
        assertEquals("1300 draws", SettingRegistry.formatValue(midFrame, 1300))
    }
}
