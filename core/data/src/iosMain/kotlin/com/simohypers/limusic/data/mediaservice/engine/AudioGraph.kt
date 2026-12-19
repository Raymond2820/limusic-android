package com.simohypers.limusic.data.mediaservice.engine

import com.simohypers.limusic.logger.Logger
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.AVFAudio.AVAudioEngine
import platform.AVFAudio.AVAudioFile
import platform.AVFAudio.AVAudioFormat
import platform.AVFAudio.AVAudioPlayerNode
import platform.AVFAudio.AVAudioPlayerNodeCompletionDataPlayedBack
import platform.Foundation.NSError
import platform.Foundation.NSURL
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

private const val TAG = "Engine"

/**
 * Owns the `AVAudioEngine`. For now (7.4a) the graph is decks → main mixer → output; the EQ, time-pitch, per-deck
 * gain and limiter of docs/audio-engine.md (Architecture) come with 7.9–7.12, rebuilds after configuration changes
 * with 7.6. Main thread only.
 */
@OptIn(ExperimentalForeignApi::class)
internal class AudioGraph {
    val engine = AVAudioEngine()

    /** `volume × sleepFadeFactor`, on the main mixer: the decks' own volumes belong to the crossfade. */
    var outputVolume: Float
        get() = engine.mainMixerNode.outputVolume
        set(value) {
            engine.mainMixerNode.outputVolume = value
        }

    val running: Boolean get() = engine.isRunning()

    fun attach(
        node: AVAudioPlayerNode,
        format: AVAudioFormat,
    ) {
        engine.attachNode(node)
        connect(node, format)
    }

    /** (Re)connects [node] to the mixer in [format], the format of the file it is about to play. */
    fun connect(
        node: AVAudioPlayerNode,
        format: AVAudioFormat,
    ) {
        engine.connect(node, to = engine.mainMixerNode, format = format)
    }

    /** Starts the engine if it isn't running; false when it would not start. */
    fun ensureRunning(): Boolean {
        if (engine.isRunning()) return true
        engine.prepare()
        AudioEngineChoice.engineStarting()
        val ok = call("engine start") { engine.startAndReturnError(it) }
        if (ok) Logger.i(TAG, "engine started")
        return ok && engine.isRunning()
    }

    fun stop() {
        if (engine.isRunning()) engine.stop()
    }
}

/**
 * One `AVAudioPlayerNode` playing one song's frames from a file that may still be growing. [load] starts a song at a
 * frame, [extend] hands over a longer copy of the same file (reopened after the fetch appended fragments) and the
 * new frames are scheduled after the ones before, sample for sample (docs/audio-engine.md, Evidence).
 *
 * The node's player time keeps running while it has nothing to play, so a deck that ran dry is restarted at the
 * frame where its data stopped once more arrives, and its position never passes what was scheduled. "Ended" comes
 * from `.dataPlayedBack` on the last frames of the complete file: heard, not just read. Main thread only;
 * completions are moved to main and dropped when they belong to an earlier [generation].
 */
