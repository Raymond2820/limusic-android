package com.simohypers.limusic.viewModel

import com.eygraber.uri.Uri
import com.simohypers.limusic.appSupportDir
import com.simohypers.limusic.domain.repository.CacheRepository
import com.simohypers.limusic.domain.repository.CommonRepository
import com.simohypers.limusic.data.backup.BackupException
import com.simohypers.limusic.data.backup.BackupFailure
import com.simohypers.limusic.data.backup.BackupResult
import com.simohypers.limusic.data.backup.IosBackup
import com.simohypers.limusic.data.db.MusicDatabase
import com.simohypers.limusic.expect.showAlert
import com.simohypers.limusic.expect.ui.PickedFiles
import com.simohypers.limusic.expect.ui.PickedFolders
import com.simohypers.limusic.logger.Logger
import limusic.composeapp.generated.resources.Res
import limusic.composeapp.generated.resources.backup_create_failed
import limusic.composeapp.generated.resources.backup_failed_no_access
import limusic.composeapp.generated.resources.backup_failed_no_folder
import limusic.composeapp.generated.resources.backup_failed_no_space
import limusic.composeapp.generated.resources.backup_failed_read
import limusic.composeapp.generated.resources.backup_failed_write
import limusic.composeapp.generated.resources.ok
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.SYSTEM
import org.jetbrains.compose.resources.getString
import org.koin.mp.KoinPlatformTools
import platform.Foundation.NSBundle

actual suspend fun calculateDataFraction(cacheRepository: CacheRepository): SettingsStorageSectionFraction? = null

// Downloads stay in app storage on iOS; there is no folder to pick.
actual fun pickAudioFilesNative(uri: String?) {}

actual fun audioFilesFolderName(uri: String): String = uri

// Runs inside runCatching, so the TODO surfaces as the "failed" toast.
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

/**
 * The iOS backup: `uri` is `<picked folder>/<file name>` from `fileSaverResult`. Downloads are never included
 * (the toggle is hidden on iOS), so [backupDownloaded] is ignored. A failure shows an alert with its reason, then
 * goes on to the shared "failed" toast.
 */
actual suspend fun backupNative(
    commonRepository: CommonRepository,
    uri: Uri,
    backupDownloaded: Boolean,
) {
    try {
        backUpTo(uri)
    } catch (e: Exception) {
        val failure = e as? BackupException ?: BackupException(BackupFailure.WRITE, e.message ?: e::class.simpleName.orEmpty(), e)
        Logger.w("Backup", "backup failed: ${failure.message}")
        showAlert(getString(Res.string.backup_create_failed), failure.userMessage(), getString(Res.string.ok))
        throw failure
    }
}

/** The backup without the alert (used by the self-test too). */
internal suspend fun backUpTo(uri: Uri): BackupResult {
    val folder =
        PickedFolders.lookup(uri.toString())
            ?: throw BackupException(BackupFailure.NO_FOLDER, "no folder picked in this run for $uri")
    val fileName =
        uri.lastPathSegment?.takeIf { it.isNotBlank() }
            ?: throw BackupException(BackupFailure.WRITE, "no file name in $uri")
    val database = KoinPlatformTools.defaultContext().get().get<MusicDatabase>()
    return IosBackup.backUp(database, folder, fileName)
}

private suspend fun BackupException.userMessage(): String =
    when (failure) {
        BackupFailure.NO_FOLDER -> getString(Res.string.backup_failed_no_folder)
        BackupFailure.NO_ACCESS -> getString(Res.string.backup_failed_no_access)
        BackupFailure.NO_SPACE -> getString(Res.string.backup_failed_no_space, detail)
        BackupFailure.READ_DATA -> getString(Res.string.backup_failed_read, detail)
        BackupFailure.WRITE -> getString(Res.string.backup_failed_write, detail)
    }

actual fun getPackageName(): String = NSBundle.mainBundle.bundleIdentifier.orEmpty()

actual fun getFileDir(): String = appSupportDir()

// iOS sets the app language in system Settings; nothing to do in-app.
actual fun changeLanguageNative(code: String) {}
