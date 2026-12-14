package com.simohypers.limusic.expect.ui

import androidx.compose.ui.text.font.FontFamily
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.SYSTEM

// Custom font files aren't supported on iOS yet: no family, nothing imported.
actual fun fileFontFamily(path: String): FontFamily? = null

actual suspend fun importFontFile(uri: String): String? = null

actual fun deleteFontFile(path: String) {
    runCatching { FileSystem.SYSTEM.delete(path.toPath(), mustExist = false) }
}
