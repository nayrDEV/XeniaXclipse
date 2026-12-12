package com.xeniaxclipse.emu.driver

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

object GitHubDriverCatalog {
    const val RELEASES_API_URL =
        "https://api.github.com/repos/JimVulkan/radv-xclipse/releases?per_page=15"
    private const val USER_AGENT = "XeniaXclipse-Android"
    private const val CONNECT_TIMEOUT_MS = 12_000
    private const val READ_TIMEOUT_MS = 20_000

    private val json = Json { ignoreUnknownKeys = true }

    fun fetchReleases(cacheDir: File): Result<List<RemoteDriverRelease>> = runCatching {
        cacheDir.mkdirs()
        val cacheFile = File(cacheDir, "radv_releases_cache.json")
        val etagFile = File(cacheDir, "radv_releases_etag.txt")
        val previousEtag = etagFile.takeIf { it.exists() }?.readText()?.trim().orEmpty()

        val conn = (URL(RELEASES_API_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", USER_AGENT)
            if (previousEtag.isNotEmpty() && cacheFile.exists()) {
                setRequestProperty("If-None-Match", previousEtag)
            }
        }

        try {
            val code = conn.responseCode
            when (code) {
                HttpURLConnection.HTTP_OK -> {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    cacheFile.writeText(body)
                    conn.getHeaderField("ETag")?.trim()?.takeIf { it.isNotEmpty() }?.let {
                        etagFile.writeText(it)
                    }
                    parseAndFilterReleases(body)
                }
                HttpURLConnection.HTTP_NOT_MODIFIED -> {
                    require(cacheFile.exists()) { "Resposta 304 sem cache local." }
                    parseAndFilterReleases(cacheFile.readText())
                }
                else -> {
                    if (cacheFile.exists()) {
                        parseAndFilterReleases(cacheFile.readText())
                    } else {
                        error("GitHub retornou HTTP $code")
                    }
                }
            }
        } catch (t: Throwable) {
            if (cacheFile.exists()) {
                parseAndFilterReleases(cacheFile.readText())
            } else {
                throw t
            }
        } finally {
            conn.disconnect()
        }
    }

    fun downloadReleaseZip(
        release: RemoteDriverRelease,
        destFile: File,
        onProgress: (Float) -> Unit,
    ): Result<File> = runCatching {
        destFile.parentFile?.mkdirs()
        val conn = openFollowingRedirects(release.downloadUrl)
        try {
            val code = conn.responseCode
            require(code in 200..299) { "Falha no download (HTTP $code)" }
            val total = conn.contentLengthLong.takeIf { it > 0L } ?: release.assetSizeBytes
            var downloaded = 0L
            val buf = ByteArray(16 * 1024)
            conn.inputStream.use { input ->
                destFile.outputStream().use { out ->
                    while (true) {
                        val read = input.read(buf)
                        if (read < 0) break
                        downloaded += read
                        require(downloaded <= DriverPackagePipeline.MAX_PACKAGE_BYTES) {
                            "Download excedeu o limite de 128 MB."
                        }
                        out.write(buf, 0, read)
                        if (total > 0L) {
                            onProgress((downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                }
            }
            destFile
        } finally {
            conn.disconnect()
        }
    }

    fun parseAndFilterReleases(jsonText: String): List<RemoteDriverRelease> {
        val root = json.parseToJsonElement(jsonText) as? JsonArray ?: return emptyList()
        return root.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            if (obj["draft"]?.jsonPrimitive?.content == "true") return@mapNotNull null
            val assets = obj["assets"]?.jsonArray ?: return@mapNotNull null
            val chosenAsset = selectBestAndroidAsset(assets) ?: return@mapNotNull null

            val assetObj = chosenAsset.jsonObject
            RemoteDriverRelease(
                tagName = obj.str("tag_name"),
                releaseName = obj.str("name").ifBlank { obj.str("tag_name") },
                publishedAt = obj.str("published_at").take(10),
                body = obj.str("body"),
                assetName = assetObj.str("name"),
                assetSizeBytes = assetObj["size"]?.jsonPrimitive?.longOrNull ?: 0L,
                downloadUrl = assetObj.str("browser_download_url"),
            )
        }
    }

    private fun selectBestAndroidAsset(assets: JsonArray): kotlinx.serialization.json.JsonElement? {
        val compatible = assets.filter { asset ->
            val obj = asset as? JsonObject ?: return@filter false
            isCompatibleAndroidBionicAsset(obj.str("name")) && obj.str("browser_download_url").isNotBlank()
        }
        return compatible.firstOrNull {
            it.jsonObject.str("name").lowercase().startsWith("radv-xclipse-")
        } ?: compatible.firstOrNull()
    }

    fun isCompatibleAndroidBionicAsset(assetName: String): Boolean {
        val lower = assetName.lowercase()
        if (!lower.endsWith(".zip")) return false
        val rejectedTokens = listOf("-glibc-", "glibc", "-wayland-", "wayland", "opengl", "source", ".tar.")
        if (rejectedTokens.any { lower.contains(it) }) return false
        return lower.contains("radv") || lower.contains("xclipse")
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
        error("Muitos redirecionamentos no download do driver.")
    }

    private fun JsonObject.str(key: String): String =
        this[key]?.jsonPrimitive?.content?.takeIf { it != "null" }.orEmpty()
}
