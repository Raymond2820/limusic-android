package com.simohypers.limusic.lyrics.romanization

/** iOS has no analyzer, so there is no dictionary to download; report ready so nothing asks. */
actual object RomanizationDictionaryPack {
    actual fun configure(directoryPath: String) = Unit

    actual fun isReady(): Boolean = true

    actual suspend fun download(): Result<Unit> = Result.success(Unit)
}
