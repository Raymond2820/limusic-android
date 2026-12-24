@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package com.simohypers.limusic.data.backup

import androidx.room.execSQL
import androidx.room.useReaderConnection
import androidx.room.useWriterConnection
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import com.simohypers.limusic.common.DB_NAME
import com.simohypers.limusic.common.SETTINGS_FILENAME
import com.simohypers.limusic.data.appSupportDir
import com.simohypers.limusic.data.db.MusicDatabase
import com.simohypers.limusic.data.db.getDatabasePath
import com.simohypers.limusic.data.spotify.cachesDir
import com.simohypers.limusic.data.spotify.entryNames
import com.simohypers.limusic.logger.Logger
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import platform.Foundation.NSCocoaErrorDomain
import platform.Foundation.NSError
import platform.Foundation.NSFileCoordinator
import platform.Foundation.NSFileCoordinatorWritingForReplacing
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileNoSuchFileError
import platform.Foundation.NSFileReadNoPermissionError
import platform.Foundation.NSFileSystemFreeSize
import platform.Foundation.NSFileWriteNoPermissionError
import platform.Foundation.NSFileWriteOutOfSpaceError
import platform.Foundation.NSFileWriteVolumeReadOnlyError
import platform.Foundation.NSNumber
import platform.Foundation.NSUnderlyingErrorKey
import platform.Foundation.NSURL
import platform.Foundation.NSUUID

/** Why a backup failed; each has its own message for the user (composeApp iosMain `backupNative`). */
enum class BackupFailure {
    /** The folder was picked in an earlier run: its access is gone. */
    NO_FOLDER,

    /** iOS or the file provider refused the write. */
    NO_ACCESS,

    /** Not enough free space, here or where the file goes. [BackupException.detail] is the size needed. */
    NO_SPACE,

    /** The library or the settings couldn't be read or snapshotted. */
    READ_DATA,

    /** Writing the file failed for another reason. */
    WRITE,
}

class BackupException(
    val failure: BackupFailure,
    val detail: String,
    cause: Throwable? = null,
) : IOException("backup ${failure.name.lowercase()}: $detail", cause)

class BackupResult(
    val fileName: String,
    val bytes: Long,
    val userVersion: Long,
)

/**
 * The iOS backup (design `docs/import-backup.md` §4): the same file as Android's, without downloads.
 *
 * Entries, in Android's order: `settings.preferences_pb` (DataStore's file as is: it writes by atomic rename) and
 * `Music Database` (a `VACUUM INTO` snapshot taken on Room's writer connection, so it is consistent and one file).
 * The zip is built in `Caches/backup/<uuid>/`, then copied into the picked folder through `NSFileCoordinator`.
 */
object IosBackup {
    const val SETTINGS_ENTRY = "$SETTINGS_FILENAME.preferences_pb"
    const val DATABASE_ENTRY = DB_NAME
    private const val TAG = "IosBackup"
    private const val MARGIN = 5L * 1024 * 1024

    fun settingsPath(): Path = "${appSupportDir()}/datastore/$SETTINGS_ENTRY".toPath()

    /** Where backups are built (`Caches/backup/<uuid>/`), empty between backups. */
    fun workRoot(): Path = cachesDir() / "backup"

    /** Writes a backup of [database] and the settings into [folder] (a picked, security-scoped folder) as [fileName]. */
    suspend fun backUp(
        database: MusicDatabase,
        folder: NSURL,
        fileName: String,
    ): BackupResult {
        val fs = FileSystem.SYSTEM
        val work = workRoot() / NSUUID().UUIDString
        try {
            val archive = work / fileName
            val result =
                writeArchive(
                    archive = archive,
                    work = work,
                    settings = settingsPath(),
                    databaseFile = getDatabasePath().toPath(),
                ) { snapshotDatabase(database, it) }
            copyIntoFolder(folder, archive, fileName)
            Logger.i(TAG, "backup: ${result.fileName}, ${result.bytes / 1024} KB, user_version ${result.userVersion}")
            return result
        } finally {
            fs.deleteRecursively(work, mustExist = false)
        }
    }

    /** Leftovers of a backup that was cut short (the app killed mid-way). Called at launch. */
    fun cleanStale() = FileSystem.SYSTEM.deleteRecursively(workRoot(), mustExist = false)

