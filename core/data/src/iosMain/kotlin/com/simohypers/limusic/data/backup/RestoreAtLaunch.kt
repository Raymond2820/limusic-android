@file:OptIn(ExperimentalTime::class)

package com.simohypers.limusic.data.backup

import com.simohypers.limusic.data.db.getDatabasePath
import com.simohypers.limusic.logger.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/** What this launch did about a restore (design `docs/import-backup.md` §5 phase B). */
enum class LaunchRestore {
    /** Nothing was pending. */
    NONE,

    /** The staged files are in place; [RestoreAtLaunch.confirm] still has to see them open. */
    APPLIED,

    /** A restore was rolled back: the swap failed, or the launch after it died before the confirmation. */
    UNDONE,
}

/**
 * `restore/applied.json`, written before the first file moves and removed once the restored data has opened. A
 * launch that finds it rolls back. The `had…` values say what to do with a live slot whose original is not in
 * `rollback/`: with no original, whatever is there came from the backup.
 */
@Serializable
data class AppliedRestore(
    val hadDatabase: Boolean,
    val swapSettings: Boolean,
    val hadSettings: Boolean,
    /** The pre-restore backup, relative to Documents (kept either way). */
    val preRestoreBackup: String,
    val appliedAtMillis: Long,
)

/**
 * Restore on iOS, phase B: applies `restore/pending.json` at launch, before Koin opens the database or DataStore.
 * Every step is a rename inside the app container. The live files go to `restore/rollback/`, the staged ones into
 * place; [confirm] after Koin deletes the rollback. A launch that finds `applied.json` (the previous one died first)
 * moves the rollback files back.
 */
object RestoreAtLaunch {
    const val ROLLBACK = "rollback"
    private const val TAG = "IosRestore"
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Runs at launch. [database] and [settings] are the live paths; [afterSwap] runs once the files are in place
     * (the crash self-test aborts there). Never throws: a restore that can't be applied is logged and dropped.
     */
    fun run(
        root: Path = IosRestore.restoreRoot(),
        database: Path = getDatabasePath().toPath(),
        settings: Path = IosBackup.settingsPath(),
        fs: FileSystem = FileSystem.SYSTEM,
        nowMillis: Long = Clock.System.now().toEpochMilliseconds(),
        afterSwap: () -> Unit = {},
    ): LaunchRestore {
        if (fs.exists(root / IosRestore.APPLIED)) {
            Logger.w(TAG, "restore: the last launch didn't finish the restore, rolling back")
            return if (rollBack(root, database, settings, fs)) LaunchRestore.UNDONE else LaunchRestore.NONE
        }
        val pending =
            try {
                IosRestore.readPending(root, fs) ?: return LaunchRestore.NONE
            } catch (e: Exception) {
                Logger.e(TAG, "restore: pending.json unreadable (${e.message}), dropped")
                IosRestore.discard(root, fs)
                return LaunchRestore.NONE
            }
        val staging = root / pending.staging
        val stagedDatabase = staging / IosBackup.DATABASE_ENTRY
        val stagedSettings = staging / IosBackup.SETTINGS_ENTRY
        if (!fs.exists(stagedDatabase)) {
            Logger.e(TAG, "restore: staged database missing, dropped")
            IosRestore.discard(root, fs)
            return LaunchRestore.NONE
        }
        val swapSettings = pending.hasSettings && fs.exists(stagedSettings)
        val applied =
            AppliedRestore(
                hadDatabase = fs.exists(database),
                swapSettings = swapSettings,
                hadSettings = fs.exists(settings),
                preRestoreBackup = pending.preRestoreBackup,
                appliedAtMillis = nowMillis,
            )
        val rollback = root / ROLLBACK
        try {
            fs.deleteRecursively(rollback, mustExist = false)
            fs.createDirectories(rollback)
            writeApplied(root, applied, fs)
        } catch (e: IOException) {
            Logger.e(TAG, "restore: couldn't prepare the swap (${e.message}), dropped; nothing was moved")
            fs.delete(root / IosRestore.APPLIED, mustExist = false)
            fs.deleteRecursively(rollback, mustExist = false)
            IosRestore.discard(root, fs)
            return LaunchRestore.NONE
        }
        try {
            // The database last: rollBack takes "the database is in rollback/" to mean the live slot is the backup's.
            for (file in databaseFiles(database).reversed()) moveIfPresent(file, rollback / file.name, fs)
            if (swapSettings) moveIfPresent(settings, rollback / settings.name, fs)
            database.parent?.let { fs.createDirectories(it) }
            fs.atomicMove(stagedDatabase, database)
            if (swapSettings) {
                settings.parent?.let { fs.createDirectories(it) }
                fs.atomicMove(stagedSettings, settings)
            }
        } catch (e: IOException) {
            Logger.e(TAG, "restore: swap failed (${e.message}), moving the live files back")
            return if (rollBack(root, database, settings, fs)) LaunchRestore.UNDONE else LaunchRestore.NONE
        }
        fs.delete(root / IosRestore.PENDING, mustExist = false)
        fs.deleteRecursively(staging, mustExist = false)
        Logger.i(TAG, "restore: swapped in the backup${if (swapSettings) " and its settings" else " (no settings in it)"}, live files in rollback/")
        afterSwap()
        return LaunchRestore.APPLIED
    }

