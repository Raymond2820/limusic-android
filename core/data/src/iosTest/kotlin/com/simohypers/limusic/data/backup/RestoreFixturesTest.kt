package com.simohypers.limusic.data.backup

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.simohypers.limusic.data.dataStore.DataStoreManagerImpl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSUUID
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 8.6: the committed backups from `scripts/make-restore-fixtures.py` (built from Room's schema files, zipped by
 * Python's zipfile like java.util.zip would): version 30 stages and migrates to the current version with its rows,
 * a newer and a damaged one are refused, and one made by the Android app (8.7) stages with its rows and settings.
 * The simulator self-tests take the same files through the real restore.
 */
class RestoreFixturesTest {
    private val fs = FileSystem.SYSTEM
    private val root: Path = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "restorefixtures-${NSUUID().UUIDString}"

    @AfterTest
    fun cleanUp() = fs.deleteRecursively(root, mustExist = false)

    private fun fixture(name: String): Path {
        val executable = (NSProcessInfo.processInfo.arguments.first() as String).toPath()
        var dir: Path? = executable.parent
        while (dir != null) {
            val candidate = dir / "core" / "data" / "src" / "iosTest" / "resources" / "backups" / name
            if (fs.exists(candidate)) return candidate
            dir = dir.parent
        }
        error("$name not found above $executable")
    }

    @Test
    fun version30IsMigratedWithItsRows() =
        runBlocking<Unit> {
            val staged = IosRestore.stage(fixture("limusic-v30.backup"), root, fs) { Long.MAX_VALUE }
            assertEquals(30, staged.fromVersion)
            assertEquals(3, staged.songs)
            assertEquals(2, staged.playlists)
            assertTrue(staged.signedIn, "account B's cookie and row")
            assertTrue(staged.hasSettings)
            assertFalse(staged.skippedDownloads)

            read(staged.staging / IosBackup.DATABASE_ENTRY) { db ->
                assertEquals(IosRestore.currentVersion.toString(), db.text("PRAGMA user_version"))
                assertEquals(ROOM_IDENTITY_HASHES[IosRestore.currentVersion], db.text("SELECT identity_hash FROM room_master_table"))
                assertEquals("ok", db.text("PRAGMA integrity_check"))
                assertEquals("2", db.text("SELECT count(*) FROM song WHERE liked = 1"))
                assertEquals("Old backup v30 A|Old backup v30 B", db.text("SELECT group_concat(title, '|') FROM (SELECT title FROM local_playlist ORDER BY id)"))
                assertEquals("4", db.text("SELECT count(*) FROM pair_song_local_playlist"))
                // 31 -> 32 fills `at` from the old order.
                assertEquals(
                    "old search third|old search second|old search first",
                    db.text("SELECT group_concat(query, '|') FROM (SELECT query FROM search_history ORDER BY at DESC)"),
                )
                assertEquals("lm-old-30", db.text("SELECT limusicId FROM lyrics WHERE videoId = 'LmOld30Sg1'"))
                // 30 -> 31 drops SimpMusic's play table and adds the listening log.
                assertEquals("0", db.text("SELECT count(*) FROM sqlite_master WHERE name = 'playback_event'"))
                assertEquals("0", db.text("SELECT count(*) FROM listens"))
                assertEquals("0", db.text("SELECT count(*) FROM import_matches"))
                assertEquals("1", db.text("SELECT count(*) FROM GoogleAccountEntity WHERE isUsed = 1"))
            }
            val job = SupervisorJob()
            try {
                val store =
                    PreferenceDataStoreFactory.createWithPath(
                        scope = CoroutineScope(Dispatchers.IO + job),
                        produceFile = { staged.staging / IosBackup.SETTINGS_ENTRY },
                    )
                val prefs = store.data.first()
                assertEquals("v30", prefs[stringPreferencesKey("restore_selftest_marker")])
                assertTrue(prefs[DataStoreManagerImpl.COOKIE].orEmpty().startsWith("SAPISID=LmMadeUpAccountB"), "account B's cookie")
            } finally {
                job.cancelAndJoin()
            }
        }

    /** 8.7: made by the Android debug app on the emulator (`scripts/seed-android-library.py`, then Settings > Backup). */
    @Test
    fun androidBackupStagesWithItsRowsAndSettings() =
        runBlocking<Unit> {
            val staged = IosRestore.stage(fixture("limusic-android.backup"), root, fs) { Long.MAX_VALUE }
            assertEquals(34, staged.fromVersion)
            assertEquals(5, staged.songs)
            assertEquals(2, staged.playlists)
            assertFalse(staged.signedIn, "made signed out")
            assertTrue(staged.hasSettings)
            assertFalse(staged.skippedDownloads)
            assertTrue(staged.droppedSettings.isEmpty(), "${staged.droppedSettings}")

            read(staged.staging / IosBackup.DATABASE_ENTRY) { db ->
                assertEquals("ok", db.text("PRAGMA integrity_check"))
                assertEquals("LmAndTrip01|LmAndTrip02|LmAndTrip04", db.text("SELECT group_concat(videoId, '|') FROM (SELECT videoId FROM song WHERE liked = 1 ORDER BY videoId)"))
                assertEquals(
                    "Android trip A:LmAndTrip01,LmAndTrip03,LmAndTrip05|Android trip B:LmAndTrip02,LmAndTrip04",
                    db.text(
                        "SELECT group_concat(t, '|') FROM (SELECT p.title || ':' || (SELECT group_concat(songId, ',') FROM " +
                            "(SELECT songId FROM pair_song_local_playlist WHERE playlistId = p.id ORDER BY position)) AS t FROM local_playlist p ORDER BY p.id)",
                    ),
                )
                assertEquals("LmAndArtistA", db.text("SELECT channelId FROM artist WHERE followed = 1"))
            }
            val job = SupervisorJob()
            try {
                val store =
                    PreferenceDataStoreFactory.createWithPath(
                        scope = CoroutineScope(Dispatchers.IO + job),
                        produceFile = { staged.staging / IosBackup.SETTINGS_ENTRY },
                    )
                val prefs = store.data.first()
                assertEquals("android", prefs[stringPreferencesKey("roundtrip_marker")])
                assertEquals("LIGHT", prefs[stringPreferencesKey("theme_mode")])
                assertEquals(7000, prefs[intPreferencesKey("crossfade_duration")])
                assertEquals(1.25f, prefs[floatPreferencesKey("playback_speed")])
            } finally {
                job.cancelAndJoin()
            }
        }

    @Test
    fun newerVersionIsRefused() =
        runBlocking<Unit> {
            val e = assertFailsWith<RestoreException> { IosRestore.stage(fixture("limusic-newer.backup"), root, fs) { Long.MAX_VALUE } }
            assertEquals(RestoreFailure.NEWER_VERSION, e.failure)
            assertEquals("35", e.detail)
            assertFalse(fs.exists(root / IosRestore.STAGING))
        }

    @Test
    fun damagedDatabaseIsRefused() =
        runBlocking<Unit> {
            val e = assertFailsWith<RestoreException> { IosRestore.stage(fixture("limusic-damaged.backup"), root, fs) { Long.MAX_VALUE } }
            assertEquals(RestoreFailure.DAMAGED, e.failure, e.message)
            assertFalse(fs.exists(root / IosRestore.STAGING))
        }

    private fun read(
        path: Path,
        block: (SQLiteConnection) -> Unit,
    ) {
        val connection = BundledSQLiteDriver().open(path.toString(), SQLITE_OPEN_READONLY)
        try {
            block(connection)
        } finally {
            connection.close()
        }
    }

    private fun SQLiteConnection.text(sql: String): String? = prepare(sql).use { if (it.step()) it.getText(0) else null }
}
