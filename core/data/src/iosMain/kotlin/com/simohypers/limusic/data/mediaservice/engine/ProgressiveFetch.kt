package com.simohypers.limusic.data.mediaservice.engine

import com.simohypers.limusic.data.mediaservice.urlDuration
import com.simohypers.limusic.logger.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okio.Path
import okio.use
import kotlin.concurrent.AtomicLong

/**
 * Fills `Caches/engine/<id>.part` from a stream URL by the chunk plan ([ChunkPlan]), through [RangeFetcher], so
 * playback can start after the first fragment (docs/audio-engine.md, Fetch and prefetch). The file on disk only
 * ever ends on a fragment end, so it opens at any moment; [progress] says how far that is. At the end the file
 * moves to `<id>.m4a` with its `.dur`. A `.part` left from before (written the same way) is gone on from.
 * Not fragmented MP4: the bytes go straight to disk and nothing is playable until the whole file is there.
 */
internal class ProgressiveFetch(
    val id: String,
    private val fetcher: RangeFetcher,
    private val cache: EngineCache = EngineCache.shared,
) {
    /** How much of the song is on disk and openable. */
    data class Progress(
        /** Bytes `AVAudioFile` can open (a fragment-aligned prefix, or the whole file once complete). */
        val playableBytes: Long = 0,
        val fragments: Int = 0,
        val total: Long? = null,
        val complete: Boolean = false,
        /** null until the layout is known. */
        val fragmented: Boolean? = null,
    )

    private val _progress = MutableStateFlow(Progress())
    val progress: StateFlow<Progress> = _progress.asStateFlow()

    /** Bytes this fetch has had over the network, heads included (for the per-song log, P8). Any thread. */
    val received = AtomicLong(0)

    /**
     * Fetches what is missing from [url] ([renew] gives a fresh one after a 403/410) and returns the complete
     * file. Errors are [RangeFetcher]'s; the `.part` stays for the next try.
     */
    suspend fun run(
        url: String,
        renew: suspend () -> String,
    ): Path =
        withContext(Dispatchers.IO) {
            cache.finishedFile(id)?.let { file ->
                _progress.value = Progress(cache.sizeOf(file), 0, cache.sizeOf(file), complete = true, fragmented = null)
                return@withContext file
            }
            val part = AlignedPart(cache, id, { received.addAndGet(it.toLong()) }) { publish(it) }
            publish(part)
            // A part from before already has its head: go on with the larger chunks.
            val firstStep = if (part.position > 0) 1 else 0
            val finalUrl =
                fetcher.fetch(
                    id = id,
                    url = url,
                    target = part,
                    renew = renew,
                    chunkEnd = { position, step, total -> ChunkPlan.end(position, step + firstStep, total, part.plannedEnds) },
                )
            complete(part, finalUrl)
        }

    /**
     * The next song's head (docs/audio-engine.md, Prefetch): only the first chunk into the `.part`, so that [run]
     * opens it at once when the song becomes current and goes on with the larger chunks. A head already on disk
     * asks nothing; a file no longer than the head is finished as [run] would.
     */
    suspend fun head(
        url: String,
        renew: suspend () -> String,
    ): Progress =
        withContext(Dispatchers.IO) {
            cache.finishedFile(id)?.let { file ->
                return@withContext Progress(cache.sizeOf(file), 0, cache.sizeOf(file), complete = true, fragmented = null)
            }
            val part = AlignedPart(cache, id, { received.addAndGet(it.toLong()) }) { publish(it) }
            if (part.position == 0L) {
                // 256 KB, moved up to the fragment end after it once `sidx` (in the first answer) gives the ends:
                // a torn last fragment would only be dropped and fetched again.
                val stopAt = { part.plannedEnds.firstOrNull { it >= ChunkPlan.HEAD_BYTES } ?: ChunkPlan.HEAD_BYTES }
                val finalUrl =
                    fetcher.fetch(
                        id = id,
                        url = url,
                        target = part,
                        renew = renew,
                        chunkEnd = { position, step, total -> minOf(ChunkPlan.end(position, step, total, part.plannedEnds), stopAt() - 1) },
                        until = stopAt,
                    )
                val total = part.total
                if (total != null && part.position >= total) {
                    complete(part, finalUrl)
                    return@withContext _progress.value
                }
            }
            Progress(part.playable, part.fragments, part.total, complete = false, fragmented = part.fragmented)
        }

    private fun complete(
        part: AlignedPart,
        finalUrl: String,
    ): Path {
        part.finish()
        cache.finish(id, urlDuration(finalUrl))
        _progress.value = Progress(part.written, part.fragments, part.written, complete = true, fragmented = part.fragmented)
        Logger.i(TAG, "$id fetched, ${part.written / 1024} KB, ${part.fragments} fragments")
        return cache.audio(id)
    }

    private fun publish(part: AlignedPart) {
        _progress.value = Progress(part.playable, part.fragments, part.total, complete = false, fragmented = part.fragmented)
    }

    private companion object {
        const val TAG = "Engine"
    }
}

