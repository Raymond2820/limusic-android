package com.simohypers.limusic

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.simohypers.limusic.data.backup.IosBackup
import com.simohypers.limusic.data.backup.IosRestore
import com.simohypers.limusic.data.backup.LaunchRestore
import com.simohypers.limusic.data.db.MusicDatabase
import com.simohypers.limusic.domain.data.entities.LocalPlaylistEntity
import com.simohypers.limusic.logger.Logger
import com.simohypers.limusic.viewModel.RestoreOutcome
import com.simohypers.limusic.viewModel.restoreFrom
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.SYSTEM
import org.koin.mp.KoinPlatformTools
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSThread
import platform.Foundation.NSURL
import platform.posix.exit

private const val TAG = "RoundTripSelfTest"
private const val ENV = "LIMUSIC_SELFTEST_ROUNDTRIP"
private const val FILE = "LIMUSIC_RESTORE_FILE"
private const val IOS_PLAYLIST = "Made on iOS"
private const val IOS_BACKUP = "Limusic_ios_roundtrip.backup"
private val MARKER = stringPreferencesKey("roundtrip_marker")
private val THEME = stringPreferencesKey("theme_mode")
private val NORMALIZE = stringPreferencesKey("normalize_volume")
private val CROSSFADE = intPreferencesKey("crossfade_duration")
private val HOME_LIMIT = intPreferencesKey("home_limit")
private val SPEED = floatPreferencesKey("playback_speed")
private val COOKIE = stringPreferencesKey("cookie")

/**
 * 8.7, Android <-> iOS. `=1` with `LIMUSIC_RESTORE_FILE=<a backup made by the Android app>` (the committed
 * `core/data/src/iosTest/resources/backups/limusic-android.backup`, from `scripts/seed-android-library.py`): stages it
 * through `restoreFrom` (the code behind Settings > Restore) and exits like Close Limusic. `=2`: the launch applied it;
 * the Android settings read back with their types (theme LIGHT, normalize on, crossfade 7000, home limit 8, speed
 * 1.25), signed out; then changes the data on iOS (playlist "Made on iOS", song 5 liked, marker "ios", theme DARK,
 * crossfade 3000) and backs it up to `Documents/RoundTrip/Limusic_ios_roundtrip.backup`, for `adb push` and a restore
 * on Android. `=3`: stages the pre-restore copy and exits; the next plain launch puts the simulator's data back.
 * The library rows themselves are compared on the Mac with sqlite3 (`docs/ios-notes.md`, 8.7).
 * app.log: `Round trip self-test (n): PASS/FAIL`.
 */
