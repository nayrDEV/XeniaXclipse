package com.xeniaxclipse.emu.library

import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets

data class DiscoveredGame(
    val path: String,
    val format: GameFormat,
    val fallbackName: String,
    val sizeBytes: Long,
)

object GameScanner {
    private val ignoredExtensions = setOf("zip", "jpg", "jpeg", "png", "toml", "log", "txt", "json", "xml", "db")
    private val godMagics = setOf("CON ", "LIVE", "PIRS")

    fun scanDirectories(roots: List<File>, maxDepth: Int = 5): List<DiscoveredGame> {
        val found = linkedMapOf<String, DiscoveredGame>()
        roots.forEach { root ->
            if (root.exists() && root.isDirectory && root.canRead()) {
                walk(root, depth = 0, maxDepth = maxDepth, found = found)
            }
        }
        return found.values.sortedBy { it.fallbackName.lowercase() }
    }

    private fun walk(
        dir: File,
        depth: Int,
        maxDepth: Int,
        found: MutableMap<String, DiscoveredGame>,
    ) {
        if (depth > maxDepth) return
        val name = dir.name
        if (name.startsWith(".") || name.endsWith(".data", ignoreCase = true)) return

        val children = dir.listFiles()?.sortedBy { it.name.lowercase() } ?: return

        val defaultXex = children.firstOrNull { it.isFile && it.name.equals("default.xex", ignoreCase = true) }
        if (defaultXex != null) {
            val abs = defaultXex.absolutePath
            found[abs] = DiscoveredGame(
                path = abs,
                format = GameFormat.XEX_FOLDER,
                fallbackName = dir.name.ifBlank { "Xbox 360 Title" },
                sizeBytes = defaultXex.length(),
            )
            return
        }

        children.forEach { child ->
            if (child.isDirectory) {
                walk(child, depth + 1, maxDepth, found)
            } else if (child.isFile) {
                inspectFile(child)?.let { found[it.path] = it }
            }
        }
    }

    private fun inspectFile(file: File): DiscoveredGame? {
        if (file.name.startsWith(".")) return null
        val ext = file.extension.lowercase()
        if (ext in ignoredExtensions) return null

        return when (ext) {
            "iso" -> if (file.length() > 1024L * 1024L) {
                DiscoveredGame(file.absolutePath, GameFormat.ISO, file.nameWithoutExtension, file.length())
            } else null
            "zar" -> if (file.length() > 1024L) {
                DiscoveredGame(file.absolutePath, GameFormat.ZAR, file.nameWithoutExtension, file.length())
            } else null
            "" -> detectGodContainer(file)
            else -> null
        }
    }

    private fun detectGodContainer(file: File): DiscoveredGame? {
        if (file.length() < 0x1000L) return null
        val magicBytes = ByteArray(4)
        val ok = runCatching {
            RandomAccessFile(file, "r").use { raf -> raf.readFully(magicBytes) }
            true
        }.getOrDefault(false)
        if (!ok) return null

        val magic = String(magicBytes, StandardCharsets.US_ASCII)
        if (magic !in godMagics) return null

        val parent = file.parentFile
        val grand = parent?.parentFile
        val fallbackName = when {
            parent != null && (parent.name.equals("00007000", true) || parent.name.equals("000D0000", true)) && grand != null ->
                "${grand.name} (${file.name.take(8)})"
            else -> file.name
        }
        return DiscoveredGame(file.absolutePath, GameFormat.GOD, fallbackName, file.length())
    }
}
