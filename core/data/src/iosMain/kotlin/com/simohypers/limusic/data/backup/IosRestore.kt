@file:OptIn(ExperimentalForeignApi::class, ExperimentalTime::class)

package com.simohypers.limusic.data.backup

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.room.Room
import androidx.room.useReaderConnection
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteException
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READWRITE
import com.simohypers.limusic.data.appSupportDir
import com.simohypers.limusic.data.dataStore.DataStoreManagerImpl
import com.simohypers.limusic.data.db.Converters
import com.simohypers.limusic.data.db.MusicDatabase
import com.simohypers.limusic.data.db.getDatabasePath
import com.simohypers.limusic.data.db.withMigrationsAndCallbacks
import com.simohypers.limusic.domain.manager.DataStoreManager
import com.simohypers.limusic.logger.Logger
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okio.Buffer
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.buffer
import okio.openZip
import okio.use
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSUUID
import platform.Foundation.NSUserDomainMask
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/** Why a restore was refused; each has its own message for the user (composeApp iosMain `restoreNative`). */
enum class RestoreFailure {
    /** Not a zip with a `Music Database` that Room made for Limusic (no master table, no version, a foreign hash). */
    NOT_BACKUP,

    /** A zip or database that is cut short or has damaged pages, or settings that can't be read. */
    DAMAGED,

    /** Made by a newer Limusic: [RestoreException.detail] is the backup's database version. */
    NEWER_VERSION,

    /** An older database that a migration can't bring up to the current version. */
    CANT_UPGRADE,

    /** Not enough free space to stage it: [RestoreException.detail] is the size needed. */
    NO_SPACE,

    /** The picked file itself couldn't be read. */
    UNREADABLE,

    /** The copy of the current data, made before anything changes, failed. */
    PRE_RESTORE_COPY,
}

class RestoreException(
    val failure: RestoreFailure,
    val detail: String,
    cause: Throwable? = null,
) : IOException("restore ${failure.name.lowercase()}: $detail", cause)

/** A backup checked and staged in [staging], waiting for the user's Replace. */
class StagedRestore(
    val staging: Path,
    /** The backup's own database version, before the dry-run migration. */
    val fromVersion: Int,
    /** The database entry's time in the zip, or null when it has none. */
    val backupTimeMillis: Long?,
    val playlists: Long,
    val songs: Long,
    /** A YouTube cookie in the settings, or rows in `GoogleAccountEntity`. */
    val signedIn: Boolean,
    /** Android's `download/` or `exoplayer_internal.db` entries were in the file and are left out. */
    val skippedDownloads: Boolean,
    /** False when the backup has no settings entry: the live settings then stay. */
    val hasSettings: Boolean,
    /** Settings keys taken out of the staged copy because they misbehave on iOS. */
    val droppedSettings: List<String>,
)

/** `restore/pending.json`: a staged restore that the next launch applies (8.5b). Paths are relative, since iOS moves the container. */
@Serializable
data class PendingRestore(
    /** The staging folder, relative to `Application Support/restore/`. */
    val staging: String,
    val hasSettings: Boolean,
    /** The pre-restore backup, relative to Documents. */
    val preRestoreBackup: String,
    val createdAtMillis: Long,
)

/**
 * Restore on iOS, phase A (design `docs/import-backup.md` §5): check a backup and stage it in
 * `Application Support/restore/staging/` without touching the live database or settings. The swap happens at the
 * next launch, before Koin opens either (8.5b).
 */
object IosRestore {
    const val STAGING = "staging"
    const val PENDING = "pending.json"
    const val APPLIED = "applied.json"
    const val PRE_RESTORE_PREFIX = "Before restore "
    const val PRE_RESTORE_KEEP = 3
    private const val TAG = "IosRestore"
    private const val MARGIN = 5L * 1024 * 1024
    private const val DOWNLOADS_PREFIX = "download/"
    private const val MEDIA3_DATABASE = "exoplayer_internal.db"
    private const val SQLITE_HEADER = "SQLite format 3\u0000"
    private const val ROOM_MASTER_ID = 42

    /** The current database version: the newest in the hash table (the test checks it is the schema's). */
    val currentVersion: Int = ROOM_IDENTITY_HASHES.keys.max()

    private val json = Json { ignoreUnknownKeys = true }

    fun restoreRoot(): Path = "${appSupportDir()}/restore".toPath()

    fun backupsDir(): Path = documentsDir() / "Backups"

