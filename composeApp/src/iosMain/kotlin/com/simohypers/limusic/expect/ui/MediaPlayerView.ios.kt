package com.simohypers.limusic.expect.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import com.simohypers.limusic.domain.data.model.metadata.Lyrics
import com.simohypers.limusic.domain.data.model.streams.TimeLine

// TODO(phase 4): AVPlayerLayer. Empty boxes keep the layout; no video is shown.
@Composable
actual fun MediaPlayerView(
    url: String,
    modifier: Modifier,
    cropToBounds: Boolean,
    onFirstFrame: () -> Unit,
) {
    Box(modifier)
}

@Composable
actual fun MediaPlayerViewWithSubtitle(
    modifier: Modifier,
    playerName: String,
    shouldPip: Boolean,
    shouldShowSubtitle: Boolean,
    shouldScaleDownSubtitle: Boolean,
    isInPipMode: Boolean,
    timelineState: TimeLine,
    lyricsData: Lyrics?,
    translatedLyricsData: Lyrics?,
    mainTextStyle: TextStyle,
    translatedTextStyle: TextStyle,
) {
    Box(modifier)
}

@Composable
actual fun rememberVideoAspectRatio(playerName: String): Float? = null

@Composable
actual fun rememberHasPicture(playerName: String): Boolean = false
