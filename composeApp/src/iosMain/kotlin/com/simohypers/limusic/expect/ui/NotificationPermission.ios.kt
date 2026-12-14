package com.simohypers.limusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState

// iOS playback needs no notification permission (Now Playing is separate), so report it as granted.
@Composable
actual fun rememberNotificationPermission(onResult: (granted: Boolean) -> Unit): NotificationPermission {
    val callback = rememberUpdatedState(onResult)
    return remember {
        object : NotificationPermission {
            override val granted: Boolean = true

            override fun request() = callback.value(true)
        }
    }
}
