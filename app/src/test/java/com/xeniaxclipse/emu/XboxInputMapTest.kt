package com.xeniaxclipse.emu

import com.xeniaxclipse.emu.emulation.XboxInputMap
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XboxInputMapTest {
    @Test
    fun `touch controls show only when enabled and unobstructed`() {
        assertTrue(XboxInputMap.shouldShowTouchControls(true, false, false, false))
        assertFalse(XboxInputMap.shouldShowTouchControls(false, false, false, false))
        assertFalse(XboxInputMap.shouldShowTouchControls(true, true, false, false))
        assertFalse(XboxInputMap.shouldShowTouchControls(true, false, true, false))
    }

    @Test
    fun `physical controller hides and returning to touch shows again`() {
        assertFalse(XboxInputMap.shouldShowTouchControls(true, false, false, true))
        assertTrue(XboxInputMap.shouldShowTouchControls(true, false, false, false))
    }
}
