package com.xeniaxclipse.emu.emulation

import com.xeniaxclipse.emu.config.ConfigRepository
import com.xeniaxclipse.emu.config.RadvOverrides
import com.xeniaxclipse.emu.config.SettingRegistry
import com.xeniaxclipse.emu.core.DeviceSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipFile

class DiagnosticLogTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fakeDevice = DeviceSummary(
        deviceName = "Samsung SM-A556E",
        socModel = "s5e8845",
        xclipseChipLabel = "Samsung Xclipse 530 (TITAN, 2 CU)",
        gpuDeviceNameVk = "AMD Radeon Xclipse 530 (RADV TITAN)",
        sysfsGpuModel = "Samsung Xclipse 530",
        hasSgpuNode = true,
        gpuMaxClockMhz = 1300,
        cpuClusterSummary = "4x 2.05 GHz + 4x 2.75 GHz",
        ramTotalGiB = 8.0,
        androidVersionLabel = "Android 17 (API 37)",
    )

    @Test
    fun `parses proc stat with spaces and parentheses in thread names`() {
        val line = "12345 (Guest CPU 0) R 1 12345 12345 0 -1 4194304 100 0 0 0 420 80 0 0 20 0 10 0 999"
        val parsed = ProcCpuMonitor.parseProcStat(line)
        assertNotNull(parsed)
        assertEquals("Guest CPU 0", parsed!!.first)
        assertEquals(500L, parsed.second)

        val nested = "99 (Audio (XMA)) S 1 2 3 0 -1 0 0 0 0 0 12 3 0 0 20 0"
        val parsedNested = ProcCpuMonitor.parseProcStat(nested)
        assertNotNull(parsedNested)
        assertEquals("Audio (XMA)", parsedNested!!.first)
        assertEquals(15L, parsedNested.second)
    }

    @Test
    fun `formats contiguous cpu cluster clocks compactly`() {
        assertEquals(
            "c0-3:1824 c4-7:2400",
            ProcCpuMonitor.formatClusterClocks(listOf(1824, 1824, 1824, 1824, 2400, 2400, 2400, 2400)),
        )
        assertEquals("-", ProcCpuMonitor.formatClusterClocks(emptyList()))
    }

    @Test
    fun `diagnostic log mode spec defaults off and is global`() {
        val spec = SettingRegistry.byId(SettingRegistry.KEY_DIAGNOSTIC_LOG_MODE)
        assertNotNull(spec)
        assertEquals(false, spec!!.defaultValue)
        assertFalse(spec.perGameAllowed)
        assertTrue(spec.restartRequired)
    }

    @Test
    fun `recorder writes session log and exporter bundles complete zip`() {
        val root = tempFolder.newFolder("compose")
        val globalCfg = File(root, "xenia-canary.config.toml").apply {
            writeText("[XeniaXclipse]\ndiagnostic_log_mode = true\n")
        }
        val configDir = File(root, "config").apply { mkdirs() }
        File(configDir, "43430833.config.toml").writeText("[Vulkan]\nvulkan_shading_rate = 1\n")

        File(root, "xe.log").writeText(
            """
            i> f:0000000 Engine detected for 43430833: [ENG-MTF] MT Framework (via vfs:GAME:\nativeXenon)
            i> f:0000000 Deferred host engine quirk [ENG-MTF] (MT Framework) for 43430833: vulkan_direct_host_resolve_copy_image
            i> f:0000001 VkPromoteDccCopy: 1280x720 fmt=6 vk=37 (#1)
            i> f:0000300 GpuFrame: gpu_exec=11.80ms resolve_ms=7.39 draws=485 render_passes=90
            i> f:0000300 VkPassTime: 1280x720 12.31 ms/fr
            i> f:0000300 VkResolveTime: 1280x720 k_8_8_8_8 2.87 ms/fr
            """.trimIndent()
        )

        val repo = ConfigRepository(storageRoot = root, globalConfigFile = globalCfg)
        assertTrue(repo.isDiagnosticLogModeEnabled())

        val recorder = DiagnosticLogRecorder(
            storageRoot = root,
            deviceSummary = fakeDevice,
            appVersion = "0.1.0-xclipse",
            gamePath = "/sdcard/game/RE_Rev/Default.xex",
            initialTitleId = "43430833",
            driverDisplayName = "radv-xclipse-t27-02e4e41",
            driverSha256 = "abcdef1234567890",
            radvOverrides = RadvOverrides(pbb = -1, dcc = -1, nggc = -1, perfLog = 1),
        )
        val sessionFile = recorder.start()
        assertNotNull(sessionFile)
        recorder.updateRuntimeIdentity("43430833", longArrayOf(0x1122334455667788L))
        recorder.recordSample(
            TelemetrySnapshot(
                fps = 29.8f,
                frameTimeMs = 33.5f,
                gpuBusyPct = 82,
                gpuClockMhz = 1025,
                gpuMaxClockMhz = 1300,
                gpuTempC = 54.0f,
                shaderCompilesInFlight = 0,
                hostPresents = 120L,
            )
        )
        recorder.stopAndFinalize()

        val sessionContent = sessionFile!!.readText()
        assertTrue(sessionContent.contains("Samsung Xclipse 530"))
        assertTrue(sessionContent.contains("RESUMO DA SESSÃO"))
        assertTrue(sessionContent.contains("gpu_clock_mhz"))

        val exporter = DiagnosticLogExporter(
            configRepository = repo,
            deviceSummary = fakeDevice,
            appVersion = "0.1.0-xclipse",
            activeDriverLabel = { "radv-xclipse-t27-02e4e41" },
            logcatCollector = { "I/XeniaXclipsePerf: fps=29.8 gpu_busy=82" },
        )
        val status = exporter.inspectStatus()
        assertTrue(status.hasAnyLogs)
        assertEquals(1, status.sessionCount)
        assertEquals("43430833", status.latestSessionTitleId)

        val exported = exporter.exportBundle()
        assertTrue(exported.zipFile.isFile)
        assertTrue(exported.sizeBytes > 0L)
        ZipFile(exported.zipFile).use { zip ->
            val names = zip.entries().toList().map { it.name }.toSet()
            assertTrue("00_README_REPORT.txt" in names)
            assertTrue("01_telemetry_cpu_gpu.txt" in names)
            assertTrue("02_xe.log" in names)
            assertTrue("03_xenia-canary.config.toml" in names)
            assertTrue("04_game_configs/43430833.config.toml" in names)
            assertTrue("05_logcat_app.txt" in names)

            val readme = zip.getInputStream(zip.getEntry("00_README_REPORT.txt")).bufferedReader().readText()
            assertTrue(readme.contains("[ENG-MTF] MT Framework"))
            assertTrue(readme.contains("VkPromoteDccCopy"))
            assertTrue(readme.contains("GpuFrame:"))
        }

        val cleared = exporter.clearLogs()
        assertTrue(cleared >= 2)
        assertEquals(0, exporter.inspectStatus().sessionCount)
    }
}
