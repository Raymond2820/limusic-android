package com.simohypers.limusic.expect.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable

// No wallpaper colours on iOS: the app falls back to its default light/dark scheme.
@Composable
actual fun platformDynamicColorScheme(isDark: Boolean): ColorScheme? = null

actual fun isWallpaperDynamicColorSupported(): Boolean = false

@Composable
actual fun SystemBarAppearanceEffect(isDark: Boolean) {}
