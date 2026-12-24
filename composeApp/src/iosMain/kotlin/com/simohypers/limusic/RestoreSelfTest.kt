package com.simohypers.limusic

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.simohypers.limusic.data.backup.IosBackup
import com.simohypers.limusic.data.backup.IosRestore
import com.simohypers.limusic.data.backup.LaunchRestore
import com.simohypers.limusic.data.backup.RestoreAtLaunch
import com.simohypers.limusic.data.db.MusicDatabase
import com.simohypers.limusic.domain.data.entities.LocalPlaylistEntity
import com.simohypers.limusic.logger.Logger
import com.simohypers.limusic.viewModel.RestoreOutcome
import com.simohypers.limusic.viewModel.restoreFrom
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.SYSTEM
import org.koin.mp.KoinPlatformTools
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSThread
import platform.posix.exit

private const val TAG = "RestoreSelfTest"
private const val ENV = "LIMUSIC_SELFTEST_RESTORE"
private const val PLAYLIST = "Restore self-test 8.5b"
private val MARKER = stringPreferencesKey("restore_selftest_marker")
private val counts = MapSerializer(String.serializer(), Long.serializer())

/**
 * 8.5b, three launches. `=1`: marks a setting "backup", makes a backup, adds a playlist and marks the setting
 * "changed", then stages that backup through `restoreFrom` (the test answers the confirmation) and exits like Close
 * Limusic. `=2` (plain next launch): the restore was applied and confirmed, the live row counts and the setting are
 * the backup's, the pre-restore copy holds the changed data, and the restore folder is empty. Or, for the crash
 * check, launch with `LIMUSIC_RESTORE_CRASH_AFTER_SWAP=1` after `=1` (it aborts after the swap), then `=3`: the
 * launch rolled back and the data is the changed data. app.log: `Restore self-test (n): PASS/FAIL`.
 */
@OptIn(DelicateCoroutinesApi::class)
internal fun maybeSelfTestRestore() {
    val phase = NSProcessInfo.processInfo.environment[ENV] as? String ?: return
    GlobalScope.launch(Dispatchers.Default) {
        delay(3_000)
        val failures = mutableListOf<String>()

        fun check(
            ok: Boolean,
            what: String,
        ) {
            Logger.i(TAG, "Restore self-test ($phase): ${if (ok) "ok" else "FAILED"} $what")
            if (!ok) failures += what
        }
        val fs = FileSystem.SYSTEM
        val dir = "${appSupportDir()}/restore-selftest".toPath()
        val koin = KoinPlatformTools.defaultContext().get()
        val database = koin.get<MusicDatabase>()
        val store = koin.get<DataStore<Preferences>>()
        try {
            if (phase == "1") {
                fs.deleteRecursively(dir, mustExist = false)
                fs.createDirectories(dir)
                check(RestoreLaunch.result == LaunchRestore.NONE, "no restore at this launch (${RestoreLaunch.result})")
                store.edit { it[MARKER] = "backup" }
                val archive = IosRestore.savePreRestoreCopy(database, backups = dir)
                val backupCounts = IosBackup.tableCounts(database)
                database.getDatabaseDao().insertLocalPlaylist(LocalPlaylistEntity(title = PLAYLIST))
                store.edit { it[MARKER] = "changed" }
                val changedCounts = IosBackup.tableCounts(database)
                check(changedCounts["local_playlist"] == (backupCounts["local_playlist"] ?: 0) + 1, "playlist added after the backup")
                fs.write(dir / "backup.json") { writeUtf8(Json.encodeToString(counts, backupCounts)) }
                fs.write(dir / "changed.json") { writeUtf8(Json.encodeToString(counts, changedCounts)) }

                val outcome = restoreFrom(archive) { staged -> staged.playlists == backupCounts["local_playlist"] }
                check(outcome == RestoreOutcome.PENDING, "staged and pending ($outcome)")
                val pending = IosRestore.readPending()
                check(pending != null, "pending.json written")
                if (pending != null) {
                    val copy = IosRestore.backupsDir().parent!! / pending.preRestoreBackup
                    check(fs.exists(copy), "pre-restore copy ${pending.preRestoreBackup}")
                    fs.write(dir / "copy.txt") { writeUtf8(pending.preRestoreBackup) }
                }
            } else {
                val confirmed = RestoreLaunch.confirmed.await()
                val root = IosRestore.restoreRoot()
                val applying = phase == "2"
                val expected = if (applying) LaunchRestore.APPLIED else LaunchRestore.UNDONE
                check(RestoreLaunch.result == expected, "launch result ${RestoreLaunch.result}")
                if (applying) check(confirmed == true, "the restored data opened (confirm $confirmed)")
                val want = Json.decodeFromString(counts, fs.read(dir / if (applying) "backup.json" else "changed.json") { readUtf8() })
                val live = IosBackup.tableCounts(database)
                val differing = (want.keys + live.keys).filter { want[it] != live[it] }.map { "$it ${live[it]}/${want[it]}" }
                check(differing.isEmpty(), "row counts are the ${if (applying) "backup's" else "changed data's"} (${live.values.sum()} rows) $differing")
                val marker = store.data.first()[MARKER]
                check(marker == if (applying) "backup" else "changed", "setting is \"$marker\"")
                val left = fs.listOrNull(root).orEmpty().map { it.name }
                check(left.isEmpty(), "restore folder empty $left")
                check(!fs.exists(root / RestoreAtLaunch.ROLLBACK), "rollback gone")

                // The pre-restore copy is kept either way and holds the changed data: stage it in a sandbox to read it.
                val copy = IosRestore.backupsDir().parent!! / fs.read(dir / "copy.txt") { readUtf8() }
                check(fs.exists(copy), "pre-restore copy kept")
                val sandbox = dir / "copy-check"
                val staged = IosRestore.stage(copy, root = sandbox)
                val changed = Json.decodeFromString(counts, fs.read(dir / "changed.json") { readUtf8() })
                check(staged.playlists == changed["local_playlist"], "copy has ${staged.playlists} playlists (changed: ${changed["local_playlist"]})")
                val copyMarker = readMarker(staged.staging / IosBackup.SETTINGS_ENTRY)
                check(copyMarker == "changed", "copy's setting is \"$copyMarker\"")
                fs.deleteRecursively(sandbox, mustExist = false)
            }
        } catch (e: Throwable) {
            Logger.e(TAG, "Restore self-test ($phase): error ${e::class.simpleName}: ${e.message}")
            failures += "error ${e.message}"
        }
        val next = if (phase == "1") ", relaunch with $ENV=2 (or LIMUSIC_RESTORE_CRASH_AFTER_SWAP=1, then $ENV=3)" else ""
        Logger.i(TAG, "Restore self-test ($phase): ${if (failures.isEmpty()) "PASS$next" else "FAIL ${failures.joinToString("; ")}"}")
        if (phase == "1" && failures.isEmpty()) {
            // Like Close Limusic: the next launch applies it.
            NSThread.sleepForTimeInterval(0.5)
            exit(0)
        }
    }
}

private suspend fun readMarker(path: Path): String? {
    val job = SupervisorJob()
    try {
        val copy = PreferenceDataStoreFactory.createWithPath(scope = CoroutineScope(Dispatchers.IO + job), produceFile = { path })
        return copy.data.first()[MARKER]
    } finally {
        job.cancelAndJoin()
    }
}
