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
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionPortDescription
import platform.AVFAudio.AVAudioEngineConfigurationChangeNotification
import platform.AVFAudio.IOBufferDuration
import platform.AVFAudio.currentRoute
import platform.AVFAudio.outputLatency
import platform.Foundation.NSError
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.darwin.NSObjectProtocol
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.time.TimeSource

private const val TAG = "Engine"
private const val LATENCY_REFRESH_MS = 1_000L
private const val LATENCY_LOG_STEP_MS = 5L

/**
 * Owns the `AVAudioEngine`. For now the graph is decks → main mixer → output; the EQ, time-pitch, per-deck gain and
 * limiter of docs/audio-engine.md (Architecture) come with 7.9–7.12.
 *
 * iOS stops the engine on its own when the route or the output format changes
 * (`AVAudioEngineConfigurationChangeNotification`) and leaves it dead after a media services reset. [onReset] is
 * called after both, once the graph is connected again ([rebuild] makes a new engine, so the decks need new nodes):
 * the decks reschedule from the frame last heard. Main thread only.
 */
@OptIn(ExperimentalForeignApi::class)
internal class AudioGraph(
    private val onReset: (rebuilt: Boolean) -> Unit,
) {
    var engine = AVAudioEngine()
        private set
    private var configObserver: NSObjectProtocol? = null

    /** `volume × sleepFadeFactor`, on the main mixer: the decks' own volumes belong to the crossfade. */
    var outputVolume: Float = 1f
        set(value) {
            field = value
            engine.mainMixerNode.outputVolume = value
        }

    val running: Boolean get() = engine.isRunning()

    init {
        observe()
    }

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
        if (ok) Logger.i(TAG, "engine started, output ${outputDescription()}")
        return ok && engine.isRunning()
    }

    /** Stops the I/O cycle but keeps the graph ready (the player paused for a while: no audio work while paused). */
    fun pause() {
        if (!engine.isRunning()) return
        engine.pause()
        Logger.i(TAG, "engine paused (player idle)")
    }

    fun stop() {
        if (engine.isRunning()) engine.stop()
    }

    /** After a media services reset: the old engine is gone, so a new one with the same settings. */
    fun rebuild() {
        Logger.w(TAG, "engine rebuilt (media services reset)")
        forget()
        runCatching { engine.stop() }
        engine = AVAudioEngine()
        engine.mainMixerNode.outputVolume = outputVolume
        observe()
        onReset(true)
    }

    fun release() {
        forget()
        stop()
    }

    /** The current route's outputs and the engine's output rate, for the log. */
    fun outputDescription(): String {
        val ports =
            AVAudioSession.sharedInstance().currentRoute.outputs
                .mapNotNull { (it as? AVAudioSessionPortDescription)?.portType }
                .joinToString("+")
                .ifEmpty { "none" }
        val rate = engine.outputNode.outputFormatForBus(0u).sampleRate.toInt()
        return "$ports $rate Hz"
    }

    private fun observe() {
        configObserver =
            NSNotificationCenter.defaultCenter.addObserverForName(
                AVAudioEngineConfigurationChangeNotification,
                engine,
                NSOperationQueue.mainQueue,
            ) { _ -> onConfigurationChange() }
    }

    private fun forget() {
        configObserver?.let { NSNotificationCenter.defaultCenter.removeObserver(it) }
        configObserver = null
    }

    /** iOS has stopped the engine: the output changed (headphones, AirPods, sample rate). */
    private fun onConfigurationChange() {
        Logger.i(TAG, "engine configuration changed, running ${engine.isRunning()}, output now ${outputDescription()}")
        stop()
        engine.connect(engine.mainMixerNode, to = engine.outputNode, format = null)
        onReset(false)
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
    /** Source frames per output frame (time-pitch, 7.10): the latency downstream counts in source frames at this rate. */
    var rate: Double = 1.0

    private var node = AVAudioPlayerNode()
    private var format: AVAudioFormat = AVAudioFormat(standardFormatWithSampleRate = 44_100.0, channels = 2u)
    private var file: AVAudioFile? = null
    private var generation = 0

    // The node's player time 0 is this frame of the song.
    private var base = 0L
    private var scheduledEnd = 0L
    private var lastPosition = 0L
    private var wantPlaying = false

    // Rendered → heard, in seconds of output, read again at most once a second and after every reset.
    private var latency = 0.0
    private var latencyMark: TimeSource.Monotonic.ValueTimeMark? = null
    private var loggedLatencyMs = -1L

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

    /**
     * Plays when there is something to play; false when the engine would not start. An engine that stopped under
     * the node (paused while idle, an interruption, a route change) starts again from the frame last heard.
     */
    fun play(): Boolean {
        wantPlaying = true
        if (file == null || ended || dry) return true
        if (!graph.running) {
            if (!graph.ensureRunning()) return false
            restartAt(lastPosition)
            return true
        }
        node.play()
        return true
    }

    /**
     * The graph was reset under the deck ([AudioGraph.onReset]): connects again (a new node when the engine is new)
     * and reschedules from the frame last heard, without playing; [play] resumes.
     */
    fun reattach(rebuilt: Boolean) {
        if (rebuilt) {
            generation++
            node = AVAudioPlayerNode()
            graph.attach(node, format)
        } else {
            graph.connect(node, format)
        }
        latencyMark = null
        if (file != null) restartAt(lastPosition, play = false)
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

    /**
     * The frame being heard: the node's rendered frame less what is still on its way to the ear
     * (docs/audio-engine.md, Lyrics sync and latency). Never before the last seek target, never past what was
     * scheduled; a node that ran dry still counts time, so the heard frame catches up with the end of its data.
     */
    fun positionFrames(): Long {
        if (file == null) return lastPosition
        val nodeTime = node.lastRenderTime ?: return lastPosition
        val playerTime = node.playerTimeForNodeTime(nodeTime) ?: return lastPosition
        if (!playerTime.sampleTimeValid || playerTime.sampleTime < 0) return lastPosition
        val behind = (heardLatency() * rate * sampleRate).roundToLong()
        lastPosition = (base + playerTime.sampleTime - behind).coerceAtMost(scheduledEnd).coerceAtLeast(base)
        return lastPosition
    }

    /**
     * Seconds from the node's render to the ear: the node's `outputPresentationLatency` (the units downstream and
     * the output, Bluetooth included) plus the I/O buffer; the session's `outputLatency` when the node reads 0.
     * Logged with its parts whenever it moves by 5 ms or more (a new route).
     */
    private fun heardLatency(): Double {
        latencyMark?.let { if (it.elapsedNow().inWholeMilliseconds < LATENCY_REFRESH_MS) return latency }
        latencyMark = TimeSource.Monotonic.markNow()
        val session = AVAudioSession.sharedInstance()
        val nodeLatency = node.outputPresentationLatency
        val sessionOutput = session.outputLatency
        val io = session.IOBufferDuration
        val fromNode = nodeLatency > 0
        latency = ((if (fromNode) nodeLatency else sessionOutput) + io).coerceAtLeast(0.0)
        val ms = (latency * 1000).roundToLong()
        if (loggedLatencyMs < 0 || abs(ms - loggedLatencyMs) >= LATENCY_LOG_STEP_MS) {
            loggedLatencyMs = ms
            Logger.i(
                TAG,
                "heard latency $ms ms (${if (fromNode) "node" else "session output"} + I/O buffer): " +
                    "node ${(nodeLatency * 1000).roundToLong()} ms, output node ${(graph.engine.outputNode.presentationLatency * 1000).roundToLong()} ms, " +
                    "session output ${(sessionOutput * 1000).roundToLong()} ms, I/O buffer ${(io * 1000).roundToLong()} ms, " +
                    "rate $rate, route ${graph.outputDescription()}",
            )
        }
        return latency
    }

    fun framesFor(ms: Long): Long = (ms * sampleRate / 1000).toLong()

    fun msFor(frames: Long): Long = (frames * 1000 / sampleRate).toLong()

    private fun stopNode() {
        generation++
        node.stop()
    }

    /** Player time 0 at [frame]: schedules from there and plays if asked to. The node is stopped. */
    private fun restartAt(
        frame: Long,
        play: Boolean = wantPlaying,
    ) {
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
        if (play && !dry && graph.ensureRunning()) node.play()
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
