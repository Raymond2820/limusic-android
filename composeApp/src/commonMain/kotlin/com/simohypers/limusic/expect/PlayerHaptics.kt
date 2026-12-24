package com.simohypers.limusic.expect

/**
 * Haptic ticks for the player's controls: play/pause, next and previous ([button]) and the seek bar ([seek]: when it is
 * grabbed and when it is let go). Only taps call them, so nothing runs while music plays on its own.
 * iOS fires UIKit's feedback generators; Android's actual does nothing, so Android behaves as before.
 */
expect object PlayerHaptics {
    /** Whether this platform has them, so Settings shows the "Haptic feedback" switch. */
    val supported: Boolean

    /** The "Haptic feedback" setting, read once at launch and set by its switch. Off: nothing fires. */
    var enabled: Boolean

    fun button()

    fun seek()
}
