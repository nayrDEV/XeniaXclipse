package com.xeniaxclipse.emu.driver

import java.io.File

/**
 * macXenos-inspired host shader/pipeline cache stamp:
 * Tracks `<appVersion>|<activeDriverSha256>` in `<storageRoot>/cache/xclipse_driver_stamp.txt`.
 * When the build or active Vulkan driver changes, clears ONLY host-compiled shader/pipeline
 * caches so RADV never loads stale Vulkan pipeline artifacts, while keeping shareable guest shaders.
 */
class ShaderCacheStamp(
    private val cacheRoot: File,
) {
    private val stampFile = File(cacheRoot, "xclipse_driver_stamp.txt")

    fun invalidateIfChanged(buildVersion: String, activeDriverSha256: String): Boolean {
        val currentSignature = "${buildVersion.trim()}|${activeDriverSha256.ifBlank { "system" }}"
        val previous = runCatching {
            if (stampFile.exists()) stampFile.readText().trim() else null
        }.getOrNull()

        if (previous == currentSignature) {
            return false
        }
        val cleared = purgeHostCompiledCaches()
        stampFile.parentFile?.mkdirs()
        stampFile.writeText(currentSignature)
        return previous != null || cleared
    }

    private fun purgeHostCompiledCaches(): Boolean {
        if (!cacheRoot.exists()) return false
        var deletedAny = false
        val localShaders = File(File(cacheRoot, "shaders"), "local")
        if (localShaders.exists() && localShaders.deleteRecursively()) {
            deletedAny = true
        }
        val pipelines = File(cacheRoot, "pipelines")
        if (pipelines.exists() && pipelines.deleteRecursively()) {
            deletedAny = true
        }
        cacheRoot.listFiles()?.forEach { child ->
            if (child.isFile && (child.name.endsWith(".vkcache") || child.name.endsWith(".bin"))) {
                if (child.delete()) deletedAny = true
            }
        }
        return deletedAny
    }
}
