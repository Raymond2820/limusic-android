package com.simohypers.limusic.data.spotify

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/** Which IOException DataStore really throws on iOS, and that `isIoError` (SpotifyImport's cover write) catches it. */
class IoErrorTest {
    private val fs = FileSystem.SYSTEM
    private val dir: Path = (NSTemporaryDirectory() + "ioerror-" + NSUUID().UUIDString).toPath().also { fs.createDirectories(it) }

    @AfterTest
    fun cleanUp() = fs.deleteRecursively(dir)

    @Test
    fun bothIoClasses() {
        assertTrue(isIoError(okio.IOException("x")))
        assertTrue(isIoError(okio.FileNotFoundException("x")))
        assertTrue(isIoError(kotlinx.io.IOException("x")))
        assertTrue(isIoError(kotlinx.io.EOFException("x")))
        assertTrue(isIoError(androidx.datastore.core.CorruptionException("x")))
        assertFalse(isIoError(IllegalStateException("x")))
        assertFalse(isIoError(kotlinx.coroutines.CancellationException("x")))
    }

    /** Thrown by a DataStore write; printed so the class can be written into the design. */
    private fun failedWrite(file: Path): Throwable = failedWrite(PreferenceDataStoreFactory.createWithPath(produceFile = { file }))

    private fun failedWrite(store: DataStore<Preferences>): Throwable {
        val e =
            runCatching { runBlocking { store.edit { it[stringPreferencesKey("k")] = "v" } } }.exceptionOrNull()
                ?: fail("the write should fail")
        println(
            "IoErrorTest: ${e::class.qualifiedName} okio=${e is okio.IOException} kotlinx.io=${e is kotlinx.io.IOException} " +
                "cause=${e.cause?.let { it::class.qualifiedName }}: ${e.message}",
        )
        return e
    }

    @Test
    fun dataStoreWriteIntoAFile() {
        // The parent "directory" is a regular file, so DataStore can create neither the folder nor the file.
        val blocker = dir / "blocker"
        fs.write(blocker) { writeUtf8("not a folder") }
        assertTrue(isIoError(failedWrite(blocker / "settings.preferences_pb")))
    }

    @Test
    fun dataStoreReadOnlyFolder() {
        val ro = dir / "ro"
        fs.createDirectories(ro)
        platform.posix.chmod(ro.toString(), 0x16D.toUShort()) // r-x r-x r-x
        try {
            assertTrue(isIoError(failedWrite(ro / "settings.preferences_pb")))
        } finally {
            platform.posix.chmod(ro.toString(), 0x1ED.toUShort())
        }
    }

    @Test
    fun dataStoreCorruptFile() {
        // A damaged file: DataStore's CorruptionException on reading it.
        val file = dir / "settings.preferences_pb"
        fs.write(file) { write(byteArrayOf(0x0A, 0x7F, 0x01, 0x02)) }
        val store = PreferenceDataStoreFactory.createWithPath(produceFile = { file })
        val e = runCatching { runBlocking { store.data.first() } }.exceptionOrNull() ?: fail("the read should fail")
        println("IoErrorTest corrupt: ${e::class.qualifiedName} okio=${e is okio.IOException} kotlinx.io=${e is kotlinx.io.IOException}")
        assertTrue(isIoError(e))
        // An edit reads the file first, so the cover write in SpotifyImport meets the same exception.
        assertTrue(isIoError(failedWrite(store)))
    }
}
