package com.xeniaxclipse.emu.driver

import kotlinx.serialization.Serializable

@Serializable
data class DriverMeta(
    val schemaVersion: Int = 1,
    val name: String = "Custom Vulkan Driver",
    val description: String = "",
    val author: String = "",
    val packageVersion: String = "",
    val vendor: String = "Mesa RADV",
    val driverVersion: String = "",
    val minApi: Int = 29,
    val libraryName: String = "",
)

@Serializable
enum class DriverSource {
    GITHUB_RADV_XCLIPSE,
    LOCAL_ZIP,
}

@Serializable
enum class DriverProbeState {
    UNVERIFIED,
    PASSED,
    FAILED,
}

@Serializable
data class InstalledDriver(
    val id: String,
    val sha256: String,
    val displayName: String,
    val driverVersion: String,
    val author: String,
    val libraryPath: String,
    val installDir: String,
    val source: DriverSource,
    val sourceTag: String = "",
    val installedAtEpochMs: Long = 0L,
    val minApi: Int = 29,
    val probeState: DriverProbeState = DriverProbeState.UNVERIFIED,
    val probedGpuName: String = "",
    val probedVulkanApi: String = "",
    val probeMessage: String = "",
)

data class RemoteDriverRelease(
    val tagName: String,
    val releaseName: String,
    val publishedAt: String,
    val body: String,
    val assetName: String,
    val assetSizeBytes: Long,
    val downloadUrl: String,
)

@Serializable
data class BootCanaryRecord(
    val armedAtEpochMs: Long,
    val activeDriverId: String,
    val activeDriverName: String,
    val activeDriverPath: String,
    val fallbackDriverPath: String = "",
)
