package com.simohypers.limusic.viewModel

import com.eygraber.uri.Uri
import com.simohypers.limusic.appSupportDir
import com.simohypers.limusic.domain.repository.CacheRepository
import com.simohypers.limusic.domain.repository.CommonRepository
import com.simohypers.limusic.expect.ui.PickedFiles
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.SYSTEM
import platform.Foundation.NSBundle

actual suspend fun calculateDataFraction(cacheRepository: CacheRepository): SettingsStorageSectionFraction? = null

// Downloads stay in app storage on iOS; there is no folder to pick.
actual fun pickAudioFilesNative(uri: String?) {}

actual fun audioFilesFolderName(uri: String): String = uri

// Both run inside runCatching, so the TODO surfaces as the "failed" toast.
actual suspend fun restoreNative(
    commonRepository: CommonRepository,
    uri: Uri,
    getData: () -> Unit,
): Unit = TODO("iOS: restore from backup")

/**
 * iOS pickers hand back file URLs or paths; read them with okio. A picked copy (Caches/picked/<uuid>/) is
 * removed once read: every caller reads a pick once, straight after the picker.
 */
actual suspend fun readPickedFile(uri: Uri): ByteArray {
    val path = requireNotNull(uri.path ?: uri.toString()) { "No path in $uri" }
    try {
        return FileSystem.SYSTEM.read(path.toPath()) { readByteArray() }
    } finally {
        PickedFiles.release(path)
    }
}

actual suspend fun backupNative(
    commonRepository: CommonRepository,
    uri: Uri,
    backupDownloaded: Boolean,
): Unit = TODO("iOS: create backup")

actual fun getPackageName(): String = NSBundle.mainBundle.bundleIdentifier.orEmpty()

actual fun getFileDir(): String = appSupportDir()

// iOS sets the app language in system Settings; nothing to do in-app.
actual fun changeLanguageNative(code: String) {}
