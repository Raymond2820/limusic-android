package com.simohypers.limusic.data.backup

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.room.Room
import androidx.room.useReaderConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.simohypers.limusic.data.dataStore.DataStoreManagerImpl
import com.simohypers.limusic.data.db.Converters
import com.simohypers.limusic.data.db.MusicDatabase
import com.simohypers.limusic.data.db.withMigrationsAndCallbacks
import com.simohypers.limusic.domain.data.entities.LocalPlaylistEntity
import com.simohypers.limusic.domain.data.entities.SongEntity
import com.simohypers.limusic.domain.manager.DataStoreManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okio.ByteString
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import platform.Foundation.NSUUID
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IosRestoreTest {
    private val fs = FileSystem.SYSTEM
    private val dir: Path = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "iosrestore-${NSUUID().UUIDString}"
    private val root = dir / "restore"
    private val live = dir / "live"
    private val liveDatabase = live / IosBackup.DATABASE_ENTRY
    private val liveSettings = live / "datastore" / IosBackup.SETTINGS_ENTRY

    @AfterTest
    fun cleanUp() = fs.deleteRecursively(dir, mustExist = false)

    /** A database Room made at the current version, with [songs] songs and two playlists, as one file (DELETE journal). */
    private suspend fun roomDatabase(
        path: Path,
        songs: Int = 20,
    ): Path {
        fs.createDirectories(path.parent!!)
        val database =
            Room
                .databaseBuilder<MusicDatabase>(name = path.toString())
                .addTypeConverter(Converters())
                .withMigrationsAndCallbacks()
                .setDriver(BundledSQLiteDriver())
                .setQueryCoroutineContext(Dispatchers.IO)
                .build()
        try {
            val dao = database.getDatabaseDao()
            repeat(songs) {
                dao.insertSong(
                    SongEntity(
                        videoId = "video$it",
                        duration = "3:00",
                        durationSeconds = 180,
                        isAvailable = true,
                        isExplicit = false,
                        likeStatus = "INDIFFERENT",
                        title = "Song $it with a title long enough to fill pages ${"x".repeat(200)}",
                        videoType = "MUSIC_VIDEO_TYPE_ATV",
                        category = null,
                        resultType = null,
                    ),
                )
            }
            dao.insertLocalPlaylist(LocalPlaylistEntity(title = "One"))
            dao.insertLocalPlaylist(LocalPlaylistEntity(title = "Two"))
            database.useReaderConnection { it.usePrepared("SELECT 1") { st -> st.step() } }
        } finally {
            database.close()
        }
        BundledSQLiteDriver().open(path.toString()).also { connection ->
            connection.prepare("PRAGMA journal_mode = DELETE").use { it.step() }
            connection.close()
        }
        fs.delete("$path.lck".toPath(), mustExist = false)
        return path
    }

    private suspend fun settingsFile(
        path: Path,
        block: suspend (androidx.datastore.preferences.core.MutablePreferences) -> Unit,
    ): Path {
        fs.createDirectories(path.parent!!)
        val job = SupervisorJob()
        val store = PreferenceDataStoreFactory.createWithPath(scope = CoroutineScope(Dispatchers.IO + job), produceFile = { path })
        store.edit { block(it) }
        job.cancelAndJoin()
        return path
    }

    private fun zip(
        name: String,
        vararg entries: Pair<String, Path>,
    ): Path {
        val archive = dir / name
        ZipWriter.write(archive, dir / "zip-$name", fs) { entries.forEach { (entry, path) -> addFile(entry, path) } }
        return archive
    }

    private suspend fun goodBackup(): Path {
        val database = roomDatabase(dir / "src" / IosBackup.DATABASE_ENTRY)
        val settings =
            settingsFile(dir / "src" / IosBackup.SETTINGS_ENTRY) {
                it[DataStoreManagerImpl.COOKIE] = "SAPISID=test"
                it[DataStoreManagerImpl.EQUALIZER_TYPE] = DataStoreManager.EQUALIZER_TYPE_SYSTEM
            }
        return zip("good.backup", IosBackup.SETTINGS_ENTRY to settings, IosBackup.DATABASE_ENTRY to database)
    }

    /** Stand-ins for the live files: their SHA-256 must not change whatever a restore check does. */
    private suspend fun liveFiles(): Map<Path, ByteString> {
        roomDatabase(liveDatabase, songs = 3)
        settingsFile(liveSettings) { it[DataStoreManagerImpl.COOKIE] = "live" }
        return listOf(liveDatabase, liveSettings).associateWith { fs.read(it) { readByteString() }.sha256() }
    }

    private fun assertLiveUnchanged(before: Map<Path, ByteString>) {
        for ((path, hash) in before) assertEquals(hash, fs.read(path) { readByteString() }.sha256(), "$path unchanged")
        assertEquals(listOf(liveDatabase.name, "datastore"), fs.list(live).map { it.name }.sorted(), "nothing new next to the live files")
    }

    private suspend fun assertRefused(
        archive: Path,
        failure: RestoreFailure,
        live: Map<Path, ByteString>,
    ): RestoreException {
        val e = assertFailsWith<RestoreException> { IosRestore.stage(archive, root, fs) { Long.MAX_VALUE } }
        assertEquals(failure, e.failure, e.message)
        assertFalse(fs.exists(root / IosRestore.STAGING), "no staging folder after a refusal")
        assertLiveUnchanged(live)
        return e
    }

    @Test
    fun goodBackupIsStagedAndMigratedInPlace() =
        runBlocking<Unit> {
            val live = liveFiles()
            val staged = IosRestore.stage(goodBackup(), root, fs) { Long.MAX_VALUE }
            assertEquals(IosRestore.currentVersion, staged.fromVersion)
            assertEquals(2, staged.playlists)
            assertEquals(20, staged.songs)
            assertTrue(staged.signedIn, "cookie seen")
            assertFalse(staged.skippedDownloads)
            assertTrue(staged.hasSettings)
            assertEquals(listOf("equalizer_type"), staged.droppedSettings)
            assertTrue(staged.backupTimeMillis != null)
            // The dry run leaves the staged files and nothing else (no -wal, -shm or anything Room wrote elsewhere).
            assertEquals(
                listOf(IosBackup.DATABASE_ENTRY, IosBackup.SETTINGS_ENTRY),
                fs.list(staged.staging).map { it.name }.sorted(),
            )
            assertEquals(IosRestore.currentVersion.toLong(), IosBackup.readUserVersion(staged.staging / IosBackup.DATABASE_ENTRY))
            // The SYSTEM equalizer type is gone from the staged settings, the cookie stays.
            val job = SupervisorJob()
            val prefs =
                PreferenceDataStoreFactory
                    .createWithPath(scope = CoroutineScope(Dispatchers.IO + job), produceFile = { staged.staging / IosBackup.SETTINGS_ENTRY })
                    .data
                    .first()
            job.cancelAndJoin()
            assertNull(prefs[DataStoreManagerImpl.EQUALIZER_TYPE])
            assertEquals("SAPISID=test", prefs[DataStoreManagerImpl.COOKIE])
            assertLiveUnchanged(live)

            // A second stage in the same run replaces the first (DataStore let go of the staged file).
            val again = IosRestore.stage(dir / "good.backup", root, fs) { Long.MAX_VALUE }
            assertEquals(20, again.songs)
        }

    @Test
    fun androidDownloadEntriesAreSkipped() =
        runBlocking<Unit> {
            val database = roomDatabase(dir / "src" / IosBackup.DATABASE_ENTRY)
            val audio = (dir / "src" / "audio").also { fs.write(it) { writeUtf8("not audio") } }
            val archive = zip("android.backup", IosBackup.DATABASE_ENTRY to database, "exoplayer_internal.db" to audio, "download/abc.0.0.v3.exo" to audio)
            val staged = IosRestore.stage(archive, root, fs) { Long.MAX_VALUE }
            assertTrue(staged.skippedDownloads)
            assertFalse(staged.hasSettings)
            assertFalse(staged.signedIn)
            assertEquals(listOf(IosBackup.DATABASE_ENTRY), fs.list(staged.staging).map { it.name })
        }

    @Test
    fun notAZipIsNotABackup() =
        runBlocking<Unit> {
            val live = liveFiles()
            val file = (dir / "photo.jpg").also { fs.write(it) { write(ByteArray(5_000) { (it * 31).toByte() }) } }
            assertRefused(file, RestoreFailure.NOT_BACKUP, live)
        }

    @Test
    fun truncatedZipIsDamaged() =
        runBlocking<Unit> {
            val live = liveFiles()
            val good = fs.read(goodBackup()) { readByteArray() }
            val cut = (dir / "cut.backup").also { path -> fs.write(path) { write(good, 0, good.size / 2) } }
            assertRefused(cut, RestoreFailure.DAMAGED, live)
        }

    @Test
    fun zipWithoutDatabaseIsNotABackup() =
        runBlocking<Unit> {
            val live = liveFiles()
            val settings = settingsFile(dir / "src" / IosBackup.SETTINGS_ENTRY) { it[DataStoreManagerImpl.COOKIE] = "x" }
            val e = assertRefused(zip("nodb.backup", IosBackup.SETTINGS_ENTRY to settings), RestoreFailure.NOT_BACKUP, live)
            assertTrue(e.detail.contains("no Music Database"), e.detail)
        }

    @Test
    fun damagedPageIsDamaged() =
        runBlocking<Unit> {
            val live = liveFiles()
            val database = roomDatabase(dir / "src" / IosBackup.DATABASE_ENTRY, songs = 600)
            val bytes = fs.read(database) { readByteArray() }
            val pageSize = 4096
            val pages = bytes.size / pageSize
            assertTrue(pages > 20, "$pages pages")
            // A page in the middle of the song table's b-tree: garbage, header and all.
            val page = pages / 2
            for (i in page * pageSize until (page + 1) * pageSize) bytes[i] = 0x5A
            fs.write(database) { write(bytes) }
            val e = assertRefused(zip("damaged.backup", IosBackup.DATABASE_ENTRY to database), RestoreFailure.DAMAGED, live)
            assertTrue(e.detail.startsWith("integrity_check") || e.detail.startsWith("sqlite"), e.detail)
        }

    @Test
    fun newerVersionIsRefused() =
        runBlocking<Unit> {
            val live = liveFiles()
            val database = roomDatabase(dir / "src" / IosBackup.DATABASE_ENTRY)
            BundledSQLiteDriver().open(database.toString()).also {
                it.execSQL("PRAGMA user_version = 99")
                it.close()
            }
            val e = assertRefused(zip("newer.backup", IosBackup.DATABASE_ENTRY to database), RestoreFailure.NEWER_VERSION, live)
            assertEquals("99", e.detail)
        }

    @Test
    fun foreignIdentityHashIsNotABackup() =
        runBlocking<Unit> {
            val live = liveFiles()
            val database = roomDatabase(dir / "src" / IosBackup.DATABASE_ENTRY)
            BundledSQLiteDriver().open(database.toString()).also {
                it.execSQL("UPDATE room_master_table SET identity_hash = '00000000000000000000000000000000'")
                it.close()
            }
            val e = assertRefused(zip("fork.backup", IosBackup.DATABASE_ENTRY to database), RestoreFailure.NOT_BACKUP, live)
            assertTrue(e.detail.startsWith("identity hash"), e.detail)
        }

    @Test
    fun plainSqliteWithoutRoomIsNotABackup() =
        runBlocking<Unit> {
            val live = liveFiles()
            val database = (dir / "src" / IosBackup.DATABASE_ENTRY).also { fs.createDirectories(it.parent!!) }
            BundledSQLiteDriver().open(database.toString()).also {
                it.execSQL("CREATE TABLE notes (id INTEGER PRIMARY KEY)")
                it.close()
            }
            val e = assertRefused(zip("plain.backup", IosBackup.DATABASE_ENTRY to database), RestoreFailure.NOT_BACKUP, live)
            assertEquals("no room_master_table", e.detail)
        }

    @Test
    fun tooLittleSpaceIsRefused() =
        runBlocking<Unit> {
            val live = liveFiles()
            val archive = goodBackup()
            val e = assertFailsWith<RestoreException> { IosRestore.stage(archive, root, fs) { 1_000_000L } }
            assertEquals(RestoreFailure.NO_SPACE, e.failure)
            assertFalse(fs.exists(root / IosRestore.STAGING))
            assertLiveUnchanged(live)
        }

    @Test
    fun damagedSettingsAreDamaged() =
        runBlocking<Unit> {
            val live = liveFiles()
            val database = roomDatabase(dir / "src" / IosBackup.DATABASE_ENTRY)
            val settings = (dir / "src" / IosBackup.SETTINGS_ENTRY).also { fs.write(it) { write(ByteArray(300) { 0x7F }) } }
            val e = assertRefused(zip("badsettings.backup", IosBackup.SETTINGS_ENTRY to settings, IosBackup.DATABASE_ENTRY to database), RestoreFailure.DAMAGED, live)
            assertTrue(e.detail.startsWith("settings"), e.detail)
        }

    @Test
    fun missingFileIsUnreadable() =
        runBlocking<Unit> {
            val e = assertFailsWith<RestoreException> { IosRestore.stage(dir / "gone.backup", root, fs) { Long.MAX_VALUE } }
            assertEquals(RestoreFailure.UNREADABLE, e.failure)
        }

    @Test
    fun pendingRoundTripAndCleanUp() =
        runBlocking<Unit> {
            val staged = IosRestore.stage(goodBackup(), root, fs) { Long.MAX_VALUE }
            val documents = dir / "Documents"
            val copy = documents / "Backups" / "Before restore 2026-12-23 10.00.00.backup"
            IosRestore.writePending(staged, copy, root, documents, nowMillis = 1234L, fs = fs)
            assertEquals(
                PendingRestore(staging = "staging", hasSettings = true, preRestoreBackup = "Backups/Before restore 2026-12-23 10.00.00.backup", createdAtMillis = 1234L),
                IosRestore.readPending(root, fs),
            )
            assertFalse(fs.exists(root / "${IosRestore.PENDING}.tmp"))
            // A pending restore keeps its staging folder at launch; without one, the folder is a leftover.
            IosRestore.cleanStale(root, fs)
            assertTrue(fs.exists(root / IosRestore.STAGING))
            fs.delete(root / IosRestore.PENDING)
            IosRestore.cleanStale(root, fs)
            assertFalse(fs.exists(root / IosRestore.STAGING))
            // Cancel: staging and pending both go.
            IosRestore.stage(dir / "good.backup", root, fs) { Long.MAX_VALUE }
            IosRestore.writePending(staged, copy, root, documents, fs = fs)
            IosRestore.discard(root, fs)
            assertNull(IosRestore.readPending(root, fs))
            assertFalse(fs.exists(root / IosRestore.STAGING))
        }

    @Test
    fun onlyTheNewestThreePreRestoreCopiesStay() {
        val backups = dir / "Backups"
        fs.createDirectories(backups)
        val names =
            listOf("2026-12-20 09.00.00", "2026-12-23 08.00.00", "2026-12-21 10.00.00", "2026-12-22 11.30.00", "2026-12-19 23.59.59")
                .map { "${IosRestore.PRE_RESTORE_PREFIX}$it.backup" }
        (names + "Limusic_20261201000000.backup").forEach { name -> fs.write(backups / name) { writeUtf8(name) } }
        val removed = IosRestore.prunePreRestoreCopies(backups, fs = fs)
        assertEquals(listOf("2026-12-20 09.00.00", "2026-12-19 23.59.59").map { "${IosRestore.PRE_RESTORE_PREFIX}$it.backup" }, removed.map { it.name })
        assertEquals(
            listOf("2026-12-21 10.00.00", "2026-12-22 11.30.00", "2026-12-23 08.00.00").map { "${IosRestore.PRE_RESTORE_PREFIX}$it.backup" } +
                "Limusic_20261201000000.backup",
            fs.list(backups).map { it.name }.sorted(),
        )
    }

    @Test
    fun timestampSortsAndHasNoColon() {
        val stamp = IosRestore.timestamp(1_766_484_000_000L)
        assertTrue(Regex("""\d{4}-\d{2}-\d{2} \d{2}\.\d{2}\.\d{2}""").matches(stamp), stamp)
    }
}
