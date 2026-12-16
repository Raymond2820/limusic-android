@file:Suppress("ktlint:standard:filename")

package com.simohypers.limusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import platform.Photos.PHAccessLevelAddOnly
import platform.Photos.PHAuthorizationStatus
import platform.Photos.PHAuthorizationStatusAuthorized
import platform.Photos.PHAuthorizationStatusLimited
import platform.Photos.PHPhotoLibrary
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * Add-only Photos access (NSPhotoLibraryAddUsageDescription in Info.plist). The system asks once;
 * after that the stored answer comes back at once, and a refusal shows the caller's
 * "permission denied" message.
 */
@Composable
actual fun rememberSaveImagePermission(onResult: (granted: Boolean) -> Unit): SaveImagePermissionRequester {
    val callback = rememberUpdatedState(onResult)
    return remember {
        object : SaveImagePermissionRequester {
            override fun requestIfNeeded() {
                PHPhotoLibrary.requestAuthorizationForAccessLevel(PHAccessLevelAddOnly) { status: PHAuthorizationStatus ->
                    val granted = status == PHAuthorizationStatusAuthorized || status == PHAuthorizationStatusLimited
                    dispatch_async(dispatch_get_main_queue()) { callback.value(granted) }
                }
            }
        }
    }
}
