package com.simohypers.limusic.expect.ui

import androidx.compose.ui.Modifier

// Android keeps its live blur, brush sweep and frame rate.
internal actual val preBlurClassicFrost: Boolean = false

internal actual val sweepLyricsWithMask: Boolean = false

internal actual fun Modifier.seekBarFrameRate(): Modifier = this
