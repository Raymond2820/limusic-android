package com.simohypers.limusic.data.mediaservice.engine

import com.simohypers.limusic.data.download.DownloadFiles
import com.simohypers.limusic.data.mediaservice.engine.withoutRangeParam
import com.simohypers.limusic.data.mediaservice.urlDuration
import com.simohypers.limusic.domain.manager.DataStoreManager
import com.simohypers.limusic.domain.repository.StreamRepository
import com.simohypers.limusic.ktorext.getEngine
import com.simohypers.limusic.logger.Logger
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.readRemaining
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.readByteArray
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.buffer
import okio.use
import platform.AVFAudio.AVAudioEngine
import platform.AVFAudio.AVAudioFile
import platform.AVFAudio.AVAudioFormat
import platform.AVFAudio.AVAudioPCMBuffer
import platform.AVFAudio.AVAudioPlayerNode
import platform.AVFAudio.AVAudioPlayerNodeCompletionDataPlayedBack
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFAudio.AVAudioSessionModeDefault
import platform.AVFAudio.AVAudioUnitEQ
import platform.AVFAudio.AVAudioUnitEQFilterParameters
import platform.AVFAudio.AVAudioUnitEQFilterTypeParametric
import platform.AVFAudio.AVAudioUnitTimePitch
import platform.AVFAudio.IOBufferDuration
import platform.AVFAudio.currentRoute
import platform.AVFAudio.outputLatency
import platform.AVFAudio.setActive
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.Foundation.NSUserDomainMask
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private const val TAG = "EngineProof"
private const val HEAD_BYTES = 256 * 1024L
private val CHUNK_PLAN = longArrayOf(512 * 1024L, 1024 * 1024L, 4 * 1024 * 1024L)

