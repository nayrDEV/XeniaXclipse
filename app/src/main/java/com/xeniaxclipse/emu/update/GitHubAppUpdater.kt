package com.xeniaxclipse.emu.update

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class AppReleaseInfo(
    val tagName: String,
    val releaseName: String,
    val publishedAt: String,
    val body: String,
    val htmlUrl: String,
    val assetName: String,
    val assetSizeBytes: Long,
    val downloadUrl: String,
    val isPreRelease: Boolean,
) {
    val hasApkAsset: Boolean get() = downloadUrl.isNotBlank() && assetName.lowercase().endsWith(".apk")
}

data class AppUpdateCheckResult(
    val currentVersion: String,
    val latestRelease: AppReleaseInfo?,
    val hasUpdate: Boolean,
    val fromCache: Boolean = false,
)

/**
 * Checks GitHub Releases of `nayrDEV/XeniaXclipse` (with ETag + local cache fallback)
 * and downloads official arm64 APK updates atomically.
 */
object GitHubAppUpdater {
    const val REPO_RELEASES_API_URL =
        "https://api.github.com/repos/nayrDEV/XeniaXclipse/releases?per_page=10"
    const val REPO_RELEASES_WEB_URL =
        "https://github.com/nayrDEV/XeniaXclipse/releases"

    private const val USER_AGENT = "XeniaXclipse-Android-Updater"
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 20_000
    const val MAX_APK_BYTES: Long = 256L * 1024L * 1024L

    private val json = Json { ignoreUnknownKeys = true }
    private val versionRegex = Regex("""(\d+)(?:\.(\d+))?(?:\.(\d+))?(?:-([A-Za-z0-9._-]+))?""")

    data class ParsedVersion(
        val major: Int,
        val minor: Int,
        val patch: Int,
        val preReleaseRank: Int,
    ) : Comparable<ParsedVersion> {
        override fun compareTo(other: ParsedVersion): Int {
            if (major != other.major) return major.compareTo(other.major)
            if (minor != other.minor) return minor.compareTo(other.minor)
            if (patch != other.patch) return patch.compareTo(other.patch)
            return preReleaseRank.compareTo(other.preReleaseRank)
        }
    }

    fun parseVersion(raw: String): ParsedVersion? {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V")
        val match = versionRegex.find(cleaned) ?: return null
        val major = match.groupValues[1].toIntOrNull() ?: return null
        val minor = match.groupValues[2].toIntOrNull() ?: 0
        val patch = match.groupValues[3].toIntOrNull() ?: 0
        val suffix = match.groupValues[4].lowercase()
        val preRank = when {
            suffix.isEmpty() || suffix == "xclipse" || suffix.startsWith("xclipse") -> 100
            suffix.contains("rc") -> 80
            suffix.contains("beta") -> 50
            suffix.contains("alpha") -> 20
            else -> 90
        }
        return ParsedVersion(major, minor, patch, preRank)
    }

    fun isNewerVersion(remoteTagOrVersion: String, currentVersion: String): Boolean {
        val remote = parseVersion(remoteTagOrVersion) ?: return false
        val current = parseVersion(currentVersion) ?: return true
        return remote > current
    }

    fun checkForUpdate(
        currentVersion: String,
        cacheDir: File,
        apiUrl: String = REPO_RELEASES_API_URL,
    ): Result<AppUpdateCheckResult> = runCatching {
        cacheDir.mkdirs()
        val cacheFile = File(cacheDir, "app_releases_cache.json")
        val etagFile = File(cacheDir, "app_releases_etag.txt")
        val previousEtag = etagFile.takeIf { it.isFile }?.readText()?.trim().orEmpty()

        var fromCache = false
        val bodyText = try {
            val conn = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", USER_AGENT)
                if (previousEtag.isNotEmpty() && cacheFile.isFile) {
                    setRequestProperty("If-None-Match", previousEtag)
                }
            }
            try {
                when (val code = conn.responseCode) {
                    HttpURLConnection.HTTP_OK -> {
                        val text = conn.inputStream.bufferedReader().use { it.readText() }
                        writeTextAtomically(cacheFile, text)
                        conn.getHeaderField("ETag")?.trim()?.takeIf { it.isNotEmpty() }?.let {
                            writeTextAtomically(etagFile, it)
                        }
                        text
                    }
                    HttpURLConnection.HTTP_NOT_MODIFIED -> {
                        require(cacheFile.isFile) { "Resposta 304 sem cache local." }
                        fromCache = true
                        cacheFile.readText()
                    }
                    else -> {
                        if (cacheFile.isFile) {
                            fromCache = true
                            cacheFile.readText()
                        } else {
                            error("GitHub retornou HTTP $code")
                        }
                    }
                }
            } finally {
                conn.disconnect()
            }
        } catch (t: Throwable) {
            if (cacheFile.isFile) {
                fromCache = true
                cacheFile.readText()
            } else {
                throw t
            }
        }

