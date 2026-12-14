package com.simohypers.limusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

// Cast/AirPlay is out of scope on iOS for now.
@Composable
actual fun PlatformCastButton(
    modifier: Modifier,
    tint: Color,
) {}

actual fun isPlatformCastAvailable(): Boolean = false

@Composable
actual fun rememberCastReceivers(discover: Boolean): CastReceivers = remember { CastReceivers(emptyList(), {}, {}) }
