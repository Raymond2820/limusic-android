package com.simohypers.limusic.data.spotify

import kotlinx.cinterop.ExperimentalForeignApi
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.openZip
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSUUID
import platform.Foundation.NSUserDomainMask

/**
 * okio reads a zip only from a file, so the bytes go to a temp file in Caches first.
 * A file that isn't a zip, or is cut short, is reported as unreadable, as on Android when nothing can be read.
 */
internal actual fun unzipEntries(
    bytes: ByteArray,
    wanted: (String) -> Boolean,
): Map<String, ByteArray> {
    val fs = FileSystem.SYSTEM
    val temp = cachesDir() / "unzip-${NSUUID().UUIDString}.zip"
    try {
        val names = entryNames(bytes).filter { !it.endsWith('/') && wanted(it) }
        if (names.isEmpty()) return emptyMap()
        fs.write(temp) { write(bytes) }
        val zip = fs.openZip(temp)
        val files = LinkedHashMap<String, ByteArray>()
        for (name in names) files[name] = zip.read("/$name".toPath()) { readByteArray() }
        return files
    } catch (e: IOException) {
        throw SpotifyError("unreadable")
    } finally {
        fs.delete(temp, mustExist = false)
    }
}

/**
 * The entry names in the central directory, in zip order. okio's index is sorted by name,
 * and the Android reader (`ZipInputStream`) gives the entries in the order they were written.
 */
internal fun entryNames(zip: ByteArray): List<String> {
    fun u16(at: Int): Int {
        if (at < 0 || at + 2 > zip.size) throw IOException("zip: cut short")
        return (zip[at].toInt() and 0xFF) or ((zip[at + 1].toInt() and 0xFF) shl 8)
    }

    fun u32(at: Int): Long = u16(at).toLong() or (u16(at + 2).toLong() shl 16)

    // The end record is the last 22 bytes, plus a comment of up to 64 KB.
    var end = zip.size - 22
    val stop = maxOf(0, zip.size - 22 - 0xFFFF)
    while (end >= stop && u32(end) != 0x06054b50L) end--
    if (end < stop) throw IOException("zip: no end record")
    val count = u16(end + 10)
    var at = u32(end + 16).toInt()
    if (at < 0) throw IOException("zip: bad central directory")
    val names = ArrayList<String>(count)
    repeat(count) {
        if (u32(at) != 0x02014b50L) throw IOException("zip: bad central directory")
        val nameLength = u16(at + 28)
        val skip = u16(at + 30) + u16(at + 32)
        if (at + 46 + nameLength > zip.size) throw IOException("zip: cut short")
        names.add(zip.decodeToString(at + 46, at + 46 + nameLength))
        at += 46 + nameLength + skip
    }
    return names
}

@OptIn(ExperimentalForeignApi::class)
internal fun cachesDir(): Path =
    (
        NSFileManager.defaultManager
            .URLForDirectory(NSCachesDirectory, NSUserDomainMask, null, true, null)
            ?.path ?: throw IOException("no Caches directory")
    ).toPath()
