package com.simohypers.limusic.expect.ui

import androidx.compose.runtime.Composable

// iOS has no system back button; edge-swipe back can come later.
@Composable
internal actual fun PlatformBackHandler(
    enabled: Boolean,
    onBack: () -> Unit,
) {}
