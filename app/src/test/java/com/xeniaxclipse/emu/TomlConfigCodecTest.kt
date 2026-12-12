package com.xeniaxclipse.emu.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TomlConfigCodecTest {
    @Test
    fun `parses preserves comments and updates existing keys`() {
        val raw = """
            # Header
            [GPU]
            render_target_path = "performance" # comment with = and # inside
            draw_resolution_scale_x = 1

            [Vulkan]
            vulkan_async_skip_draws = true
        """.trimIndent()

        val doc = TomlDocument.parse(raw)
        assertEquals("performance", doc.getString("GPU", "render_target_path"))
        assertEquals(1, doc.getInt("GPU", "draw_resolution_scale_x"))
        assertEquals(true, doc.getBoolean("Vulkan", "vulkan_async_skip_draws"))

        doc.setValue("GPU", "render_target_path", "accuracy")
        doc.setValue("XeniaXclipse", "radv_pbb", 0)
        val out = doc.serialize()

        assertTrue(out.contains("render_target_path = \"accuracy\" # comment with = and # inside"))
        assertTrue(out.contains("[XeniaXclipse]\nradv_pbb = 0"))
    }

    @Test
    fun `removes keys cleanly and detects empty overlay`() {
        val doc = TomlDocument.parse("[GPU]\nvulkan_shading_rate = 1\n")
        assertFalse(doc.isEffectivelyEmpty())
        assertTrue(doc.remove("GPU", "vulkan_shading_rate"))
        assertNull(doc.getInt("GPU", "vulkan_shading_rate"))
        assertTrue(doc.isEffectivelyEmpty())
    }
}
