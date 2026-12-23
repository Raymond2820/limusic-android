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
import platform.AVFAudio.AVAudioMixerNode
import platform.AVFAudio.AVAudioNode
import platform.AVFAudio.AVAudioPlayerNode
import platform.AVFAudio.AVAudioPlayerNodeCompletionDataPlayedBack
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionPortDescription
import platform.AVFAudio.AVAudioTime
import platform.AVFAudio.AVAudioUnitEQ
import platform.AVFAudio.AVAudioUnitEffect
import platform.AVFAudio.AVAudioUnitTimePitch
import platform.AVFAudio.AVAudioEngineConfigurationChangeNotification
import platform.AVFAudio.IOBufferDuration
import platform.AVFAudio.currentRoute
import platform.AVFAudio.outputLatency
import platform.AVFAudio.setPreferredIOBufferDuration
import platform.Foundation.NSError
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSProcessInfo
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
private const val FALLBACK_RATE = 48_000.0

// Tuning knob for 7.14 on the iPhone: the I/O buffer the engine asks for, in seconds (unset: iOS's own choice).
private const val IO_BUFFER_ENV = "LIMUSIC_IO_BUFFER"

/**
 * Owns the `AVAudioEngine`. The graph is decks (node → gain) → mix → EQ → time-pitch → limiter → main mixer → output
 * (docs/audio-engine.md, Architecture), two decks during a crossfade (7.11: their nodes' own volumes carry the ramp).
 * Each deck's gain unit carries its song's loudness gain (7.12), so in a crossfade each song keeps its own; the
 * shared peak limiter is bypassed unless some deck lifts its song above 0 dB ([deckGain]). Mix → … → main mixer
 * run at the output's rate, so the EQ's bands are set for the rate it really runs at; the decks connect to the mix
 * in their file's format and the mix converts. The time-pitch unit (7.10) pulls `rate` times as many frames as it
 * puts out, so the decks' player time stays in song time at any speed.
 *
 * Idle units are out of the chain (7.14a), not only bypassed: a bypassed unit still renders (the time-pitch unit
 * ~0.6–1.15 s of CPU a minute on the iPhone, locked) and still delays the sound (time-pitch 85 ms). A unit goes in
 * as soon as it has work (the EQ not flat, speed or pitch set, a song lifted); one with nothing left to do is
 * bypassed at once and taken out when nothing is sounding ([settle]: a deck's node stopped, the engine paused or
 * stopped), so the cut never lands in the middle of a song. Going in while playing costs the unit's latency once
 * (85 ms of silence for the time-pitch unit, ~0 for the EQ); the heard latency follows ([chainVersion]).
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
    private var mix = AVAudioMixerNode()
    private var eq = AVAudioUnitEQ(numberOfBands = EQ_BANDS_HZ.size.toULong())
    private var timePitch = AVAudioUnitTimePitch()
    private var limiter = newPeakLimiter()
    private var chainRate = 0.0

    // The units between the mix and the main mixer now, in order; [connectChain] changes them.
    private var chain: List<AVAudioNode> = emptyList()

    // The decks' nodes, to tell when nothing is sounding.
    private val nodes = mutableListOf<AVAudioPlayerNode>()

    /** Counts chain changes: the decks read their heard latency again after one. */
    var chainVersion = 0
        private set

    // Each deck's loudness gain in dB (7.12): the limiter works only while one of them is above 0.
    private val deckGains = mutableMapOf<Any, Float>()

    /** The limiter is in use (self-tests). */
    val limiting: Boolean get() = !limiter.bypass

    /** What the equalizer plays (7.9): set from the handler's `setEqualizer`, kept across resets and rebuilds. */
    var equalizer: EqCurve = EqCurve.FLAT
        set(value) {
            if (value == field) return
            field = value
            eq.apply(value, chainRate)
            Logger.i(TAG, "equalizer ${if (value.isFlat) "flat (bypassed)" else "bands ${value.bandsDb} dB, preamp ${value.preampDb} dB"}")
            updateChain()
        }

    /** Speed and transpose (7.10): set from the handler's `playbackParameters`, kept across resets and rebuilds. */
    var playbackFx: PlaybackFx = PlaybackFx.NORMAL
        set(value) {
            if (value == field) return
            field = value
            timePitch.apply(value)
            Logger.i(TAG, "time-pitch $value")
            updateChain()
        }

    /**
     * The time-pitch unit's own latency as it reports it, in seconds, while it is in the chain (bypassed included: a
     * bypassed unit still delays the sound by it, 85 ms at 1× on the iPhone, `FX_LATENCY` self-test, 7.10b); 0 out of it.
     */
    val timePitchLatency: Double get() = if (timePitch in chain) timePitch.AUAudioUnit.latency else 0.0

    /** The units in the chain now, mix to main mixer (self-tests and the log): "eq", "time-pitch", "limiter". */
    val chainUnits: List<String> get() = chain.map(::unitName)

    /** What the time-pitch unit holds now (self-tests): rate, cents, bypassed. */
    val timePitchState: Triple<Float, Float, Boolean> get() = Triple(timePitch.rate, timePitch.pitch, timePitch.bypass)

    /** `volume × sleepFadeFactor`, on the main mixer: the decks' own volumes belong to the crossfade. */
    var outputVolume: Float = 1f
        set(value) {
            field = value
            engine.mainMixerNode.outputVolume = value
        }

    val running: Boolean get() = engine.isRunning()

    init {
        buildChain()
        observe()
    }

    fun attach(
        node: AVAudioPlayerNode,
        gain: AVAudioUnitEQ,
        format: AVAudioFormat,
    ) {
        engine.attachNode(node)
        engine.attachNode(gain)
        nodes += node
        connect(node, gain, format)
    }

    /**
     * Nothing may be sounding now (a deck stopped its node, the engine paused): takes out the units left with
     * nothing to do. Cheap when there are none.
     */
    fun settle() {
        if (chain != wantedChain() && quiet()) connectChain()
    }

    /** (Re)connects [node] → [gain] → the mixer in [format], the format of the file it is about to play. */
    fun connect(
        node: AVAudioPlayerNode,
        gain: AVAudioUnitEQ,
        format: AVAudioFormat,
    ) {
        engine.connect(node, to = gain, format = format)
        engine.connect(gain, to = mix, format = format)
    }

    /** [deck]'s loudness gain is now [db]: the limiter follows whether any deck lifts its song. */
    fun deckGain(
        deck: Any,
        db: Float,
    ) {
        if (db == 0f) deckGains.remove(deck) else deckGains[deck] = db
        updateLimiter()
    }

    private fun updateLimiter() {
        val on = deckGains.values.any { it > 0f }
        if (on == !limiter.bypass) return
        limiter.bypass = !on
        Logger.i(TAG, if (on) "limiter on (a song lifted ${deckGains.values.max()} dB)" else "limiter off (bypassed)")
        updateChain()
    }

    /** The units with work to do, in chain order. */
    private fun wantedChain(): List<AVAudioNode> =
        buildList {
            if (!equalizer.isFlat) add(eq)
            if (!playbackFx.isIdentity) add(timePitch)
            if (!limiter.bypass) add(limiter)
        }

    // No deck's node is playing, or the engine isn't running: a unit can leave without a cut being heard.
    private fun quiet(): Boolean = !engine.isRunning() || nodes.none { it.isPlaying() }

    /** A unit with work goes in now; one without leaves now if nothing is sounding, else at the next [settle]. */
    private fun updateChain() {
        val wanted = wantedChain()
        if (wanted == chain) return
        when {
            quiet() -> connectChain()
            !chain.containsAll(wanted) -> connectChain(keep = true) // live: the node plays on, nothing calls play()
        }
    }

    private fun unitName(unit: AVAudioNode): String =
        when (unit) {
            eq -> "eq"
            timePitch -> "time-pitch"
            limiter -> "limiter"
            else -> "?"
        }

    /** Attaches the effect chain to a new engine. */
    private fun buildChain() {
        mix = AVAudioMixerNode()
        eq = AVAudioUnitEQ(numberOfBands = EQ_BANDS_HZ.size.toULong())
        timePitch = AVAudioUnitTimePitch().also { it.apply(playbackFx) }
        limiter = newPeakLimiter().also { it.bypass = deckGains.values.none { db -> db > 0f } }
        chain = emptyList()
        nodes.clear()
        engine.attachNode(mix)
        engine.attachNode(eq)
        engine.attachNode(timePitch)
        engine.attachNode(limiter)
        connectChain()
    }

    /**
     * Mix → the units with work (EQ → time-pitch → limiter, in that order) → main mixer, at the output's current
     * rate; the EQ's bandwidths follow the rate. With [keep], units in the chain now stay in it even if idle
     * (something is sounding: they leave at the next [settle]).
     */
    private fun connectChain(keep: Boolean = false) {
        val rate = engine.outputNode.outputFormatForBus(0u).sampleRate.takeIf { it > 0 } ?: FALLBACK_RATE
        val format = AVAudioFormat(standardFormatWithSampleRate = rate, channels = 2u)
        if (rate != chainRate) {
            chainRate = rate
            eq.apply(equalizer, rate)
        }
        val wanted = wantedChain()
        val units = listOf(eq, timePitch, limiter).filter { it in wanted || (keep && it in chain) }
        val before = chain
        // The units going out are disconnected first: the engine still counts a replaced link as the old unit's, so
        // disconnecting its output after the new path is made cuts the new link into the main mixer (silence, and
        // the next node.play() throws "player did not see an IO cycle"; 7.14a).
        for (unit in listOf(eq, timePitch, limiter) - units.toSet()) {
            engine.disconnectNodeInput(unit)
            engine.disconnectNodeOutput(unit)
        }
        var from: AVAudioNode = mix
        for (unit in units) {
            engine.connect(from, to = unit, fromBus = 0u, toBus = 0u, format = format)
            from = unit
        }
        engine.connect(from, to = engine.mainMixerNode, fromBus = 0u, toBus = 0u, format = format)
        chain = units
        if (units != before) {
            chainVersion++
            Logger.i(TAG, "chain: mix → ${(units.map(::unitName) + "main mixer").joinToString(" → ")}")
        }
    }

    /** Starts the engine if it isn't running; false when it would not start. */
    fun ensureRunning(): Boolean {
        if (engine.isRunning()) return true
        settle()
        preferIoBuffer()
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
        settle()
    }

    fun stop() {
        if (engine.isRunning()) engine.stop()
    }

    // [IO_BUFFER_ENV] for the 7.14 runs; the session keeps it until the app quits, so asked once.
    private var ioBufferAsked = false

    private fun preferIoBuffer() {
        if (ioBufferAsked) return
        ioBufferAsked = true
        val seconds = (NSProcessInfo.processInfo.environment[IO_BUFFER_ENV] as? String)?.toDoubleOrNull() ?: return
        val session = AVAudioSession.sharedInstance()
        call("preferred I/O buffer $seconds s") { session.setPreferredIOBufferDuration(seconds, it) }
        Logger.i(TAG, "I/O buffer asked $seconds s ($IO_BUFFER_ENV), session now ${(session.IOBufferDuration * 1000).roundToLong()} ms")
    }

    /** After a media services reset: the old engine is gone, so a new one with the same settings. */
    fun rebuild() {
        Logger.w(TAG, "engine rebuilt (media services reset)")
        forget()
        runCatching { engine.stop() }
        engine = AVAudioEngine()
        engine.mainMixerNode.outputVolume = outputVolume
        chainRate = 0.0
        buildChain()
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
        connectChain()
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
 *
 * Gapless (7.8b): [queueNext] schedules the next song's file on the same node straight after the last frame of a
 * complete song, sample for sample. When this song's last frames have been played back, the queued song becomes
 * the deck's song in place ([onJoin], with the frame the old one ended on): the node never stops, its player time
 * goes on, and the new song's frame 0 is where the old song ended. Anything that stops the node (a seek, a reset,
 * [clear], [dropQueued]) drops the queued song; the node can't unschedule one segment.
 *
 * Crossfade (7.11): a second deck [cue]s the next song without playing, [playAt] starts it at a host time worked out
 * with [hostTimeAt] from the first deck's frame, and [volume] (the node's own, never the user's) carries the ramp.
 */
