package com.simohypers.limusic.expect

private val ANDROID_FEATURES =
    AudioFeatures(eq = true, crossfade = true, pitch = true, normalize = true, skipSilence = true, engineChoice = false)

actual fun audioFeatures(): AudioFeatures = ANDROID_FEATURES

actual fun storedAdvancedAudioEngine(): Boolean = false

actual fun setStoredAdvancedAudioEngine(advanced: Boolean) {}
