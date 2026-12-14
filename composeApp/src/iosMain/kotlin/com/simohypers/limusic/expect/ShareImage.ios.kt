package com.simohypers.limusic.expect

// Not implemented on iOS yet (5.3); false reports the failure to the caller.
actual suspend fun saveImageToDevice(
    bytes: ByteArray,
    fileName: String,
): Boolean = false

actual suspend fun shareImage(
    bytes: ByteArray,
    fileName: String,
    chooserTitle: String,
    mimeType: String,
): Boolean = false
