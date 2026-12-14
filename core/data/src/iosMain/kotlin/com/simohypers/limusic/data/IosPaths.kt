package com.simohypers.limusic.data

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSUserDomainMask

/** The app's Application Support directory (created if missing): the iOS counterpart of Android's filesDir. */
@OptIn(ExperimentalForeignApi::class)
internal fun appSupportDir(): String {
    val url =
        NSFileManager.defaultManager.URLForDirectory(
            directory = NSApplicationSupportDirectory,
            inDomain = NSUserDomainMask,
            appropriateForURL = null,
            create = true,
            error = null,
        )
    return requireNotNull(url?.path) { "Application Support directory unavailable" }
}