/** How the engine asks for a stream: a small head to start on, then larger chunks, each ending on a fragment end. */
internal object ChunkPlan {
    const val HEAD_BYTES = 256 * 1024L

    /** Chunk sizes by step: the head (header + `sidx` + 1–2 fragments), then 512 KB, 1 MiB, and 4 MiB from there on. */
    val SIZES = longArrayOf(HEAD_BYTES, 512 * 1024L, 1024 * 1024L, 4 * 1024 * 1024L)

    /**
     * The last byte to ask for at [position] on [step]: the step's size on from [position], moved up to the next
     * fragment end in [plannedEnds] (from `sidx`) when there is one, and never past [total].
     */
    fun end(
        position: Long,
        step: Int,
        total: Long?,
        plannedEnds: List<Long>,
    ): Long {
        val target = position + SIZES[step.coerceIn(0, SIZES.lastIndex)]
        val aligned = plannedEnds.firstOrNull { it >= target } ?: target
        return (total?.let { minOf(aligned, it) } ?: aligned) - 1
    }
}

/**
 * The [RangeTarget] behind [ProgressiveFetch]: holds what arrived in memory and appends it to the `.part` only up
 * to the end of the last complete fragment, so the file on disk always opens. [onReceived] counts the bytes that
 * arrive, [onWritten] runs after each append.
 */
internal class AlignedPart(
    private val cache: EngineCache,
    private val id: String,
    private val onReceived: (Int) -> Unit = {},
    private val onWritten: (AlignedPart) -> Unit = {},
) : RangeTarget {
    private var walker = Mp4Fragments()
    private var pending = ByteArray(256 * 1024)
    private var pendingSize = 0

    // Not fragmented (or a box the walker can't size): everything goes straight to disk.
    private var passThrough = false

    /** Bytes on disk. */
    var written = 0L
        private set

    var total: Long? = null
        private set

    val fragmented: Boolean? get() = walker.fragmented ?: if (passThrough) false else null
    val fragments: Int get() = walker.fragmentEnds.size
    val plannedEnds: List<Long> get() = walker.plannedEnds

    /** Bytes that open as they are: the fragment-aligned file (in pass-through, the part aligned before it). */
    val playable: Long get() = if (passThrough) walker.alignedEnd else written

    override val position: Long get() = written + pendingSize

    init {
        val size = cache.sizeOf(cache.part(id))
        if (size > 0) {
            val found = Mp4Fragments.of(cache.part(id))
            if (found.fragmented == true && found.alignedEnd == size) {
                walker = found
                written = size
            } else {
                cache.delete(id)
            }
        }
    }

    override fun restart() {
        pendingSize = 0
        written = 0
        walker = Mp4Fragments()
        passThrough = false
        cache.delete(id)
    }

    override fun write(
        bytes: ByteArray,
        count: Int,
    ) {
        onReceived(count)
        if (pendingSize + count > pending.size) pending = pending.copyOf(maxOf(pending.size * 2, pendingSize + count))
        bytes.copyInto(pending, pendingSize, 0, count)
        pendingSize += count
        if (!passThrough) {
            walker.walk(pending, written, pendingSize)
            if (walker.fragmented == false || walker.stuck) {
                passThrough = true
                Logger.i("Engine", "engine: $id not fragmented, whole-file (${if (walker.stuck) "unsized box" else "no moof"} at ${walker.next})")
            }
        }
        val upTo = if (passThrough) position else walker.alignedEnd
        if (upTo > written) flush(upTo)
    }

    override fun settle(total: Long?) {
        if (total != null) this.total = total
    }

    /** The file has all its bytes: whatever is still held (a trailing box after the last fragment) goes to disk. */
    fun finish() {
        if (pendingSize > 0) flush(position)
    }

    private fun flush(upTo: Long) {
        val n = (upTo - written).toInt()
        cache.appendTo(id).use { it.write(pending, 0, n) }
        pending.copyInto(pending, 0, n, pendingSize)
        pendingSize -= n
        written = upTo
        onWritten(this)
    }
}
