package com.xeniaxclipse.emu.library

import android.content.Context
import android.os.Environment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import xendroid.compose.Application
import xendroid.compose.Emulator
import java.io.File
import java.security.MessageDigest

@Serializable
private data class LibraryCacheState(
    val folderPaths: List<String> = emptyList(),
    val games: List<GameEntry> = emptyList(),
)

class GameLibraryRepository(
    private val storageRoot: File,
    private val cacheRoot: File,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    private val indexFile = File(storageRoot, "library_index.json")
    private val iconsDir = File(cacheRoot, "icons")
    private val lock = Any()

    private val _folders = MutableStateFlow<List<String>>(emptyList())
    val folders: StateFlow<List<String>> = _folders.asStateFlow()

    private val _games = MutableStateFlow<List<GameEntry>>(emptyList())
    val games: StateFlow<List<GameEntry>> = _games.asStateFlow()

    init {
        loadFromDisk()
    }

    fun reloadFromDisk() {
        loadFromDisk()
    }

    fun addFolder(path: String) {
        val clean = path.trim()
        if (clean.isEmpty()) return
        synchronized(lock) {
            if (clean !in _folders.value) {
                val updated = _folders.value + clean
                _folders.value = updated
                saveToDiskLocked()
            }
        }
    }

    fun removeFolder(path: String) {
        synchronized(lock) {
            _folders.value = _folders.value.filterNot { it == path }
            saveToDiskLocked()
        }
    }

    fun markPlayed(path: String) {
        synchronized(lock) {
            val now = System.currentTimeMillis()
            _games.value = _games.value.map { g ->
                if (g.path == path) g.copy(lastPlayedEpochMs = now) else g
            }.sortedWith(compareByDescending<GameEntry> { it.lastPlayedEpochMs }.thenBy { it.displayName.lowercase() })
            saveToDiskLocked()
        }
    }

    suspend fun rescan(): List<GameEntry> = withContext(Dispatchers.IO) {
        ensureDefaultGameFolderIfEmpty()
        val roots = _folders.value.map { File(it) }
        val discovered = GameScanner.scanDirectories(roots)
        val previousByPath = synchronized(lock) { _games.value.associateBy { it.path } }

        ensureNativeLoaded()
        val enriched = discovered.map { item ->
            val prev = previousByPath[item.path]
            val needsMetadata = prev == null || prev.titleId.isBlank()
            if (!needsMetadata) {
                prev!!.copy(fileSizeBytes = item.sizeBytes)
            } else {
                enrichMetadata(item, prev?.lastPlayedEpochMs ?: 0L)
            }
        }.sortedWith(compareByDescending<GameEntry> { it.lastPlayedEpochMs }.thenBy { it.displayName.lowercase() })

        synchronized(lock) {
            _games.value = enriched
            saveToDiskLocked()
        }
        enriched
    }

    private fun ensureDefaultGameFolderIfEmpty() {
        synchronized(lock) {
            if (_folders.value.isNotEmpty()) return
            val defaultDir = File(Environment.getExternalStorageDirectory(), "game/XBOX 360")
            if (defaultDir.exists() && defaultDir.isDirectory && defaultDir.canRead()) {
                _folders.value = listOf(defaultDir.absolutePath)
                saveToDiskLocked()
            }
        }
    }

    private fun enrichMetadata(item: DiscoveredGame, lastPlayed: Long): GameEntry {
        val core = Emulator.get
        val meta = runCatching {
            when (item.format) {
                GameFormat.GOD -> core?.meta_info_from_god_path(item.path)
                else -> core?.meta_from_path(item.path, item.format.titleIdCode)
            }
        }.getOrNull()

        val titleId = meta?.titleId?.trim().orEmpty()
        val resolvedName = meta?.name?.trim()?.takeIf { it.isNotEmpty() } ?: item.fallbackName
        val iconPath = saveIconIfPresent(item.path, titleId, meta?.icon)

        return GameEntry(
            path = item.path,
            format = item.format,
            displayName = resolvedName,
            titleId = titleId,
            mediaId = meta?.mediaId?.trim().orEmpty(),
            discNumber = meta?.discNumber ?: 0,
            discCount = meta?.discCount ?: 0,
            iconPath = iconPath,
            fileSizeBytes = item.sizeBytes,
            lastPlayedEpochMs = lastPlayed,
        )
    }

    private fun saveIconIfPresent(gamePath: String, titleId: String, bytes: ByteArray?): String {
        if (bytes == null || bytes.isEmpty()) return ""
        iconsDir.mkdirs()
        val key = titleId.ifBlank { shortSha(gamePath) }
        val file = File(iconsDir, "$key.png")
        runCatching { file.writeBytes(bytes) }
        return if (file.exists()) file.absolutePath else ""
    }

    private fun ensureNativeLoaded() {
        if (Emulator.get == null) {
            runCatching { Emulator.load_library() }
        }
    }

    private fun loadFromDisk() {
        synchronized(lock) {
            if (!indexFile.exists()) return
            val parsed = runCatching {
                json.decodeFromString<LibraryCacheState>(indexFile.readText())
            }.getOrNull() ?: return
            _folders.value = parsed.folderPaths
            _games.value = parsed.games
        }
    }

    private fun saveToDiskLocked() {
        storageRoot.mkdirs()
        val state = LibraryCacheState(folderPaths = _folders.value, games = _games.value)
        indexFile.writeText(json.encodeToString(state))
    }

    private fun shortSha(input: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray())
            .take(8)
            .joinToString("") { "%02x".format(it) }

    companion object {
        fun fromApp(context: Context): GameLibraryRepository {
            val storageRoot = Application.get_app_data_dir()
                ?: File(context.getExternalFilesDir("compose")?.absolutePath ?: context.filesDir.absolutePath)
            return GameLibraryRepository(storageRoot = storageRoot, cacheRoot = File(storageRoot, "cache"))
        }
    }
}
