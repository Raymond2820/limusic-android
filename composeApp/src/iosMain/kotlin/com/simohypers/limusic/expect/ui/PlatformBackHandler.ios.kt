package com.simohypers.limusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.backhandler.BackHandler

// Compose's common BackHandler: the left-edge swipe (ComposeUIViewController's back gesture) reaches it before the NavHost,
// so an in-screen state (search panel, selection, lyrics/queue view) closes first, as Android's back does.
@OptIn(ExperimentalComposeUiApi::class)
@Suppress("DEPRECATION") // "Use NavigationEventHandler": BackHandler sits on it and keeps the same expect signature
@Composable
internal actual fun PlatformBackHandler(
    enabled: Boolean,
    onBack: () -> Unit,
) {
    BackHandler(enabled = enabled, onBack = onBack)
}