    /**
     * Checks [archive] and extracts it into `<root>/staging/` (emptied first, with any `pending.json`): zip, size,
     * database integrity, version and identity hash, a dry-run migration of the staged copy, and the settings.
     * A refusal throws [RestoreException] and leaves no staging folder. Nothing outside [root] is written.
     */
    suspend fun stage(
        archive: Path,
        root: Path = restoreRoot(),
        fs: FileSystem = FileSystem.SYSTEM,
        freeBytes: (Path) -> Long? = ::freeBytes,
    ): StagedRestore {
        val staging = root / STAGING
        discard(root, fs)
        try {
            val staged = stageInto(archive, staging, fs, freeBytes)
            Logger.i(
                TAG,
                "restore: staged version ${staged.fromVersion} -> $currentVersion, ${staged.playlists} playlists, ${staged.songs} songs" +
                    "${if (staged.signedIn) ", signed in" else ""}${if (staged.skippedDownloads) ", downloads skipped" else ""}" +
                    "${if (staged.hasSettings) "" else ", no settings"}${staged.droppedSettings.joinToString("") { ", dropped $it" }}",
            )
            return staged
        } catch (e: Throwable) {
            fs.deleteRecursively(staging, mustExist = false)
            if (e is RestoreException) Logger.w(TAG, "restore: refused, ${e.message}")
            throw e
        }
    }

    /** Removes the staging folder and `pending.json` (a cancel, or a new restore replacing one not yet applied). */
    fun discard(
        root: Path = restoreRoot(),
        fs: FileSystem = FileSystem.SYSTEM,
    ) {
        fs.delete(root / PENDING, mustExist = false)
        fs.deleteRecursively(root / STAGING, mustExist = false)
    }

    /** At launch: a staging folder with neither `pending.json` nor `applied.json` is left from a run killed mid-stage. */
    fun cleanStale(
        root: Path = restoreRoot(),
        fs: FileSystem = FileSystem.SYSTEM,
    ) {
        if (!fs.exists(root / STAGING) || fs.exists(root / PENDING) || fs.exists(root / APPLIED)) return
        fs.deleteRecursively(root / STAGING, mustExist = false)
        Logger.i(TAG, "restore: removed a staging folder left from an earlier run")
    }

    private suspend fun stageInto(
        archive: Path,
        staging: Path,
        fs: FileSystem,
        freeBytes: (Path) -> Long?,
    ): StagedRestore {
        val header =
            try {
                fs.read(archive) { readByteArray(minOf(4L, fs.metadata(archive).size ?: 0L)) }
            } catch (e: IOException) {
                throw RestoreException(RestoreFailure.UNREADABLE, e.message ?: "read failed", e)
            }
        val looksLikeZip = header.size == 4 && header[0] == 'P'.code.toByte() && header[1] == 'K'.code.toByte() && header[2] == 3.toByte() && header[3] == 4.toByte()
        val zip =
            try {
                fs.openZip(archive)
            } catch (e: IOException) {
                // A zip's start without its end record: cut short. Anything else isn't a zip at all.
                throw RestoreException(if (looksLikeZip) RestoreFailure.DAMAGED else RestoreFailure.NOT_BACKUP, "zip: ${e.message}", e)
            }
        val entries =
            try {
                zip.listRecursively("/".toPath()).map { it.toString().removePrefix("/") }.toList()
            } catch (e: IOException) {
                throw RestoreException(RestoreFailure.DAMAGED, "zip: ${e.message}", e)
            }
        val databaseEntry = "/${IosBackup.DATABASE_ENTRY}".toPath()
        val settingsEntry = "/${IosBackup.SETTINGS_ENTRY}".toPath()
        val databaseMeta =
            zip.metadataOrNull(databaseEntry)?.takeIf { it.isRegularFile }
                ?: throw RestoreException(RestoreFailure.NOT_BACKUP, "no ${IosBackup.DATABASE_ENTRY} entry")
        val settingsMeta = zip.metadataOrNull(settingsEntry)?.takeIf { it.isRegularFile }
        val skippedDownloads = entries.any { it.startsWith(DOWNLOADS_PREFIX) || it == MEDIA3_DATABASE }

        // Size: the staged database, its WAL during the dry run, the settings, and a margin. A declared size that
        // doesn't fit is refused here, and extraction stops at the declared size, so a zip bomb goes nowhere.
        val databaseSize = databaseMeta.size ?: throw RestoreException(RestoreFailure.DAMAGED, "database entry has no size")
        val settingsSize = settingsMeta?.size ?: 0L
        val needed = 2 * databaseSize + settingsSize + MARGIN
        fs.createDirectories(staging)
        val free = freeBytes(staging)
        if (free != null && free < needed) throw RestoreException(RestoreFailure.NO_SPACE, megabytes(needed))

        val stagedDatabase = staging / IosBackup.DATABASE_ENTRY
        val stagedSettings = staging / IosBackup.SETTINGS_ENTRY
        extract(zip, databaseEntry, stagedDatabase, databaseSize, fs)
        if (settingsMeta != null) extract(zip, settingsEntry, stagedSettings, settingsSize, fs)

        val fromVersion = checkDatabase(stagedDatabase, fs)
        dryRun(stagedDatabase, fromVersion, fs)
        val counts = withConnection(stagedDatabase, SQLITE_OPEN_READONLY) { connection -> countsOf(connection) }
        val settings = if (settingsMeta != null) checkSettings(stagedSettings) else SettingsCheck(signedIn = false, dropped = emptyList())

        return StagedRestore(
            staging = staging,
            fromVersion = fromVersion,
            backupTimeMillis = databaseMeta.lastModifiedAtMillis,
            playlists = counts.playlists,
            songs = counts.songs,
            signedIn = settings.signedIn || counts.accounts > 0,
            skippedDownloads = skippedDownloads,
            hasSettings = settingsMeta != null,
            droppedSettings = settings.dropped,
        )
    }

