package com.simohypers.limusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier

// The QR scanner is out of scope on iOS: no camera, permission never granted.
@Composable
actual fun QrCameraPreview(
    onSighting: (QrSighting) -> Unit,
    onTrouble: (CameraTrouble) -> Unit,
    modifier: Modifier,
) {}

@Composable
actual fun rememberCameraPermission(onResult: (granted: Boolean, blocked: Boolean) -> Unit): CameraPermission {
    val callback = rememberUpdatedState(onResult)
    return remember {
        object : CameraPermission {
            override val granted: Boolean = false
            override val hasCamera: Boolean = false

            override fun request() = callback.value(false, false)

            override fun openSettings() {}
        }
    }
}

@Composable
actual fun CameraDialogWindow() {}
