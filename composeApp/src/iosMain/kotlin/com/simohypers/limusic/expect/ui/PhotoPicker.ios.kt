@file:Suppress("ktlint:standard:filename")

package com.simohypers.limusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState

// TODO(5.5): PHPickerViewController. Until then a pick reports "cancelled" (null).
@Composable
actual fun photoPickerResult(onResultUri: (String?) -> Unit): PhotoPickerLauncher {
    val callback = rememberUpdatedState(onResultUri)
    return remember {
        object : PhotoPickerLauncher {
            override fun launch() = callback.value(null)
        }
    }
}
