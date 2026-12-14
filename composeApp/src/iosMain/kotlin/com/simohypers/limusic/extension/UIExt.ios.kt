package com.simohypers.limusic.extension

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import com.simohypers.limusic.domain.data.model.ui.ScreenSizeInfo
import platform.UIKit.UIApplication

@OptIn(ExperimentalComposeUiApi::class)
@Composable
actual fun getScreenSizeInfo(): ScreenSizeInfo {
    val size = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    return remember(size, density) {
        ScreenSizeInfo(
            hDP = with(density) { size.height.toDp().value.toInt() },
            wDP = with(density) { size.width.toDp().value.toInt() },
            hPX = size.height,
            wPX = size.width,
        )
    }
}

@Composable
actual fun KeepScreenOn() {
    DisposableEffect(Unit) {
        UIApplication.sharedApplication.idleTimerDisabled = true
        onDispose { UIApplication.sharedApplication.idleTimerDisabled = false }
    }
}

@Composable
actual fun rememberIsInPipMode(): Boolean = false
