package com.simohypers.limusic.kotlinytmusicscraper.extractor

import com.simohypers.limusic.kotlinytmusicscraper.cipher.FaradayCipherEngine

// Ytmusic builds this at Koin start and calls init()/logIn() then, so those are no-ops until
// phases 3.1/3.2. No PoToken means the web client is skipped for the fallback clients.
actual class Extractor {
    actual fun init() {}

    actual fun logIn(cookie: String?) {}

    actual val cipher: FaradayCipherEngine
        get() = TODO("iOS: Extractor.cipher (phase 3.1)")

    actual suspend fun webPoTokens(
        videoId: String,
        visitorData: String,
    ): WebPoTokens? = null

    actual fun webPoTokenRefused() {}

    actual fun liveHlsUrl(videoId: String): String? = null
}
