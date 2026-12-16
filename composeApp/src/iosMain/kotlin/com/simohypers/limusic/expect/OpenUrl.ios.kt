package com.simohypers.limusic.expect

import com.simohypers.limusic.logger.Logger
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

actual fun openUrl(url: String) {
    val nsUrl = NSURL.URLWithString(url) ?: return
    UIApplication.sharedApplication.openURL(nsUrl, options = emptyMap<Any?, Any>(), completionHandler = null)
}

/**
 * Opens the share sheet. A plain web link goes as an NSURL (Messages and Mail show a preview,
 * AirDrop opens it in Safari); anything else, like Listen Together's invite text, goes as text,
 * which is what Android sends in both cases. [title] is Android's chooser title: iOS has none.
 */
actual fun shareUrl(
    title: String,
    url: String,
) {
    val link =
        url.takeIf { (it.startsWith("https://") || it.startsWith("http://")) && it.none(Char::isWhitespace) }
            ?.let { NSURL.URLWithString(it) }
    val item: Any = link ?: url
    dispatch_async(dispatch_get_main_queue()) {
        if (!presentShareSheet(listOf(item))) Logger.w("ShareUrl", "No view controller to show the share sheet from")
    }
}
