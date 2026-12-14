package com.simohypers.limusic

import platform.UIKit.UIDevice

actual fun getPlatform(): Platform = Platform.iOS

actual fun deviceSummary(): String =
    UIDevice.currentDevice.let { "${it.model}, ${it.systemName} ${it.systemVersion}" }
