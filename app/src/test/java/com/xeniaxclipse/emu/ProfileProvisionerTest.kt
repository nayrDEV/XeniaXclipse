package com.xeniaxclipse.emu.emulation

import com.xeniaxclipse.emu.config.ConfigRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class ProfileProvisionerTest {
    @Test
    fun `normalizeXuid validates 16-char non-zero hex`() {
        assertEquals("E00000001234ABCD", ProfileProvisioner.normalizeXuid(" e00000001234abcd "))
        assertNull(ProfileProvisioner.normalizeXuid("0000000000000000"))
        assertNull(ProfileProvisioner.normalizeXuid("1234"))
        assertNull(ProfileProvisioner.normalizeXuid("ZZZZ00001234ABCD"))
    }

    @Test
    fun `ensureDefaultProfile creates once and logs slot 0 idempotently`() {
        val dir = createTempDirectory("xeniaxclipse_prof_test").toFile()
        try {
            val repo = ConfigRepository(dir, File(dir, "xenia-canary.config.toml"))
            val store = mutableListOf<String>()
            var creates = 0

            val first = ProfileProvisioner.ensureDefaultProfile(
                configRepository = repo,
                contentRoot = File(dir, "content"),
                listXuids = { store.toList() },
                createProfile = {
                    creates++
                    "e000000000000101".also { store += it }
                },
            )
            assertEquals("E000000000000101", first)
            assertEquals(1, creates)
            assertEquals("E000000000000101", repo.getLoggedProfileXuid(0))

            // Second invocation reuses existing profile and does not recreate.
            val second = ProfileProvisioner.ensureDefaultProfile(
                configRepository = repo,
                contentRoot = File(dir, "content"),
                listXuids = { store.toList() },
                createProfile = {
                    creates++
                    "e000000000000999"
                },
            )
            assertEquals("E000000000000101", second)
            assertEquals(1, creates)
        } finally {
            dir.deleteRecursively()
        }
    }
}
