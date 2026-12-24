package com.simohypers.limusic.expect

// No haptics on Android (unchanged from before): every call is a no-op and Settings hides the switch.
actual object PlayerHaptics {
    actual val supported: Boolean = false

    actual var enabled: Boolean = false

    actual fun button() {}

    actual fun seek() {}
}
