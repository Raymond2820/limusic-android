package com.simohypers.limusic

import com.simohypers.limusic.common.AppVisible
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification

// Kept so the observers live as long as the app.
private var visibilityObservers: List<Any> = emptyList()

/**
 * iOS counterpart of MainActivity's onStart/onStop: keeps [AppVisible] true while the app is on
 * screen. The handler's progress loop ticks every 50 ms only while it is true (once a second
 * otherwise), and that tick is the position the lyrics and seek bar show. Nothing set it on iOS,
 * so lyrics moved once a second and trailed the vocals.
 *
 * Active counts as visible from launch; the app becoming inactive (Control Center, a call banner)
 * still shows it, so only entering the background turns it off.
 */
fun trackAppVisibility() {
    if (visibilityObservers.isNotEmpty()) return
    val center = NSNotificationCenter.defaultCenter
    val queue = NSOperationQueue.mainQueue
    visibilityObservers =
        listOf(
            center.addObserverForName(UIApplicationDidBecomeActiveNotification, null, queue) { _ -> AppVisible.state.value = true },
            center.addObserverForName(UIApplicationWillEnterForegroundNotification, null, queue) { _ -> AppVisible.state.value = true },
            center.addObserverForName(UIApplicationDidEnterBackgroundNotification, null, queue) { _ -> AppVisible.state.value = false },
        )
}
