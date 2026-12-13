package com.xeniaxclipse.emu

import com.xeniaxclipse.emu.ui.emulation.XboxTextInputRules
import org.junit.Assert.assertEquals
import org.junit.Test

class XboxTextInputRulesTest {
    @Test
    fun `resolveMaxLength handles invalid and large limits`() {
        assertEquals(XboxTextInputRules.DEFAULT_MAX_LENGTH, XboxTextInputRules.resolveMaxLength(0))
        assertEquals(XboxTextInputRules.DEFAULT_MAX_LENGTH, XboxTextInputRules.resolveMaxLength(-5))
        assertEquals(15, XboxTextInputRules.resolveMaxLength(15))
        assertEquals(XboxTextInputRules.HARD_MAX_LENGTH, XboxTextInputRules.resolveMaxLength(2048))
    }

    @Test
    fun `clampUtf16 enforces limit without splitting surrogate pairs`() {
        assertEquals("Xclipse", XboxTextInputRules.clampUtf16("Xclipse", 15))
        assertEquals("Xclip", XboxTextInputRules.clampUtf16("Xclipse", 5))
        // Rocket emoji is 2 UTF-16 code units; clamping at 3 must drop the unpaired high surrogate.
        val withEmoji = "AB\uD83D\uDE80Z"
        assertEquals("AB", XboxTextInputRules.clampUtf16(withEmoji, 3))
        assertEquals("AB\uD83D\uDE80", XboxTextInputRules.clampUtf16(withEmoji, 4))
    }
}
