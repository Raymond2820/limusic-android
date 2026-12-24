package com.simohypers.limusic.expect

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.create
import platform.UIKit.UIActivityViewController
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

@OptIn(ExperimentalForeignApi::class)
internal fun ByteArray.toNSData(): NSData =
    if (isEmpty()) {
        NSData()
    } else {
        usePinned { NSData.create(bytes = it.addressOf(0), length = size.toULong()) }
    }
