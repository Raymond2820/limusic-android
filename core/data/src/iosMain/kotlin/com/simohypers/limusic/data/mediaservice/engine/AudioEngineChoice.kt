package com.simohypers.limusic.data.mediaservice.engine

import com.simohypers.limusic.logger.Logger
import platform.Foundation.NSProcessInfo

/**
 * Standard (AvPlayerAdapter) or Advanced (EnginePlayerAdapter), read once at launch by Loader.ios.kt.
 * For now only the `LIMUSIC_ENGINE=standard|advanced` environment variable picks it (self-tests); 7.5 adds the
 * Settings row (NSUserDefaults `limusic.audioEngine`) and the launch canary (docs/audio-engine.md, Fallback switch).
 */
object AudioEngineChoice {
    private const val ENV = "LIMUSIC_ENGINE"

    fun advanced(): Boolean {
        val env = NSProcessInfo.processInfo.environment[ENV] as? String
        val advanced = env == "advanced"
        Logger.i("Engine", "audio engine: ${if (advanced) "advanced" else "standard"}${if (env != null) " (env)" else ""}")
        return advanced
    }
}
