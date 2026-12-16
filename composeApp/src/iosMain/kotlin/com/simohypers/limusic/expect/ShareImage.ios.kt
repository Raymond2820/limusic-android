package com.simohypers.limusic.expect

import com.simohypers.limusic.logger.Logger
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.writeToFile
import platform.Photos.PHAssetCreationRequest
import platform.Photos.PHAssetResourceCreationOptions
import platform.Photos.PHAssetResourceTypePhoto
import platform.Photos.PHPhotoLibrary
import kotlin.coroutines.resume

private const val TAG = "ShareImage"

/**
 * Adds the image to the Photos library (add-only access; `rememberSaveImagePermission` has
 * already asked). [fileName] is kept as the asset's original file name.
 */
actual suspend fun saveImageToDevice(
    bytes: ByteArray,
    fileName: String,
): Boolean {
    val data = bytes.toNSData()
    return suspendCancellableCoroutine { cont ->
        PHPhotoLibrary.sharedPhotoLibrary().performChanges(
            changeBlock = {
                val options = PHAssetResourceCreationOptions().apply { originalFilename = fileName }
                PHAssetCreationRequest.creationRequestForAsset().addResourceWithType(PHAssetResourceTypePhoto, data, options)
            },
            completionHandler = { success, error ->
                if (!success) Logger.e(TAG, "Could not save $fileName to Photos: ${error?.localizedDescription}")
                if (cont.isActive) cont.resume(success)
            },
        )
    }
}

/**
 * Writes [bytes] under the temporary directory and shares the file, so the receiving app gets the
 * file name and type (a .png shows "Save Image", the app log arrives as a .txt). [mimeType] needs
 * no passing on: iOS reads the type from the extension. [chooserTitle] has no iOS counterpart.
 */
@OptIn(ExperimentalForeignApi::class)
actual suspend fun shareImage(
    bytes: ByteArray,
    fileName: String,
    chooserTitle: String,
    mimeType: String,
): Boolean {
    val file =
        withContext(Dispatchers.IO) {
            runCatching {
                val dir = NSTemporaryDirectory().trimEnd('/') + "/shared_images"
                NSFileManager.defaultManager.createDirectoryAtPath(dir, withIntermediateDirectories = true, attributes = null, error = null)
                val path = "$dir/$fileName"
                check(bytes.toNSData().writeToFile(path, atomically = true)) { "write failed" }
                NSURL.fileURLWithPath(path)
            }.onFailure { Logger.e(TAG, "Could not write $fileName for sharing: ${it.message}") }
                .getOrNull()
        } ?: return false
    return withContext(Dispatchers.Main) {
        presentShareSheet(listOf(file)).also { shown ->
            if (!shown) Logger.e(TAG, "No view controller to show the share sheet for $fileName")
        }
    }
}
