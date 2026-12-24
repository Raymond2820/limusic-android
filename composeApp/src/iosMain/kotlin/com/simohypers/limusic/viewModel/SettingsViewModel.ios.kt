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
import com.simohypers.limusic.data.backup.IosRestore
import com.simohypers.limusic.data.backup.RestoreException
import com.simohypers.limusic.data.backup.RestoreFailure
import com.simohypers.limusic.data.backup.StagedRestore
import com.simohypers.limusic.domain.mediaservice.handler.MediaPlayerHandler
import com.simohypers.limusic.expect.confirmAlert
import com.simohypers.limusic.expect.showFinalAlert
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import okio.Path
import platform.Foundation.NSThread
import platform.posix.exit
import kotlin.time.ExperimentalTime
import kotlin.time.Instant
import limusic.composeapp.generated.resources.cancel
import limusic.composeapp.generated.resources.restore_close_app
import limusic.composeapp.generated.resources.restore_confirm_copy
import limusic.composeapp.generated.resources.restore_confirm_downloads_skipped
import limusic.composeapp.generated.resources.restore_confirm_sign_in
import limusic.composeapp.generated.resources.restore_confirm_summary
import limusic.composeapp.generated.resources.restore_confirm_title
import limusic.composeapp.generated.resources.restore_failed
import limusic.composeapp.generated.resources.restore_failed_cant_upgrade
import limusic.composeapp.generated.resources.restore_failed_damaged
import limusic.composeapp.generated.resources.restore_failed_newer
import limusic.composeapp.generated.resources.restore_failed_no_space
import limusic.composeapp.generated.resources.restore_failed_not_backup
import limusic.composeapp.generated.resources.restore_failed_pre_restore_copy
import limusic.composeapp.generated.resources.restore_failed_unreadable
import limusic.composeapp.generated.resources.restore_ready_message
import limusic.composeapp.generated.resources.restore_ready_title
import limusic.composeapp.generated.resources.restore_replace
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

/**
 * The iOS restore, phase A (design §5): check and stage the picked backup, confirm, save a copy of the current data,
 * write `pending.json`, then ask the user to close Limusic; the next launch applies it (8.5b). A refusal or a cancel
 * shows its own alert and returns normally, so the shared "failed" toast is left for unexpected errors.
 */
actual suspend fun restoreNative(
    commonRepository: CommonRepository,
    uri: Uri,
    getData: () -> Unit,
) {
    val path = requireNotNull(uri.path ?: uri.toString()) { "No path in $uri" }
    try {
        val outcome = restoreFrom(path.toPath()) { confirmRestore(it) }
        if (outcome == RestoreOutcome.PENDING) {
            stopPlayback()
            showFinalAlert(
                getString(Res.string.restore_ready_title),
                getString(Res.string.restore_ready_message),
                getString(Res.string.restore_close_app),
            ) { closeLimusic() }
        }
    } finally {
        PickedFiles.release(path)
    }
}

internal enum class RestoreOutcome { REFUSED, CANCELLED, PENDING }

/**
 * Phase A without the closing alert (the 8.5b self-test calls it with its own [confirm]). Refusals are shown here as
 * an alert. Unexpected errors discard the staging folder and go on.
 */
internal suspend fun restoreFrom(
    archive: Path,
    confirm: suspend (StagedRestore) -> Boolean,
): RestoreOutcome {
    try {
        val staged = IosRestore.stage(archive)
        if (!confirm(staged)) {
            IosRestore.discard()
            Logger.i("Restore", "restore: cancelled")
            return RestoreOutcome.CANCELLED
        }
        val database = KoinPlatformTools.defaultContext().get().get<MusicDatabase>()
        val copy = IosRestore.savePreRestoreCopy(database)
        IosRestore.writePending(staged, copy)
        return RestoreOutcome.PENDING
    } catch (e: RestoreException) {
        IosRestore.discard()
        Logger.w("Restore", "restore: refused, ${e.message}")
        showAlert(getString(Res.string.restore_failed), e.userMessage(), getString(Res.string.ok))
        return RestoreOutcome.REFUSED
    } catch (e: Throwable) {
        IosRestore.discard()
        throw e
    }
}

private suspend fun confirmRestore(staged: StagedRestore): Boolean {
    val lines =
        buildList {
            add(
                getString(
                    Res.string.restore_confirm_summary,
                    staged.backupTimeMillis?.let(::displayTime) ?: "?",
                    staged.fromVersion.toString(),
                    staged.playlists.toString(),
                    staged.songs.toString(),
                ),
            )
            if (staged.signedIn) add(getString(Res.string.restore_confirm_sign_in))
            if (staged.skippedDownloads) add(getString(Res.string.restore_confirm_downloads_skipped))
            add(getString(Res.string.restore_confirm_copy))
        }
    return confirmAlert(
        getString(Res.string.restore_confirm_title),
        lines.joinToString("\n\n"),
        getString(Res.string.restore_replace),
        getString(Res.string.cancel),
    )
}

@OptIn(ExperimentalTime::class)
private fun displayTime(millis: Long): String {
    val t = Instant.fromEpochMilliseconds(millis).toLocalDateTime(TimeZone.currentSystemDefault())
    fun two(n: Int) = n.toString().padStart(2, '0')
    return "${t.year}-${two(t.month.ordinal + 1)}-${two(t.day)} ${two(t.hour)}:${two(t.minute)}"
}

private suspend fun stopPlayback() =
    runCatching {
        val handler = KoinPlatformTools.defaultContext().get().get<MediaPlayerHandler>()
        withContext(Dispatchers.Main) { handler.player.pause() }
    }.onFailure { Logger.w("Restore", "restore: couldn't pause playback: ${it.message}") }

/** Close Limusic: give the log writer a moment to reach app.log, then exit. */
private fun closeLimusic() {
    Logger.i("Restore", "restore: closing Limusic to apply at the next launch")
    NSThread.sleepForTimeInterval(0.5)
    exit(0)
}

private suspend fun RestoreException.userMessage(): String =
    when (failure) {
        RestoreFailure.NOT_BACKUP -> getString(Res.string.restore_failed_not_backup)
        RestoreFailure.DAMAGED -> getString(Res.string.restore_failed_damaged, detail)
        RestoreFailure.NEWER_VERSION -> getString(Res.string.restore_failed_newer, detail)
        RestoreFailure.CANT_UPGRADE -> getString(Res.string.restore_failed_cant_upgrade, detail)
        RestoreFailure.NO_SPACE -> getString(Res.string.restore_failed_no_space, detail)
        RestoreFailure.UNREADABLE -> getString(Res.string.restore_failed_unreadable, detail)
        RestoreFailure.PRE_RESTORE_COPY -> getString(Res.string.restore_failed_pre_restore_copy, detail)
    }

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
