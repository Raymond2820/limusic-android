package com.simohypers.limusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import platform.Foundation.NSURL

/**
 * One picker per launcher. [toResult] turns the picked URL into what the shared code gets (null = nothing).
 * The delegate is kept here, since UIKit holds it weakly.
 */
@Composable
private fun pickerLauncher(
    kind: PickKind,
    onResultUri: (String?) -> Unit,
    toResult: (NSURL) -> String?,
): FilePickerLauncher {
    val callback = rememberUpdatedState(onResultUri)
    val convert = rememberUpdatedState(toResult)
    return remember(kind) {
        object : FilePickerLauncher {
            private var delegate: Any? = null

            override fun launch() {
                delegate =
                    presentDocumentPicker(kind) { url ->
                        delegate = null
                        // Cancel or swipe-down: null, which every caller treats as "do nothing".
                        callback.value(url?.let(convert.value))
                    }
            }
        }
    }
}

/** A copy of the picked file under `Caches/picked/<uuid>/<original name>`, as a file URL. */
@Composable
actual fun filePickerResult(onResultUri: (String?) -> Unit): FilePickerLauncher =
    pickerLauncher(PickKind.File, onResultUri) { PickedFiles.adopt(it) }

/**
 * iOS has no "save as" picker for data the app hasn't written yet, so the user picks a folder and the result is
 * `<folder URL>/<fileName>`; the writer (backupNative) finds the folder's scoped URL in [PickedFolders].
 */
@Composable
actual fun fileSaverResult(
    fileName: String,
    mimeType: String,
    onResultUri: (String?) -> Unit,
): FilePickerLauncher {
    val name = rememberUpdatedState(fileName)
    return pickerLauncher(PickKind.Folder, onResultUri) { folder ->
        PickedFolders.register(folder)
        folder.URLByAppendingPathComponent(name.value)?.absoluteString
    }
}

/** A security-scoped folder, usable for this run only (no bookmark is kept). */
@Composable
actual fun folderPickerResult(onResultUri: (String?) -> Unit): FilePickerLauncher =
    pickerLauncher(PickKind.Folder, onResultUri) { PickedFolders.register(it) }
