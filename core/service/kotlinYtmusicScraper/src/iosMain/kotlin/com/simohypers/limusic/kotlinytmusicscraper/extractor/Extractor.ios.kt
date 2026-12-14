package com.simohypers.limusic.kotlinytmusicscraper.extractor

import com.simohypers.limusic.kotlinytmusicscraper.cipher.FaradayCipherEngine

actual class Extractor {
    actual fun init() {
        TODO("iOS: Extractor.init")
    }

    actual fun logIn(cookie: String?) {
        TODO("iOS: Extractor.logIn")
    }

    actual val cipher: FaradayCipherEngine
        get() = TODO("iOS: Extractor.cipher (phase 3.1)")

    actual suspend fun webPoTokens(
        videoId: String,
        visitorData: String,
    ): WebPoTokens? = TODO("iOS: Extractor.webPoTokens (phase 3.2)")

    actual fun webPoTokenRefused() {
        TODO("iOS: Extractor.webPoTokenRefused")
    }

    actual fun liveHlsUrl(videoId: String): String? = TODO("iOS: Extractor.liveHlsUrl")
}
