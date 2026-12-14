package com.simohypers.limusic.data.mediaservice

import platform.Foundation.NSProcessInfo
import platform.Foundation.NSThread
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationState
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_sync

// systemUptime stops in sleep; that only shortens a WatchTime gap spent asleep, which is paused anyway.
internal actual fun elapsedRealtimeMs(): Long = (NSProcessInfo.processInfo.systemUptime * 1000).toLong()

internal actual fun isAppInForeground(): Boolean {
    fun active() = UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateActive
    if (NSThread.isMainThread) return active()
    var result = false
    dispatch_sync(dispatch_get_main_queue()) { result = active() }
    return result
}

// No system equalizer to hand an audio session to on iOS (EQ is out of scope).
internal actual fun sendEqualizerSessionBroadcast(
    open: Boolean,
    audioSessionId: Int,
) {}
