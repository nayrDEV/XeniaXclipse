package com.xeniaxclipse.emu.config

/**
 * Pure Kotlin TOML subset codec matching Xenia's config files:
 * `[Section]` headers, `key = value # comment` entries, booleans, ints, floats, and quoted strings.
 * Preserves comments, ordering, and untouched keys when serializing edits back to disk.
 */
class TomlDocument private constructor(
    private val lines: MutableList<String>,
) {
    fun getString(section: String, key: String): String? =
        findValue(section, key)?.let(::unquote)

    fun getBoolean(section: String, key: String): Boolean? =
        findValue(section, key)?.lowercase()?.toBooleanStrictOrNull()

    fun getInt(section: String, key: String): Int? =
        findValue(section, key)?.toIntOrNull()

    fun setValue(section: String, key: String, value: Any) {
        val rendered = renderLiteral(value)
        val existingIdx = findEntryIndex(section, key)
        if (existingIdx >= 0) {
            val comment = extractTrailingComment(lines[existingIdx])
            lines[existingIdx] = buildEntryLine(key, rendered, comment)
            return
        }
        val sectionIdx = findSectionHeaderIndex(section)
        if (sectionIdx < 0) {
            if (lines.isNotEmpty() && lines.last().isNotBlank()) lines.add("")
            lines.add("[$section]")
            lines.add(buildEntryLine(key, rendered, ""))
            return
        }
        val insertAt = findSectionEndIndex(sectionIdx)
        lines.add(insertAt, buildEntryLine(key, rendered, ""))
    }

    fun remove(section: String, key: String): Boolean {
        val idx = findEntryIndex(section, key)
        if (idx < 0) return false
        lines.removeAt(idx)
        return true
    }

    fun isEffectivelyEmpty(): Boolean =
        lines.none { raw ->
            val trimmed = stripInlineComment(raw).trim()
            trimmed.isNotEmpty() && !trimmed.startsWith("[")
        }

    fun serialize(): String =
        lines.joinToString(separator = "\n", postfix = if (lines.isEmpty()) "" else "\n")

    private fun findValue(section: String, key: String): String? {
        val idx = findEntryIndex(section, key)
        if (idx < 0) return null
        val cleaned = stripInlineComment(lines[idx])
        val eq = cleaned.indexOf('=')
        if (eq < 0) return null
        return cleaned.substring(eq + 1).trim()
    }

    private fun findSectionHeaderIndex(section: String): Int =
        lines.indexOfFirst { parseSectionName(it) == section }

    private fun findSectionEndIndex(sectionHeaderIdx: Int): Int {
        var idx = sectionHeaderIdx + 1
        while (idx < lines.size) {
            if (parseSectionName(lines[idx]) != null) break
            idx++
        }
        while (idx > sectionHeaderIdx + 1 && lines[idx - 1].isBlank()) {
            idx--
        }
        return idx
    }

    private fun findEntryIndex(section: String, key: String): Int {
        var currentSection = ""
        for (i in lines.indices) {
            val sec = parseSectionName(lines[i])
            if (sec != null) {
                currentSection = sec
                continue
            }
            if (currentSection != section) continue
            val parsedKey = parseEntryKey(lines[i])
            if (parsedKey == key) return i
        }
        return -1
    }

    companion object {
        fun parse(text: String): TomlDocument {
            if (text.isEmpty()) return TomlDocument(mutableListOf())
            val split = text.replace("\r\n", "\n").split("\n").toMutableList()
            if (split.isNotEmpty() && split.last().isEmpty()) {
                split.removeAt(split.lastIndex)
            }
            return TomlDocument(split)
        }

        private fun parseSectionName(raw: String): String? {
            val trimmed = stripInlineComment(raw).trim()
            if (trimmed.length < 2 || !trimmed.startsWith("[") || !trimmed.endsWith("]")) {
                return null
            }
            return trimmed.substring(1, trimmed.length - 1).trim()
        }

        private fun parseEntryKey(raw: String): String? {
            val cleaned = stripInlineComment(raw).trim()
            if (cleaned.isEmpty() || cleaned.startsWith("[")) return null
            val eq = cleaned.indexOf('=')
            if (eq <= 0) return null
            return cleaned.substring(0, eq).trim()
        }

        private fun stripInlineComment(raw: String): String {
            var inQuotes = false
            var escaped = false
            for (i in raw.indices) {
                val ch = raw[i]
                if (escaped) {
                    escaped = false
                    continue
                }
                if (ch == '\\' && inQuotes) {
                    escaped = true
                    continue
                }
                if (ch == '"') {
                    inQuotes = !inQuotes
                    continue
                }
                if (ch == '#' && !inQuotes) {
                    return raw.substring(0, i)
                }
            }
            return raw
        }

        private fun extractTrailingComment(raw: String): String {
            val cleaned = stripInlineComment(raw)
            return if (cleaned.length < raw.length) raw.substring(cleaned.length) else ""
        }

        private fun buildEntryLine(key: String, renderedValue: String, trailingComment: String): String {
            val suffix = if (trailingComment.isEmpty()) "" else " $trailingComment".trimEnd()
            return "$key = $renderedValue$suffix"
        }

        private fun renderLiteral(value: Any): String = when (value) {
            is Boolean -> value.toString()
            is Int -> value.toString()
            is Long -> value.toString()
            is Float -> value.toString()
            is Double -> value.toString()
            else -> {
                val escaped = value.toString()
                    .replace("\\", "\\\\")
                    .replace("\"", "\\\"")
                "\"$escaped\""
            }
        }

        private fun unquote(literal: String): String {
            if (literal.length >= 2 && literal.startsWith("\"") && literal.endsWith("\"")) {
                return literal.substring(1, literal.length - 1)
                    .replace("\\\"", "\"")
                    .replace("\\\\", "\\")
            }
            if (literal.length >= 2 && literal.startsWith("'") && literal.endsWith("'")) {
                return literal.substring(1, literal.length - 1)
            }
            return literal
        }
    }
}