    /**
     * Builds the zip at [archive] from [settings] and a snapshot that [snapshot] writes into the path it is given.
     * [databaseFile] (and its `-wal`) is only measured for the free-space check, which [freeBytes] answers.
     */
    suspend fun writeArchive(
        archive: Path,
        work: Path,
        settings: Path,
        databaseFile: Path,
        fs: FileSystem = FileSystem.SYSTEM,
        freeBytes: (Path) -> Long? = ::freeBytes,
        snapshot: suspend (Path) -> Unit,
    ): BackupResult {
        fs.createDirectories(work)
        val settingsSize =
            fs.metadataOrNull(settings)?.size
                ?: throw BackupException(BackupFailure.READ_DATA, "settings file missing ($SETTINGS_ENTRY)")
        val databaseSize = (fs.metadataOrNull(databaseFile)?.size ?: 0L) + (fs.metadataOrNull("$databaseFile-wal".toPath())?.size ?: 0L)
        // The snapshot, an entry's deflated temp file and the archive can all be on disk at once.
        val needed = 3 * databaseSize + 2 * settingsSize + MARGIN
        val free = freeBytes(work)
        if (free != null && free < needed) throw BackupException(BackupFailure.NO_SPACE, megabytes(needed))

        val snapshotPath = work / "snapshot.db"
        try {
            snapshot(snapshotPath)
        } catch (e: BackupException) {
            throw e
        } catch (e: Exception) {
            throw BackupException(BackupFailure.READ_DATA, "snapshot: ${e.message}", e)
        }
        val userVersion =
            try {
                readUserVersion(snapshotPath)
            } catch (e: Exception) {
                throw BackupException(BackupFailure.READ_DATA, "snapshot unreadable: ${e.message}", e)
            }
        if (userVersion <= 0) throw BackupException(BackupFailure.READ_DATA, "snapshot has no database version")

        try {
            ZipWriter.write(archive, work / "zip", fs) {
                addFile(SETTINGS_ENTRY, settings)
                addFile(DATABASE_ENTRY, snapshotPath)
            }
        } catch (e: IOException) {
            throw BackupException(BackupFailure.WRITE, "zip: ${e.message}", e)
        } finally {
            fs.delete(snapshotPath, mustExist = false)
        }
        return BackupResult(archive.name, fs.metadata(archive).size ?: 0L, userVersion)
    }

    /** `VACUUM INTO` on Room's writer connection, outside a transaction (SQLite refuses it inside one). */
    suspend fun snapshotDatabase(
        database: MusicDatabase,
        target: Path,
    ) {
        FileSystem.SYSTEM.delete(target, mustExist = false) // VACUUM INTO refuses an existing file
        database.useWriterConnection { it.execSQL("VACUUM INTO ${sqlString(target.toString())}") }
    }

    /** Copies [archive] into [folder] as [fileName], inside the folder's security scope and a coordinated write. */
    fun copyIntoFolder(
        folder: NSURL,
        archive: Path,
        fileName: String,
    ) {
        val scoped = folder.startAccessingSecurityScopedResource()
        try {
            val size = FileSystem.SYSTEM.metadata(archive).size ?: 0L
            folder.path?.let { freeBytes(it.toPath()) }?.let { free ->
                if (free < size + MARGIN / 5) throw BackupException(BackupFailure.NO_SPACE, megabytes(size + MARGIN / 5))
            }
            val target =
                folder.URLByAppendingPathComponent(fileName)
                    ?: throw BackupException(BackupFailure.WRITE, "bad file name $fileName")
            val source = NSURL.fileURLWithPath(archive.toString())
            var copyError: NSError? = null
            var ran = false
            val coordinationError =
                memScoped {
                    val err = alloc<ObjCObjectVar<NSError?>>()
                    err.value = null
                    NSFileCoordinator(filePresenter = null).coordinateWritingItemAtURL(
                        target,
                        options = NSFileCoordinatorWritingForReplacing,
                        error = err.ptr,
                    ) { url ->
                        ran = true
                        copyError = copyReplacing(source, url ?: target)
                    }
                    err.value
                }
            if (!ran && coordinationError != null) {
                // The coordinator refused before the write (seen in a process with no file coordination, such as the
                // simulator's test runner). A plain copy inside the scope is what a file provider gets anyway.
                Logger.w(TAG, "backup: coordination refused (${coordinationError.domain} ${coordinationError.code}), copying directly")
                copyError = copyReplacing(source, target)
            } else if (copyError == null) {
                copyError = coordinationError
            }
            copyError?.let { throw it.toBackupException(scoped, megabytes(size + MARGIN / 5)) }
            Logger.i(TAG, "backup: written into the folder${if (ran) " (coordinated)" else ""}${if (scoped) ", scoped" else ""}")
        } finally {
            if (scoped) folder.stopAccessingSecurityScopedResource()
        }
    }

