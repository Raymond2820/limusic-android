package com.simohypers.limusic.data.mediaservice.engine

import com.simohypers.limusic.logger.Logger
import kotlinx.cinterop.ExperimentalForeignApi
import okio.BufferedSink
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.buffer
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSDate
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileModificationDate
import platform.Foundation.NSUserDomainMask

/**
 * The audio engine's stream cache: `Caches/engine/`, per song a `<id>.part` while it comes in (written only up to
 * fragment ends, so it always opens), then `<id>.m4a`, with `<id>.dur` holding the URL's `dur` in ms, as the
 * downloads folder does (DownloadFiles). Least recently used songs go first once the folder passes [limitBytes];
 * the songs passed as `keep` (current, previous, next) never do. iOS may purge Caches too: that only costs a
 * re-fetch. Used from one coroutine at a time per song.
 */
internal class EngineCache(
    val dir: Path,
    private val limitBytes: Long = LIMIT_BYTES,
    private val fs: FileSystem = FileSystem.SYSTEM,
) {
    init {
        fs.createDirectories(dir)
    }

    fun part(id: String): Path = dir / "$id$PART"

    fun audio(id: String): Path = dir / "$id$AUDIO"

    private fun length(id: String): Path = dir / "$id$LENGTH"

    /** The complete file of [id], or null when it has none. */
    fun finishedFile(id: String): Path? = audio(id).takeIf { fs.exists(it) }

    /** The song's real length in ms from its `.dur`, 0 when unknown. */
    fun lengthMs(id: String): Long = runCatching { fs.read(length(id)) { readUtf8().trim().toLong() } }.getOrDefault(0L)

    fun sizeOf(path: Path): Long = fs.metadataOrNull(path)?.size ?: 0L

    /** The partial file, opened for appending. */
    fun appendTo(id: String): BufferedSink = fs.appendingSink(part(id)).buffer()

    /** The partial file into place, with its real length ([lengthMs], 0 when unknown) beside it. */
    fun finish(
        id: String,
        lengthMs: Long,
    ) {
        if (lengthMs > 0) fs.write(length(id)) { writeUtf8(lengthMs.toString()) }
        fs.atomicMove(part(id), audio(id))
    }

    fun delete(id: String) {
        fs.delete(audio(id), mustExist = false)
        fs.delete(part(id), mustExist = false)
        fs.delete(length(id), mustExist = false)
    }

    /** Marks [id] as used [at] (now by default), so the trim keeps it longer. */
    @OptIn(ExperimentalForeignApi::class)
    fun touch(
        id: String,
        at: NSDate = NSDate(),
    ) {
        listOf(audio(id), part(id), length(id)).filter { fs.exists(it) }.forEach {
            NSFileManager.defaultManager.setAttributes(mapOf(NSFileModificationDate to at), ofItemAtPath = it.toString(), error = null)
        }
    }

    /** What the folder holds, one entry per song. */
    fun entries(): List<Entry> =
        fs
            .list(dir)
            .groupBy { it.name.substringBeforeLast('.') }
            .map { (id, files) ->
                val metas = files.mapNotNull { fs.metadataOrNull(it) }
                Entry(id, metas.sumOf { it.size ?: 0L }, metas.maxOfOrNull { it.lastModifiedAtMillis ?: 0L } ?: 0L)
            }

    /** Deletes least recently used songs, never those in [keep], until the folder is within the limit. */
    fun trim(keep: Set<String> = emptySet()) {
        val entries = entries()
        val gone = evictions(entries, limitBytes, keep)
        if (gone.isEmpty()) return
        gone.forEach(::delete)
        Logger.i(TAG, "engine cache: trimmed ${gone.size} song(s), ${entries.sumOf { it.bytes } / 1024 / 1024} MB before")
    }

    class Entry(
        val id: String,
        val bytes: Long,
        val lastUsedMs: Long,
    )

    companion object {
        private const val TAG = "EngineCache"
        const val LIMIT_BYTES = 100L * 1024 * 1024
        private const val AUDIO = ".m4a"
        private const val PART = ".part"
        private const val LENGTH = ".dur"

        /** The app's cache in Caches/engine. */
        @OptIn(ExperimentalForeignApi::class)
        val shared: EngineCache by lazy {
            val caches =
                NSFileManager.defaultManager
                    .URLForDirectory(NSCachesDirectory, NSUserDomainMask, null, true, null)
                    ?.path ?: error("no Caches directory")
            EngineCache("$caches/engine".toPath())
        }

        /** The songs to delete, oldest use first, until the rest fit in [limitBytes]; [keep] is never chosen. */
        fun evictions(
            entries: List<Entry>,
            limitBytes: Long,
            keep: Set<String>,
        ): List<String> {
            var total = entries.sumOf { it.bytes }
            val gone = mutableListOf<String>()
            for (entry in entries.filter { it.id !in keep }.sortedBy { it.lastUsedMs }) {
                if (total <= limitBytes) break
                gone += entry.id
                total -= entry.bytes
            }
            return gone
        }
    }
}

/** Drops one song from the engine cache, so its next play starts cold (self-tests). */
fun dropFromEngineCache(videoId: String) = EngineCache.shared.delete(videoId)
