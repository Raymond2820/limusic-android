package com.simohypers.limusic.data.backup

import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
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

/** 8.5b: the launch-time swap, its rollback and the confirmation, on plain files (no Room: only renames are tested). */
class RestoreAtLaunchTest {
    private val fs = FileSystem.SYSTEM
    private val dir: Path = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "restorelaunch-${NSUUID().UUIDString}"
    private val root = dir / "restore"
    private val database = dir / "live" / IosBackup.DATABASE_ENTRY
    private val wal = "$database-wal".toPath()
    private val shm = "$database-shm".toPath()
    private val settings = dir / "live" / "datastore" / IosBackup.SETTINGS_ENTRY
    private val staging = root / IosRestore.STAGING

    @AfterTest
    fun cleanUp() = fs.deleteRecursively(dir, mustExist = false)

    private fun put(
        path: Path,
        text: String,
    ) {
        fs.createDirectories(path.parent!!)
        fs.write(path) { writeUtf8(text) }
    }

    private fun text(path: Path): String? = if (fs.exists(path)) fs.read(path) { readUtf8() } else null

    private fun live(withDatabase: Boolean = true) {
        if (withDatabase) {
            put(database, "old db")
            put(wal, "old wal")
            put(shm, "old shm")
        }
        put(settings, "old settings")
    }

    private fun pending(withSettings: Boolean = true) {
        put(staging / IosBackup.DATABASE_ENTRY, "new db")
        if (withSettings) put(staging / IosBackup.SETTINGS_ENTRY, "new settings")
        put(
            root / IosRestore.PENDING,
            """{"staging":"${IosRestore.STAGING}","hasSettings":$withSettings,"preRestoreBackup":"Backups/Before restore x.backup","createdAtMillis":1}""",
        )
    }

    private fun run(fileSystem: FileSystem = fs, afterSwap: () -> Unit = {}) =
        RestoreAtLaunch.run(root = root, database = database, settings = settings, fs = fileSystem, nowMillis = 2, afterSwap = afterSwap)

    private fun assertOriginals() {
        assertEquals("old db", text(database))
        assertEquals("old wal", text(wal))
        assertEquals("old shm", text(shm))
        assertEquals("old settings", text(settings))
    }

    /** Only an empty restore folder (or none) is left. */
    private fun assertRestoreFolderClean() = assertEquals(emptyList(), fs.listOrNull(root).orEmpty().map { it.name })

    @Test
    fun nothingPendingTouchesNothing() {
        live()
        assertEquals(LaunchRestore.NONE, run())
        assertOriginals()
        assertFalse(fs.exists(root))
    }

    @Test
    fun swapThenConfirmMakesItFinal() =
        runBlocking {
            live()
            pending()
            assertEquals(LaunchRestore.APPLIED, run())
            assertEquals("new db", text(database))
            assertNull(text(wal))
            assertNull(text(shm))
            assertEquals("new settings", text(settings))
            val rollback = root / RestoreAtLaunch.ROLLBACK
            assertEquals("old db", text(rollback / database.name))
            assertEquals("old wal", text(rollback / wal.name))
            assertEquals("old settings", text(rollback / settings.name))
            assertTrue(fs.exists(root / IosRestore.APPLIED))
            assertFalse(fs.exists(root / IosRestore.PENDING))
            assertFalse(fs.exists(staging))
            assertEquals(true, RestoreAtLaunch.readApplied(root)?.hadDatabase)

            assertTrue(RestoreAtLaunch.confirm(root = root, fs = fs) { })
            assertRestoreFolderClean()
            assertEquals("new db", text(database))
            // A later launch has nothing to do.
            assertEquals(LaunchRestore.NONE, run())
            assertEquals("new db", text(database))
        }

    @Test
    fun aBackupWithoutSettingsKeepsTheLiveOnes() =
        runBlocking {
            live()
            pending(withSettings = false)
            assertEquals(LaunchRestore.APPLIED, run())
            assertEquals("new db", text(database))
            assertEquals("old settings", text(settings))
            assertTrue(RestoreAtLaunch.confirm(root = root, fs = fs) { })
            assertEquals("old settings", text(settings))
        }

    @Test
    fun aLaunchThatDiedAfterTheSwapIsRolledBack() {
        live()
        pending()
        // The restored app ran (it made a WAL and changed its settings), then died before the confirmation.
        assertEquals(
            LaunchRestore.APPLIED,
            run {
                put(wal, "restored wal")
                put(settings, "restored settings changed")
            },
        )
        assertEquals(LaunchRestore.UNDONE, run())
        assertOriginals()
        assertRestoreFolderClean()
    }

    @Test
    fun aFailedConfirmationRollsBackAtTheNextLaunch() =
        runBlocking {
            live()
            pending()
            assertEquals(LaunchRestore.APPLIED, run())
            assertFalse(RestoreAtLaunch.confirm(root = root, fs = fs) { throw IllegalStateException("no such table") })
            assertTrue(fs.exists(root / IosRestore.APPLIED))
            assertEquals(LaunchRestore.UNDONE, run())
            assertOriginals()
            assertRestoreFolderClean()
        }

    @Test
    fun aFailingRenameMovesTheLiveFilesBack() {
        live()
        pending()
        var failed = false
        val failing =
            object : ForwardingFileSystem(fs) {
                override fun atomicMove(
                    source: Path,
                    target: Path,
                ) {
                    if (target == settings && source.parent == staging && !failed) {
                        failed = true
                        throw IOException("test: rename refused")
                    }
                    super.atomicMove(source, target)
                }
            }
        assertEquals(LaunchRestore.UNDONE, run(failing))
        assertTrue(failed)
        assertOriginals()
        assertRestoreFolderClean()
    }

    @Test
    fun aLaunchKilledMidSwapIsRolledBack() {
        live()
        pending()
        // Killed after the sidecars moved, before the database did.
        val dying =
            object : ForwardingFileSystem(fs) {
                override fun atomicMove(
                    source: Path,
                    target: Path,
                ) {
                    if (source == database) throw IllegalStateException("killed")
                    super.atomicMove(source, target)
                }
            }
        assertFailsWith<IllegalStateException> { run(dying) }
        assertEquals("old db", text(database))
        assertNull(text(wal))
        assertEquals(LaunchRestore.UNDONE, run())
        assertOriginals()
        assertRestoreFolderClean()
    }

    @Test
    fun noLiveDatabaseBeforeMeansNoneAfterARollback() {
        live(withDatabase = false)
        pending()
        assertEquals(LaunchRestore.APPLIED, run { put(wal, "restored wal") })
        assertEquals(false, RestoreAtLaunch.readApplied(root)?.hadDatabase)
        assertEquals(LaunchRestore.UNDONE, run())
        assertFalse(fs.exists(database))
        assertFalse(fs.exists(wal))
        assertEquals("old settings", text(settings))
    }

    @Test
    fun aPendingRestoreWithoutItsDatabaseIsDropped() {
        live()
        pending()
        fs.delete(staging / IosBackup.DATABASE_ENTRY)
        assertEquals(LaunchRestore.NONE, run())
        assertOriginals()
        assertRestoreFolderClean()
    }

    @Test
    fun anUnreadablePendingFileIsDropped() {
        live()
        pending()
        put(root / IosRestore.PENDING, "{not json")
        assertEquals(LaunchRestore.NONE, run())
        assertOriginals()
        assertRestoreFolderClean()
    }
}
