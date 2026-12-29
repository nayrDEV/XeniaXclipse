package com.xeniaxclipse.emu.config

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import xendroid.compose.Application
import java.io.File

data class RadvOverrides(
    val pbb: Int = -1,
    val dcc: Int = -1,
    val nggc: Int = -1,
    val perfLog: Int = 0,
)

data class SettingsSnapshot(
    val revision: Long,
    val values: Map<String, Any>,
    val overriddenIds: Set<String> = emptySet(),
)

class ConfigRepository(
    val storageRoot: File,
    val globalConfigFile: File,
) {
    private data class CachedDoc(
        val exists: Boolean,
        val lastModified: Long,
        val length: Long,
        val doc: TomlDocument,
    )

    private val lock = Any()
    private val docCache = HashMap<String, CachedDoc>()
    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()

    fun gameConfigFile(titleId: String): File =
        File(File(storageRoot, "config"), "${titleId.uppercase()}.config.toml")

    fun hasGameOverrides(titleId: String): Boolean {
        synchronized(lock) {
            val file = gameConfigFile(titleId)
            return file.exists() && !readDoc(file).isEffectivelyEmpty()
        }
    }

    /**
     * Produces a consistent immutable snapshot of all requested settings in one
     * lock acquisition so Compose recomposes reliably without per-row disk I/O.
     */
    fun snapshot(specs: List<SettingSpec<*>>, titleId: String? = null): SettingsSnapshot {
        synchronized(lock) {
            val globalDoc = readDoc(globalConfigFile)
            val gameDoc = if (!titleId.isNullOrBlank()) readDoc(gameConfigFile(titleId)) else null
            val values = LinkedHashMap<String, Any>(specs.size)
            val overriddenIds = HashSet<String>()
            for (spec in specs) {
                val gameVal = if (gameDoc != null && spec.perGameAllowed) readTyped(gameDoc, spec) else null
                if (gameVal != null) {
                    values[spec.id] = gameVal
                    overriddenIds.add(spec.id)
                } else {
                    values[spec.id] = readTyped(globalDoc, spec) ?: spec.defaultValue
                }
            }
            return SettingsSnapshot(
                revision = _revision.value,
                values = values,
                overriddenIds = overriddenIds,
            )
        }
    }

    /**
     * Detects out-of-process edits (e.g. from EmulationActivity running in `:emu`)
     * and bumps [revision] so UI screens reflect them immediately on resume.
     */
    fun syncFromDiskIfChanged(): Boolean {
        synchronized(lock) {
            var changed = false
            val entries = docCache.entries.toList()
            for ((path, cached) in entries) {
                val file = File(path)
                val exists = file.exists()
                val mod = if (exists) file.lastModified() else 0L
                val len = if (exists) file.length() else 0L
                if (exists != cached.exists || mod != cached.lastModified || len != cached.length) {
                    docCache.remove(path)
                    changed = true
                }
            }
            if (changed) {
                _revision.value += 1L
            }
            return changed
        }
    }

    /**
     * Drops all cached TOML documents and bumps [revision], used after restoring a backup.
     */
    fun reloadAllFromDisk() {
        synchronized(lock) {
            docCache.clear()
            _revision.value += 1L
        }
    }

    fun getValue(spec: SettingSpec<*>, titleId: String? = null): Any {
        synchronized(lock) {
            if (!titleId.isNullOrBlank() && spec.perGameAllowed) {
                val gameDoc = readDoc(gameConfigFile(titleId))
                readTyped(gameDoc, spec)?.let { return it }
            }
            val globalDoc = readDoc(globalConfigFile)
            return readTyped(globalDoc, spec) ?: spec.defaultValue
        }
    }

    fun isOverriddenForGame(spec: SettingSpec<*>, titleId: String): Boolean {
        if (!spec.perGameAllowed) return false
        synchronized(lock) {
            return readTyped(readDoc(gameConfigFile(titleId)), spec) != null
        }
    }

    fun setValue(spec: SettingSpec<*>, value: Any, titleId: String? = null) {
        synchronized(lock) {
            val targetFile = resolveTargetFile(spec, titleId)
            val doc = readDoc(targetFile)
            doc.setValue(spec.section, spec.key, value)
            if (spec.id == "draw_resolution_scale_x") {
                doc.setValue("GPU", "draw_resolution_scale_y", value)
            }
            writeAtomically(targetFile, doc.serialize())
            _revision.value += 1L
        }
    }

    fun clearPerGameOverride(spec: SettingSpec<*>, titleId: String) {
        synchronized(lock) {
            val file = gameConfigFile(titleId)
            if (!file.exists()) return
            val doc = readDoc(file)
            var changed = doc.remove(spec.section, spec.key)
            if (spec.id == "draw_resolution_scale_x") {
                changed = doc.remove("GPU", "draw_resolution_scale_y") || changed
            }
            if (!changed) return
            if (doc.isEffectivelyEmpty()) {
                file.delete()
                docCache.remove(file.absolutePath)
            } else {
                writeAtomically(file, doc.serialize())
            }
            _revision.value += 1L
        }
    }

    fun clearAllGameOverrides(titleId: String) {
        synchronized(lock) {
            val file = gameConfigFile(titleId)
            docCache.remove(file.absolutePath)
            if (file.exists() && file.delete()) {
                _revision.value += 1L
            }
        }
    }

    fun resetGlobalToDefaults() {
        synchronized(lock) {
            val doc = readDoc(globalConfigFile)
            SettingRegistry.all.forEach { spec ->
                doc.setValue(spec.section, spec.key, spec.defaultValue)
                if (spec.id == "draw_resolution_scale_x") {
                    doc.setValue("GPU", "draw_resolution_scale_y", spec.defaultValue)
                }
            }
            writeAtomically(globalConfigFile, doc.serialize())
            _revision.value += 1L
        }
    }

    fun applyPreset(preset: ConfigPreset, titleId: String? = null) {
        synchronized(lock) {
            val perGame = !titleId.isNullOrBlank()
            val targetFile = if (perGame) gameConfigFile(titleId!!) else globalConfigFile
            val doc = readDoc(targetFile)
            preset.values.forEach { (id, value) ->
                val spec = SettingRegistry.byId(id) ?: return@forEach
                if (perGame && !spec.perGameAllowed) return@forEach
                doc.setValue(spec.section, spec.key, value)
                if (spec.id == "draw_resolution_scale_x") {
                    doc.setValue("GPU", "draw_resolution_scale_y", value)
                }
            }
            writeAtomically(targetFile, doc.serialize())
            _revision.value += 1L
        }
    }

    fun getActiveDriverPath(): String {
        synchronized(lock) {
            return readDoc(globalConfigFile).getString("Vulkan", "vulkan_lib_path").orEmpty()
        }
    }

    fun setActiveDriverPath(path: String) {
        synchronized(lock) {
            val doc = readDoc(globalConfigFile)
            doc.setValue("Vulkan", "vulkan_lib_path", path)
            writeAtomically(globalConfigFile, doc.serialize())
            _revision.value += 1L
        }
    }

    fun getRadvOverrides(): RadvOverrides {
        synchronized(lock) {
            val doc = readDoc(globalConfigFile)
            return RadvOverrides(
                pbb = doc.getInt(SettingRegistry.SECTION_XCLIPSE, SettingRegistry.KEY_RADV_PBB) ?: -1,
                dcc = doc.getInt(SettingRegistry.SECTION_XCLIPSE, SettingRegistry.KEY_RADV_DCC) ?: -1,
                nggc = doc.getInt(SettingRegistry.SECTION_XCLIPSE, SettingRegistry.KEY_RADV_NGGC) ?: -1,
                perfLog = if (doc.getBoolean(
                        SettingRegistry.SECTION_XCLIPSE,
                        SettingRegistry.KEY_RADV_PERF_LOG
                    ) == true
                ) 1 else 0,
            )
        }
    }

    fun isDiagnosticLogModeEnabled(): Boolean {
        synchronized(lock) {
            return readDoc(globalConfigFile).getBoolean(
                SettingRegistry.SECTION_XCLIPSE,
                SettingRegistry.KEY_DIAGNOSTIC_LOG_MODE,
            ) == true
        }
    }

    fun getLoggedProfileXuid(slot: Int = 0): String {
        synchronized(lock) {
            return readDoc(globalConfigFile).getString("Profiles", loggedProfileKey(slot)).orEmpty()
        }
    }

    fun setLoggedProfileXuid(xuid: String, slot: Int = 0) {
        synchronized(lock) {
            val doc = readDoc(globalConfigFile)
            doc.setValue("Profiles", loggedProfileKey(slot), xuid)
            writeAtomically(globalConfigFile, doc.serialize())
            _revision.value += 1L
        }
    }

    private fun loggedProfileKey(slot: Int): String = "logged_profile_slot_${slot}_xuid"

    private fun resolveTargetFile(spec: SettingSpec<*>, titleId: String?): File =
        if (!titleId.isNullOrBlank() && spec.perGameAllowed) {
            gameConfigFile(titleId)
        } else {
            globalConfigFile
        }

    private fun readDoc(file: File): TomlDocument {
        val key = file.absolutePath
        val exists = file.exists()
        val mod = if (exists) file.lastModified() else 0L
        val len = if (exists) file.length() else 0L
        val cached = docCache[key]
        if (cached != null && cached.exists == exists && cached.lastModified == mod && cached.length == len) {
            return cached.doc
        }
        val parsed = if (exists) TomlDocument.parse(file.readText()) else TomlDocument.parse("")
        docCache[key] = CachedDoc(exists = exists, lastModified = mod, length = len, doc = parsed)
        return parsed
    }

    private fun readTyped(doc: TomlDocument, spec: SettingSpec<*>): Any? = when (spec) {
        is ToggleSpec -> doc.getBoolean(spec.section, spec.key)
        is IntSliderSpec -> doc.getInt(spec.section, spec.key)
        is ChoiceSpec<*> -> when (spec.defaultValue) {
            is Int -> doc.getInt(spec.section, spec.key)
            is Boolean -> doc.getBoolean(spec.section, spec.key)
            else -> doc.getString(spec.section, spec.key)
        }
    }

    private fun writeAtomically(target: File, content: String) {
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, "${target.name}.tmp")
        temp.writeText(content)
        if (!temp.renameTo(target)) {
            target.writeText(content)
            temp.delete()
        }
        val exists = target.exists()
        docCache[target.absolutePath] = CachedDoc(
            exists = exists,
            lastModified = if (exists) target.lastModified() else 0L,
            length = if (exists) target.length() else 0L,
            doc = TomlDocument.parse(content),
        )
    }

    companion object {
        fun fromApp(context: Context): ConfigRepository {
            val storageRoot = Application.get_app_data_dir()
                ?: File(context.getExternalFilesDir("compose")?.absolutePath ?: context.filesDir.absolutePath)
            val globalConfig = Application.get_global_config_file()
                ?: File(storageRoot, "xenia-canary.config.toml")
            return ConfigRepository(storageRoot = storageRoot, globalConfigFile = globalConfig)
        }
    }
}
