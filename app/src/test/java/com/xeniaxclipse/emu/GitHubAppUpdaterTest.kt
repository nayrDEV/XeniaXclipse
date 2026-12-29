package com.xeniaxclipse.emu

import com.xeniaxclipse.emu.update.GitHubAppUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubAppUpdaterTest {

    @Test
    fun versionComparisonHandlesXclipseTagsAndMultiDigitNumbers() {
        assertTrue(GitHubAppUpdater.isNewerVersion("v0.3.0-xclipse", "0.2.0-xclipse"))
        assertTrue(GitHubAppUpdater.isNewerVersion("v0.10.0-xclipse", "0.3.0-xclipse"))
        assertTrue(GitHubAppUpdater.isNewerVersion("v1.0.0", "0.9.9-xclipse"))
        assertTrue(GitHubAppUpdater.isNewerVersion("v0.3.0-xclipse", "0.3.0-beta"))

        assertFalse(GitHubAppUpdater.isNewerVersion("v0.3.0-xclipse", "0.3.0-xclipse"))
        assertFalse(GitHubAppUpdater.isNewerVersion("v0.2.0-xclipse", "0.3.0-xclipse"))
        assertFalse(GitHubAppUpdater.isNewerVersion("v0.3.0-beta", "0.3.0-xclipse"))
    }

    @Test
    fun parseReleasesFiltersDraftsAndSelectsArm64Apk() {
        val payload = """
            [
              {
                "tag_name": "v0.4.0-xclipse",
                "name": "Draft Release",
                "draft": true,
                "prerelease": false,
                "published_at": "2026-12-30T10:00:00Z",
                "html_url": "https://github.com/nayrDEV/XeniaXclipse/releases/tag/v0.4.0-xclipse",
                "body": "should be ignored",
                "assets": [
                  { "name": "XeniaXclipse-v0.4.0-arm64.apk", "size": 90000000, "browser_download_url": "https://example/04.apk" }
                ]
              },
              {
                "tag_name": "v0.2.0-xclipse",
                "name": "XeniaXclipse v0.2.0-xclipse (Beta)",
                "draft": false,
                "prerelease": true,
                "published_at": "2026-12-28T18:00:00Z",
                "html_url": "https://github.com/nayrDEV/XeniaXclipse/releases/tag/v0.2.0-xclipse",
                "body": "old notes",
                "assets": [
                  { "name": "XeniaXclipse-v0.2.0-arm64.apk", "size": 88000000, "browser_download_url": "https://example/02.apk" }
                ]
              },
              {
                "tag_name": "v0.3.0-xclipse",
                "name": "XeniaXclipse v0.3.0-xclipse",
                "draft": false,
                "prerelease": false,
                "published_at": "2026-12-29T10:00:00Z",
                "html_url": "https://github.com/nayrDEV/XeniaXclipse/releases/tag/v0.3.0-xclipse",
                "body": "new notes",
                "assets": [
                  { "name": "XeniaXclipse-v0.3.0-debug.apk", "size": 99000000, "browser_download_url": "https://example/debug.apk" },
                  { "name": "checksums.txt", "size": 128, "browser_download_url": "https://example/sha.txt" },
                  { "name": "XeniaXclipse-v0.3.0-arm64.apk", "size": 89000000, "browser_download_url": "https://example/03-arm64.apk" }
                ]
              }
            ]
        """.trimIndent()

        val releases = GitHubAppUpdater.parseReleases(payload)
        assertEquals(2, releases.size)

        val latest = GitHubAppUpdater.selectLatestRelease(releases)
        assertNotNull(latest)
        assertEquals("v0.3.0-xclipse", latest!!.tagName)
        assertEquals("XeniaXclipse-v0.3.0-arm64.apk", latest.assetName)
        assertEquals("https://example/03-arm64.apk", latest.downloadUrl)
        assertTrue(latest.hasApkAsset)
        assertTrue(GitHubAppUpdater.isNewerVersion(latest.tagName, "0.2.0-xclipse"))
        assertFalse(GitHubAppUpdater.isNewerVersion(latest.tagName, "0.3.0-xclipse"))
    }
}
