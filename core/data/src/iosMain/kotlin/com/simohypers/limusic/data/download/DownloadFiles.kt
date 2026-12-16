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
 * Where iOS downloads live: Application Support/downloads, one `<videoId>.m4a` per finished song,
 * a `<videoId>.part` while it comes in, and a `<videoId>.dur` holding the song's real length in ms
 * (the stream URL's `dur`): AVFoundation reports twice the length for these files, as it does for
 * the streams (PROGRESS.md, Known issues), and a file URL has no `dur` to correct it. Application Support, not Caches, so iOS never purges them;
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

    private fun length(videoId: String): Path = dir / "$videoId$LENGTH"

    /** The finished file of [videoId], or null when it has none. */
    fun finishedFile(videoId: String): Path? = audio(videoId).takeIf { fs.exists(it) }

    /** The real length in ms saved beside a finished file at [audioPath], or 0 when none was. */
    fun lengthMsOf(audioPath: String): Long {
        val id = audioPath.toPath().name.removeSuffix(AUDIO)
        return runCatching { fs.read(length(id)) { readUtf8().trim().toLong() } }.getOrDefault(0L)
    }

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
        fs.delete(length(videoId), mustExist = false)
    }

    fun deleteAll() = fs.list(dir).forEach { fs.delete(it, mustExist = false) }

    /** The partial file into place, with its real length ([lengthMs], 0 when unknown) beside it. */
    fun finish(
        videoId: String,
        lengthMs: Long,
    ) {
        if (lengthMs > 0) fs.write(length(videoId)) { writeUtf8(lengthMs.toString()) }
        fs.atomicMove(part(videoId), audio(videoId))
    }

    /** The partial file, opened for appending. */
    fun appendTo(videoId: String): BufferedSink = fs.appendingSink(part(videoId)).buffer()

    private const val AUDIO = ".m4a"
    private const val PART = ".part"
    private const val LENGTH = ".dur"
}
