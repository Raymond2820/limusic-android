package com.simohypers.limusic.data.mediaservice.engine

import com.simohypers.limusic.common.MERGING_DATA_TYPE
import com.simohypers.limusic.data.download.DownloadFiles
import com.simohypers.limusic.data.mediaservice.StreamUrlResolver
import com.simohypers.limusic.data.mediaservice.queryParam
import com.simohypers.limusic.data.mediaservice.urlDuration
import com.simohypers.limusic.domain.data.player.GenericMediaItem
import com.simohypers.limusic.logger.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import platform.Foundation.NSURL
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource

private const val TAG = "Engine"

/**
 * The next song, made ready while the current one plays (docs/audio-engine.md, Fetch and prefetch): its URL is
 * resolved once the current song has played [RESOLVE_AFTER_MS] or has fewer than [RESOLVE_LEFT_MS] left, and its
 * first chunk (256 KB) is fetched into the engine cache's `.part` once fewer than max([HEAD_LEFT_MS], crossfade +
 * 15 s) are left and the current song is all on disk (so the head never competes with it). When the next becomes
 * current, the load takes the URL from here ([urlFor]) and `ProgressiveFetch.run` opens the head at once and goes
 * on with the larger chunks. Nothing more is fetched ahead, so a song skipped after a few seconds costs about the
 * head (P8). A next that changes (queue edited, shuffle) drops what was started; its head stays in the cache.
 *
 * Main thread only, like EnginePlayerAdapter, which calls [update] from its poll.
 */
