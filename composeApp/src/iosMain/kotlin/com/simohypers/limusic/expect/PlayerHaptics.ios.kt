package com.simohypers.limusic.expect

import platform.UIKit.UIImpactFeedbackGenerator
import platform.UIKit.UIImpactFeedbackStyle
import platform.UIKit.UISelectionFeedbackGenerator

/**
 * UIKit's feedback generators, made once on first use and kept: a light impact for the transport buttons, a selection
 * tick for the seek bar. Each is prepare()d when made and again after it fires, so the next tap has no Taptic Engine
 * start-up lag; iOS lets a prepared engine idle again after a few seconds. Called from taps only, on the main thread.
 * iOS itself skips them when Settings > Sounds & Haptics > System Haptics is off.
 */
actual object PlayerHaptics {
    actual val supported: Boolean = true

    actual var enabled: Boolean = true

    private val impact by lazy { UIImpactFeedbackGenerator(style = UIImpactFeedbackStyle.UIImpactFeedbackStyleLight).also { it.prepare() } }
    private val selection by lazy { UISelectionFeedbackGenerator().also { it.prepare() } }

    actual fun button() {
        if (!enabled) return
        impact.impactOccurred()
        impact.prepare()
    }

    actual fun seek() {
        if (!enabled) return
        selection.selectionChanged()
        selection.prepare()
    }
}