    /** Copies one entry out, stopping with DAMAGED if it inflates past its declared size or can't be read. */
    private fun extract(
        zip: FileSystem,
        entry: Path,
        target: Path,
        declared: Long,
        fs: FileSystem,
    ) {
        try {
            zip.source(entry).buffer().use { source ->
                fs.sink(target).buffer().use { sink ->
                    val buffer = Buffer()
                    var total = 0L
                    while (true) {
                        val read = source.read(buffer, 64 * 1024L)
                        if (read == -1L) break
                        total += read
                        if (total > declared) throw RestoreException(RestoreFailure.DAMAGED, "${entry.name} is larger than its zip entry says")
                        sink.write(buffer, read)
                    }
                    if (total != declared) throw RestoreException(RestoreFailure.DAMAGED, "${entry.name}: $total of $declared bytes")
                }
            }
        } catch (e: RestoreException) {
            throw e
        } catch (e: IOException) {
            throw RestoreException(RestoreFailure.DAMAGED, "${entry.name}: ${e.message}", e)
        }
    }

    /**
     * Plain SQLite checks, before Room sees the file: integrity, Room's master table, the version and its identity
     * hash. Returns the backup's database version.
     */
    internal fun checkDatabase(
        path: Path,
        fs: FileSystem = FileSystem.SYSTEM,
    ): Int {
        val head = fs.read(path) { readByteArray(minOf(16L, fs.metadata(path).size ?: 0L)) }
        if (head.decodeToString() != SQLITE_HEADER) throw RestoreException(RestoreFailure.NOT_BACKUP, "not an SQLite database")
        return try {
            withConnection(path, SQLITE_OPEN_READONLY) { connection ->
                val integrity = connection.prepare("PRAGMA integrity_check").use { st -> if (st.step()) st.getText(0) else "no result" }
                if (integrity != "ok") throw RestoreException(RestoreFailure.DAMAGED, "integrity_check: ${integrity.lineSequence().first().take(200)}")
                val hasMaster =
                    connection.prepare("SELECT count(*) FROM sqlite_master WHERE type = 'table' AND name = 'room_master_table'").use { st ->
                        st.step() && st.getLong(0) > 0
                    }
                if (!hasMaster) throw RestoreException(RestoreFailure.NOT_BACKUP, "no room_master_table")
                val version = connection.prepare("PRAGMA user_version").use { st -> if (st.step()) st.getLong(0) else 0L }
                if (version <= 0) throw RestoreException(RestoreFailure.NOT_BACKUP, "user_version $version")
                if (version > currentVersion) throw RestoreException(RestoreFailure.NEWER_VERSION, version.toString())
                val hash =
                    connection.prepare("SELECT identity_hash FROM room_master_table WHERE id = $ROOM_MASTER_ID").use { st ->
                        if (st.step() && !st.isNull(0)) st.getText(0) else null
                    }
                val expected = ROOM_IDENTITY_HASHES[version.toInt()]
                if (expected == null || hash != expected) {
                    throw RestoreException(RestoreFailure.NOT_BACKUP, "identity hash $hash for version $version, expected $expected")
                }
                version.toInt()
            }
        } catch (e: RestoreException) {
            throw e
        } catch (e: SQLiteException) {
            throw RestoreException(RestoreFailure.DAMAGED, "sqlite: ${e.message}", e)
        }
    }

