package com.xeniaxclipse.emu.driver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DriverPackagePipelineTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `installs valid ELF64 AArch64 zip and deduplicates identical sha256`() {
        val driversDir = tempFolder.newFolder("drivers")
        val zipFile = buildDriverZip(
            name = "radv-valid.zip",
            metaJson = """{"schemaVersion":1,"name":"RADV Xclipse T27","author":"JimVulkan","driverVersion":"27.0","minApi":29,"libraryName":"vulkan.radeon.so"}""",
            soEntryName = "vulkan.radeon.so",
            soBytes = buildElfHeader(elfClass = 2, elfType = 3, elfMachine = 183),
        )

        val first = DriverPackagePipeline.installFromZipFile(
            zipFile = zipFile,
            driversDir = driversDir,
            source = DriverSource.LOCAL_ZIP,
            currentApi = 35,
        )
        assertTrue(first.isSuccess)
        val installed = first.getOrThrow()
        assertEquals("RADV Xclipse T27", installed.displayName)
        assertTrue(File(installed.libraryPath).exists())

        val second = DriverPackagePipeline.installFromZipFile(
            zipFile = zipFile,
            driversDir = driversDir,
            source = DriverSource.LOCAL_ZIP,
            currentApi = 35,
            existingBySha = mapOf(installed.sha256 to installed),
        )
        assertEquals(installed.id, second.getOrThrow().id)
    }

    @Test
    fun `rejects non-aarch64 elf and zip-slip paths and high minApi`() {
        val driversDir = tempFolder.newFolder("drivers2")

        val x86Zip = buildDriverZip(
            name = "x86.zip",
            metaJson = null,
            soEntryName = "vulkan.radeon.so",
            soBytes = buildElfHeader(elfClass = 2, elfType = 3, elfMachine = 62),
        )
        assertTrue(DriverPackagePipeline.installFromZipFile(x86Zip, driversDir, DriverSource.LOCAL_ZIP, currentApi = 35).isFailure)

        val highApiZip = buildDriverZip(
            name = "future.zip",
            metaJson = """{"name":"Future","minApi":99,"libraryName":"vulkan.radeon.so"}""",
            soEntryName = "vulkan.radeon.so",
            soBytes = buildElfHeader(elfClass = 2, elfType = 3, elfMachine = 183),
        )
        val highApiRes = DriverPackagePipeline.installFromZipFile(highApiZip, driversDir, DriverSource.LOCAL_ZIP, currentApi = 35)
        assertTrue(highApiRes.isFailure)
        assertNotNull(highApiRes.exceptionOrNull()?.message)

        val zipSlipZip = buildDriverZip(
            name = "slip.zip",
            metaJson = null,
            soEntryName = "../../evil.so",
            soBytes = buildElfHeader(elfClass = 2, elfType = 3, elfMachine = 183),
        )
        assertTrue(DriverPackagePipeline.installFromZipFile(zipSlipZip, driversDir, DriverSource.LOCAL_ZIP, currentApi = 35).isFailure)
    }

    private fun buildElfHeader(elfClass: Int, elfType: Int, elfMachine: Int): ByteArray {
        val bytes = ByteArray(64)
        bytes[0] = 0x7F
        bytes[1] = 'E'.code.toByte()
        bytes[2] = 'L'.code.toByte()
        bytes[3] = 'F'.code.toByte()
        bytes[4] = elfClass.toByte()
        bytes[5] = 1 // little-endian
        bytes[16] = (elfType and 0xFF).toByte()
        bytes[17] = ((elfType shr 8) and 0xFF).toByte()
        bytes[18] = (elfMachine and 0xFF).toByte()
        bytes[19] = ((elfMachine shr 8) and 0xFF).toByte()
        return bytes
    }

    private fun buildDriverZip(name: String, metaJson: String?, soEntryName: String, soBytes: ByteArray): File {
        val file = tempFolder.newFile(name)
        ZipOutputStream(file.outputStream()).use { zos ->
            if (metaJson != null) {
                zos.putNextEntry(ZipEntry("meta.json"))
                zos.write(metaJson.toByteArray())
                zos.closeEntry()
            }
            zos.putNextEntry(ZipEntry(soEntryName))
            zos.write(soBytes)
            zos.closeEntry()
        }
        return file
    }
}
