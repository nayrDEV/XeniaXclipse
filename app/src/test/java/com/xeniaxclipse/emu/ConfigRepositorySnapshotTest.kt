package com.xeniaxclipse.emu

import com.xeniaxclipse.emu.config.ConfigRepository
import com.xeniaxclipse.emu.config.Presets
import com.xeniaxclipse.emu.config.SettingRegistry
import com.xeniaxclipse.emu.config.TomlDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ConfigRepositorySnapshotTest {
    private fun newRepo(): Pair<File, ConfigRepository> {
        val dir = Files.createTempDirectory("xenia_cfg_snap_test").toFile()
        val global = File(dir, "xenia-canary.config.toml")
        return dir to ConfigRepository(storageRoot = dir, globalConfigFile = global)
    }

    @Test
    fun snapshotReflectsToggleChoiceAndSliderWritesImmediately() {
        val (dir, repo) = newRepo()
        try {
            val toggle = SettingRegistry.byId("vulkan_auto_vrs_thermal")!!
            val choice = SettingRegistry.byId("vulkan_shading_rate")!!
            val slider = SettingRegistry.byId("apu_aaudio_buffer_bursts")!!

            val snap0 = repo.snapshot(SettingRegistry.all)
            assertEquals(0L, snap0.revision)
            assertEquals(false, snap0.values[toggle.id])
            assertEquals(0, snap0.values[choice.id])
            assertEquals(4, snap0.values[slider.id])

            repo.setValue(toggle, true)
            val snap1 = repo.snapshot(SettingRegistry.all)
            assertEquals(1L, snap1.revision)
            assertEquals(true, snap1.values[toggle.id])
            assertNotEquals(snap0, snap1)

            repo.setValue(choice, 3)
            repo.setValue(slider, 6)
            val snap2 = repo.snapshot(SettingRegistry.all)
            assertEquals(3L, snap2.revision)
            assertEquals(3, snap2.values[choice.id])
            assertEquals(6, snap2.values[slider.id])
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun perGameSnapshotTracksOverridesAndFallsBackToGlobal() {
        val (dir, repo) = newRepo()
        try {
            val perGameSpecs = SettingRegistry.all.filter { it.perGameAllowed }
            val vrs = SettingRegistry.byId("vulkan_shading_rate")!!
            val fps = SettingRegistry.byId("framerate_limit")!!

            repo.setValue(vrs, 1)
            repo.setValue(fps, 30, titleId = "545407E7")

            val snap = repo.snapshot(perGameSpecs, titleId = "545407E7")
            assertEquals(1, snap.values[vrs.id])
            assertFalse(vrs.id in snap.overriddenIds)
            assertEquals(30, snap.values[fps.id])
            assertTrue(fps.id in snap.overriddenIds)

            repo.clearPerGameOverride(fps, "545407E7")
            val cleared = repo.snapshot(perGameSpecs, titleId = "545407E7")
            assertEquals(0, cleared.values[fps.id])
            assertFalse(fps.id in cleared.overriddenIds)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun syncFromDiskDetectsCrossProcessEdits() {
        val (dir, repo) = newRepo()
        try {
            val hud = SettingRegistry.byId(SettingRegistry.KEY_SHOW_XCLIPSE_HUD)!!
            repo.setValue(hud, true)
            val before = repo.snapshot(SettingRegistry.all)
            assertEquals(true, before.values[hud.id])

            // Simulate `:emu` process writing directly to the global TOML file.
            val doc = TomlDocument.parse(repo.globalConfigFile.readText())
            doc.setValue(hud.section, hud.key, false)
            repo.globalConfigFile.writeText(doc.serialize())
            repo.globalConfigFile.setLastModified(repo.globalConfigFile.lastModified() + 2000L)

            assertTrue(repo.syncFromDiskIfChanged())
            val after = repo.snapshot(SettingRegistry.all)
            assertTrue(after.revision > before.revision)
            assertEquals(false, after.values[hud.id])
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun applyPresetAndResetDefaultsAdvanceSnapshot() {
        val (dir, repo) = newRepo()
        try {
            val balanced = Presets.all.first { it.id == "xclipse_balanced" }
            val maxFps = Presets.all.first { it.id == "xclipse_max_fps" }

            repo.applyPreset(maxFps)
            val s1 = repo.snapshot(SettingRegistry.all)
            assertEquals("none", s1.values["readback_resolve"])

            repo.applyPreset(balanced)
            val s2 = repo.snapshot(SettingRegistry.all)
            assertEquals("uma", s2.values["readback_resolve"])
            assertTrue(s2.revision > s1.revision)

            repo.resetGlobalToDefaults()
            val s3 = repo.snapshot(SettingRegistry.all)
            assertTrue(s3.revision > s2.revision)
        } finally {
            dir.deleteRecursively()
        }
    }
}
