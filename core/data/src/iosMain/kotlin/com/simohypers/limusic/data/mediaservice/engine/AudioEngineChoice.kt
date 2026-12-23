package com.simohypers.limusic.data.mediaservice.engine

import com.simohypers.limusic.logger.Logger
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSUserDefaults

/**
 * Standard (AvPlayerAdapter) or Advanced (EnginePlayerAdapter), read once at launch by Loader.ios.kt
 * (docs/audio-engine.md, Fallback switch).
 *
 * - The setting is NSUserDefaults `limusic.audioEngine` (`standard` / `advanced`), not DataStore: Koin builds the
 *   player before DataStore could be read. Settings writes it; it takes effect at the next launch.
 * - `LIMUSIC_ENGINE=standard|advanced` in the environment wins over the setting (self-tests).
 * - Launch canary: the first engine start of a run adds one to `limusic.audioEngine.pendingStarts`, the first rendered
 *   buffer of the run sets it back to 0. Two starts in a row that never rendered (a crash, a hang) → the setting goes
 *   back to Standard at the next launch.
 *
 * Advanced is the default since 7.15c (2026-12-23): no stored value means Advanced; Standard only when stored.
 */
object AudioEngineChoice {
    private const val TAG = "Engine"
    private const val ENV = "LIMUSIC_ENGINE"
    private const val KEY = "limusic.audioEngine"
    private const val PENDING_KEY = "limusic.audioEngine.pendingStarts"
    private const val ADVANCED = "advanced"
    private const val STANDARD = "standard"
    private const val MAX_FAILED_STARTS = 2L

    private val defaults get() = NSUserDefaults.standardUserDefaults

    private var decided: Boolean? = null
    private var startCounted = false
    private var renderSeen = false

    /** The engine this run uses. Decided on the first call (Loader.ios.kt, at launch) and fixed for the run. */
    fun advanced(): Boolean {
        decided?.let { return it }
        val env = NSProcessInfo.processInfo.environment[ENV] as? String
        val pending = defaults.integerForKey(PENDING_KEY)
        if (pending >= MAX_FAILED_STARTS && storedAdvanced()) {
            defaults.setObject(STANDARD, KEY)
            defaults.removeObjectForKey(PENDING_KEY)
            defaults.synchronize()
            Logger.w(TAG, "audio engine: reverted to standard after failed starts ($pending)")
        }
        val advanced = if (env != null) env == ADVANCED else storedAdvanced()
        decided = advanced
        Logger.i(TAG, "audio engine: ${if (advanced) ADVANCED else STANDARD}${if (env != null) " (env)" else ""}")
        return advanced
    }

    /** What the setting says; the running engine may differ until the next launch (see [advanced]). */
    fun storedAdvanced(): Boolean = defaults.stringForKey(KEY) != STANDARD

    /** The Settings row. A new choice starts with a clean canary. */
    fun setStoredAdvanced(advanced: Boolean) {
        defaults.setObject(if (advanced) ADVANCED else STANDARD, KEY)
        defaults.removeObjectForKey(PENDING_KEY)
        Logger.i(TAG, "audio engine setting: ${if (advanced) ADVANCED else STANDARD} (next launch)")
    }

    /** Called before `engine.start()`; counts the first start of the run. */
    internal fun engineStarting() {
        if (startCounted || renderSeen) return
        startCounted = true
        defaults.setInteger(defaults.integerForKey(PENDING_KEY) + 1, PENDING_KEY)
        // Written now: a crash right after this must still find it.
        defaults.synchronize()
    }

    /** Called once the engine has rendered a song's first buffer; clears the canary for this run. */
    internal fun engineRendered() {
        if (renderSeen) return
        renderSeen = true
        defaults.removeObjectForKey(PENDING_KEY)
    }
}
