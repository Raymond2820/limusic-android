package com.simohypers.limusic.expect.ui

import androidx.compose.ui.window.DialogProperties

/** A dialog drawn edge to edge: no platform width, and on Android not fitted to the system bars. */
expect fun fullScreenDialogProperties(): DialogProperties