@OptIn(ExperimentalForeignApi::class)
internal class Deck(
    private val graph: AudioGraph,
    private val onChange: (Deck) -> Unit,
    private val onJoin: (Deck, endFrame: Long) -> Unit = { _, _ -> },
) {
    /** The node's own volume: the crossfade ramp's (the user's volume is on the main mixer). Kept across a new node. */
    var volume: Float = 1f
        set(value) {
            field = value
            node.volume = value
        }

    /** Source frames per output frame (time-pitch, 7.10): the latency downstream counts in source frames at this rate. */
    var rate: Double = 1.0
        set(value) {
            if (value == field) return
            field = value
            latencyMark = null // the unit's latency changes with its bypass, and the log line says the rate
            loggedLatencyMs = -1
        }

    /**
     * The song's loudness gain in dB (7.12, 0 = as it is) on the deck's own gain unit, kept across a new node. Set
     * per song by the adapter; a gapless join changes it when the next song becomes the deck's ([onJoin]).
     */
    var gainDb: Float = 0f
        set(value) {
            if (value == field) return
            field = value
            gain.setGainDb(value)
            graph.deckGain(this, value)
        }

    /** The song (video id) whose loudness [gainDb] carries, set by the adapter; null after [clear]. */
    var loudnessId: String? = null

    private var node = AVAudioPlayerNode()
    private var gain = newGainUnit(0f)
    private var format: AVAudioFormat = AVAudioFormat(standardFormatWithSampleRate = 44_100.0, channels = 2u)
    private var file: AVAudioFile? = null
    private var generation = 0

    // The node's player time 0 is this frame of the song (negative after a gapless join); the position never reads
    // before [floor] (the frame started from).
    private var base = 0L
    private var floor = 0L
    private var scheduledEnd = 0L
    private var lastPosition = 0L
    private var wantPlaying = false

    // The next song, scheduled after this one's last frame; [song] tells the two songs' segments apart.
    private class Queued(
        val file: AVAudioFile,
        val complete: Boolean,
        /** The node's player time at which its frame 0 plays. */
        val offset: Long,
    )

    private var queued: Queued? = null
    private var song = 0

    // Rendered → heard, in seconds of output, read again at most once a second and after every reset.
    private var latency = 0.0
    private var latencyMark: TimeSource.Monotonic.ValueTimeMark? = null
    private var loggedLatencyMs = -1L
    private var latencyChain = -1

    /** The file holds the whole song. */
    var complete = false
        private set

    /** Played its last frame. */
    var ended = false
        private set

    /** Nothing scheduled ahead: waiting for the fetch (or for the first file). */
    var dry = true
        private set

    /** When a deck with a song went dry (ran out mid-song or seeked past the fetched part), for the resume line. */
    private var dryMark: TimeSource.Monotonic.ValueTimeMark? = null

    val hasSource: Boolean get() = file != null

    /** A next song is scheduled after this one. */
    val hasQueued: Boolean get() = queued != null

    /** Times the node was stopped (a seek, a load, a reset): a gapless join leaves it as it was (self-tests). */
    val stops: Int get() = generation

    /** The node is connected in [format]: a file in another one can't be queued after this song. */
    fun plays(format: AVAudioFormat): Boolean = format == this.format

    fun formatDescription(format: AVAudioFormat = this.format): String = "${format.sampleRate.toInt()} Hz, ${format.channelCount} ch"
    val sampleRate: Double get() = format.sampleRate
    val playableFrames: Long get() = file?.length ?: 0L

    init {
        graph.attach(node, gain, format)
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
            graph.connect(node, gain, format)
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
        onChange(this)
    }

    /**
     * Schedules [file], the next song, straight after this song's last frame. Only when this song is complete and
     * all scheduled, nothing is queued yet, and [file] has this deck's format (a node plays one format); false
     * otherwise, and the next song loads as usual when this one ends.
     */
    fun queueNext(
        file: AVAudioFile,
        complete: Boolean,
    ): Boolean {
        val current = this.file ?: return false
        if (!this.complete || ended || dry || queued != null || scheduledEnd < current.length) return false
        if (file.processingFormat != format || file.length <= 0) return false
        val next = Queued(file, complete, offset = scheduledEnd - base)
        queued = next
        schedule(file, 0, file.length, song + 1)
        Logger.i(TAG, "deck: next song queued after frame $scheduledEnd, ${msFor(file.length)} ms${if (complete) " (whole)" else ""}")
        return true
    }

    /**
     * Unschedules the queued song (the next changed): the node restarts on this song at the frame it was rendering,
     * so nothing heard is played twice.
     */
    fun dropQueued() {
        if (queued == null) return
        val at = renderedFrame() ?: lastPosition
        Logger.i(TAG, "deck: queued next song dropped at ${msFor(at)} ms")
        restartAt(at.coerceIn(0, scheduledEnd))
    }

    fun seek(frame: Long) {
        if (file == null) return
        restartAt(frame.coerceAtLeast(0))
    }

    /** A new song from its first frame, scheduled but not playing: the next song of a crossfade, until [playAt]. */
    fun cue(
        file: AVAudioFile,
        complete: Boolean,
    ) {
        wantPlaying = false
        load(file, complete, 0)
    }

    /**
     * Starts a [cue]d song when the output reaches [hostTime] (now when null), on the sample whatever the main thread
     * is doing; false when there is nothing scheduled or the engine would not start.
     */
    fun playAt(hostTime: ULong?): Boolean {
        wantPlaying = true
        if (file == null || ended || dry) return false
        if (!graph.ensureRunning()) return false
        if (hostTime == null) node.play() else node.playAtTime(AVAudioTime(hostTime = hostTime))
        return true
    }

    /**
     * The host time at which the node will render [frame] of this song, from its last render (the node's player time
     * runs at the file's rate times [rate]); null when the node isn't rendering or [frame] is already past.
     */
    fun hostTimeAt(frame: Long): ULong? {
        val nodeTime = node.lastRenderTime ?: return null
        if (!nodeTime.hostTimeValid) return null
        val playerTime = node.playerTimeForNodeTime(nodeTime) ?: return null
        if (!playerTime.sampleTimeValid || playerTime.sampleTime < 0) return null
        val ahead = frame - (base + playerTime.sampleTime)
        if (ahead <= 0) return null
        return nodeTime.hostTime + AVAudioTime.hostTimeForSeconds(ahead / (sampleRate * rate))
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
            node.volume = volume
            gain = newGainUnit(gainDb)
            graph.attach(node, gain, format)
        } else {
            graph.connect(node, gain, format)
        }
        latencyMark = null
        if (file != null) restartAt(lastPosition, play = false)
    }

    fun pause() {
        wantPlaying = false
        positionFrames()
        node.pause()
    }

    /** Drops the song (and its gain). */
    fun clear() {
        stopNode()
        loudnessId = null
        gainDb = 0f
        file = null
        complete = false
        ended = false
        dry = true
        dryMark = null
        base = 0
        floor = 0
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
        lastPosition = (base + playerTime.sampleTime - behind).coerceAtMost(scheduledEnd).coerceAtLeast(floor)
        return lastPosition
    }

    /** The frame the node is rendering (ahead of the heard one by the latency), or null when it isn't. */
    fun renderedFrame(): Long? {
        val nodeTime = node.lastRenderTime ?: return null
        val playerTime = node.playerTimeForNodeTime(nodeTime) ?: return null
        if (!playerTime.sampleTimeValid || playerTime.sampleTime < 0) return null
        return base + playerTime.sampleTime
    }

    /**
     * Seconds from the node's render to the ear: the node's `outputPresentationLatency` (the units downstream and
     * the output, Bluetooth included) plus the I/O buffer. The node's figure already holds the time-pitch unit's own
     * latency, bypassed or not, and follows it with the speed (iPhone, 7.10b `FX_LATENCY`: node 101 = output 16 +
     * unit 85 ms at 1×, 87 at 1.5×, 115 at 0.75×; the tone came out 84 ms after the node rendered it, bypassed too),
     * so it is not added again. When the node reads 0: the session's `outputLatency` plus the unit's latency.
     * Logged with its parts whenever it moves by 5 ms or more (a new route, a new speed).
     */
    private fun heardLatency(): Double {
        if (latencyChain != graph.chainVersion) latencyMark = null // a unit went in or out (its latency with it)
        latencyChain = graph.chainVersion
        latencyMark?.let { if (it.elapsedNow().inWholeMilliseconds < LATENCY_REFRESH_MS) return latency }
        latencyMark = TimeSource.Monotonic.markNow()
        val session = AVAudioSession.sharedInstance()
        val nodeLatency = node.outputPresentationLatency
        val sessionOutput = session.outputLatency
        val io = session.IOBufferDuration
        val fromNode = nodeLatency > 0
        val unit = graph.timePitchLatency
        latency = ((if (fromNode) nodeLatency else sessionOutput + unit) + io).coerceAtLeast(0.0)
        val ms = (latency * 1000).roundToLong()
        if (loggedLatencyMs < 0 || abs(ms - loggedLatencyMs) >= LATENCY_LOG_STEP_MS) {
            loggedLatencyMs = ms
            Logger.i(
                TAG,
                "heard latency $ms ms (${if (fromNode) "node" else "session output + time-pitch"} + I/O buffer): " +
                    "node ${(nodeLatency * 1000).roundToLong()} ms, output node ${(graph.engine.outputNode.presentationLatency * 1000).roundToLong()} ms, " +
                    "session output ${(sessionOutput * 1000).roundToLong()} ms, I/O buffer ${(io * 1000).roundToLong()} ms, " +
                    "time-pitch ${(unit * 1000).roundToLong()} ms, rate $rate, chain ${graph.chainUnits.ifEmpty { listOf("none") }}, " +
                    "route ${graph.outputDescription()}",
            )
        }
        return latency
    }

    fun framesFor(ms: Long): Long = (ms * sampleRate / 1000).toLong()

    fun msFor(frames: Long): Long = (frames * 1000 / sampleRate).toLong()

    private fun stopNode() {
        generation++
        queued = null
        node.stop()
        graph.settle() // an idle unit can leave the chain while nothing plays
    }

    /** Player time 0 at [frame]: schedules from there and plays if asked to. The node is stopped. */
    private fun restartAt(
        frame: Long,
        play: Boolean = wantPlaying,
    ) {
        stopNode()
        base = frame
        floor = frame
        scheduledEnd = frame
        lastPosition = frame
        ended = false
        dry = true
        val file = file ?: return
        if (complete && frame >= file.length) {
            ended = true
            onChange(this)
            return
        }
        scheduleMore()
        if (dry && !complete && dryMark == null) {
            dryMark = TimeSource.Monotonic.markNow()
            Logger.i(TAG, "deck: dry at ${msFor(frame)} ms (past the fetched part, ${msFor(file.length)} ms on disk)")
        }
        if (play && !dry && graph.ensureRunning()) node.play()
    }

    private fun scheduleMore() {
        val file = file ?: return
        val start = scheduledEnd
        val end = file.length
        if (end <= start) return
        schedule(file, start, end, song)
        scheduledEnd = end
        dry = false
        dryMark?.let {
            dryMark = null
            Logger.i(TAG, "deck: resumed after ${it.elapsedNow().inWholeMilliseconds} ms dry, at ${msFor(start)} ms")
        }
    }

    /** Frames [start] to [end] of [file], after whatever is scheduled; the completion says which [forSong] it was. */
    private fun schedule(
        file: AVAudioFile,
        start: Long,
        end: Long,
        forSong: Int,
    ) {
        val gen = generation
        node.scheduleSegment(
            file,
            startingFrame = start,
            frameCount = (end - start).toUInt(),
            atTime = null,
            completionCallbackType = AVAudioPlayerNodeCompletionDataPlayedBack,
        ) { _ ->
            dispatch_async(dispatch_get_main_queue()) { segmentPlayed(gen, forSong, end) }
        }
    }

    private fun segmentPlayed(
        gen: Int,
        forSong: Int,
        end: Long,
    ) {
        if (gen != generation || forSong != song || end != scheduledEnd) return
        val file = file ?: return
        if (complete && end >= file.length) {
            queued?.let { return join(it, end) }
            ended = true
            Logger.i(TAG, "deck: played to the end, frame $end")
        } else {
            dry = true
            dryMark = TimeSource.Monotonic.markNow()
            Logger.i(TAG, "deck: ran dry at ${msFor(end)} ms (fetch behind)")
        }
        positionFrames()
        onChange(this)
    }

    /** This song's last frame has been heard: the queued one, already playing on the node, is the deck's song now. */
    private fun join(
        next: Queued,
        endFrame: Long,
    ) {
        queued = null
        song++
        file = next.file
        complete = next.complete
        base = -next.offset
        floor = 0
        scheduledEnd = next.file.length
        lastPosition = 0
        ended = false
        dry = false
        Logger.i(TAG, "deck: gapless join at frame $endFrame (${msFor(endFrame)} ms)")
        onJoin(this, endFrame)
        onChange(this)
    }
}

/** Milliseconds from now to [hostTime], 0 when it has passed (the uptime clock is the host clock in seconds). */
internal fun msUntilHostTime(hostTime: ULong): Long {
    val ms = (AVAudioTime.secondsForHostTime(hostTime) - NSProcessInfo.processInfo.systemUptime) * 1000
    return ms.roundToLong().coerceAtLeast(0)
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
