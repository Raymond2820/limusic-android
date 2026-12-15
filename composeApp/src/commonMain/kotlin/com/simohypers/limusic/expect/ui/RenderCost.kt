package com.simohypers.limusic.expect.ui

import androidx.compose.ui.Modifier

/**
 * Where drawing the player costs more on one platform than on another, so each platform draws it
 * its own way. On iOS Compose renders the whole window with Skia on every frame, and the player
 * draws a frame on every display refresh while a song plays (the lyric sweep, the wavy seek bar),
 * so anything costly per frame runs dozens of times a second. Android keeps its own way for each.
 */

/**
 * Classic's frosted cover is blurred once on the CPU when it loads (PreBlurredCover, as Immersive
 * does) instead of a live full-screen blur redrawn on every frame.
 */
internal expect val preBlurClassicFrost: Boolean

/**
 * The lyric word being sung is lit by a gradient mask over its text, not by drawing the text again
 * with a moving gradient brush: Skia lays a paragraph out again whenever its paint changes, which
 * that brush does on every frame.
 */
internal expect val sweepLyricsWithMask: Boolean

/** The wavy seek bar asks for a lower frame rate, which applies when nothing else is animating. */
internal expect fun Modifier.seekBarFrameRate(): Modifier