    /**
     * Opens the staged copy with the app's own builder (migrations, open callback, BundledSQLiteDriver), runs one
     * query and closes it: an older backup is migrated here, in staging. Then the WAL is folded back so the staged
     * database is a single file. The open callback only adds a trigger inside the file; next to it Room writes only the
     * WAL pair and an empty `<name>.lck`, removed here (8.5a, `IosRestoreTest` checks the folder).
     */
    private suspend fun dryRun(
        path: Path,
        fromVersion: Int,
        fs: FileSystem,
    ) {
        val database =
            Room
                .databaseBuilder<MusicDatabase>(name = path.toString())
                .addTypeConverter(Converters())
                .withMigrationsAndCallbacks()
                .setDriver(BundledSQLiteDriver())
                .setQueryCoroutineContext(Dispatchers.IO)
                .build()
        try {
            database.useReaderConnection { connection ->
                connection.usePrepared("SELECT count(*) FROM song") { it.step() }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val failure = if (fromVersion < currentVersion) RestoreFailure.CANT_UPGRADE else RestoreFailure.DAMAGED
            throw RestoreException(failure, "open from version $fromVersion: ${e.message}", e)
        } finally {
            database.close()
        }
        try {
            withConnection(path, SQLITE_OPEN_READWRITE) { connection ->
                connection.prepare("PRAGMA journal_mode = DELETE").use { it.step() }
                val version = connection.prepare("PRAGMA user_version").use { st -> if (st.step()) st.getLong(0) else 0L }
                if (version != currentVersion.toLong()) {
                    throw RestoreException(RestoreFailure.CANT_UPGRADE, "version $version after the dry run")
                }
            }
        } catch (e: SQLiteException) {
            throw RestoreException(RestoreFailure.DAMAGED, "after the dry run: ${e.message}", e)
        }
        // Room's own leftovers: the WAL pair (folded back above) and `<name>.lck`, the empty lock file Room on
        // Native creates next to every database it opens.
        for (suffix in listOf("-wal", "-shm", ".lck")) fs.delete("$path$suffix".toPath(), mustExist = false)
    }

    private class Counts(
        val playlists: Long,
        val songs: Long,
        val accounts: Long,
    )

    private fun countsOf(connection: SQLiteConnection): Counts {
        fun count(table: String) = connection.prepare("SELECT count(*) FROM $table").use { st -> if (st.step()) st.getLong(0) else 0L }
        return Counts(playlists = count("local_playlist"), songs = count("song"), accounts = count("GoogleAccountEntity"))
    }

    private class SettingsCheck(
        val signedIn: Boolean,
        val dropped: List<String>,
    )

    /**
     * Reads the staged settings with a DataStore of their own (another file, so no clash with the live one), then
     * stops it. Values that misbehave on iOS are taken out of the staged copy:
     * - `equalizer_type` = SYSTEM (Android's system equalizer): iOS hides the type row, and the shared handler turns
     *   the built-in curve off while the type is SYSTEM, so the EQ row would show but do nothing. Removed, so the
     *   default (built-in) applies.
     * Kept: the download folder (`pickAudioFilesNative` is a no-op on iOS), font ids (`fileFontFamily` is null on
     * iOS, so the default font shows).
     */
    private suspend fun checkSettings(path: Path): SettingsCheck {
        val job = SupervisorJob()
        try {
            val store = PreferenceDataStoreFactory.createWithPath(scope = CoroutineScope(Dispatchers.IO + job), produceFile = { path })
            val preferences = store.data.first()
            val dropped = mutableListOf<String>()
            if (preferences[DataStoreManagerImpl.EQUALIZER_TYPE] == DataStoreManager.EQUALIZER_TYPE_SYSTEM) {
                store.edit { it.remove(DataStoreManagerImpl.EQUALIZER_TYPE) }
                dropped += DataStoreManagerImpl.EQUALIZER_TYPE.name
            }
            return SettingsCheck(signedIn = !preferences[DataStoreManagerImpl.COOKIE].isNullOrEmpty(), dropped = dropped)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw RestoreException(RestoreFailure.DAMAGED, "settings: ${e.message ?: e::class.simpleName}", e)
        } finally {
            // Waits for DataStore to let go of the file, so a second restore in this run can open it again.
            job.cancelAndJoin()
        }
    }

    /**
     * The copy of the current data made before a restore: the §4 backup into `Documents/Backups/Before restore
     * <time>.backup`, keeping the newest [PRE_RESTORE_KEEP]. Returns its path. Failures are [RestoreException]
     * (NO_SPACE, or PRE_RESTORE_COPY with the backup's reason).
     */
    suspend fun savePreRestoreCopy(
        database: MusicDatabase,
        backups: Path = backupsDir(),
        nowMillis: Long = Clock.System.now().toEpochMilliseconds(),
        fs: FileSystem = FileSystem.SYSTEM,
    ): Path {
        val name = "$PRE_RESTORE_PREFIX${timestamp(nowMillis)}.backup"
        val work = IosBackup.workRoot() / NSUUID().UUIDString
        try {
            val archive = work / name
            try {
                IosBackup.writeArchive(archive, work, IosBackup.settingsPath(), getDatabasePath().toPath(), fs) {
                    IosBackup.snapshotDatabase(database, it)
                }
                fs.createDirectories(backups)
                val target = backups / name
                fs.delete(target, mustExist = false)
                fs.atomicMove(archive, target)
            } catch (e: BackupException) {
                if (e.failure == BackupFailure.NO_SPACE) throw RestoreException(RestoreFailure.NO_SPACE, e.detail, e)
                throw RestoreException(RestoreFailure.PRE_RESTORE_COPY, e.detail, e)
            } catch (e: IOException) {
                throw RestoreException(RestoreFailure.PRE_RESTORE_COPY, e.message ?: "move failed", e)
            }
            val removed = prunePreRestoreCopies(backups, fs = fs)
            Logger.i(TAG, "restore: pre-restore copy Backups/$name${if (removed.isEmpty()) "" else ", removed ${removed.size} older"}")
            return backups / name
        } finally {
            fs.deleteRecursively(work, mustExist = false)
        }
    }

    /** Deletes all but the newest [keep] pre-restore copies in [backups] (by name: the time sorts). Returns those deleted. */
    fun prunePreRestoreCopies(
        backups: Path,
        keep: Int = PRE_RESTORE_KEEP,
        fs: FileSystem = FileSystem.SYSTEM,
    ): List<Path> {
        val copies =
            fs.listOrNull(backups).orEmpty()
                .filter { it.name.startsWith(PRE_RESTORE_PREFIX) && it.name.endsWith(".backup") }
                .sortedByDescending { it.name }
        return copies.drop(keep).onEach { fs.delete(it, mustExist = false) }
    }

    /** Writes `pending.json` (through a temp file and a rename, so it is whole or absent). */
    fun writePending(
        staged: StagedRestore,
        preRestoreCopy: Path,
        root: Path = restoreRoot(),
        documents: Path = documentsDir(),
        nowMillis: Long = Clock.System.now().toEpochMilliseconds(),
        fs: FileSystem = FileSystem.SYSTEM,
    ) {
        val pending =
            PendingRestore(
                staging = staged.staging.relativeTo(root).toString(),
                hasSettings = staged.hasSettings,
                preRestoreBackup = preRestoreCopy.relativeTo(documents).toString(),
                createdAtMillis = nowMillis,
            )
        val temp = root / "$PENDING.tmp"
        fs.write(temp) { writeUtf8(json.encodeToString(PendingRestore.serializer(), pending)) }
        fs.atomicMove(temp, root / PENDING)
        Logger.i(TAG, "restore: pending written (staging ${pending.staging}, copy ${pending.preRestoreBackup})")
    }

    fun readPending(
        root: Path = restoreRoot(),
        fs: FileSystem = FileSystem.SYSTEM,
    ): PendingRestore? =
        fs.metadataOrNull(root / PENDING)?.let {
            json.decodeFromString(PendingRestore.serializer(), fs.read(root / PENDING) { readUtf8() })
        }

    /** `yyyy-MM-dd HH.mm.ss` in local time: sorts by name, and has no colon (Files doesn't take one). */
    internal fun timestamp(millis: Long): String {
        val t = kotlin.time.Instant.fromEpochMilliseconds(millis).toLocalDateTime(TimeZone.currentSystemDefault())
        fun two(n: Int) = n.toString().padStart(2, '0')
        return "${t.year}-${two(t.month.ordinal + 1)}-${two(t.day)} ${two(t.hour)}.${two(t.minute)}.${two(t.second)}"
    }

    private fun <T> withConnection(
        path: Path,
        flags: Int,
        block: (SQLiteConnection) -> T,
    ): T {
        val connection = BundledSQLiteDriver().open(path.toString(), flags)
        try {
            return block(connection)
        } finally {
            connection.close()
        }
    }

    private fun megabytes(bytes: Long) = "${(bytes + 1024 * 1024 - 1) / (1024 * 1024)} MB"
}

internal fun documentsDir(): Path =
    (
        NSFileManager.defaultManager
            .URLForDirectory(NSDocumentDirectory, NSUserDomainMask, null, true, null)
            ?.path ?: throw IOException("no Documents directory")
    ).toPath()
