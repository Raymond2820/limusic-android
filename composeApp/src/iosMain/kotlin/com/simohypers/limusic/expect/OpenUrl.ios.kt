package com.simohypers.limusic.expect

import platform.Foundation.NSURL
import platform.UIKit.UIApplication

actual fun openUrl(url: String) {
    val nsUrl = NSURL.URLWithString(url) ?: return
    UIApplication.sharedApplication.openURL(nsUrl, options = emptyMap<Any?, Any>(), completionHandler = null)
}

// TODO(5.3): UIActivityViewController. No-op for now.
actual fun shareUrl(
    title: String,
    url: String,
) {}
