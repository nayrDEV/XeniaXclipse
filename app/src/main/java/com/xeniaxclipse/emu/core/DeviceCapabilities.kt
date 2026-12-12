package com.xeniaxclipse.emu.core

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.os.Build
import xendroid.compose.Application
import java.io.File
import java.util.Locale

data class DeviceSummary(
    val deviceName: String,
    val socModel: String,
    val xclipseChipLabel: String,
    val gpuDeviceNameVk: String,
    val sysfsGpuModel: String,
    val hasSgpuNode: Boolean,
    val gpuMaxClockMhz: Int?,
    val cpuClusterSummary: String,
    val ramTotalGiB: Double,
    val androidVersionLabel: String,
)

object DeviceCapabilities {
    private data class ChipRule(
        val socPrefix: String,
        val token: String,
        val label: String,
    )

    private val chipRules = listOf(
        ChipRule("s5e8845", "530", "Samsung Xclipse 530 (TITAN, 2 CU)"),
        ChipRule("s5e8855", "540", "Samsung Xclipse 540 (ARIEL, 4 CU)"),
        ChipRule("s5e8865", "550", "Samsung Xclipse 550 (TRITON, 4 CU)"),
        ChipRule("s5e9925", "920", "Samsung Xclipse 920 (VANGOGHLITE, 6 CU)"),
        ChipRule("s5e9935", "920", "Samsung Xclipse 920 (VANGOGHLITE, 6 CU)"),
        ChipRule("s5e9945", "940", "Samsung Xclipse 940 (MAGELLAN CARL, 12 CU)"),
        ChipRule("s5e9955", "950", "Samsung Xclipse 950 (GALILEO, 16 CU)"),
        ChipRule("s5e9965", "960", "Samsung Xclipse 960 (JUNO, 16 CU)"),
    )

    fun probe(context: Context): DeviceSummary {
        val soc = readSocModel()
        val sysfsGpu = readTrimmed("/sys/kernel/gpu/gpu_model")
        val vkGpu = Application.gpu_device_name_vk.orEmpty()
        val maxKhz = readTrimmed("/sys/kernel/gpu/gpu_max_clock").toIntOrNull()
        val chipLabel = resolveChipLabel(soc, sysfsGpu, vkGpu)

        return DeviceSummary(
            deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            socModel = soc.ifBlank { Build.HARDWARE },
            xclipseChipLabel = chipLabel,
            gpuDeviceNameVk = vkGpu.ifBlank { "Vulkan não inicializado" },
            sysfsGpuModel = sysfsGpu.ifBlank { "-" },
            hasSgpuNode = File("/dev/sgpu").exists(),
            gpuMaxClockMhz = maxKhz?.div(1000),
            cpuClusterSummary = probeCpuClusters(),
            ramTotalGiB = probeRamGiB(context),
            androidVersionLabel = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
        )
    }

    private fun resolveChipLabel(soc: String, sysfsGpu: String, vkGpu: String): String {
        val lowerSoc = soc.lowercase(Locale.US)
        val combinedGpu = "$sysfsGpu $vkGpu".lowercase(Locale.US)
        chipRules.firstOrNull { lowerSoc.contains(it.socPrefix) }?.let { return it.label }
        chipRules.firstOrNull { combinedGpu.contains(it.token) }?.let { return it.label }
        if (combinedGpu.contains("xclipse") || File("/dev/sgpu").exists()) {
            return "Samsung Xclipse"
        }
        return vkGpu.ifBlank { "GPU Vulkan desconhecida" }
    }

    @SuppressLint("PrivateApi")
    private fun readSocModel(): String {
        val prop = runCatching {
            val sp = Class.forName("android.os.SystemProperties")
            val get = sp.getMethod("get", String::class.java, String::class.java)
            get.invoke(null, "ro.soc.model", "") as? String
        }.getOrNull().orEmpty().trim()
        if (prop.isNotEmpty()) return prop
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return Build.SOC_MODEL.orEmpty()
        }
        return ""
    }

    private fun probeCpuClusters(): String {
        val freqs = buildList {
            for (cpu in 0 until 16) {
                val khz = readTrimmed("/sys/devices/system/cpu/cpu$cpu/cpufreq/cpuinfo_max_freq")
                    .toLongOrNull() ?: break
                add(khz)
            }
        }
        if (freqs.isEmpty()) return "${Runtime.getRuntime().availableProcessors()} núcleos"
        return freqs.groupingBy { it }
            .eachCount()
            .entries
            .sortedBy { it.key }
            .joinToString(" + ") { (khz, count) ->
                String.format(Locale.US, "%dx %.2f GHz", count, khz / 1_000_000.0)
            }
    }

    private fun probeRamGiB(context: Context): Double {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return 0.0
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return info.totalMem / (1024.0 * 1024.0 * 1024.0)
    }

    private fun readTrimmed(path: String): String =
        runCatching { File(path).takeIf { it.canRead() }?.readText()?.trim() }
            .getOrNull()
            .orEmpty()
}
