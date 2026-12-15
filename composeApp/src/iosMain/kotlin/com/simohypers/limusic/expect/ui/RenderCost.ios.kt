package com.simohypers.limusic.expect.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.preferredFrameRate

internal actual val preBlurClassicFrost: Boolean = true

internal actual val sweepLyricsWithMask: Boolean = true

// The wave drifts slowly; 30 fps looks the same. With only it moving the player drew ~39 frames a
// second instead of 120 on a 120 Hz iPhone (the rest are the 20 Hz position ticks). Anything else
// animating (the lyric sweep, a scroll, a drag) still runs at the display's rate.
private const val SEEK_BAR_FPS = 30f

internal actual fun Modifier.seekBarFrameRate(): Modifier = preferredFrameRate(SEEK_BAR_FPS)
