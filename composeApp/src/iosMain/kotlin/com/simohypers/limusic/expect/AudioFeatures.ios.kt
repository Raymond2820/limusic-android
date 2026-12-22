package com.simohypers.limusic.expect

import com.simohypers.limusic.data.mediaservice.engine.AudioEngineChoice

/**
 * Standard supports none of these. Advanced (`AudioEngineChoice.advanced()`, the running engine) gains each with its
 * task: EQ 7.9 (done), pitch 7.10 (done), crossfade 7.11 (done), normalization 7.12 (done); skip silence is skipped for now (7.13).
 * Follows the engine running now, not the stored choice (that one starts at the next launch).
 */
actual fun audioFeatures(): AudioFeatures =
    AudioFeatures(
        eq = AudioEngineChoice.advanced(),
        crossfade = AudioEngineChoice.advanced(),
        pitch = AudioEngineChoice.advanced(),
        normalize = AudioEngineChoice.advanced(),
        skipSilence = false,
        engineChoice = true,
    )

actual fun storedAdvancedAudioEngine(): Boolean = AudioEngineChoice.storedAdvanced()

actual fun setStoredAdvancedAudioEngine(advanced: Boolean) = AudioEngineChoice.setStoredAdvanced(advanced)
