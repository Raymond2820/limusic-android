package com.simohypers.limusic.data.download

import com.simohypers.limusic.data.appSupportDir
import kotlinx.cinterop.ExperimentalForeignApi
import okio.BufferedSink
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.buffer
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey

/**
 * Where iOS downloads live: Application Support/downloads, one `<videoId>.m4a` per finished song and
 * a `<videoId>.part` while it comes in. Application Support, not Caches, so iOS never purges them;
 * the folder is kept out of iCloud and Finder backups, since every file can be fetched again.
 * Only AAC (.m4a) is ever offered on iOS (the scraper's `playsWebmAudio` is false there).
 */
internal object DownloadFiles {
    private val fs = FileSystem.SYSTEM

    @OptIn(ExperimentalForeignApi::class)
    val dir: Path by lazy {
        val dir = "${appSupportDir()}/downloads".toPath()
        fs.createDirectories(dir)
        NSURL.fileURLWithPath(dir.toString()).setResourceValue(true, forKey = NSURLIsExcludedFromBackupKey, error = null)
        dir
    }

    fun audio(videoId: String): Path = dir / "$videoId$AUDIO"

    fun part(videoId: String): Path = dir / "$videoId$PART"

    /** The ids whose download finished. */
    fun finished(): Set<String> =
        fs
            .list(dir)
            .map { it.name }
            .filter { it.endsWith(AUDIO) }
            .map { it.removeSuffix(AUDIO) }
            .toSet()

    fun sizeOf(path: Path): Long = fs.metadataOrNull(path)?.size ?: 0L

    /** Bytes taken by downloads, finished or not. */
    fun totalSize(): Long = fs.list(dir).sumOf(::sizeOf)

    fun delete(videoId: String) {
        fs.delete(audio(videoId), mustExist = false)
        fs.delete(part(videoId), mustExist = false)
    }

    fun deleteAll() = fs.list(dir).forEach { fs.delete(it, mustExist = false) }

    fun finish(videoId: String) = fs.atomicMove(part(videoId), audio(videoId))

    /** The partial file, opened for appending. */
    fun appendTo(videoId: String): BufferedSink = fs.appendingSink(part(videoId)).buffer()

    private const val AUDIO = ".m4a"
    private const val PART = ".part"
}