@OptIn(DelicateCoroutinesApi::class)
internal fun maybeSelfTestRoundTrip() {
    val phase = NSProcessInfo.processInfo.environment[ENV] as? String ?: return
    val file = (NSProcessInfo.processInfo.environment[FILE] as? String)?.toPath()
    GlobalScope.launch(Dispatchers.Default) {
        delay(3_000)
        val failures = mutableListOf<String>()

        fun check(
            ok: Boolean,
            what: String,
        ) {
            Logger.i(TAG, "Round trip self-test ($phase): ${if (ok) "ok" else "FAILED"} $what")
            if (!ok) failures += what
        }
        val fs = FileSystem.SYSTEM
        val dir = "${appSupportDir()}/roundtrip-selftest".toPath()
        val documents = IosRestore.backupsDir().parent!!
        val koin = KoinPlatformTools.defaultContext().get()
        val database = koin.get<MusicDatabase>()
        val store = koin.get<DataStore<Preferences>>()
        var exitAfter = false
        try {
            when (phase) {
                "1" -> {
                    requireNotNull(file) { "$FILE not set" }
                    fs.deleteRecursively(dir, mustExist = false)
                    fs.createDirectories(dir)
                    check(RestoreLaunch.result == LaunchRestore.NONE, "no restore at this launch (${RestoreLaunch.result})")
                    val outcome =
                        restoreFrom(file) {
                            Logger.i(
                                TAG,
                                "Round trip self-test (1): staged v${it.fromVersion}, ${it.playlists} playlists, ${it.songs} songs, " +
                                    "signed in ${it.signedIn}, downloads skipped ${it.skippedDownloads}, dropped ${it.droppedSettings}",
                            )
                            it.fromVersion == IosRestore.currentVersion && it.playlists == 2L && it.songs == 5L && !it.signedIn && it.hasSettings
                        }
                    check(outcome == RestoreOutcome.PENDING, "Android backup staged and pending ($outcome)")
                    val pending = IosRestore.readPending()
                    check(pending != null, "pending.json written")
                    if (pending != null) fs.write(dir / "copy.txt") { writeUtf8(pending.preRestoreBackup) }
                    exitAfter = failures.isEmpty()
                }

                "2" -> {
                    val confirmed = RestoreLaunch.confirmed.await()
                    check(RestoreLaunch.result == LaunchRestore.APPLIED && confirmed == true, "applied (${RestoreLaunch.result}, confirm $confirmed)")
                    val prefs = store.data.first()
                    check(prefs[MARKER] == "android", "marker \"${prefs[MARKER]}\"")
                    check(prefs[THEME] == "LIGHT", "theme \"${prefs[THEME]}\"")
                    check(prefs[NORMALIZE] == "TRUE", "normalize \"${prefs[NORMALIZE]}\"")
                    check(prefs[CROSSFADE] == 7000, "crossfade ${prefs[CROSSFADE]}")
                    check(prefs[HOME_LIMIT] == 8, "home limit ${prefs[HOME_LIMIT]}")
                    check(prefs[SPEED] == 1.25f, "speed ${prefs[SPEED]}")
                    check(prefs[COOKIE].isNullOrEmpty(), "signed out")
                    Logger.i(TAG, "Round trip self-test (2): restored counts ${IosBackup.tableCounts(database).filterValues { it > 0 }}")

                    // Change the data on iOS, then back it up for Android.
                    val dao = database.getDatabaseDao()
                    dao.insertLocalPlaylistWithTracks(
                        LocalPlaylistEntity(title = IOS_PLAYLIST, tracks = listOf("LmAndTrip05", "LmAndTrip01")),
                        listOf("LmAndTrip05", "LmAndTrip01"),
                    )
                    dao.updateLiked(1, "LmAndTrip05")
                    store.edit {
                        it[MARKER] = "ios"
                        it[THEME] = "DARK"
                        it[CROSSFADE] = 3000
                    }
                    val folder = documents / "RoundTrip"
                    fs.deleteRecursively(folder, mustExist = false)
                    fs.createDirectories(folder)
                    val result = IosBackup.backUp(database, NSURL.fileURLWithPath(folder.toString()), IOS_BACKUP)
                    check(fs.exists(folder / IOS_BACKUP), "iOS backup written (${result.bytes / 1024} KB, user_version ${result.userVersion})")
                    Logger.i(TAG, "Round trip self-test (2): iOS backup at ${folder / IOS_BACKUP}")
                }

                "3" -> {
                    val copy = documents / fs.read(dir / "copy.txt") { readUtf8() }
                    check(fs.exists(copy), "pre-restore copy kept")
                    val outcome = restoreFrom(copy) { true }
                    check(outcome == RestoreOutcome.PENDING, "pre-restore copy staged ($outcome)")
                    fs.deleteRecursively(dir, mustExist = false)
                    exitAfter = failures.isEmpty()
                }

                else -> failures += "unknown phase"
            }
        } catch (e: Throwable) {
            Logger.e(TAG, "Round trip self-test ($phase): error ${e::class.simpleName}: ${e.message}")
            failures += "error ${e.message}"
        }
        val next = if (exitAfter) ", relaunch${if (phase == "1") " with $ENV=2" else ""}" else ""
        Logger.i(TAG, "Round trip self-test ($phase): ${if (failures.isEmpty()) "PASS$next" else "FAIL ${failures.joinToString("; ")}"}")
        if (exitAfter) {
            // Like Close Limusic: the next launch applies it.
            NSThread.sleepForTimeInterval(0.5)
            exit(0)
        }
    }
}
