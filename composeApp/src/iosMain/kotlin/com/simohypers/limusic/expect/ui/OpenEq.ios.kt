package com.simohypers.limusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

// No system equalizer on iOS (the equalizer is out of scope).
@Composable
actual fun openEqResult(audioSessionId: Int): OpenEqLauncher =
    remember {
        object : OpenEqLauncher {
            override fun launch() {}
        }
    }