@OptIn(ExperimentalForeignApi::class)
internal class Deck(
    private val graph: AudioGraph,
    private val onChange: () -> Unit,
) {
    private val node = AVAudioPlayerNode()
    private var format: AVAudioFormat = AVAudioFormat(standardFormatWithSampleRate = 44_100.0, channels = 2u)
    private var file: AVAudioFile? = null
    private var generation = 0

    // The node's player time 0 is this frame of the song.
    private var base = 0L
    private var scheduledEnd = 0L
    private var lastPosition = 0L
    private var wantPlaying = false

    /** The file holds the whole song. */
    var complete = false
        private set

    /** Played its last frame. */
    var ended = false
        private set

    /** Nothing scheduled ahead: waiting for the fetch (or for the first file). */
    var dry = true
        private set

    val hasSource: Boolean get() = file != null
    val sampleRate: Double get() = format.sampleRate
    val playableFrames: Long get() = file?.length ?: 0L

    init {
        graph.attach(node, format)
    }

    /** A new song from [startFrame]. */
    fun load(
        file: AVAudioFile,
        complete: Boolean,
        startFrame: Long,
    ) {
        val newFormat = file.processingFormat
        if (newFormat != format) stopNode()
        if (newFormat != format) {
            format = newFormat
            Logger.i(TAG, "deck: format ${format.sampleRate.toInt()} Hz, ${format.channelCount} ch")
            graph.connect(node, format)
        }
        this.file = file
        this.complete = complete
        restartAt(startFrame)
    }

    /** A longer copy of the current song's file. */
    fun extend(
        file: AVAudioFile,
        complete: Boolean,
    ) {
        this.file = file
        this.complete = complete
        if (dry) restartAt(scheduledEnd) else scheduleMore()
        onChange()
    }

    fun seek(frame: Long) {
        if (file == null) return
        restartAt(frame.coerceAtLeast(0))
    }

    /** Plays when there is something to play; false when the engine would not start. */
    fun play(): Boolean {
        wantPlaying = true
        if (file == null || ended || dry) return true
        if (!graph.ensureRunning()) return false
        node.play()
        return true
    }

    fun pause() {
        wantPlaying = false
        positionFrames()
        node.pause()
    }

    /** Drops the song. */
    fun clear() {
        stopNode()
        file = null
        complete = false
        ended = false
        dry = true
        base = 0
        scheduledEnd = 0
        lastPosition = 0
    }

    fun positionFrames(): Long {
        if (file == null) return lastPosition
        val nodeTime = node.lastRenderTime ?: return lastPosition
        val playerTime = node.playerTimeForNodeTime(nodeTime) ?: return lastPosition
        if (!playerTime.sampleTimeValid || playerTime.sampleTime < 0) return lastPosition
        // A node that ran dry still counts time: stop at what was scheduled.
        lastPosition = (base + playerTime.sampleTime).coerceAtMost(scheduledEnd).coerceAtLeast(base)
        return lastPosition
    }

    fun framesFor(ms: Long): Long = (ms * sampleRate / 1000).toLong()

    fun msFor(frames: Long): Long = (frames * 1000 / sampleRate).toLong()

    private fun stopNode() {
        generation++
        node.stop()
    }

    /** Player time 0 at [frame]: schedules from there and plays if asked to. The node is stopped. */
    private fun restartAt(frame: Long) {
        stopNode()
        base = frame
        scheduledEnd = frame
        lastPosition = frame
        ended = false
        dry = true
        val file = file ?: return
        if (complete && frame >= file.length) {
            ended = true
            onChange()
            return
        }
        scheduleMore()
        if (wantPlaying && !dry && graph.ensureRunning()) node.play()
    }

    private fun scheduleMore() {
        val file = file ?: return
        val start = scheduledEnd
        val end = file.length
        if (end <= start) return
        val gen = generation
        node.scheduleSegment(
            file,
            startingFrame = start,
            frameCount = (end - start).toUInt(),
            atTime = null,
            completionCallbackType = AVAudioPlayerNodeCompletionDataPlayedBack,
        ) { _ ->
            dispatch_async(dispatch_get_main_queue()) { segmentPlayed(gen, end) }
        }
        scheduledEnd = end
        dry = false
    }

    private fun segmentPlayed(
        gen: Int,
        end: Long,
    ) {
        if (gen != generation || end != scheduledEnd) return
        val file = file ?: return
        if (complete && end >= file.length) {
            ended = true
            Logger.i(TAG, "deck: played to the end, frame $end")
        } else {
            dry = true
            Logger.i(TAG, "deck: ran dry at ${msFor(end)} ms (fetch behind)")
        }
        positionFrames()
        onChange()
    }
}

/** Opens [path] for reading, or null (logged) when AVAudioFile can't. */
@OptIn(ExperimentalForeignApi::class)
internal fun openAudioFile(path: String): AVAudioFile? =
    memScoped {
        val err = alloc<ObjCObjectVar<NSError?>>()
        val file = runCatching { AVAudioFile(forReading = NSURL.fileURLWithPath(path), error = err.ptr) }.getOrNull()
        err.value?.let { Logger.w(TAG, "open $path: ${it.domain} ${it.code} ${it.localizedDescription}") }
        file?.takeIf { err.value == null }
    }

@OptIn(ExperimentalForeignApi::class)
private fun call(
    what: String,
    block: (kotlinx.cinterop.CPointer<ObjCObjectVar<NSError?>>) -> Boolean,
): Boolean =
    memScoped {
        val err = alloc<ObjCObjectVar<NSError?>>()
        val ok = block(err.ptr)
        if (!ok) Logger.w(TAG, "$what failed: ${err.value?.localizedDescription}")
        ok
    }
