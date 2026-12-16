package com.simohypers.limusic.expect

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.create
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.UISceneActivationStateForegroundActive
import platform.UIKit.UIViewController
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowScene
import platform.UIKit.popoverPresentationController

/**
 * Shows the system share sheet for [items] (NSURL, NSString, ...). Must run on the main thread.
 *
 * Returns false when there is no view controller to present from (no foreground window yet), so
 * callers can report the failure instead of pretending a sheet appeared.
 */
internal fun presentShareSheet(items: List<Any>): Boolean {
    val presenter = topViewController() ?: return false
    val sheet = UIActivityViewController(activityItems = items, applicationActivities = null)
    // Required on iPad (a popover needs an anchor); harmless on iPhone.
    sheet.popoverPresentationController?.sourceView = presenter.view
    presenter.presentViewController(sheet, animated = true, completion = null)
    return true
}

/** The view controller on top of the foreground key window: Compose's, or whatever it presented. */
private fun topViewController(): UIViewController? {
    val scenes = UIApplication.sharedApplication.connectedScenes.filterIsInstance<UIWindowScene>()
    val scene = scenes.firstOrNull { it.activationState == UISceneActivationStateForegroundActive } ?: scenes.firstOrNull()
    val windows = scene?.windows?.filterIsInstance<UIWindow>().orEmpty()
    val window = windows.firstOrNull { it.isKeyWindow() } ?: windows.firstOrNull()
    var top = window?.rootViewController ?: return null
    while (true) {
        val next = top.presentedViewController ?: break
        // A sheet that is already going away can't present another one.
        if (next.isBeingDismissed()) break
        top = next
    }
    return top
}

@OptIn(ExperimentalForeignApi::class)
internal fun ByteArray.toNSData(): NSData =
    if (isEmpty()) {
        NSData()
    } else {
        usePinned { NSData.create(bytes = it.addressOf(0), length = size.toULong()) }
    }
