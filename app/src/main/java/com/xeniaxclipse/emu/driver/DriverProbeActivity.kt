package com.xeniaxclipse.emu.driver

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Process
import xendroid.compose.Emulator
import kotlin.concurrent.thread

data class DriverProbeResult(
    val passed: Boolean,
    val gpuName: String = "",
    val vulkanApi: String = "",
    val message: String = "",
)

class DriverProbeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val driverId = intent.getStringExtra(EXTRA_DRIVER_ID).orEmpty()
        val libraryPath = intent.getStringExtra(EXTRA_LIBRARY_PATH).orEmpty()

        thread(name = "XeniaXclipseDriverProbe") {
            val raw = runCatching {
                if (Emulator.get == null) Emulator.load_library()
                Emulator.probe_vulkan_driver(libraryPath, applicationInfo.nativeLibraryDir)
            }.getOrElse { err ->
                "ERR|${err.message ?: err.javaClass.simpleName}"
            }

            runOnUiThread {
                val reply = Intent().apply {
                    putExtra(EXTRA_DRIVER_ID, driverId)
                    putExtra(EXTRA_PROBE_RAW, raw)
                }
                setResult(RESULT_OK, reply)
                finish()
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) {
            // Isolate dlopen/Vulkan ICD probes from the main process and release cleanly.
            Process.killProcess(Process.myPid())
        }
    }

    companion object {
        const val EXTRA_DRIVER_ID = "driver_id"
        const val EXTRA_LIBRARY_PATH = "library_path"
        const val EXTRA_PROBE_RAW = "probe_raw"

        fun createIntent(context: Context, driver: InstalledDriver): Intent =
            Intent(context, DriverProbeActivity::class.java).apply {
                putExtra(EXTRA_DRIVER_ID, driver.id)
                putExtra(EXTRA_LIBRARY_PATH, driver.libraryPath)
            }

        fun parseProbeResult(raw: String?): DriverProbeResult {
            if (raw.isNullOrBlank()) {
                return DriverProbeResult(passed = false, message = "Sem resposta do probe Vulkan.")
            }
            val parts = raw.split('|')
            return when (parts.firstOrNull()) {
                "OK" -> DriverProbeResult(
                    passed = true,
                    gpuName = parts.getOrElse(1) { "Vulkan GPU" },
                    vulkanApi = parts.getOrElse(2) { "" },
                    message = "Driver validado com sucesso.",
                )
                else -> DriverProbeResult(
                    passed = false,
                    message = parts.getOrElse(1) { raw },
                )
            }
        }
    }
}
