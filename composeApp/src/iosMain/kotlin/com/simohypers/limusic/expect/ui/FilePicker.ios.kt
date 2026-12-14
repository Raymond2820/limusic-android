package com.simohypers.limusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState

// TODO(5.5): UIDocumentPickerViewController. Until then every pick reports "cancelled" (null).
@Composable
private fun cancelledLauncher(onResultUri: (String?) -> Unit): FilePickerLauncher {
    val callback = rememberUpdatedState(onResultUri)
    return remember {
        object : FilePickerLauncher {
            override fun launch() = callback.value(null)
        }
    }
}

@Composable
actual fun filePickerResult(onResultUri: (String?) -> Unit): FilePickerLauncher = cancelledLauncher(onResultUri)

@Composable
actual fun fileSaverResult(
    fileName: String,
    mimeType: String,
    onResultUri: (String?) -> Unit,
): FilePickerLauncher = cancelledLauncher(onResultUri)

@Composable
actual fun folderPickerResult(onResultUri: (String?) -> Unit): FilePickerLauncher = cancelledLauncher(onResultUri)