    /**
     * After Koin: [check] opens the restored database and settings (a query, `data.first()`). On success the
     * rollback and `applied.json` go and the restore is final. On failure they stay, so the next launch rolls back;
     * the caller tells the user and closes the app. Returns whether it passed.
     */
    suspend fun confirm(
        root: Path = IosRestore.restoreRoot(),
        fs: FileSystem = FileSystem.SYSTEM,
        check: suspend () -> Unit,
    ): Boolean {
        try {
            check()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "restore: the restored data didn't open (${e.message ?: e::class.simpleName}), rolling back at the next launch")
            return false
        }
        fs.deleteRecursively(root / ROLLBACK, mustExist = false)
        fs.delete(root / IosRestore.APPLIED, mustExist = false)
        Logger.i(TAG, "restore: applied")
        return true
    }

    /** Puts the live files from `rollback/` back and clears the restore folder. False when that failed (it is tried again next launch). */
    internal fun rollBack(
        root: Path,
        database: Path,
        settings: Path,
        fs: FileSystem,
    ): Boolean {
        val rollback = root / ROLLBACK
        try {
            val applied = readApplied(root, fs)
            // The backup's database (or nothing) is in the live slot once the original is in rollback/, or when
            // there was none: its -wal and -shm must not meet the original, so all three go first.
            if (fs.exists(rollback / database.name) || applied?.hadDatabase == false) {
                for (file in databaseFiles(database)) fs.delete(file, mustExist = false)
            }
            for (file in databaseFiles(database)) moveBack(rollback / file.name, file, fs)
            if (applied?.swapSettings != false) {
                if (fs.exists(rollback / settings.name)) {
                    moveBack(rollback / settings.name, settings, fs)
                } else if (applied?.hadSettings == false) {
                    fs.delete(settings, mustExist = false)
                }
            }
            fs.deleteRecursively(rollback, mustExist = false)
            fs.deleteRecursively(root / IosRestore.STAGING, mustExist = false)
            fs.delete(root / IosRestore.PENDING, mustExist = false)
            fs.delete(root / IosRestore.APPLIED, mustExist = false)
            Logger.i(TAG, "restore: undone, the data is as before${applied?.let { " (pre-restore copy ${it.preRestoreBackup} kept)" } ?: ""}")
            return true
        } catch (e: IOException) {
            Logger.e(TAG, "restore: rollback failed (${e.message}), trying again at the next launch")
            return false
        }
    }

    internal fun readApplied(
        root: Path,
        fs: FileSystem = FileSystem.SYSTEM,
    ): AppliedRestore? =
        try {
            fs.metadataOrNull(root / IosRestore.APPLIED)?.let {
                json.decodeFromString(AppliedRestore.serializer(), fs.read(root / IosRestore.APPLIED) { readUtf8() })
            }
        } catch (e: Exception) {
            if (e is IOException) throw e
            // Unreadable: roll back whatever rollback/ holds, conservatively (nulls take the "original" branches).
            null
        }

    private fun writeApplied(
        root: Path,
        applied: AppliedRestore,
        fs: FileSystem,
    ) {
        val temp = root / "${IosRestore.APPLIED}.tmp"
        fs.write(temp) { writeUtf8(json.encodeToString(AppliedRestore.serializer(), applied)) }
        fs.atomicMove(temp, root / IosRestore.APPLIED)
    }

    /** The database and its sidecars, the database first. */
    private fun databaseFiles(database: Path): List<Path> = listOf(database, "$database-wal".toPath(), "$database-shm".toPath())

    private fun moveIfPresent(
        from: Path,
        to: Path,
        fs: FileSystem,
    ) {
        if (fs.exists(from)) fs.atomicMove(from, to)
    }

    private fun moveBack(
        from: Path,
        to: Path,
        fs: FileSystem,
    ) {
        if (!fs.exists(from)) return
        fs.delete(to, mustExist = false)
        to.parent?.let { fs.createDirectories(it) }
        fs.atomicMove(from, to)
    }
}

