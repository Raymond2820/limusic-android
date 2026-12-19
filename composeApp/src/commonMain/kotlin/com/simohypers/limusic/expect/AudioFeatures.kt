package com.simohypers.limusic.expect

/**
 * Which audio settings the running player acts on, so rows that would do nothing stay hidden.
 * Android supports them all. On iOS it follows the audio engine picked at launch (docs/audio-engine.md, UI: rows
 * follow the engine): Standard (AVPlayer) supports none of them.
 */
data class AudioFeatures(
    val eq: Boolean,
    val crossfade: Boolean,
    val pitch: Boolean,
    val normalize: Boolean,
    val skipSilence: Boolean,
    /** Show the "Audio engine" setting (iOS only). */
    val engineChoice: Boolean,
)

expect fun audioFeatures(): AudioFeatures

/** The "Audio engine" setting: true for Advanced. It takes effect at the next launch. False where there is no choice. */
expect fun storedAdvancedAudioEngine(): Boolean

expect fun setStoredAdvancedAudioEngine(advanced: Boolean)
