package com.xeniaxclipse.emu.emulation

import com.xeniaxclipse.emu.config.ConfigRepository
import xendroid.compose.Emulator
import java.io.File

/**
 * Ensures a local Xbox 360 profile exists and is signed into slot 0 before guest boot,
 * avoiding `(NOT SIGNED IN)` blocks in titles such as Gears of War.
 */
object ProfileProvisioner {
    private const val DEFAULT_GAMERTAG = "Xclipse"
    private const val DEFAULT_LANGUAGE_EN = 1
    private const val DEFAULT_COUNTRY_US = 103
    private val HEX_16 = Regex("^[0-9A-Fa-f]{16}$")

    fun normalizeXuid(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (!HEX_16.matches(trimmed)) return null
        val upper = trimmed.uppercase()
        return if (upper == "0000000000000000") null else upper
    }

    fun ensureDefaultProfile(configRepository: ConfigRepository): String? {
        val core = Emulator.get ?: return null
        val contentRoot = File(configRepository.storageRoot, "content")
        contentRoot.mkdirs()
        return ensureDefaultProfile(
            configRepository = configRepository,
            contentRoot = contentRoot,
            listXuids = { root ->
                core.list_profiles(root.absolutePath)?.mapNotNull { it?.xuid }.orEmpty()
            },
            createProfile = { root ->
                core.create_profile(
                    root.absolutePath,
                    DEFAULT_GAMERTAG,
                    DEFAULT_LANGUAGE_EN,
                    DEFAULT_COUNTRY_US,
                )
            },
        )
    }

    internal fun ensureDefaultProfile(
        configRepository: ConfigRepository,
        contentRoot: File,
        listXuids: (File) -> List<String>,
        createProfile: (File) -> String?,
    ): String? {
        val existing = runCatching { listXuids(contentRoot) }
            .getOrDefault(emptyList())
            .mapNotNull(::normalizeXuid)

        val currentSlot = normalizeXuid(configRepository.getLoggedProfileXuid(0))
        if (currentSlot != null && existing.contains(currentSlot)) {
            return currentSlot
        }

        val resolvedXuid = existing.firstOrNull() ?: runCatching {
            normalizeXuid(createProfile(contentRoot))
        }.getOrNull() ?: return null

        if (currentSlot != resolvedXuid) {
            configRepository.setLoggedProfileXuid(resolvedXuid, 0)
        }
        return resolvedXuid
    }
}
