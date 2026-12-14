package com.simohypers.limusic.expect.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import coil3.Image
import coil3.toBitmap
import org.jetbrains.skia.EncodedImageFormat

private fun ImageBitmap.encode(format: EncodedImageFormat): ByteArray? =
    runCatching {
        org.jetbrains.skia.Image
            .makeFromBitmap(asSkiaBitmap())
            .encodeToData(format, 100)
            ?.bytes
    }.getOrNull()

actual fun ImageBitmap.toByteArray(): ByteArray? = encode(EncodedImageFormat.JPEG)

actual fun ImageBitmap.toPngByteArray(): ByteArray? = encode(EncodedImageFormat.PNG)

actual fun Image.toImageBitmap(): ImageBitmap = toBitmap().asComposeImageBitmap()

// Skia bitmaps are already CPU-readable; no software copy or rescale needed.
actual fun ImageBitmap.toReadableBitmap(
    width: Int,
    height: Int,
): ImageBitmap = this
