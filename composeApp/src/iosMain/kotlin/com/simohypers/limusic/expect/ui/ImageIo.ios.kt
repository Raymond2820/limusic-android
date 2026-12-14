@file:Suppress("ktlint:standard:filename")

package com.simohypers.limusic.expect.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap

actual fun decodeImageBitmap(bytes: ByteArray): ImageBitmap? =
    runCatching { org.jetbrains.skia.Image.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()

// TODO(5.5): photo picking isn't wired on iOS, so there is nothing to persist.
actual suspend fun persistPickedImage(
    bytes: ByteArray,
    fileName: String,
): String? = null