    /** Copies [source] to [destination], replacing a file already there. Returns the error, or null. */
    private fun copyReplacing(
        source: NSURL,
        destination: NSURL,
    ): NSError? =
        memScoped {
            val fm = NSFileManager.defaultManager
            val err = alloc<ObjCObjectVar<NSError?>>()
            err.value = null
            destination.path?.takeIf { fm.fileExistsAtPath(it) }?.let { fm.removeItemAtURL(destination, error = null) }
            if (fm.copyItemAtURL(source, toURL = destination, error = err.ptr)) {
                null
            } else {
                err.value ?: NSError.errorWithDomain(NSCocoaErrorDomain, code = 0, userInfo = null)
            }
        }

    /** `PRAGMA user_version` of the database file at [path], opened read-only. */
    fun readUserVersion(path: Path): Long = withReadOnly(path) { it.longQuery("PRAGMA user_version") }

    /** Row counts of every table in the database file at [path] (Room's own and SQLite's left out). */
    fun tableCounts(path: Path): Map<String, Long> = withReadOnly(path) { tableCounts(it) }

    /** The same counts, read from the live database. */
    suspend fun tableCounts(database: MusicDatabase): Map<String, Long> =
        database.useReaderConnection { connection ->
            val tables =
                connection.usePrepared(TABLES) { st ->
                    buildList { while (st.step()) add(st.getText(0)) }
                }
            tables.associateWith { table ->
                connection.usePrepared("SELECT count(*) FROM ${sqlName(table)}") { st -> if (st.step()) st.getLong(0) else -1L }
            }
        }

    /** The entry names of a backup, in zip order. */
    fun entryNamesOf(archive: Path): List<String> = entryNames(FileSystem.SYSTEM.read(archive) { readByteArray() })

    private fun tableCounts(connection: SQLiteConnection): Map<String, Long> {
        val tables =
            connection.prepare(TABLES).use { st ->
                buildList { while (st.step()) add(st.getText(0)) }
            }
        return tables.associateWith { connection.longQuery("SELECT count(*) FROM ${sqlName(it)}") }
    }

    private const val TABLES =
        "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' " +
            "AND name NOT IN ('room_master_table', 'android_metadata') ORDER BY name"

    private fun <T> withReadOnly(
        path: Path,
        block: (SQLiteConnection) -> T,
    ): T {
        val connection = BundledSQLiteDriver().open(path.toString(), SQLITE_OPEN_READONLY)
        try {
            return block(connection)
        } finally {
            connection.close()
        }
    }

    private fun SQLiteConnection.longQuery(sql: String): Long = prepare(sql).use { if (it.step()) it.getLong(0) else -1L }

    private fun sqlString(value: String) = "'" + value.replace("'", "''") + "'"

    private fun sqlName(value: String) = "\"" + value.replace("\"", "\"\"") + "\""

    private fun megabytes(bytes: Long) = "${(bytes + 1024 * 1024 - 1) / (1024 * 1024)} MB"

    private fun NSError.toBackupException(
        scoped: Boolean,
        needed: String,
    ): BackupException {
        val underlying = (userInfo[NSUnderlyingErrorKey] as? NSError)?.let { ", underlying ${it.domain} ${it.code}: ${it.localizedDescription}" }.orEmpty()
        val text = "$localizedDescription ($domain $code$underlying${if (scoped) "" else ", no scope"})"
        val failure =
            when {
                domain != NSCocoaErrorDomain -> BackupFailure.WRITE
                code == NSFileWriteNoPermissionError || code == NSFileReadNoPermissionError ||
                    code == NSFileWriteVolumeReadOnlyError -> BackupFailure.NO_ACCESS
                code == NSFileWriteOutOfSpaceError -> BackupFailure.NO_SPACE
                code == NSFileNoSuchFileError && !scoped -> BackupFailure.NO_ACCESS
                else -> BackupFailure.WRITE
            }
        return BackupException(failure, if (failure == BackupFailure.NO_SPACE) needed else text)
    }
}

/** Free bytes on the volume holding [path], or null when iOS doesn't say. */
internal fun freeBytes(path: Path): Long? =
    (NSFileManager.defaultManager.attributesOfFileSystemForPath(path.toString(), error = null)?.get(NSFileSystemFreeSize) as? NSNumber)
        ?.longLongValue