        val releases = parseReleases(bodyText)
        val latest = selectLatestRelease(releases)
        val hasUpdate = latest != null && isNewerVersion(latest.tagName, currentVersion)
        AppUpdateCheckResult(
            currentVersion = currentVersion,
            latestRelease = latest,
            hasUpdate = hasUpdate,
            fromCache = fromCache,
        )
    }

    fun parseReleases(jsonText: String): List<AppReleaseInfo> {
        val root = json.parseToJsonElement(jsonText) as? JsonArray ?: return emptyList()
        return root.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            if (obj.str("draft") == "true") return@mapNotNull null
            val tag = obj.str("tag_name")
            if (tag.isBlank()) return@mapNotNull null

            val assets = obj["assets"]?.jsonArray
            val apkAsset = assets?.let(::selectBestApkAsset)?.jsonObject

            AppReleaseInfo(
                tagName = tag,
                releaseName = obj.str("name").ifBlank { tag },
                publishedAt = obj.str("published_at").take(10),
                body = obj.str("body"),
                htmlUrl = obj.str("html_url").ifBlank { REPO_RELEASES_WEB_URL },
                assetName = apkAsset?.str("name").orEmpty(),
                assetSizeBytes = apkAsset?.get("size")?.jsonPrimitive?.longOrNull ?: 0L,
                downloadUrl = apkAsset?.str("browser_download_url").orEmpty(),
                isPreRelease = obj.str("prerelease") == "true",
            )
        }
    }

    fun selectLatestRelease(releases: List<AppReleaseInfo>): AppReleaseInfo? {
        if (releases.isEmpty()) return null
        val withApk = releases.filter { it.hasApkAsset }
        val pool = if (withApk.isNotEmpty()) withApk else releases
        return pool.maxWithOrNull(
            compareBy<AppReleaseInfo> { parseVersion(it.tagName) ?: ParsedVersion(0, 0, 0, 0) }
                .thenBy { it.publishedAt }
        )
    }

    fun downloadApk(
        release: AppReleaseInfo,
        destDir: File,
        onProgress: (Float) -> Unit,
    ): Result<File> = runCatching {
        require(release.hasApkAsset) { "Esta release não possui um APK anexado." }
        destDir.mkdirs()

        // Keep update cache lean by removing previous APKs before downloading.
        destDir.listFiles { f -> f.isFile && (f.name.endsWith(".apk") || f.name.endsWith(".tmp")) }
            ?.forEach { it.delete() }

        val safeName = release.assetName.replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifBlank { "XeniaXclipse_${release.tagName}.apk" }
        val finalFile = File(destDir, safeName)
        val tempFile = File(destDir, "$safeName.tmp")

        val conn = openFollowingRedirects(release.downloadUrl)
        try {
            val code = conn.responseCode
            require(code in 200..299) { "Falha no download do APK (HTTP $code)" }
            val total = conn.contentLengthLong.takeIf { it > 0L } ?: release.assetSizeBytes
            var downloaded = 0L
            val buf = ByteArray(16 * 1024)
            conn.inputStream.use { input ->
                tempFile.outputStream().use { out ->
                    while (true) {
                        val read = input.read(buf)
                        if (read < 0) break
                        downloaded += read
                        require(downloaded <= MAX_APK_BYTES) {
                            "Download excedeu o limite de 256 MB."
                        }
                        out.write(buf, 0, read)
                        if (total > 0L) {
                            onProgress((downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                }
            }
            require(isValidZipHeader(tempFile)) { "Arquivo baixado não é um APK/ZIP válido." }
            if (finalFile.exists()) finalFile.delete()
            if (!tempFile.renameTo(finalFile)) {
                tempFile.copyTo(finalFile, overwrite = true)
                tempFile.delete()
            }
            onProgress(1f)
            finalFile
        } catch (t: Throwable) {
            tempFile.delete()
            throw t
        } finally {
            conn.disconnect()
        }
    }

    private fun selectBestApkAsset(assets: JsonArray): kotlinx.serialization.json.JsonElement? {
        val apks = assets.filter { el ->
            val obj = el as? JsonObject ?: return@filter false
            val name = obj.str("name").lowercase()
            name.endsWith(".apk") && obj.str("browser_download_url").isNotBlank()
        }
        return apks.firstOrNull {
            val n = it.jsonObject.str("name").lowercase()
            n.contains("arm64") && !n.contains("debug")
        } ?: apks.firstOrNull {
            !it.jsonObject.str("name").lowercase().contains("debug")
        } ?: apks.firstOrNull()
    }

    private fun isValidZipHeader(file: File): Boolean {
        if (!file.isFile || file.length() < 4L) return false
        val header = ByteArray(4)
        file.inputStream().use { if (it.read(header) != 4) return false }
        return header[0] == 0x50.toByte() &&
            header[1] == 0x4B.toByte() &&
            header[2] == 0x03.toByte() &&
            header[3] == 0x04.toByte()
    }

    private fun openFollowingRedirects(initialUrl: String): HttpURLConnection {
        var current = initialUrl
        repeat(5) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", USER_AGENT)
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                require(!location.isNullOrBlank()) { "Redirect sem Location" }
                current = location
            } else {
                return conn
            }
        }
        error("Muitos redirecionamentos no download do APK.")
    }

    private fun writeTextAtomically(target: File, text: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) {
            target.writeText(text)
            tmp.delete()
        }
    }

    private fun JsonObject.str(key: String): String =
        this[key]?.jsonPrimitive?.content?.takeIf { it != "null" }.orEmpty()
}
