package com.simohypers.limusic.ui.screen.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect

// No forced rotation / immersive bars on iOS yet; the callbacks still fire.
@Composable
actual fun FullScreenRotationImmersive(
    onLaunch: () -> Unit,
    onDispose: () -> Unit,
) {
    DisposableEffect(Unit) {
        onLaunch()
        onDispose { onDispose() }
    }
}
