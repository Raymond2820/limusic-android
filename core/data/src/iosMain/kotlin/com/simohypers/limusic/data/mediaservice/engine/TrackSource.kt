package com.simohypers.limusic.data.mediaservice.engine

import com.simohypers.limusic.data.mediaservice.queryParam
import com.simohypers.limusic.data.mediaservice.urlDuration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.Path
import platform.AVFAudio.AVAudioFile

/**
 * One song as local frames for a [Deck] (docs/audio-engine.md, Architecture): a finished file (a download or the
 * engine cache's `.m4a`), or a stream filled into the cache's `.part` by [ProgressiveFetch]. [deliver] hands the
 * deck an `AVAudioFile` each time more of the song can be opened, the last one complete.
 */
internal sealed class TrackSource(
    val id: String,
) {
    /** For the log: where the frames come from. */
    abstract val origin: String

    /** The real length in ms when known beforehand (the URL's `dur`, a `.dur` file), else 0. */
    abstract val lengthMs: Long

    /** Bytes openable so far, for the log. */
    open val playableBytes: Long get() = 0

    /** Bytes this source had over the network (the per-song log, P8). */
    open val fetchedBytes: Long get() = 0

    /**
     * Calls [onFile] (on the caller's thread, the main one) with the song as far as it opens, the last call with
     * `complete = true`, and returns then. Throws [OpenFailed] when the file won't open, or the fetch's error.
     */
    abstract suspend fun deliver(onFile: (file: AVAudioFile, complete: Boolean) -> Unit)

    /** A file that is already whole. */
    class Local(
        id: String,
        private val path: String,
        override val origin: String,
        override val lengthMs: Long,
    ) : TrackSource(id) {
        override suspend fun deliver(onFile: (AVAudioFile, Boolean) -> Unit) {
            val file = withContext(Dispatchers.IO) { openAudioFile(path) } ?: throw OpenFailed(path)
            onFile(file, true)
        }
    }

    /** A stream, fetched by the chunk plan into the engine cache and opened at each fragment end. */
    class Stream(
        id: String,
        private val url: String,
        private val fetcher: RangeFetcher,
        private val cache: EngineCache,
        private val renew: suspend () -> String,
    ) : TrackSource(id) {
        override val origin = "stream itag ${queryParam(url, "itag")}"
        override val lengthMs = urlDuration(url)
        private val fetch = ProgressiveFetch(id, fetcher, cache)
        override val playableBytes: Long get() = fetch.progress.value.playableBytes
        override val fetchedBytes: Long get() = fetch.received.value

        override suspend fun deliver(onFile: (AVAudioFile, Boolean) -> Unit) =
            coroutineScope {
                // A fetch of the same song from an earlier load (or its prefetched head) may still be writing its
                // .part: let it stop first; what it wrote stays and is gone on from.
                running.remove(id)?.cancelAndJoin()
                var failure: Throwable? = null
                val job =
                    launch(Dispatchers.IO) {
                        try {
                            fetch.run(url, renew)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            failure = e
                        }
                    }
                running[id] = job
                var opened = 0L
                var openedComplete = false

                suspend fun take(p: ProgressiveFetch.Progress) {
                    if (openedComplete || (!p.complete && p.playableBytes <= opened)) return
                    val path = if (p.complete) cache.audio(id) else cache.part(id)
                    val file = withContext(Dispatchers.IO) { openSettled(path, p) }
                    if (file == null) {
                        if (p.complete) throw OpenFailed(path.toString())
                        return // the fetch is appending right now: the next progress opens it
                    }
                    opened = p.playableBytes
                    openedComplete = p.complete
                    onFile(file, p.complete)
                }

                val watcher = launch { fetch.progress.collect { take(it) } }
                job.join()
                watcher.cancelAndJoin()
                if (running[id] === job) running.remove(id)
                failure?.let { throw it }
                take(fetch.progress.value)
                if (!openedComplete) throw OpenFailed(cache.audio(id).toString())
            }

        /**
         * Opens [path] when it holds exactly the bytes [p] announced, before and after the open: a `.part` is only
         * appended whole fragments at a time, but an append in progress could tear the last one.
         */
        private fun openSettled(
            path: Path,
            p: ProgressiveFetch.Progress,
        ): AVAudioFile? {
            if (p.complete) return openAudioFile(path.toString())
            if (cache.sizeOf(path) != p.playableBytes) return null
            val file = openAudioFile(path.toString()) ?: return null
            return file.takeIf { cache.sizeOf(path) == p.playableBytes }
        }

        companion object {
            // Fetches in flight by song (a load's or a prefetched head's), main thread only.
            val running = HashMap<String, Job>()
        }
    }

    class OpenFailed(
        path: String,
    ) : Exception("AVAudioFile could not open $path")
}

/** HLS (an audio-only fallback, #802) or a live stream: not a file the engine can fill. StreamDeck in 7.4b. */
internal fun isManifestUrl(url: String): Boolean = url.contains(".m3u8") || url.contains("/manifest/")

