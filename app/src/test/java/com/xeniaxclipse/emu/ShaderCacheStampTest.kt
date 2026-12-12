package com.xeniaxclipse.emu.driver

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ShaderCacheStampTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `purges local host shader caches on driver change while keeping shareable shaders`() {
        val cacheRoot = tempFolder.newFolder("cache")
        val localDir = File(cacheRoot, "shaders/local").apply { mkdirs() }
        val localBlob = File(localDir, "shader1.spirv").apply { writeText("host") }
        val shareableDir = File(cacheRoot, "shaders/shareable").apply { mkdirs() }
        val shareableBlob = File(shareableDir, "guest1.bin").apply { writeText("guest") }
        val pipelinesDir = File(cacheRoot, "pipelines").apply { mkdirs() }
        val pipelineFile = File(pipelinesDir, "pso.bin").apply { writeText("pso") }

        val stamp = ShaderCacheStamp(cacheRoot)
        assertTrue(stamp.invalidateIfChanged("0.1.0", "sha_a"))
        assertFalse(localBlob.exists())
        assertFalse(pipelineFile.exists())
        assertTrue(shareableBlob.exists())

        // Re-running with identical build + driver is a clean no-op.
        localDir.mkdirs()
        localBlob.writeText("fresh")
        assertFalse(stamp.invalidateIfChanged("0.1.0", "sha_a"))
        assertTrue(localBlob.exists())

        // Changing driver invalidates again.
        assertTrue(stamp.invalidateIfChanged("0.1.0", "sha_b"))
        assertFalse(localBlob.exists())
        assertTrue(shareableBlob.exists())
    }
}
