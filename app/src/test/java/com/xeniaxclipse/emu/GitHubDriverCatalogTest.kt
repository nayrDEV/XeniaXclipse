package com.xeniaxclipse.emu.driver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubDriverCatalogTest {
    @Test
    fun `filters exclusively Android Bionic radv zips and rejects glibc or opengl`() {
        val json = """
            [
              {
                "tag_name": "v1.9.5",
                "name": "radv-xclipse v1.9.5",
                "draft": false,
                "published_at": "2026-10-01T12:00:00Z",
                "body": "Android release",
                "assets": [
                  { "name": "radv-xclipse-glibc-arm64.zip", "size": 5000000, "browser_download_url": "https://example.com/glibc.zip" },
                  { "name": "radv-xclipse-wayland.tar.gz", "size": 5000000, "browser_download_url": "https://example.com/wayland.tar.gz" },
                  { "name": "radv-xclipse-t27-02e4e41.zip", "size": 5450000, "browser_download_url": "https://example.com/android.zip" }
                ]
              },
              {
                "tag_name": "v1.9.0",
                "name": "draft build",
                "draft": true,
                "published_at": "2026-09-01T12:00:00Z",
                "body": "",
                "assets": [
                  { "name": "radv-xclipse-t26.zip", "size": 5000000, "browser_download_url": "https://example.com/draft.zip" }
                ]
              }
            ]
        """.trimIndent()

        val releases = GitHubDriverCatalog.parseAndFilterReleases(json)
        assertEquals(1, releases.size)
        assertEquals("radv-xclipse-t27-02e4e41.zip", releases[0].assetName)
        assertEquals("https://example.com/android.zip", releases[0].downloadUrl)
        assertEquals("2026-10-01", releases[0].publishedAt)

        assertTrue(GitHubDriverCatalog.isCompatibleAndroidBionicAsset("radv-xclipse-27.0.0-devel-cc87fdf.zip"))
        assertFalse(GitHubDriverCatalog.isCompatibleAndroidBionicAsset("radv-xclipse-opengl-es.zip"))
        assertFalse(GitHubDriverCatalog.isCompatibleAndroidBionicAsset("source.zip"))
    }
}
