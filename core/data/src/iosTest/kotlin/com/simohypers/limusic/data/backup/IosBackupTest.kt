package com.simohypers.limusic.data.backup

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.openZip
import platform.Foundation.NSURL
import platform.Foundation.NSUUID
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IosBackupTest {
    private val fs = FileSystem.SYSTEM
    private val dir: Path = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "iosbackup-${NSUUID().UUIDString}"
    private val settings = dir / "datastore" / IosBackup.SETTINGS_ENTRY
    private val database = dir / "live.db"
    private val work = dir / "work"
    private val archive = work / "Limusic_20261223120000.backup"
    private val settingsBytes = ByteArray(3_000) { (it * 7).toByte() }

    @AfterTest
    fun cleanUp() = fs.deleteRecursively(dir, mustExist = false)

    /** A live-like database: WAL, user_version 34, rows still in the -wal when the snapshot is taken. */
    private fun liveDatabase(): SQLiteConnection {
        fs.createDirectories(dir / "datastore")
        fs.write(settings) { write(settingsBytes) }
        val connection = BundledSQLiteDriver().open(database.toString())
        connection.prepare("PRAGMA journal_mode = WAL").use { it.step() }
        connection.execSQL("PRAGMA wal_autocheckpoint = 0")
        connection.execSQL("PRAGMA user_version = 34")
        connection.execSQL("CREATE TABLE song (videoId TEXT PRIMARY KEY, title TEXT)")
        connection.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
        connection.execSQL("INSERT INTO room_master_table VALUES (42, 'hash')")
        repeat(500) { connection.execSQL("INSERT INTO song VALUES ('id$it', 'Song ''$it''')") }
        return connection
    }

    private suspend fun write(
        connection: SQLiteConnection,
        freeBytes: (Path) -> Long? = { Long.MAX_VALUE },
    ) = IosBackup.writeArchive(archive, work, settings, database, fs, freeBytes) { target ->
        connection.execSQL("VACUUM INTO '$target'")
    }

    @Test
    fun archiveHasAndroidsEntriesAndAConsistentSnapshot() =
        runBlocking {
            val connection = liveDatabase()
            try {
                val result = write(connection)
                assertEquals(34, result.userVersion)
                assertEquals(fs.metadata(archive).size, result.bytes)
                assertEquals(listOf(IosBackup.SETTINGS_ENTRY, IosBackup.DATABASE_ENTRY), IosBackup.entryNamesOf(archive))
                assertFalse(fs.exists(work / "snapshot.db"), "snapshot removed")

                val zip = fs.openZip(archive)
                assertContentEquals(settingsBytes, zip.read("/${IosBackup.SETTINGS_ENTRY}".toPath()) { readByteArray() })
                val extracted = dir / "extracted.db"
                fs.write(extracted) { write(zip.read("/${IosBackup.DATABASE_ENTRY}".toPath()) { readByteArray() }) }
                assertEquals(34, IosBackup.readUserVersion(extracted))
                assertEquals(mapOf("song" to 500L), IosBackup.tableCounts(extracted))
            } finally {
                connection.close()
            }
        }

    @Test
    fun tooLittleSpaceFailsBeforeWriting() =
        runBlocking {
            val connection = liveDatabase()
            try {
                val e = assertFailsWith<BackupException> { write(connection) { 1024L } }
                assertEquals(BackupFailure.NO_SPACE, e.failure)
                assertTrue(e.detail.endsWith("MB"), e.detail)
                assertFalse(fs.exists(archive))
                assertFalse(fs.exists(work / "snapshot.db"))
            } finally {
                connection.close()
            }
        }

    @Test
    fun missingSettingsAndBadSnapshotEachHaveTheirReason() =
        runBlocking {
            val connection = liveDatabase()
            try {
                fs.delete(settings)
                assertEquals(BackupFailure.READ_DATA, assertFailsWith<BackupException> { write(connection) }.failure)
                fs.write(settings) { write(settingsBytes) }
                val failed =
                    assertFailsWith<BackupException> {
                        IosBackup.writeArchive(archive, work, settings, database, fs, { null }) { error("disk I/O error") }
                    }
                assertEquals(BackupFailure.READ_DATA, failed.failure)
                assertTrue(failed.detail.contains("disk I/O error"), failed.detail)
                // A snapshot that isn't a database (or has no version) is refused before any zip is written.
                val noVersion =
                    assertFailsWith<BackupException> {
                        IosBackup.writeArchive(archive, work, settings, database, fs, { null }) { fs.write(it) { writeUtf8("") } }
                    }
                assertEquals(BackupFailure.READ_DATA, noVersion.failure)
                assertFalse(fs.exists(archive))
            } finally {
                connection.close()
            }
        }

    @Test
    fun copiesIntoAFolderAndReportsAMissingOne() =
        runBlocking {
            val connection = liveDatabase()
            try {
                write(connection)
                val folder = dir / "picked folder"
                fs.createDirectories(folder)
                val folderUrl = NSURL.fileURLWithPath(folder.toString(), isDirectory = true)
                IosBackup.copyIntoFolder(folderUrl, archive, archive.name)
                assertContentEquals(fs.read(archive) { readByteArray() }, fs.read(folder / archive.name) { readByteArray() })
                // Again under the same name: replaced, not an error.
                IosBackup.copyIntoFolder(folderUrl, archive, archive.name)
                assertEquals(listOf(archive.name), fs.list(folder).map { it.name })

                val gone = NSURL.fileURLWithPath((dir / "no such folder").toString(), isDirectory = true)
                val e = assertFailsWith<BackupException> { IosBackup.copyIntoFolder(gone, archive, archive.name) }
                assertTrue(e.failure == BackupFailure.NO_ACCESS || e.failure == BackupFailure.WRITE, e.failure.name)
            } finally {
                connection.close()
            }
        }
}