internal class NextPrefetch(
    private val resolver: StreamUrlResolver,
    private val fetcher: RangeFetcher,
    private val cache: EngineCache,
    private val scope: CoroutineScope,
) {
    private var item: GenericMediaItem? = null
    private var id: String? = null
    private var resolveStarted = false
    private var resolveJob: Job? = null
    private var url: String? = null
    private var resolvedAt = TimeSource.Monotonic.markNow()
    private var headJob: Job? = null
    private var headFetch: ProgressiveFetch? = null
    private var headProgress: ProgressiveFetch.Progress? = null
    private var headConsumed = false

    /** The next song's id once its URL (or its cached file) is known, for self-tests. */
    var resolvedId: String? = null
        private set

    /** The next song's id once its head is on disk and opens, for self-tests. */
    var headId: String? = null
        private set

    /**
     * Follows the current song: [next] is what plays after it (null for none or repeat-one), the rest the current
     * song's place. Steps start only while [playing]; a changed [next] drops the old one at once.
     */
    fun update(
        next: GenericMediaItem?,
        playing: Boolean,
        positionMs: Long,
        durationMs: Long,
        currentComplete: Boolean,
        crossfadeMs: Long = 0,
    ) {
        val nextId = next?.mediaId?.removePrefix(MERGING_DATA_TYPE.VIDEO)
        if (nextId != id) {
            drop()
            item = next
            id = nextId
        }
        if (nextId == null || next == null || !playing) return
        val left = if (durationMs > 0) (durationMs - positionMs).coerceAtLeast(0) else null
        if (!resolveStarted && (positionMs >= RESOLVE_AFTER_MS || (left != null && left <= RESOLVE_LEFT_MS))) resolve(next, nextId)
        val headAt = maxOf(HEAD_LEFT_MS, crossfadeMs + 15_000)
        val streamUrl = url?.takeIf { !it.startsWith("file:") && !isManifestUrl(it) }
        if (headJob == null && streamUrl != null && currentComplete && left != null && left <= headAt) head(next, nextId, streamUrl)
    }

    /** What the prefetch made ready for a song that is now loading: its URL while fresh, and the head's fetch. */
    class Handover(
        val url: String?,
        val head: ProgressiveFetch?,
    )

    /**
     * [videoId] is loading: when it is the prefetched song, its URL and head go to the load. A head still in flight
     * is left to the load (`TrackSource.Stream` stops it and goes on from its `.part`), never cancelled from here.
     */
    fun handOver(videoId: String): Handover? {
        if (videoId != id) return null
        val handed = Handover(url?.takeIf { resolvedAt.elapsedNow() < URL_FRESH }, headFetch)
        headConsumed = true
        headJob = null
        return handed
    }

    /** The next song's frames on disk, for a gapless join (7.8b); [bytes] is what a `.part` must hold to open. */
    class Ready(
        val id: String,
        val path: String,
        val complete: Boolean,
        val bytes: Long,
        val lengthMs: Long,
        val origin: String,
    )

    /**
     * What of the next song opens now: its engine cache file, its download, or the head in its `.part` (fetched and
     * settled). Null before it is resolved, for HLS, and while the head is missing or in flight.
     */
    fun ready(): Ready? {
        val nextId = id ?: return null
        if (resolvedId != nextId) return null
        cache.finishedFile(nextId)?.let { return Ready(nextId, it.toString(), true, 0, cache.lengthMs(nextId), "engine cache") }
        val found = url ?: return null
        if (found.startsWith("file:")) {
            val path = NSURL.URLWithString(found)?.path ?: return null
            return Ready(nextId, path, true, 0, DownloadFiles.lengthMsOf(path), "downloaded file")
        }
        val p = headProgress?.takeIf { headId == nextId && !it.complete && it.playableBytes > 0 } ?: return null
        return Ready(nextId, cache.part(nextId).toString(), false, p.playableBytes, urlDuration(found), "head")
    }

    /** Stops what was started for the next song and forgets it. */
    fun drop() {
        val dropped = id
        resolveJob?.cancel()
        headJob?.let { job ->
            job.cancel()
            if (dropped != null && TrackSource.Stream.running[dropped] === job) TrackSource.Stream.running.remove(dropped)
        }
        val unused = if (headConsumed) 0 else headFetch?.received?.value ?: 0
        if (dropped != null && unused > 0) Logger.i(TAG, "prefetch $dropped dropped, ${unused / 1024} KB fetched unused (kept in the cache)")
        item = null
        id = null
        resolveStarted = false
        resolveJob = null
        url = null
        headJob = null
        headFetch = null
        headProgress = null
        headConsumed = false
        resolvedId = null
        headId = null
    }

    private fun resolve(
        next: GenericMediaItem,
        nextId: String,
    ) {
        resolveStarted = true
        if (cache.finishedFile(nextId) != null) {
            resolvedId = nextId
            Logger.i(TAG, "prefetch $nextId: in the engine cache, nothing to fetch")
            return
        }
        val mark = TimeSource.Monotonic.markNow()
        resolveJob =
            scope.launch {
                val found =
                    try {
                        resolver.resolve(next, false)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        Logger.w(TAG, "prefetch $nextId: resolve failed ($e), it will load cold")
                        null
                    }
                if (id != nextId || found == null) return@launch
                url = found
                resolvedAt = TimeSource.Monotonic.markNow()
                resolvedId = nextId
                val kind =
                    when {
                        found.startsWith("file:") -> "downloaded file"
                        isManifestUrl(found) -> "HLS, stream deck"
                        else -> "stream itag ${queryParam(found, "itag")}"
                    }
                Logger.i(TAG, "prefetch $nextId: resolved in ${mark.elapsedNow().inWholeMilliseconds} ms ($kind)")
            }
    }

    private fun head(
        next: GenericMediaItem,
        nextId: String,
        streamUrl: String,
    ) {
        if (TrackSource.Stream.running.containsKey(nextId)) return // already being fetched (an earlier load of it)
        val fetch = ProgressiveFetch(nextId, fetcher, cache)
        headFetch = fetch
        val mark = TimeSource.Monotonic.markNow()
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    val p =
                        fetch.head(streamUrl) {
                            Logger.i(TAG, "prefetch $nextId: renewing the URL")
                            resolver.resolve(next, true)?.also { if (id == nextId) url = it } ?: error("no stream for $nextId on renew")
                        }
                    if (id != nextId) return@launch
                    headProgress = p
                    if (p.playableBytes > 0) headId = nextId
                    Logger.i(
                        TAG,
                        "prefetch $nextId: head ${fetch.received.value / 1024} KB fetched, ${p.playableBytes / 1024} KB opens " +
                            "(${p.fragments} fragments${if (p.complete) ", whole file" else ""}) in ${mark.elapsedNow().inWholeMilliseconds} ms",
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Logger.w(TAG, "prefetch $nextId: head failed ($e), it will load cold")
                } finally {
                    if (TrackSource.Stream.running[nextId] === coroutineContext.job) TrackSource.Stream.running.remove(nextId)
                }
            }
        headJob = job
        TrackSource.Stream.running[nextId] = job
        job.start()
    }

    companion object {
        const val RESOLVE_AFTER_MS = 30_000L
        const val RESOLVE_LEFT_MS = 60_000L
        const val HEAD_LEFT_MS = 45_000L
        private val URL_FRESH = 10.minutes
    }
}