/**
 * Phase 7.1: the audio engine's approach, proven on iOS before any of it goes into the app
 * (docs/audio-engine.md). A bare graph (player node → EQ → time-pitch → output) plays (a) a downloaded
 * file and (b) a stream fetched as a 256 KB head and then the rest, written to disk only up to
 * fragment ends and scheduled fragment by fragment. Each source goes through play, pause/resume,
 * seek 60 s, seek to end − 5 s and its own end. It logs AVAudioFile's length against the URL's `dur`,
 * each splice frame, the heard position against the expected one, the fetch times, a bit-exact check
 * of every splice, and the box layout of the URL from each client the chain hands out.
 * Not used by the app: the composeApp self-tests run it (`LIMUSIC_SELFTEST_ENGINE_PROOF`; for 7.2's baselines
 * [start] and [steady] through `LIMUSIC_SELFTEST_ENGINE_START` and `LIMUSIC_SELFTEST_STEADY`).
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
class EngineProof(
    private val streams: StreamRepository,
    private val dataStoreManager: DataStoreManager,
) {
    companion object {
        /** Whether [videoId] has a finished download (the Standard player would play the file, not a stream). */
        fun isDownloaded(videoId: String) = DownloadFiles.finishedFile(videoId) != null
    }

    private val fs = FileSystem.SYSTEM
    private val failures = mutableListOf<String>()
    private val http =
        HttpClient(getEngine()) {
            expectSuccess = false
            install(HttpTimeout) {
                connectTimeoutMillis = 20_000
                socketTimeoutMillis = 30_000
            }
        }
    private val dir: Path by lazy {
        val caches =
            NSFileManager.defaultManager
                .URLForDirectory(NSCachesDirectory, NSUserDomainMask, null, true, null)
                ?.path ?: error("no Caches directory")
        "$caches/engine-proof".toPath().also {
            fs.deleteRecursively(it, mustExist = false)
            fs.createDirectories(it)
        }
    }

    private fun expect(
        ok: Boolean,
        what: String,
    ) {
        if (!ok) failures += what
        Logger.i(TAG, "Engine proof: ${if (ok) "ok" else "FAIL"} $what")
    }

    private fun log(what: String) = Logger.i(TAG, "Engine proof: $what")

    /** Runs everything on the main thread; true when every check passed. */
    suspend fun run(
        streamId: String,
        downloadId: String?,
    ): Boolean {
        val session = AVAudioSession.sharedInstance()
        call("setCategory") { session.setCategory(AVAudioSessionCategoryPlayback, AVAudioSessionModeDefault, 0u, it) }
        call("setActive") { session.setActive(true, it) }
        try {
            val streamed = runCatching { streamCase(streamId) }.getOrElse { e ->
                expect(false, "stream case threw ${e::class.simpleName}: ${e.message}")
                null
            }
            val downloaded =
                (downloadId?.let { DownloadFiles.finishedFile(it) })
                    ?: DownloadFiles.finished().firstOrNull()?.let { DownloadFiles.finishedFile(it) }
            when {
                downloaded != null -> fileCase("download ${downloaded.name}", downloaded, DownloadFiles.lengthMsOf(downloaded.toString()))
                streamed != null -> {
                    log("no finished download on this device; the stream's completed file stands in for (a)")
                    fileCase("completed stream file", streamed.first, streamed.second)
                }
                else -> expect(false, "a file to play for (a)")
            }
            runCatching { layouts(streamId) }.onFailure { expect(false, "layouts threw ${it.message}") }
        } finally {
            http.close()
            call("setActive(false)") { session.setActive(false, it) }
        }
        log(if (failures.isEmpty()) "PASS" else "FAIL (${failures.joinToString("; ")})")
        return failures.isEmpty()
    }

    /**
     * 7.2: one cold start the way the engine will make it: resolve, the 256 KB head, open, engine, play
     * until the first frame renders (polled every 5 ms). Logs `Engine proof: start <id>: ...` with each
     * step and returns the total in ms, or null when a step fails. Call [close] after the last one.
     */
    suspend fun start(id: String): Long? {
        activateSession()
        val mark = TimeSource.Monotonic.markNow()
        val url =
            withTimeoutOrNull(60_000) {
                streams.getStream(dataStoreManager, id, isDownloading = false, isVideo = false).lastOrNull()
            }?.let { withoutRangeParam(it) } ?: return null.also { log("start $id: no URL") }
        val resolveMs = mark.elapsedNow().inWholeMilliseconds
        val growing = Growing(dir / "$id.part")
        val head = fetch(url, 0, HEAD_BYTES - 1) ?: return null.also { log("start $id: head refused") }
        val headMs = mark.elapsedNow().inWholeMilliseconds - resolveMs
        growing.add(head.first, head.second)
        val file = open(growing.path) ?: return null.also { log("start $id: the head doesn't open (${growing.written} B aligned)") }
        val openMs = mark.elapsedNow().inWholeMilliseconds - resolveMs - headMs
        val deck = Deck(file.processingFormat)
        deck.source(file, complete = growing.complete)
        val engineMs = mark.elapsedNow().inWholeMilliseconds - resolveMs - headMs - openMs
        deck.play()
        val rendered =
            withTimeoutOrNull(10_000) {
                while (deck.positionFrames() <= 0) delay(5)
                true
            } == true
        val totalMs = mark.elapsedNow().inWholeMilliseconds
        deck.release()
        fs.delete(growing.path, mustExist = false)
        log(
            "start $id via ${streams.getExtractSource(id, url)}: resolve $resolveMs ms, head $headMs ms (${head.first.size / 1024} KB), " +
                "open $openMs ms, engine $engineMs ms, first render ${deck.firstRenderMs} ms; total ${if (rendered) "$totalMs ms" else "none in 10 s"}",
        )
        return totalMs.takeIf { rendered }
    }

    /**
     * 7.2's P1 for the bare graph: streams [id] (the head, then the rest by the chunk plan, spliced in)
     * and plays it straight through, from the top again at its end, for [seconds]. Nothing else runs
     * but one check a second, so a time profile sees the engine's own cost. Call [close] afterwards.
     */
    suspend fun steady(
        id: String,
        seconds: Long,
    ) {
        activateSession()
        val url =
            withTimeoutOrNull(60_000) {
                streams.getStream(dataStoreManager, id, isDownloading = false, isVideo = false).lastOrNull()
            }?.let { withoutRangeParam(it) } ?: return log("steady $id: no URL")
        val growing = Growing(dir / "$id.part")
        val head = fetch(url, 0, HEAD_BYTES - 1) ?: return log("steady $id: head refused")
        growing.add(head.first, head.second)
        val file = open(growing.path) ?: return log("steady $id: the head doesn't open")
        val deck = Deck(file.processingFormat)
        deck.source(file, complete = growing.complete)
        deck.play()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        scope.launch { if (fetchRest("steady", url, growing, deck)) log("steady: whole file fetched, ${growing.written / 1024} KB") }
        log("steady $id via ${streams.getExtractSource(id, url)}, itag ${param(url, "itag")}: playing for $seconds s")
        val end = TimeSource.Monotonic.markNow() + seconds.seconds
        var restarts = 0
        while (end.hasNotPassedNow()) {
            delay(1_000)
            if (deck.ended) {
                deck.seek(0)
                log("steady: from the top (${++restarts})")
            }
        }
        log("steady: done after $seconds s at ${deck.positionMs()} ms, $restarts restarts, ran dry ${deck.ranDry}×; ${deck.latencies()}")
        scope.cancel()
        deck.release()
        call("setActive(false)") { AVAudioSession.sharedInstance().setActive(false, it) }
    }

    fun close() = http.close()

    private fun activateSession() {
        val session = AVAudioSession.sharedInstance()
        call("setCategory") { session.setCategory(AVAudioSessionCategoryPlayback, AVAudioSessionModeDefault, 0u, it) }
        call("setActive") { session.setActive(true, it) }
    }

    // (a) A file that is all there: one segment, no network.
    private suspend fun fileCase(
        label: String,
        path: Path,
        durMs: Long,
    ) {
        log("(a) $label, ${fs.metadataOrNull(path)?.size?.div(1024)} KB")
        val opened = TimeSource.Monotonic.markNow()
        val file = open(path) ?: return expect(false, "(a) AVAudioFile opens $label")
        log("(a) opened in ${opened.elapsedNow().inWholeMilliseconds} ms")
        checkLength("(a)", file, durMs)
        // The same seek-point difference without any splice: a read from 60 s against one through it.
        val at = (60 * file.processingFormat.sampleRate).toLong()
        val straight = read(file, at - 44_100, 88_200)
        val fromSeek = read(file, at, 44_100)
        if (straight != null && fromSeek != null) log("(a) read from 60 s against a straight read: ${diff(straight, 44_100, fromSeek, 0).text}")
        val deck = Deck(file.processingFormat)
        deck.source(file, complete = true)
        exercise("(a)", deck) { true }
        deck.release()
    }

    // (b) A stream: head, play, the rest fetched and spliced in while it plays.
    private suspend fun streamCase(id: String): Pair<Path, Long>? {
        val resolveMark = TimeSource.Monotonic.markNow()
        val url =
            withTimeoutOrNull(60_000) {
                streams.getStream(dataStoreManager, id, isDownloading = false, isVideo = false).first()
            }?.let { withoutRangeParam(it) }
        if (url == null) {
            expect(false, "(b) $id resolves a URL")
            return null
        }
        val resolveMs = resolveMark.elapsedNow().inWholeMilliseconds
        val durMs = urlDuration(url)
        log("(b) $id via ${streams.getExtractSource(id, url)} in $resolveMs ms, itag ${param(url, "itag")}, dur $durMs ms")

        val growing = Growing(dir / "$id.part")
        val headMark = TimeSource.Monotonic.markNow()
        val head = fetch(url, 0, HEAD_BYTES - 1) ?: return null.also { expect(false, "(b) head fetch answers 206") }
        val headMs = headMark.elapsedNow().inWholeMilliseconds
        growing.add(head.first, head.second)
        log("(b) head ${head.first.size / 1024} KB in $headMs ms of ${head.second?.div(1024)} KB; aligned to ${growing.written} B (${growing.fragments} fragments)")
        if (growing.written == 0L) {
            expect(false, "(b) head holds a whole fragment")
            return null
        }
        val openMark = TimeSource.Monotonic.markNow()
        val first = open(growing.path) ?: return null.also { expect(false, "(b) AVAudioFile opens the fragment-aligned head") }
        log("(b) head opened in ${openMark.elapsedNow().inWholeMilliseconds} ms: ${first.length} frames (${ms(first)} ms)")
        expect(first.length > 0, "(b) the head has frames")

        val deck = Deck(first.processingFormat)
        val prefixes = mutableListOf(first)
        deck.source(first, complete = growing.complete)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val restMark = TimeSource.Monotonic.markNow()
        var restMs = -1L
        val fetcher: Job =
            scope.launch {
                if (!fetchRest("(b)", url, growing, deck) { prefixes += it }) return@launch
                restMs = restMark.elapsedNow().inWholeMilliseconds
                log("(b) whole file in ${restMs + headMs} ms (head $headMs ms, rest $restMs ms), ${growing.written / 1024} KB")
            }
        exercise("(b)", deck) { growing.complete }
        fetcher.join()
        scope.cancel()
        deck.release()
        log("(b) start: resolve $resolveMs ms, head $headMs ms (${head.first.size / 1024} KB), first render ${deck.firstRenderMs} ms after play")

        if (!growing.complete) return null
        val full = open(growing.path) ?: return null.also { expect(false, "(b) the complete file opens") }
        checkLength("(b)", full, durMs)
        expect(full.length == prefixes.last().length, "(b) the last prefix is the whole song (${prefixes.last().length} = ${full.length} frames)")
        checkSplices(prefixes.dropLast(1), full)
        return growing.path to durMs
    }

    /** Fetches the rest of [growing] by the chunk plan, handing each new fragment-aligned prefix to [deck]. */
    private suspend fun fetchRest(
        tag: String,
        url: String,
        growing: Growing,
        deck: Deck,
        onPrefix: (AVAudioFile) -> Unit = {},
    ): Boolean {
        var step = 0
        while (!growing.complete) {
            val size = CHUNK_PLAN[min(step++, CHUNK_PLAN.size - 1)]
            val start = growing.fetched
            val end = growing.total?.let { min(start + size, it) - 1 } ?: (start + size - 1)
            val got = withContext(Dispatchers.IO) { fetch(url, start, end) } ?: run {
                expect(false, "$tag chunk at $start answers 206")
                return false
            }
            val before = growing.written
            growing.add(got.first, got.second)
            if (growing.written == before) continue
            val file = open(growing.path) ?: run {
                expect(false, "$tag AVAudioFile opens the prefix of ${growing.written} B")
                return false
            }
            log("$tag splice: prefix ${growing.written / 1024} KB, ${growing.fragments} fragments, ${file.length} frames (${ms(file)} ms)")
            onPrefix(file)
            deck.source(file, complete = growing.complete)
        }
        return true
    }

    /** Play, pause/resume, seek 60 s, seek to end − 5 s, end. [complete] says when the end is there. */
    private suspend fun exercise(
        tag: String,
        deck: Deck,
        complete: () -> Boolean,
    ) {
        deck.play()
        expect(waitFor(10_000) { deck.positionFrames() > 0 }, "$tag renders (first render ${deck.firstRenderMs} ms)")
        val heard = heardCheck(deck, 3_000)
        expect(abs(heard) <= 150, "$tag heard position advances with the clock over 3 s (off by $heard ms)")

        deck.pause()
        delay(300)
        val pausedAt = deck.positionMs()
        delay(1_500)
        expect(abs(deck.positionMs() - pausedAt) <= 5, "$tag pause holds ($pausedAt → ${deck.positionMs()} ms)")
        deck.play()
        delay(1_500)
        expect(deck.positionMs() in pausedAt + 1_200..pausedAt + 1_800, "$tag resumes (${deck.positionMs()} ms, 1.5 s after $pausedAt)")

        val sixty = deck.framesFor(60_000)
        if (deck.playable < sixty + deck.framesFor(2_000)) log("$tag seek 60 s: waiting for the fetch (${deck.playable} frames here)")
        expect(waitFor(30_000) { deck.playable >= sixty + deck.framesFor(2_000) }, "$tag 62 s fetched for the seek")
        deck.seek(sixty)
        delay(1_000)
        expect(deck.positionMs() in 60_700..61_400, "$tag seek 60 s lands (${deck.positionMs()} ms 1 s later)")
        val heardAfterSeek = heardCheck(deck, 2_000)
        expect(abs(heardAfterSeek) <= 150, "$tag heard position after the seek (off by $heardAfterSeek ms)")

        expect(waitFor(60_000) { complete() }, "$tag file complete for the seek to the end")
        val length = deck.lengthFrames
        deck.seek(length - deck.framesFor(5_000))
        val seekMark = TimeSource.Monotonic.markNow()
        expect(waitFor(10_000) { deck.ended }, "$tag ends on its own after seeking to end − 5 s")
        val endMs = seekMark.elapsedNow().inWholeMilliseconds
        expect(endMs in 4_700..6_000, "$tag the end comes 5 s after the seek ($endMs ms, latency included)")
        log("$tag ended at ${deck.positionFrames()} of $length frames; ${deck.latencies()}; ran dry ${deck.ranDry}×")
    }

    /** How far the render position drifts from the wall clock over [windowMs] while playing, in ms. */
    private suspend fun heardCheck(
        deck: Deck,
        windowMs: Long,
    ): Long {
        val p0 = deck.positionMs()
        val t0 = TimeSource.Monotonic.markNow()
        delay(windowMs)
        val p1 = deck.positionMs()
        val wall = t0.elapsedNow().inWholeMilliseconds
        log("heard ${p1 - p0} ms in $wall ms of wall time (at $p1 ms)")
        return (p1 - p0) - wall
    }

    private fun checkLength(
        tag: String,
        file: AVAudioFile,
        durMs: Long,
    ) {
        val lengthMs = ms(file)
        val format = file.processingFormat
        log("$tag AVAudioFile ${format.sampleRate.toInt()} Hz × ${format.channelCount} ch, length ${file.length} frames = $lengthMs ms; dur $durMs ms (${lengthMs - durMs} ms)")
        if (durMs > 0) expect(abs(lengthMs - durMs) < 200, "$tag the real length, not a doubled one ($lengthMs vs dur $durMs ms)")
    }

    /**
     * Each prefix read to its end, then the complete file from that frame, against one read straight
     * through the splice. Not bit-exact as on the Mac: on iOS the decoder gives different samples on
     * every read of some packets (two straight reads of the same frames differ, -40 to -60 dB under the
     * signal; AAC noise substitution, which is random noise by design). So a splice passes when it differs
     * from a straight read only in packets where a second straight read differs too.
     */
    private fun checkSplices(
        prefixes: List<AVAudioFile>,
        full: AVAudioFile,
    ) {
        val n = 44_100
        for (prefix in prefixes) {
            val splice = prefix.length
            if (splice < n || splice + n > full.length) continue
            val straight = read(full, splice - n, 2 * n)
            val straight2 = read(full, splice - n, 2 * n)
            val spliced = read(prefix, splice - n, n)?.let { a -> read(full, splice, n)?.let { b -> joined(a, b) } }
            if (straight == null || straight2 == null || spliced == null) {
                expect(false, "splice at $splice reads")
                continue
            }
            val first = splice - n
            val noisy = packets(straight, straight2, first)
            val off = packets(straight, spliced, first)
            log(
                "splice at $splice: differs from a straight read in packets ${ranges(off)} (${diff(straight, 0, spliced, -n).text}); " +
                    "two straight reads differ in ${ranges(noisy)}",
            )
            expect(noisy.containsAll(off), "splice at frame $splice is exact outside the decoder's own noise (${(off - noisy).size} packets beyond it)")
        }
    }

    private fun ranges(packets: Set<Long>): String {
        if (packets.isEmpty()) return "none"
        val sorted = packets.sorted()
        val out = mutableListOf<String>()
        var start = sorted[0]
        var prev = start
        for (p in sorted.drop(1) + Long.MIN_VALUE) {
            if (p == prev + 1) {
                prev = p
                continue
            }
            out += if (start == prev) "$start" else "$start-$prev"
            start = p
            prev = p
        }
        return out.joinToString(",")
    }

    /** The AAC packets (1024 frames, after the 2112 frames of priming) where [a] and [b] differ; both start at frame [first]. */
    private fun packets(
        a: Array<FloatArray>,
        b: Array<FloatArray>,
        first: Long,
    ): Set<Long> {
        val out = mutableSetOf<Long>()
        for (ch in a.indices) for (i in a[ch].indices) if (a[ch][i] != b[ch][i]) out += (first + i + 2112) / 1024
        return out
    }

    private class Diff(
        val same: Boolean,
        val firstFrame: Int,
        val text: String,
    )

    /** How [part] differs from [ref] read from [refAt]: frames counted with [offset] added; level of the difference in dB under the signal. */
    private fun diff(
        ref: Array<FloatArray>,
        refAt: Int,
        part: Array<FloatArray>,
        offset: Int,
    ): Diff {
        var maxDiff = 0f
        var first = Int.MAX_VALUE
        var last = -1
        var diffEnergy = 0.0
        var signalEnergy = 0.0
        for (ch in part.indices) {
            for (i in part[ch].indices) {
                val r = ref[ch][refAt + i]
                val d = abs(r - part[ch][i])
                if (d > 0f) {
                    first = minOf(first, i)
                    last = maxOf(last, i)
                    maxDiff = max(maxDiff, d)
                }
                diffEnergy += d.toDouble() * d
                signalEnergy += r.toDouble() * r
            }
        }
        if (last < 0) return Diff(true, Int.MAX_VALUE, "same")
        val db = 10 * kotlin.math.log10(diffEnergy / signalEnergy)
        return Diff(false, first, "max diff $maxDiff over frames [${first + offset}, ${last + offset}], ${db.toInt()} dB under the signal")
    }

    private fun joined(
        a: Array<FloatArray>,
        b: Array<FloatArray>,
    ) = Array(a.size) { a[it] + b[it] }

    private fun read(
        file: AVAudioFile,
        from: Long,
        count: Int,
    ): Array<FloatArray>? =
        memScoped {
            val buffer = AVAudioPCMBuffer(pCMFormat = file.processingFormat, frameCapacity = count.toUInt())
            val err = alloc<ObjCObjectVar<NSError?>>()
            file.framePosition = from
            if (!file.readIntoBuffer(buffer, frameCount = count.toUInt(), error = err.ptr) || buffer.frameLength.toInt() != count) {
                Logger.w(TAG, "read $count at $from: ${err.value?.localizedDescription} (${buffer.frameLength})")
                return null
            }
            val data = buffer.floatChannelData ?: return null
            Array(file.processingFormat.channelCount.toInt()) { ch ->
                val channel = data[ch]!!
                FloatArray(count) { channel[it] }
            }
        }

    // (c) The layout of each client's URL: the box sequence of its first 256 KB and its sidx.
    private suspend fun layouts(id: String) {
        val seen = mutableSetOf<String>()
        repeat(3) {
            val url =
                withTimeoutOrNull(60_000) {
                    streams.getStream(dataStoreManager, id, isDownloading = false, isVideo = false).first()
                }?.let { withoutRangeParam(it) } ?: return log("layout: no URL on attempt ${it + 1}")
            val source = streams.getExtractSource(id, url) ?: "unknown"
            if (seen.add(source.substringBefore(" ·"))) {
                val head = fetch(url, 0, HEAD_BYTES - 1)
                if (head == null) {
                    log("layout $source: head refused")
                } else {
                    val layout = describe(head.first)
                    log("layout $source (itag ${param(url, "itag")}, ${head.second?.div(1024)} KB): $layout")
                    expect(layout.contains("moof"), "layout $source is fragmented MP4")
                }
            }
            // Bars WEB_REMIX for this song for half an hour (YouTube.markStreamFailed), so the next
            // resolve hands out the next client in the chain.
            streams.invalidateFormat(id)
        }
        if (seen.none { it.startsWith("TVHTML5") }) log("layout TVHTML5_SIMPLY: not reached (the chain asks it only when VISIONOS gives nothing)")
    }

    private fun describe(bytes: ByteArray): String {
        val boxes = topBoxes(bytes)
        val parts = mutableListOf<String>()
        var fragments = 0
        var fragmentBytes = 0L
        for (box in boxes) {
            when (box.type) {
                "moof" -> fragments++
                "mdat" -> fragmentBytes += box.size
                "sidx" -> parts += "sidx ${box.size} B (${sidx(bytes, box)})"
                else -> parts += "${box.type} ${box.size} B"
            }
        }
        val torn = boxes.lastOrNull()?.let { if (it.offset + it.size > bytes.size) " (last ${it.type} torn)" else "" } ?: ""
        return parts.joinToString(", ") + ", then $fragments × moof+mdat (mdat avg ${if (fragments > 0) fragmentBytes / fragments / 1024 else 0} KB)$torn"
    }

    /** sidx: its fragment count, average fragment length and size. */
    private fun sidx(
        b: ByteArray,
        box: Box,
    ): String {
        var p = box.offset.toInt() + 8
        if (p + 12 > b.size) return "torn"
        val version = b[p].toInt()
        p += 4 + 4 // version/flags, reference_ID
        val timescale = u32(b, p)
        p += 4 + if (version == 0) 8 else 16 // earliest_presentation_time, first_offset
        p += 2 // reserved
        val count = ((b[p].toInt() and 0xff) shl 8) or (b[p + 1].toInt() and 0xff)
        p += 2
        var bytes = 0L
        var duration = 0L
        for (i in 0 until count) {
            if (p + 12 > b.size) break
            bytes += u32(b, p) and 0x7fffffff
            duration += u32(b, p + 4)
            p += 12
        }
        if (count == 0 || timescale == 0L) return "$count refs"
        return "$count fragments of ${duration * 1000 / timescale / count} ms / ${bytes / count / 1024} KB avg, ${duration * 1000 / timescale} ms in all"
    }

    // A file written only up to fragment ends: what AVAudioFile can open at any moment.
    private inner class Growing(
        val path: Path,
    ) {
        private var bytes = ByteArray(0)
        var fetched = 0L
            private set
        var written = 0L
            private set
        var total: Long? = null
            private set
        var fragments = 0
            private set
        val complete get() = total != null && written == total

        fun add(
            chunk: ByteArray,
            total: Long?,
        ) {
            bytes += chunk
            fetched += chunk.size
            if (total != null) this.total = total
            val done = this.total?.let { fetched >= it } == true
            val boxes = topBoxes(bytes)
            fragments = boxes.count { it.type == "moof" && it.offset + it.size <= bytes.size }
            // The end of the last whole mdat (everything before it is whole too); all of it once done.
            val aligned = if (done) bytes.size.toLong() else boxes.lastOrNull { it.type == "mdat" && it.offset + it.size <= bytes.size }?.let { it.offset + it.size } ?: 0L
            if (aligned > written) {
                fs.appendingSink(path).buffer().use { it.write(bytes, written.toInt(), (aligned - written).toInt()) }
                written = aligned
            }
        }
    }

    /** One player node with the EQ and time-pitch units behind it, playing frames of one song. */
    private inner class Deck(
        format: AVAudioFormat,
    ) {
        private val engine = AVAudioEngine()
        private val node = AVAudioPlayerNode()
        private val eq = AVAudioUnitEQ(numberOfBands = 10u)
        private val timePitch = AVAudioUnitTimePitch()
        private val sampleRate = format.sampleRate
        private var file: AVAudioFile? = null
        private var complete = false
        private var generation = 0
        private var base = 0L
        private var scheduledEnd = 0L
        private var lastPosition = 0L
        private var playMark: TimeSource.Monotonic.ValueTimeMark? = null
        var firstRenderMs = -1L
            private set
        var ended = false
            private set
        var ranDry = 0
            private set
        val playable get() = file?.length ?: 0L
        val lengthFrames get() = if (complete) playable else Long.MAX_VALUE

        init {
            val centres = floatArrayOf(31f, 62f, 125f, 250f, 500f, 1_000f, 2_000f, 4_000f, 8_000f, 16_000f)
            eq.bands.forEachIndexed { i, band ->
                (band as AVAudioUnitEQFilterParameters).apply {
                    filterType = AVAudioUnitEQFilterTypeParametric
                    frequency = centres[i]
                    bandwidth = 1.0f
                    gain = 0f
                    bypass = false
                }
            }
            // Flat and 1×: bypassed, as the engine will when nothing is set (docs/audio-engine.md).
            eq.bypass = true
            timePitch.bypass = true
            listOf(node, eq, timePitch).forEach { engine.attachNode(it) }
            engine.connect(node, to = eq, format = format)
            engine.connect(eq, to = timePitch, format = format)
            engine.connect(timePitch, to = engine.mainMixerNode, format = format)
            engine.prepare()
            call("engine start") { engine.startAndReturnError(it) }
        }

        /** The song as far as [file] holds it; schedules what is new. */
        fun source(
            file: AVAudioFile,
            complete: Boolean,
        ) {
            this.file = file
            this.complete = complete
            scheduleMore()
        }

        private fun scheduleMore() {
            val file = file ?: return
            if (file.length <= scheduledEnd) return
            val start = scheduledEnd
            val end = file.length
            val gen = generation
            val last = complete
            node.scheduleSegment(
                file,
                startingFrame = start,
                frameCount = (end - start).toUInt(),
                atTime = null,
                completionCallbackType = AVAudioPlayerNodeCompletionDataPlayedBack,
            ) { _ ->
                dispatch_async(dispatch_get_main_queue()) {
                    if (gen != generation) return@dispatch_async
                    when {
                        last -> ended = true
                        scheduledEnd == end -> {
                            ranDry++
                            log("ran dry at frame $end (fetch behind)")
                        }
                    }
                }
            }
            if (start > base) log("scheduled [$start, $end) after the splice at $start")
            scheduledEnd = end
        }

        fun play() {
            if (playMark == null) playMark = TimeSource.Monotonic.markNow()
            node.play()
        }

        fun pause() = node.pause()

        fun seek(frame: Long) {
            generation++
            node.stop()
            base = frame
            scheduledEnd = frame
            lastPosition = frame
            ended = false
            scheduleMore()
            node.play()
        }

        fun positionFrames(): Long {
            val nodeTime = node.lastRenderTime ?: return lastPosition
            val playerTime = node.playerTimeForNodeTime(nodeTime) ?: return lastPosition
            if (!playerTime.sampleTimeValid || playerTime.sampleTime < 0) return lastPosition
            lastPosition = base + playerTime.sampleTime
            if (firstRenderMs < 0 && playerTime.sampleTime > 0) firstRenderMs = playMark?.elapsedNow()?.inWholeMilliseconds ?: -1
            return lastPosition
        }

        fun positionMs() = positionFrames() * 1000 / sampleRate.toLong()

        fun framesFor(ms: Long) = (ms * sampleRate / 1000).toLong()

        fun latencies(): String {
            val session = AVAudioSession.sharedInstance()
            val route = session.currentRoute.outputs.joinToString { (it as platform.AVFAudio.AVAudioSessionPortDescription).portType ?: "?" }
            return "latency: node ${(node.outputPresentationLatency * 1000).toInt()} ms, output node ${(engine.outputNode.presentationLatency * 1000).toInt()} ms" +
                ", session output ${(session.outputLatency * 1000).toInt()} ms, I/O buffer ${(session.IOBufferDuration * 1000).toInt()} ms, route $route"
        }

        fun release() {
            generation++
            node.stop()
            engine.stop()
        }
    }

    private fun open(path: Path): AVAudioFile? =
        memScoped {
            val err = alloc<ObjCObjectVar<NSError?>>()
            val file = runCatching { AVAudioFile(forReading = NSURL.fileURLWithPath(path.toString()), error = err.ptr) }.getOrNull()
            err.value?.let { Logger.w(TAG, "open $path: ${it.domain} ${it.code} ${it.localizedDescription}") }
            file?.takeIf { err.value == null }
        }

    /** One Range request: its bytes and the file's total length, or null when it isn't a 206. */
    private suspend fun fetch(
        url: String,
        start: Long,
        end: Long,
    ): Pair<ByteArray, Long?>? =
        runCatching {
            http.prepareGet(url) { header(HttpHeaders.Range, "bytes=$start-$end") }.execute { response ->
                if (response.status != HttpStatusCode.PartialContent) {
                    Logger.w(TAG, "Range $start-$end: HTTP ${response.status.value}")
                    return@execute null
                }
                val total = response.headers[HttpHeaders.ContentRange]?.substringAfterLast('/')?.toLongOrNull()
                response.bodyAsChannel().readRemaining().readByteArray() to total
            }
        }.getOrElse {
            Logger.w(TAG, "Range $start-$end failed: ${it.message}")
            null
        }

    private fun call(
        what: String,
        block: (kotlinx.cinterop.CPointer<ObjCObjectVar<NSError?>>) -> Boolean,
    ) = memScoped {
        val err = alloc<ObjCObjectVar<NSError?>>()
        if (!block(err.ptr)) Logger.w(TAG, "$what failed: ${err.value?.localizedDescription}")
    }

    private fun ms(file: AVAudioFile) = (file.length * 1000 / file.processingFormat.sampleRate).toLong()

    private suspend fun waitFor(
        timeoutMs: Long,
        condition: () -> Boolean,
    ): Boolean =
        withTimeoutOrNull(timeoutMs) {
            while (!condition()) delay(50)
            true
        } ?: false
}

private class Box(
    val type: String,
    val offset: Long,
    val size: Long,
)

/** The top-level boxes of [b], the last one possibly torn (its size reaching past the bytes). */
private fun topBoxes(b: ByteArray): List<Box> {
    val boxes = mutableListOf<Box>()
    var p = 0L
    while (p + 8 <= b.size) {
        var size = u32(b, p.toInt())
        val type = b.copyOfRange(p.toInt() + 4, p.toInt() + 8).decodeToString()
        if (size == 1L) {
            if (p + 16 > b.size) break
            size = (u32(b, p.toInt() + 8) shl 32) or u32(b, p.toInt() + 12)
        } else if (size == 0L) {
            size = b.size - p
        }
        if (size < 8) break
        boxes += Box(type, p, size)
        p += size
    }
    return boxes
}

private fun u32(
    b: ByteArray,
    p: Int,
): Long =
    ((b[p].toLong() and 0xff) shl 24) or ((b[p + 1].toLong() and 0xff) shl 16) or
        ((b[p + 2].toLong() and 0xff) shl 8) or (b[p + 3].toLong() and 0xff)

private fun param(
    url: String,
    name: String,
) = url.substringAfter('?').split('&').firstOrNull { it.startsWith("$name=") }?.substringAfter('=')
