package com.simohypers.limusic.lyrics.romanization

/** iOS reads Japanese with the system tokenizer (PlatformRomanizer.ios.kt): no dictionary to download, so report ready. */
actual object RomanizationDictionaryPack {
    actual fun configure(directoryPath: String) = Unit

    actual fun isReady(): Boolean = true

    actual suspend fun download(): Result<Unit> = Result.success(Unit)
}
