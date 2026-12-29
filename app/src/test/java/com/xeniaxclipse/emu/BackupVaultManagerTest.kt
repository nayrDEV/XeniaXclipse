package com.xeniaxclipse.emu

import com.xeniaxclipse.emu.backup.BackupVaultManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class BackupVaultManagerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun seedUserData(storageRoot: File) {
        storageRoot.mkdirs()
        File(storageRoot, "xenia-canary.config.toml").writeText(
            """
            [Profiles]
            logged_profile_slot_0_xuid = "E030000058F25B47"
            [GPU]
            draw_resolution_scale = 1
            """.trimIndent()
        )
        File(storageRoot, "library_index.json").writeText("""{"folderPaths":["/sdcard/game/XBOX 360"],"games":[]}""")

        File(storageRoot, "config/4D5307D5.config.toml").apply {
            parentFile!!.mkdirs()
            writeText("[GPU]\nreadback_resolve = \"none\"\n")
        }
        File(storageRoot, "patches/4D5307D5 - Gears.patch.toml").apply {
            parentFile!!.mkdirs()
            writeText("title_id = \"4D5307D5\"\n")
        }
        File(storageRoot, "content/E030000058F25B47/FFFE07D1/00010000/E030000058F25B47").apply {
            parentFile!!.mkdirs()
            writeBytes(byteArrayOf(0x50, 0x52, 0x4F, 0x46, 0x01, 0x02))
        }
        File(storageRoot, "content/E030000058F25B47/534307E4/00000001/MiniNinjas").apply {
            parentFile!!.mkdirs()
            writeBytes("HIRO_SAVE_V1".toByteArray())
        }
        // Cache and logs must NEVER be archived into user backups.
        File(storageRoot, "cache/shader.bin").apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(128) { 0x7F })
        }
        File(storageRoot, "xe.log").writeText("heavy log content")
    }

    @Test
    fun syncCreatesRedundantInternalAndExternalSnapshotsAndExcludesCacheLogs() {
        val storage = tmp.newFolder("compose")
        val external = tmp.newFolder("external_vault")
        seedUserData(storage)

        val vault = BackupVaultManager(storageRoot = storage, externalVaultDir = external, maxRollingSnapshots = 3)
        val status = vault.syncAutomaticVault("0.2.0-xclipse", 2L)

        assertEquals(1, status.profileCount)
        assertEquals(1, status.saveTitleCount)
        assertEquals(1, status.gameConfigCount)
        assertEquals(1, status.patchCount)
        assertTrue(status.hasGlobalConfig)
        assertTrue(status.externalMirrorAvailable)
        assertEquals(1, status.internalSnapshotCount)
        assertTrue(File(external, BackupVaultManager.AUTO_LATEST_NAME).isFile)
        assertFalse(status.needsAutoRestoreOffer)

        // Verify zip contents exclude cache/ and xe.log and include SHA-256 manifest.
        ZipFile(File(external, BackupVaultManager.AUTO_LATEST_NAME)).use { zf ->
            assertNotNull(zf.getEntry(BackupVaultManager.MANIFEST_ENTRY))
            assertNotNull(zf.getEntry("xenia-canary.config.toml"))
            assertNotNull(zf.getEntry("config/4D5307D5.config.toml"))
            assertNotNull(zf.getEntry("content/E030000058F25B47/FFFE07D1/00010000/E030000058F25B47"))
            assertNotNull(zf.getEntry("content/E030000058F25B47/534307E4/00000001/MiniNinjas"))
            assertEquals(null, zf.getEntry("cache/shader.bin"))
            assertEquals(null, zf.getEntry("xe.log"))
        }

        // Version upgrade triggers an automatic pre-upgrade snapshot.
        Thread.sleep(15)
        val upgraded = vault.syncAutomaticVault("0.3.0-xclipse", 3L)
        assertEquals(2, upgraded.internalSnapshotCount)

        // Calling sync again with no changes is a no-op (no duplicate snapshot created).
        val unchanged = vault.syncAutomaticVault("0.3.0-xclipse", 3L)
        assertEquals(2, unchanged.internalSnapshotCount)
    }

    @Test
    fun cleanReinstallOffersAutoRestoreWithoutOverwritingExternalVault() {
        val oldStorage = tmp.newFolder("old_install")
        val external = tmp.newFolder("shared_docs_vault")
        seedUserData(oldStorage)

        val oldVault = BackupVaultManager(storageRoot = oldStorage, externalVaultDir = external)
        oldVault.syncAutomaticVault("0.2.0-xclipse", 2L)
        val externalZip = File(external, BackupVaultManager.AUTO_LATEST_NAME)
        assertTrue(externalZip.isFile)
        val originalExternalBytes = externalZip.readBytes()

        // Simulate full uninstall + fresh install of v0.3.0 (brand-new empty storageRoot).
        val freshStorage = tmp.newFolder("fresh_install")
        val freshVault = BackupVaultManager(storageRoot = freshStorage, externalVaultDir = external)
        val status = freshVault.syncAutomaticVault("0.3.0-xclipse", 3L)

        assertTrue("Clean reinstall must offer external backup restore", status.needsAutoRestoreOffer)
        assertTrue("External auto_latest.zip must remain untouched", originalExternalBytes.contentEquals(externalZip.readBytes()))

        val restored = freshVault.restoreLatestExternalBackup("0.3.0-xclipse", 3L)
        assertTrue(restored.restoredFileCount >= 6)
        assertEquals(
            "HIRO_SAVE_V1",
            File(freshStorage, "content/E030000058F25B47/534307E4/00000001/MiniNinjas").readText(),
        )
        assertTrue(File(freshStorage, "content/E030000058F25B47/FFFE07D1/00010000/E030000058F25B47").isFile)
        assertTrue(File(freshStorage, "config/4D5307D5.config.toml").isFile)
        assertFalse(freshVault.inspectStatus().needsAutoRestoreOffer)
    }

    @Test
    fun corruptedSha256AndZipSlipAreRejectedWithoutTouchingLiveData() {
        val storage = tmp.newFolder("live_storage")
        val external = tmp.newFolder("ext_vault")
        seedUserData(storage)

        val vault = BackupVaultManager(storageRoot = storage, externalVaultDir = external)
        val exported = vault.exportFullBackup("0.3.0-xclipse", 3L)

        // Tamper 1 byte in MiniNinjas save inside a copy of the zip while keeping manifest SHA-256 unchanged.
        val tamperedZip = File(tmp.root, "tampered.zip")
        ZipFile(exported.zipFile).use { srcZip ->
            ZipOutputStream(FileOutputStream(tamperedZip)).use { zos ->
                val entries = srcZip.entries()
                while (entries.hasMoreElements()) {
                    val e = entries.nextElement()
                    zos.putNextEntry(ZipEntry(e.name))
                    val bytes = srcZip.getInputStream(e).readBytes()
                    if (e.name.endsWith("MiniNinjas")) {
                        bytes[0] = (bytes[0].toInt() xor 0xFF).toByte()
                    }
                    zos.write(bytes)
                    zos.closeEntry()
                }
            }
        }

        // Update live save before attempting restore to verify live data stays untouched on failure.
        val liveSave = File(storage, "content/E030000058F25B47/534307E4/00000001/MiniNinjas")
        liveSave.writeText("LIVE_NEW_PROGRESS")

        var failedIntegrity = false
        try {
            vault.restoreFromZipFile(tamperedZip, "0.3.0-xclipse", 3L)
        } catch (e: IllegalArgumentException) {
            failedIntegrity = e.message.orEmpty().contains("SHA-256")
        }
        assertTrue("Corrupted zip must fail SHA-256 check", failedIntegrity)
        assertEquals("LIVE_NEW_PROGRESS", liveSave.readText())

        // Zip Slip attempt must also be rejected.
        val evilZip = File(tmp.root, "evil_slip.zip")
        ZipOutputStream(FileOutputStream(evilZip)).use { zos ->
            zos.putNextEntry(ZipEntry("../../escaped.txt"))
            zos.write("pwn".toByteArray())
            zos.closeEntry()
        }
        var failedSlip = false
        try {
            vault.restoreFromZipFile(evilZip, "0.3.0-xclipse", 3L)
        } catch (e: IllegalArgumentException) {
            failedSlip = true
        }
        assertTrue("Zip Slip must be rejected", failedSlip)
    }

    @Test
    fun rollingPruningKeepsBoundedSnapshotCount() {
        val storage = tmp.newFolder("prune_storage")
        val external = tmp.newFolder("prune_ext")
        seedUserData(storage)

        val vault = BackupVaultManager(storageRoot = storage, externalVaultDir = external, maxRollingSnapshots = 3)
        repeat(5) { idx ->
            File(storage, "content/E030000058F25B47/534307E4/00000001/MiniNinjas").writeText("SAVE_$idx")
            Thread.sleep(1100) // distinct yyyyMMdd_HHmmss filenames
            vault.createManualSnapshot("0.3.0-xclipse", 3L, reason = "r$idx")
        }
        val status = vault.inspectStatus()
        assertEquals(3, status.internalSnapshotCount)
        assertEquals(3, status.externalSnapshotCount)
    }
}
