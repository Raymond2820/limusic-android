package com.simohypers.limusic.data.listentogether

import platform.Foundation.NSProcessInfo
import platform.UIKit.UIDevice

actual fun deviceName(): String = UIDevice.currentDevice.name.trim().ifEmpty { UIDevice.currentDevice.model }

/** Milliseconds since boot, like Android's SystemClock.elapsedRealtime (systemUptime pauses in sleep; close enough for sync). */
actual fun elapsedRealtime(): Long = (NSProcessInfo.processInfo.systemUptime * 1000).toLong()
