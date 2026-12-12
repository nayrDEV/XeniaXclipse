package com.xeniaxclipse.emu.library

import kotlinx.serialization.Serializable

@Serializable
enum class GameFormat(val titleIdCode: Int, val badgeLabel: String) {
    ISO(0, "ISO"),
    XEX_FOLDER(1, "XEX"),
    ZAR(2, "ZAR"),
    GOD(3, "GOD"),
}

@Serializable
data class GameEntry(
    val path: String,
    val format: GameFormat,
    val displayName: String,
    val titleId: String = "",
    val mediaId: String = "",
    val discNumber: Int = 0,
    val discCount: Int = 0,
    val iconPath: String = "",
    val fileSizeBytes: Long = 0L,
    val lastPlayedEpochMs: Long = 0L,
)
