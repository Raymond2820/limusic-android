package com.simohypers.limusic.lyrics.romanization

/** iOS has no Japanese or Chinese analyzer; null means "leave the line as it is". */
internal actual object PlatformRomanizer {
    actual fun japanese(line: String): String? = null

    actual fun chinese(line: String): String? = null
}
