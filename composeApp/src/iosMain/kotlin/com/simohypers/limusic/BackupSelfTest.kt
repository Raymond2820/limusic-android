package com.simohypers.limusic

import com.eygraber.uri.Uri
import com.simohypers.limusic.data.backup.BackupException
import com.simohypers.limusic.data.backup.BackupFailure
import com.simohypers.limusic.data.backup.IosBackup
import com.simohypers.limusic.data.db.MusicDatabase
import com.simohypers.limusic.expect.ui.PickedFolders
import com.simohypers.limusic.logger.Logger
import com.simohypers.limusic.viewModel.backUpTo
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.SYSTEM
import okio.openZip
import org.koin.mp.KoinPlatformTools
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUUID

private const val TAG = "BackupSelfTest"
private const val ENV = "LIMUSIC_SELFTEST_BACKUP"
private const val DATABASE_VERSION = 34L

/**
 * 8.4: a backup through `backUpTo` (what `backupNative` runs, without the alert) into a sandbox folder registered as
 * the save picker does. Checks: the file is in the folder under its name; entries named and ordered as on Android;
 * the settings entry equals the live DataStore file; the database entry's `user_version` is 34 and its row counts
 * equal the live ones; nothing is left in `Caches/backup`; a folder not picked in this run fails with NO_FOLDER
 * and writes nothing. app.log: `Backup self-test: PASS/FAIL`.
 */
@OptIn(DelicateCoroutinesApi::class)
internal fun maybeSelfTestBackup() {
    NSProcessInfo.processInfo.environment[ENV] as? String ?: return
    GlobalScope.launch(Dispatchers.Default) {
        delay(3_000)
        val failures = mutableListOf<String>()

        fun check(
            ok: Boolean,
            what: String,
        ) {
            Logger.i(TAG, "Backup self-test: ${if (ok) "ok" else "FAILED"} $what")
            if (!ok) failures += what
        }
        val fs = FileSystem.SYSTEM
        val dir = "${NSTemporaryDirectory().trimEnd('/')}/backup-selftest-${NSUUID().UUIDString}".toPath()
        try {
            fs.createDirectories(dir)
            val folder = NSURL.fileURLWithPath(dir.toString(), isDirectory = true)
            PickedFolders.register(folder)
            val name = "Limusic_selftest.backup"
            val uri = Uri.parse(requireNotNull(folder.URLByAppendingPathComponent(name)?.absoluteString))
            val database = KoinPlatformTools.defaultContext().get().get<MusicDatabase>()

            val started = kotlin.time.TimeSource.Monotonic.markNow()
            val result = backUpTo(uri)
            val live = IosBackup.tableCounts(database)
            Logger.i(TAG, "Backup self-test: ${result.bytes / 1024} KB in ${started.elapsedNow().inWholeMilliseconds} ms")
            val archive = dir / name
            check(fs.exists(archive), "file written into the folder as $name")
            check(result.userVersion == DATABASE_VERSION, "result user_version ${result.userVersion}")
            val names = IosBackup.entryNamesOf(archive)
            check(names == listOf(IosBackup.SETTINGS_ENTRY, IosBackup.DATABASE_ENTRY), "entries $names")

            val zip = fs.openZip(archive)
            val settings = zip.read("/${IosBackup.SETTINGS_ENTRY}".toPath()) { readByteArray() }
            check(settings.contentEquals(fs.read(IosBackup.settingsPath()) { readByteArray() }), "settings equal the live file (${settings.size} B)")
            val extracted = dir / "extracted.db"
            fs.write(extracted) { write(zip.read("/${IosBackup.DATABASE_ENTRY}".toPath()) { readByteArray() }) }
            check(IosBackup.readUserVersion(extracted) == DATABASE_VERSION, "snapshot user_version ${IosBackup.readUserVersion(extracted)}")
            val counts = IosBackup.tableCounts(extracted)
            val differing = (counts.keys + live.keys).filter { counts[it] != live[it] }.map { "$it ${counts[it]}/${live[it]}" }
            check(differing.isEmpty() && counts.isNotEmpty(), "row counts equal the live ones (${counts.size} tables, ${counts.values.sum()} rows) $differing")
            Logger.i(TAG, "Backup self-test: counts ${counts.filterValues { it > 0 }}")
            val work = fs.listOrNull(IosBackup.workRoot()).orEmpty()
            check(work.isEmpty(), "Caches/backup empty afterwards ($work)")

            val elsewhere = NSURL.fileURLWithPath("${NSTemporaryDirectory().trimEnd('/')}/never-picked", isDirectory = true)
            val other = Uri.parse(requireNotNull(elsewhere.URLByAppendingPathComponent(name)?.absoluteString))
            val failure = runCatching { backUpTo(other) }.exceptionOrNull()
            check((failure as? BackupException)?.failure == BackupFailure.NO_FOLDER, "unpicked folder: ${failure?.message}")
        } catch (e: Exception) {
            check(false, "threw ${e::class.simpleName}: ${e.message}")
        } finally {
            fs.deleteRecursively(dir, mustExist = false)
        }
        Logger.i(TAG, "Backup self-test: ${if (failures.isEmpty()) "PASS" else "FAIL $failures"}")
    }
}
