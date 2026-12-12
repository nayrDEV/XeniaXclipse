package com.xeniaxclipse.emu.library

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GameScannerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `detects iso xex zar and god while skipping driver zips and god data chunks`() {
        val root = tempFolder.newFolder("games")

        // 1. ISO > 1 MB
        File(root, "MostWanted.iso").writeBytes(ByteArray(1024 * 1024 + 64))
        // 2. XEX folder
        val xexDir = File(root, "PortalXEX").apply { mkdirs() }
        File(xexDir, "default.xex").writeText("XEX2")
        File(xexDir, "nested.iso").writeBytes(ByteArray(1024 * 1024 + 64)) // skipped inside XEX dir
        // 3. ZAR > 1 KB
        File(root, "Archive.zar").writeBytes(ByteArray(2048))
        // 4. GOD LIVE container + .data chunks (chunks ignored)
        val godDir = File(root, "584108DB/000D0000").apply { mkdirs() }
        val godBytes = ByteArray(4096).also {
            "LIVE".toByteArray().copyInto(it, 0)
        }
        File(godDir, "ABCDEF012345").writeBytes(godBytes)
        val dataDir = File(godDir, "ABCDEF012345.data").apply { mkdirs() }
        File(dataDir, "Data0000").writeBytes(ByteArray(4096).also { "LIVE".toByteArray().copyInto(it, 0) })
        // 5. RADV zip (ignored)
        File(root, "radv-xclipse-t27.zip").writeBytes(ByteArray(4096))

        val found = GameScanner.scanDirectories(listOf(root))
        assertEquals(4, found.size)
        val formats = found.associate { File(it.path).name to it.format }
        assertEquals(GameFormat.GOD, formats["ABCDEF012345"])
        assertEquals(GameFormat.ZAR, formats["Archive.zar"])
        assertEquals(GameFormat.ISO, formats["MostWanted.iso"])
        assertEquals(GameFormat.XEX_FOLDER, formats["default.xex"])
    }
}
