package com.simohypers.limusic.data.mediaservice.engine

import com.simohypers.limusic.common.MERGING_DATA_TYPE
import com.simohypers.limusic.data.mediaservice.urlDuration
import com.simohypers.limusic.data.download.DownloadFiles
import com.simohypers.limusic.data.mediaservice.PlaybackAudioSession
import com.simohypers.limusic.data.mediaservice.StreamUrlResolver
import com.simohypers.limusic.domain.data.player.GenericMediaItem
import com.simohypers.limusic.domain.data.player.GenericPlaybackParameters
import com.simohypers.limusic.domain.data.player.LiveStreamRegistry
import com.simohypers.limusic.domain.data.player.PlayerConstants
import com.simohypers.limusic.domain.data.player.PlayerError
import com.simohypers.limusic.domain.mediaservice.player.MediaPlayerInterface
import com.simohypers.limusic.domain.mediaservice.player.MediaPlayerListener
import com.simohypers.limusic.ktorext.getEngine
import com.simohypers.limusic.logger.Logger
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import platform.AVFAudio.AVAudioEngineConfigurationChangeNotification
import platform.AVFAudio.AVAudioFile
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionInterruptionNotification
import platform.AVFAudio.AVAudioSessionInterruptionOptionKey
import platform.AVFAudio.AVAudioSessionInterruptionOptionShouldResume
import platform.AVFAudio.AVAudioSessionInterruptionTypeBegan
import platform.AVFAudio.AVAudioSessionInterruptionTypeEnded
import platform.AVFAudio.AVAudioSessionInterruptionTypeKey
import platform.AVFAudio.AVAudioSessionMediaServicesWereResetNotification
import platform.AVFAudio.AVAudioSessionRouteChangeNotification
import platform.AVFAudio.AVAudioSessionRouteChangeReasonKey
import platform.AVFAudio.AVAudioSessionRouteChangeReasonOldDeviceUnavailable
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import kotlin.time.TimeSource

private const val TAG = "Engine"

/**
 * The Advanced player (docs/audio-engine.md): `AVAudioEngine` on local files filled fragment by fragment, behind
 * the same [MediaPlayerInterface] as AvPlayerAdapter, so the shared handler needs no change. The playlist is an
 * [EngineQueue] (a copy of AvPlayerAdapter's), one [Deck] plays the current song from its [TrackSource]: the engine
 * cache's whole file, a download, or the stream as it arrives.
 *
 * As with AvPlayerAdapter everything runs on the main thread; state, playing and loading are reported by a 250 ms
 * poll and on deck events. The position is the deck's heard frame. Length: the URL's `dur` (or a `.dur` file), else
 * the file's own once complete; the song ends when its last frame has been played back, at the file's real end.
 * Running dry (the fetch behind playback) reads BUFFERING until the next fragment lands.
 *
 * Live broadcasts and HLS audio fallbacks play on a [StreamDeck] (AVPlayer, effects off) instead, while the engine
 * stops; the same queue, state and errors apply.
 *
 * Session and system (7.6): the engine runs between songs while playing and is paused a second after playback
 * stops. When it stops under us (an interruption, a route or format change) or dies (media services reset), the deck
 * reschedules from the frame last heard and plays again only if it was playing; headphones out still pauses
 * (PlaybackAudioSession's `onOutputLost`).
 *
 * Prefetch (7.8a): [NextPrefetch] resolves the next song and fetches its head while this one plays, so it starts from
 * disk; the network bytes of each song are logged when it leaves the deck (`bytes <id>: …`, P8).
 *
 * Gapless (7.8b): once the current song is all on disk, the next one's frames already on disk (its prefetched head,
 * engine cache file or download) are scheduled on the same deck after its last frame ([syncGapless]); the song
 * changes (`onMediaItemTransition(AUTO)`) when that last frame has been played back, and the next one's fetch goes
 * on from its head as in any load ([onDeckJoined]). A next that changes, a seek, a skip or a new queue before then
 * drops what was queued; a seek re-queues it. Otherwise (no head in time, another format) the next loads cold.
 *
 * Equalizer (7.9): [setEqualizer] sets the graph's `AVAudioUnitEQ` (bypassed when flat); the stream deck plays
 * without it, as Android skips effects for live and HLS.
 *
 * Speed and pitch (7.10): [playbackParameters] sets the graph's `AVAudioUnitTimePitch` (bypassed at 1× and 0 cents);
 * the deck's position stays in song time and its latency correction scales with the speed. The stream deck plays at
 * the speed without transpose, as Standard does. No crossfade yet.
 */
@OptIn(ExperimentalForeignApi::class)
class EnginePlayerAdapter(
    private val resolver: StreamUrlResolver,
) : MediaPlayerInterface {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val listeners = mutableListOf<MediaPlayerListener>()
    private val http =
        HttpClient(getEngine()) {
            expectSuccess = false
            install(HttpTimeout) {
                connectTimeoutMillis = 20_000
                socketTimeoutMillis = 30_000
            }
        }
    private val fetcher = RangeFetcher(http, TAG)
    private val cache = EngineCache.shared
    private val graph = AudioGraph { rebuilt -> onEngineReset(rebuilt) }
    private val deck = Deck(graph, onChange = { onDeckChange() }, onJoin = { onDeckJoined(it) })
    private val stream = StreamDeck { onStreamChange() }
    private val prefetch = NextPrefetch(resolver, fetcher, cache, scope)

    // The current song plays on [stream] (HLS/live), not on [deck].
    private var onStream = false
    private val queue = EngineQueue()

    // Set when an interruption (a call, Siri, another app) paused us while playing.
    private var resumeAfterInterruption = false
    private val audioSession =
        PlaybackAudioSession(
            onInterruptionBegan = {
                if (playWhenReady) {
                    resumeAfterInterruption = true
                    playWhenReady = false
                }
            },
            onInterruptionEnded = { shouldResume ->
                val resume = resumeAfterInterruption && shouldResume
                resumeAfterInterruption = false
                if (resume) playWhenReady = true
            },
            onOutputLost = { playWhenReady = false },
            onMediaServicesReset = { onMediaServicesReset() },
        )

    // Pauses the engine a second after playback stopped; resumes the deck after a route change has settled.
    private var idleJob: Job? = null
    private var resumeJob: Job? = null

    private var loadJob: Job? = null
    private var loadedItem: GenericMediaItem? = null
    private var source: TrackSource? = null
    private var retried = false
    private var failed = false
    private var ended = false
    private var lengthMs = 0L
    private var pendingSeekMs = 0L

    // Start timing for the log: tap → resolved → first file open → first frame heard.
    private var startMark = TimeSource.Monotonic.markNow()
    private var resolveMs = -1L
    private var firstFileMs = -1L
    private var firstFileKb = 0L
    private var startFrameMs = 0L
    private var startLogged = true

    // Network bytes of the loaded song from earlier sources (a retry) and its prefetched head, for the per-song log.
    private var songBytes = 0L
    private var songHead: ProgressiveFetch? = null

    /** The last per-song `bytes` line: the song and its network bytes, for self-tests (P8). */
    var lastSongBytes: Pair<String, Long>? = null
        private set

    // Gapless: the next song queued on the deck, the open of its file in flight, a next refused (another format).
    private var gaplessFor: String? = null
    private var gaplessReady: NextPrefetch.Ready? = null
    private var gaplessJob: Job? = null
    private var gaplessJobFor: String? = null
    private var gaplessRefused: String? = null
    // The loaded song was joined on gaplessly from this (head, engine cache, downloaded file): no resolve, no open.
    private var joinedOrigin: String? = null

    private var lastState = PlayerConstants.STATE_IDLE
    private var lastPlaying = false
    private var lastLoading = false

    init {
        scope.launch {
            while (isActive) {
                poll()
                delay(250)
            }
        }
    }

    // Playback control

    override fun play() {
        playWhenReady = true
    }

    override fun pause() {
        playWhenReady = false
    }

    override fun stop() {
        playWhenReady = false
        prefetch.drop()
        unload()
        graph.stop()
        audioSession.deactivate()
    }

    override fun seekTo(positionMs: Long) {
        val target = positionMs.coerceAtLeast(0)
        ended = false
        if (onStream) {
            stream.seek(target)
            listeners.forEach { it.onSeeked(target) }
            poll()
            return
        }
        if (!deck.hasSource) {
            pendingSeekMs = target
            if (loadedItem == null && currentMediaItem != null) load()
            poll()
            return
        }
        deck.seek(deck.framesFor(target))
        listeners.forEach { it.onSeeked(target) }
        poll()
    }

    override fun seekTo(
        mediaItemIndex: Int,
        positionMs: Long,
    ) {
        if (mediaItemIndex !in queue.items.indices) return
        if (mediaItemIndex == queue.index && loadedItem == queue.items[mediaItemIndex]) {
            seekTo(positionMs)
            return
        }
        moveTo(mediaItemIndex, positionMs, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_SEEK)
    }

    override fun seekBack() = seekTo((currentPosition - SEEK_STEP_MS).coerceAtLeast(0))

    override fun seekForward() = seekTo(currentPosition + SEEK_STEP_MS)

    override fun seekToNext() {
        queue.next()?.let { moveTo(it, 0, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_SEEK) }
    }

    override fun seekToPrevious() {
        if (currentPosition > PREVIOUS_THRESHOLD_MS || !hasPreviousMediaItem()) seekTo(0) else seekToPreviousMediaItem()
    }

    override fun seekToPreviousMediaItem() {
        queue.previous()?.let { moveTo(it, 0, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_SEEK) }
    }

    override fun prepare() {
        if (loadedItem == null && currentMediaItem != null) load()
    }

    // Media item management

    override fun setMediaItem(mediaItem: GenericMediaItem) {
        queue.setAll(listOf(mediaItem), 0)
        notifyTimeline()
        unload()
        listeners.forEach { it.onMediaItemTransition(mediaItem, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) }
    }

    override fun addMediaItem(mediaItem: GenericMediaItem) = addMediaItem(queue.items.size, mediaItem)

    override fun addMediaItem(
        index: Int,
        mediaItem: GenericMediaItem,
    ) {
        val wasEmpty = queue.add(index, mediaItem)
        notifyTimeline()
        if (wasEmpty) {
            listeners.forEach { it.onMediaItemTransition(mediaItem, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) }
        }
    }

    override fun removeMediaItem(index: Int) {
        if (index !in queue.items.indices) return
        val removingCurrent = queue.remove(index)
        notifyTimeline()
        if (removingCurrent) {
            if (queue.items.isEmpty()) {
                unload()
                listeners.forEach { it.onMediaItemTransition(null, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) }
            } else {
                moveTo(queue.index.coerceAtMost(queue.items.lastIndex), 0, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED, force = true)
            }
        }
    }

    override fun moveMediaItem(
        fromIndex: Int,
        toIndex: Int,
    ) {
        if (fromIndex !in queue.items.indices || toIndex !in queue.items.indices || fromIndex == toIndex) return
        queue.move(fromIndex, toIndex)
        notifyTimeline()
    }

    /** As AvPlayerAdapter.setQueue: the loaded song keeps playing while it is still the current one. */
    override fun setQueue(
        items: List<GenericMediaItem>,
        currentIndex: Int,
        startPositionMs: Long,
        reload: Boolean,
        playWhenReady: Boolean?,
    ) {
        if (currentIndex !in items.indices) return
        val playingId = loadedItem?.mediaId
        queue.setAll(items, currentIndex)
        notifyTimeline()
        if (reload || items[currentIndex].mediaId != playingId) {
            moveTo(currentIndex, startPositionMs, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED, force = true)
        } else {
            loadedItem = items[currentIndex]
        }
        playWhenReady?.let { this.playWhenReady = it }
    }

    override fun clearMediaItems() {
        queue.clear()
        unload()
        notifyTimeline()
        listeners.forEach { it.onMediaItemTransition(null, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) }
    }

    override fun replaceMediaItem(
        index: Int,
        mediaItem: GenericMediaItem,
    ) {
        if (index !in queue.items.indices) return
        val old = queue.items[index]
        queue.items[index] = mediaItem
        notifyTimeline()
        if (index == queue.index && old.mediaId != mediaItem.mediaId) {
            moveTo(index, 0, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED, force = true)
        } else if (index == queue.index) {
            loadedItem = mediaItem
        }
    }

    override fun getMediaItemAt(index: Int): GenericMediaItem? = queue.items.getOrNull(index)

    override fun getCurrentMediaTimeLine(): List<GenericMediaItem> = queue.items.toList()

    override fun getUnshuffledIndex(shuffledIndex: Int): Int = queue.unshuffled(shuffledIndex)

    // Playback state

    override val isPlaying: Boolean
        get() =
            if (onStream) {
                playWhenReady && stream.isPlaying && !ended
            } else {
                playWhenReady && deck.hasSource && !deck.dry && !deck.ended && !ended && graph.running
            }

    override val currentPosition: Long
        get() {
            if (onStream) return stream.positionMs().let { ms -> duration.takeIf { it > 0 }?.let(ms::coerceAtMost) ?: ms }
            if (!deck.hasSource) return pendingSeekMs
            val ms = deck.msFor(deck.positionFrames())
            val total = duration
            return if (total > 0) ms.coerceAtMost(total) else ms
        }

    override val duration: Long
        get() =
            when {
                lengthMs > 0 -> lengthMs
                onStream -> stream.durationMs().takeIf { it > 0 } ?: TIME_UNSET
                deck.complete -> deck.msFor(deck.playableFrames)
                else -> TIME_UNSET
            }

    override val bufferedPosition: Long
        get() {
            if (onStream) return stream.bufferedMs().let { ms -> duration.takeIf { it > 0 }?.let(ms::coerceAtMost) ?: ms }
            if (!deck.hasSource) return 0
            val end = deck.msFor(deck.playableFrames)
            val total = duration
            return if (total > 0) end.coerceAtMost(total) else end
        }

    override val bufferedPercentage: Int
        get() = duration.takeIf { it > 0 }?.let { (bufferedPosition * 100 / it).toInt().coerceIn(0, 100) } ?: 0

    override val currentMediaItem: GenericMediaItem? get() = queue.current
    override val currentMediaItemIndex: Int get() = queue.index
    override val mediaItemCount: Int get() = queue.items.size
    override val contentPosition: Long get() = currentPosition
    override val playbackState: Int get() = computeState()

    override fun hasNextMediaItem(): Boolean = queue.next() != null

    override fun hasPreviousMediaItem(): Boolean = queue.previous() != null

    // Playback modes

    override var shuffleModeEnabled: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            queue.shuffle = value
            val list = queue.playOrder()
            listeners.forEach { it.onShuffleModeEnabledChanged(value, list) }
            notifyTimeline()
        }

    override var repeatMode: Int = PlayerConstants.REPEAT_MODE_OFF
        set(value) {
            if (field == value) return
            field = value
            queue.repeatMode = value
            syncGapless()
            listeners.forEach { it.onRepeatModeChanged(value) }
        }

    override var playWhenReady: Boolean = false
        set(value) {
            field = value
            if (value) {
                resumeAfterInterruption = false
                idleJob?.cancel()
                audioSession.activate()
                if (ended) {
                    ended = false
                    if (onStream) stream.seek(0) else deck.seek(0)
                }
                if (loadedItem == null && currentMediaItem != null) load()
                if (onStream) {
                    stream.play()
                } else if (!deck.play()) {
                    reportError(ERROR_PLAYBACK_FAILED, "ERROR_CODE_AUDIO_TRACK_INIT_FAILED", "The audio engine would not start")
                }
            } else {
                resumeJob?.cancel()
                deck.pause()
                stream.pause()
                scheduleEngineIdle()
            }
            poll()
        }

    // The handler sets this from an IO thread; the graph is main-thread only, and launches on Main run in order.
    override var playbackParameters: GenericPlaybackParameters = GenericPlaybackParameters.DEFAULT
        set(value) {
            field = value
            val fx = PlaybackFx.of(value)
            scope.launch {
                graph.playbackFx = fx
                deck.rate = fx.speed.toDouble()
                stream.speed = fx.speed
            }
        }

    override val audioSessionId: Int = PlayerConstants.AUDIO_SESSION_ID_UNSET

    // The handler collects the setting on an IO thread; the graph is main-thread only. Launches on Main run in order,
    // so the last curve sent is the one that stays.
    override fun setEqualizer(
        bandsDb: List<Float>,
        preampDb: Float,
    ) {
        val curve = EqCurve(bandsDb, preampDb)
        scope.launch { graph.equalizer = curve }
    }

    override var volume: Float = 1f
        set(value) {
            field = value.coerceIn(0f, 1f)
            applyVolume()
            listeners.forEach { it.onVolumeChanged(field) }
        }

    override var sleepFadeFactor: Float = 1f
        set(value) {
            field = value.coerceIn(0f, 1f)
            applyVolume()
        }

    // Crossfade (7.11) and skip silence (7.13, skipped) not yet; kept so callers can set them.
    override var crossfadeSuppressed: Boolean = false
    override var albumTrackIds: Set<String> = emptySet()
    override var skipSilenceEnabled: Boolean = false

    override fun addListener(listener: MediaPlayerListener) {
        listeners.add(listener)
    }

    override fun removeListener(listener: MediaPlayerListener) {
        listeners.remove(listener)
    }

    override fun release() {
        prefetch.drop()
        unload()
        listeners.clear()
        scope.cancel()
        stream.clear()
        graph.release()
        audioSession.release()
        http.close()
    }

    /** The engine's view of the current song, for self-tests and logs. */
    fun diagnostics(): String =
        if (onStream) {
            "engine: stream deck (HLS/live), position ${stream.positionMs()} ms, buffered ${stream.bufferedMs()} ms, " +
                "duration ${stream.durationMs()} ms, waiting ${stream.waiting}, ended ${stream.ended}, engine running ${graph.running}"
        } else {
            "engine: ${source?.origin ?: "no source"}, playable ${deck.msFor(deck.playableFrames)} ms" +
                "${if (deck.complete) " (complete)" else ""}, dry ${deck.dry}, ended ${deck.ended}, running ${graph.running}"
        }

    /** The time-pitch unit's rate, cents and bypass as it holds them now (self-tests). */
    val timePitchState: Triple<Float, Float, Boolean> get() = graph.timePitchState

    /** The engine's I/O is running (for self-tests). */
    val engineRunning: Boolean get() = graph.running

    /** The next song's id once the prefetch has its URL (or cached file), and once its head is on disk (self-tests). */
    val prefetchResolvedId: String? get() = prefetch.resolvedId
    val prefetchHeadId: String? get() = prefetch.headId

    /** The last start of a song, as the `engine start` line logs it (self-tests); [gapless] when it was joined on. */
    class StartInfo(
        val mediaId: String,
        val resolveMs: Long,
        val firstFileMs: Long,
        val firstFileKb: Long,
        val origin: String,
        val gapless: Boolean = false,
    )

    var lastStart: StartInfo? = null
        private set

    /** The next song's id while it is queued on the deck after the current one (self-tests). */
    val gaplessQueuedId: String? get() = gaplessFor?.takeIf { deck.hasQueued }

    /** Times the deck's node was stopped: unchanged across a gapless join (self-tests). */
    val deckStops: Int get() = deck.stops

    /** The last gapless join: the song that ended, the one joined on, and the frame the first ended on (self-tests). */
    class JoinInfo(
        val fromId: String,
        val toId: String,
        val endFrame: Long,
        val endMs: Long,
        val origin: String,
    )

    var lastJoin: JoinInfo? = null
        private set

    /** What iOS does around the engine, for self-tests (`EngineSessionSelfTest`); posted as iOS posts them. */
    enum class SimulatedEvent { INTERRUPTION_BEGAN, INTERRUPTION_ENDED, CONFIGURATION_CHANGE, OUTPUT_LOST, MEDIA_SERVICES_RESET }

    fun simulate(event: SimulatedEvent) {
        val center = NSNotificationCenter.defaultCenter
        val session = AVAudioSession.sharedInstance()
        Logger.i(TAG, "simulated $event")
        when (event) {
            SimulatedEvent.INTERRUPTION_BEGAN -> {
                graph.stop()
                center.postNotificationName(
                    AVAudioSessionInterruptionNotification,
                    session,
                    mapOf<Any?, Any?>(AVAudioSessionInterruptionTypeKey to NSNumber(unsignedLong = AVAudioSessionInterruptionTypeBegan)),
                )
            }
            SimulatedEvent.INTERRUPTION_ENDED ->
                center.postNotificationName(
                    AVAudioSessionInterruptionNotification,
                    session,
                    mapOf<Any?, Any?>(
                        AVAudioSessionInterruptionTypeKey to NSNumber(unsignedLong = AVAudioSessionInterruptionTypeEnded),
                        AVAudioSessionInterruptionOptionKey to NSNumber(unsignedLong = AVAudioSessionInterruptionOptionShouldResume),
                    ),
                )
            SimulatedEvent.CONFIGURATION_CHANGE -> {
                graph.stop()
                center.postNotificationName(AVAudioEngineConfigurationChangeNotification, graph.engine)
            }
            SimulatedEvent.OUTPUT_LOST ->
                center.postNotificationName(
                    AVAudioSessionRouteChangeNotification,
                    session,
                    mapOf<Any?, Any?>(
                        AVAudioSessionRouteChangeReasonKey to NSNumber(unsignedLong = AVAudioSessionRouteChangeReasonOldDeviceUnavailable),
                    ),
                )
            SimulatedEvent.MEDIA_SERVICES_RESET -> center.postNotificationName(AVAudioSessionMediaServicesWereResetNotification, session)
        }
    }

    // Internals

    /** Nothing to play for a second: pause the engine so a paused app has no audio I/O (AVPlayer costs nothing then). */
    private fun scheduleEngineIdle() {
        idleJob?.cancel()
        idleJob =
            scope.launch {
                delay(ENGINE_IDLE_MS)
                if (!playWhenReady || ended || failed) graph.pause()
            }
    }

    /**
     * The graph was connected again after iOS stopped the engine (route or format change) or rebuilt it (media
     * services reset): the deck has rescheduled from the frame last heard. Playing resumes after a short wait, so
     * that headphones pulled out (whose route change pauses us) don't play a moment on the speaker.
     */
    private fun onEngineReset(rebuilt: Boolean) {
        deck.reattach(rebuilt)
        applyVolume()
        resumeJob?.cancel()
        if (onStream) return
        resumeJob =
            scope.launch {
                delay(ROUTE_SETTLE_MS)
                if (playWhenReady && !ended && !failed) {
                    audioSession.activate()
                    if (!deck.play()) {
                        reportError(ERROR_PLAYBACK_FAILED, "ERROR_CODE_AUDIO_TRACK_INIT_FAILED", "The audio engine would not start")
                        return@launch
                    }
                }
                poll()
            }
        poll()
    }

    /** mediaserverd restarted: a new engine (and a new AVPlayer for the stream deck), same song, same place. */
    private fun onMediaServicesReset() {
        graph.rebuild()
        if (onStream && loadedItem != null) {
            val live = LiveStreamRegistry.isLive(loadedItem!!.mediaId.removePrefix(MERGING_DATA_TYPE.VIDEO))
            pendingSeekMs = if (live) 0 else stream.positionMs()
            stream.rebuild()
            applyVolume()
            if (playWhenReady) audioSession.activate()
            load()
        }
    }

    private fun applyVolume() {
        graph.outputVolume = volume * sleepFadeFactor
        stream.volume = volume * sleepFadeFactor
    }

    private fun moveTo(
        newIndex: Int,
        positionMs: Long,
        reason: Int,
        force: Boolean = false,
    ) {
        if (newIndex !in queue.items.indices) return
        if (newIndex == queue.index && !force && loadedItem == queue.items[newIndex]) {
            seekTo(positionMs)
            return
        }
        queue.index = newIndex
        unload()
        pendingSeekMs = positionMs.coerceAtLeast(0)
        listeners.forEach { it.onMediaItemTransition(queue.items[newIndex], reason) }
        if (playWhenReady) load()
        poll()
    }

    /** Drops the current song from the deck; the playlist and its index stay, and so does the engine. */
    private fun unload() {
        logSongBytes()
        loadJob?.cancel()
        loadJob = null
        loadedItem = null
        source = null
        retried = false
        failed = false
        ended = false
        lengthMs = 0
        pendingSeekMs = 0
        startLogged = true
        songBytes = 0
        songHead = null
        forgetGapless()
        deck.clear()
        stream.clear()
        onStream = false
        poll()
    }

    /**
     * Finds the current entry's frames and feeds them to the deck: the engine cache's whole file without asking
     * anything, else the resolver's answer (a download, or a stream to fetch). [retry] skips both caches. [joined]:
     * the song is already playing on the deck (a gapless join): the deck is kept and its file grows from the source.
     */
    private fun load(
        retry: Boolean = false,
        joined: NextPrefetch.Ready? = null,
    ) {
        val item = currentMediaItem ?: return
        val videoId = item.mediaId.removePrefix(MERGING_DATA_TYPE.VIDEO)
        loadJob?.cancel()
        if (joined == null) {
            deck.clear()
            stream.clear()
            onStream = false
        } else {
            retried = false
            pendingSeekMs = 0
        }
        forgetGapless()
        if (loadedItem?.mediaId != item.mediaId) {
            songBytes = 0
            songHead = null
        }
        songBytes += source?.fetchedBytes ?: 0
        // Taken before the poll below, which moves the prefetch on to the song after this one.
        val handed = if (retry) null else prefetch.handOver(videoId)
        if (handed?.head != null) songHead = handed.head
        loadedItem = item
        source = null
        failed = false
        ended = false
        lengthMs = joined?.lengthMs ?: 0
        startMark = TimeSource.Monotonic.markNow()
        resolveMs = if (joined != null) 0 else -1
        firstFileMs = if (joined != null) 0 else -1
        if (joined != null) firstFileKb = joined.bytes / 1024
        joinedOrigin = joined?.let { "queued ${it.origin}" }
        startFrameMs = pendingSeekMs
        startLogged = false
        trimCache()
        poll()
        loadJob =
            scope.launch {
                val picked =
                    try {
                        pickSource(item, videoId, retry, handed?.url)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        Logger.e(TAG, "resolve ${item.mediaId}: $e")
                        null
                    }
                // A newer load cancelled this one; the repository may have swallowed that and returned null.
                ensureActive()
                if (loadedItem?.mediaId != item.mediaId) return@launch
                resolveMs = startMark.elapsedNow().inWholeMilliseconds
                when {
                    picked == null -> {
                        reportError(ERROR_NO_STREAM, "ERROR_CODE_IO_FILE_NOT_FOUND", "No stream for ${item.mediaId}")
                        return@launch
                    }
                    picked is Picked.Playlist -> {
                        playOnStreamDeck(item, picked.url, retry)
                        return@launch
                    }
                }
                val src = (picked as Picked.Source).source
                source = src
                // A joined song keeps the length it was queued with when the source has none.
                if (src.lengthMs > 0 || joined == null) lengthMs = src.lengthMs
                val head = if (src is TrackSource.Stream) cache.sizeOf(cache.part(videoId)) else 0
                Logger.i(
                    TAG,
                    "loading ${item.mediaId}${if (retry) " (retry)" else ""}${if (joined != null) " (joined, gapless)" else ""}, " +
                        "${src.origin}, dur $lengthMs ms, resolve $resolveMs ms" +
                        if (head > 0) ", ${head / 1024} KB on disk" else "",
                )
                try {
                    src.deliver { file, complete -> onFile(item, src, file, complete) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    onSourceFailed(item, videoId, e)
                }
            }
    }

    private sealed interface Picked {
        class Source(
            val source: TrackSource,
        ) : Picked

        /** HLS (a live broadcast or an HLS audio fallback): the [StreamDeck]'s. */
        class Playlist(
            val url: String,
        ) : Picked
    }

    private suspend fun pickSource(
        item: GenericMediaItem,
        videoId: String,
        retry: Boolean,
        prefetchedUrl: String?,
    ): Picked? {
        if (!retry) {
            cache.finishedFile(videoId)?.let { file ->
                cache.touch(videoId)
                return Picked.Source(TrackSource.Local(videoId, file.toString(), "engine cache", cache.lengthMs(videoId)))
            }
        }
        val url = prefetchedUrl ?: resolver.resolve(item, retry) ?: return null
        if (url.startsWith("file:")) {
            val path = NSURL.URLWithString(url)?.path ?: return null
            return Picked.Source(TrackSource.Local(videoId, path, "downloaded file", DownloadFiles.lengthMsOf(path)))
        }
        if (isManifestUrl(url)) return Picked.Playlist(url)
        return Picked.Source(
            TrackSource.Stream(videoId, url, fetcher, cache) {
                // RangeFetcher asks once after a 403/410: a fresh resolve (the resolver's retry invalidates the format).
                Logger.i(TAG, "renewing the URL of $videoId")
                resolver.resolve(item, retry = true) ?: error("no stream for $videoId on renew")
            },
        )
    }

    /** Hands an HLS playlist to the [StreamDeck]; the engine stops while it plays. */
    private fun playOnStreamDeck(
        item: GenericMediaItem,
        url: String,
        retry: Boolean,
    ) {
        val videoId = item.mediaId.removePrefix(MERGING_DATA_TYPE.VIDEO)
        val live = LiveStreamRegistry.isLive(videoId)
        lengthMs = urlDuration(url)
        graph.stop()
        if (!stream.load(url, if (live) 0 else pendingSeekMs, playWhenReady)) {
            reportError(ERROR_NO_STREAM, "ERROR_CODE_IO_FILE_NOT_FOUND", "Bad playlist URL for ${item.mediaId}")
            return
        }
        onStream = true
        pendingSeekMs = 0
        firstFileMs = startMark.elapsedNow().inWholeMilliseconds
        firstFileKb = 0
        applyVolume()
        Logger.i(TAG, "loading ${item.mediaId}${if (retry) " (retry)" else ""}, stream deck (${if (live) "live" else "HLS"}), resolve $resolveMs ms")
        poll()
    }

    private fun onStreamChange() {
        if (!onStream || loadedItem == null) return
        if (stream.ended && !ended) onItemEnded("end of playlist")
        poll()
    }

    /** As [onSourceFailed]: one retry from a fresh resolve, then an error. */
    private fun onStreamFailed(message: String) {
        val item = loadedItem ?: return
        Logger.e(TAG, "playback failed for ${item.mediaId} on the stream deck: $message")
        if (!retried) {
            retried = true
            val live = LiveStreamRegistry.isLive(item.mediaId.removePrefix(MERGING_DATA_TYPE.VIDEO))
            pendingSeekMs = if (live) 0 else stream.positionMs()
            load(retry = true)
            return
        }
        reportError(ERROR_PLAYBACK_FAILED, "ERROR_CODE_IO_BAD_HTTP_STATUS", message)
    }

    private fun onFile(
        item: GenericMediaItem,
        src: TrackSource,
        file: AVAudioFile,
        complete: Boolean,
    ) {
        if (loadedItem?.mediaId != item.mediaId || source !== src) return
        if (!deck.hasSource) {
            val rate = file.processingFormat.sampleRate
            deck.load(file, complete, (pendingSeekMs * rate / 1000).toLong())
            pendingSeekMs = 0
            firstFileMs = startMark.elapsedNow().inWholeMilliseconds
            firstFileKb = src.playableBytes / 1024
            Logger.i(TAG, "${item.mediaId}: first file ${deck.msFor(file.length)} ms open after $firstFileMs ms${if (complete) " (whole)" else ""}")
            if (playWhenReady && !deck.play()) {
                reportError(ERROR_PLAYBACK_FAILED, "ERROR_CODE_AUDIO_TRACK_INIT_FAILED", "The audio engine would not start")
                return
            }
        } else {
            deck.extend(file, complete)
        }
        if (complete) Logger.i(TAG, "${item.mediaId}: complete, ${deck.msFor(file.length)} ms (dur $lengthMs ms)")
        poll()
    }

    /** One retry from a fresh resolve (a file that won't open is dropped from the cache first), then an error. */
    private fun onSourceFailed(
        item: GenericMediaItem,
        videoId: String,
        error: Throwable,
    ) {
        if (loadedItem?.mediaId != item.mediaId) return
        Logger.e(TAG, "playback failed for ${item.mediaId}: $error")
        if (!retried) {
            retried = true
            pendingSeekMs = if (deck.hasSource) currentPosition else pendingSeekMs
            if (error is TrackSource.OpenFailed) cache.delete(videoId)
            load(retry = true)
            return
        }
        reportError(ERROR_PLAYBACK_FAILED, "ERROR_CODE_IO_BAD_HTTP_STATUS", error.message ?: error.toString())
    }

    private fun onDeckChange() {
        if (deck.ended && !ended && loadedItem != null) onItemEnded("end of file")
        poll()
    }

    /**
     * Gapless (7.8b): once the current song is all on disk and scheduled, opens what of the next is on disk (the
     * prefetch's [NextPrefetch.ready]) and queues it on the deck; drops what was queued when the next is no longer
     * that song (queue edit, shuffle, repeat-one, a new song loaded). A seek drops it too (the node restarts), and the
     * next poll queues it again. Crossfade (7.11), when on, will take the place of this.
     */
    private fun syncGapless() {
        val loaded = loadedItem
        val next = if (onStream || loaded == null || loaded.mediaId != queue.current?.mediaId || failed) null else nextItem()
        val nextId = next?.mediaId?.removePrefix(MERGING_DATA_TYPE.VIDEO)
        if (gaplessFor != null && (gaplessFor != nextId || !deck.hasQueued)) {
            // Cleared first: dropping may end the song (it was past its last frame), which loads the next from here.
            gaplessFor = null
            gaplessReady = null
            deck.dropQueued()
        }
        if (gaplessJob != null && gaplessJobFor != nextId) {
            gaplessJob?.cancel()
            gaplessJob = null
        }
        if (nextId == null || gaplessFor != null || gaplessJob != null || nextId == gaplessRefused) return
        if (!deck.complete || deck.ended || deck.dry || deck.hasQueued) return
        val ready = prefetch.ready()?.takeIf { it.id == nextId } ?: return
        gaplessJobFor = nextId
        gaplessJob =
            scope.launch {
                val file = withContext(Dispatchers.IO) { openReady(ready) }
                gaplessJob = null
                if (file == null) {
                    gaplessRefused = nextId
                    Logger.w(TAG, "gapless: $nextId (${ready.origin}) would not open, it loads when this song ends")
                    return@launch
                }
                val stillNext = loadedItem?.mediaId == loaded?.mediaId && nextItem()?.mediaId == next.mediaId
                if (!stillNext) return@launch
                if (!deck.plays(file.processingFormat)) {
                    gaplessRefused = nextId
                    Logger.i(
                        TAG,
                        "gapless: $nextId is ${deck.formatDescription(file.processingFormat)}, the deck ${deck.formatDescription()}: " +
                            "it loads when this song ends",
                    )
                    return@launch
                }
                // False when the deck moved on meanwhile (a seek, the end): the next poll tries again.
                if (deck.queueNext(file, ready.complete)) {
                    gaplessFor = nextId
                    gaplessReady = ready
                    Logger.i(TAG, "gapless: $nextId queued after ${loaded?.mediaId} (${ready.origin}, dur ${ready.lengthMs} ms)")
                }
            }
    }

    /** The next song's file as [NextPrefetch.ready] describes it; a `.part` only when it holds exactly the head. */
    private fun openReady(ready: NextPrefetch.Ready): AVAudioFile? {
        if (ready.complete) return openAudioFile(ready.path)
        val part = cache.part(ready.id)
        if (cache.sizeOf(part) != ready.bytes) return null
        return openAudioFile(ready.path)?.takeIf { cache.sizeOf(part) == ready.bytes }
    }

    private fun forgetGapless() {
        gaplessJob?.cancel()
        gaplessJob = null
        gaplessJobFor = null
        gaplessFor = null
        gaplessReady = null
        gaplessRefused = null
    }

    /**
     * The deck has played back the last frame of the loaded song and is playing the queued one: that one becomes
     * current here as in an auto-advance, without touching the deck, and its source takes over its file. Should the
     * next no longer be the queued song (every change drops it, so this is a safeguard), the deck is cut and the
     * song that should come loads as usual.
     */
    private fun onDeckJoined(endFrame: Long) {
        val joinedId = gaplessFor
        val ready = gaplessReady
        val endMs = deck.msFor(endFrame)
        val from = loadedItem
        val nextIndex = if (repeatMode == PlayerConstants.REPEAT_MODE_ONE) null else queue.next()
        val nextItem = nextIndex?.let(queue.items::getOrNull)
        Logger.i(TAG, "ended ${from?.mediaId} at $endMs ms (gapless join into $joinedId)")
        retireLoadedSong(endMs)
        if (from == null || ready == null || nextIndex == null || nextItem == null ||
            nextItem.mediaId.removePrefix(MERGING_DATA_TYPE.VIDEO) != joinedId
        ) {
            Logger.w(TAG, "gapless: joined $joinedId but the next is ${nextItem?.mediaId}, cut")
            if (repeatMode == PlayerConstants.REPEAT_MODE_ONE) {
                moveTo(queue.index, 0, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_REPEAT, force = true)
            } else if (nextIndex != null) {
                moveTo(nextIndex, 0, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_AUTO, force = true)
            } else {
                // The queue's end: as onItemEnded, with nothing loaded, so that play loads the current song again.
                unload()
                ended = true
                scheduleEngineIdle()
                poll()
            }
            return
        }
        lastJoin = JoinInfo(from.mediaId, nextItem.mediaId, endFrame, endMs, ready.origin)
        queue.index = nextIndex
        load(joined = ready)
        listeners.forEach { it.onMediaItemTransition(nextItem, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_AUTO) }
        poll()
    }

    private fun onItemEnded(why: String) {
        if (ended) return
        Logger.i(TAG, "ended ${loadedItem?.mediaId} at $currentPosition ms ($why)")
        if (repeatMode == PlayerConstants.REPEAT_MODE_ONE) {
            if (onStream) stream.seek(0) else deck.seek(0)
            listeners.forEach { it.onMediaItemTransition(currentMediaItem, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_REPEAT) }
            return
        }
        val next = queue.next()
        if (next != null) {
            moveTo(next, 0, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_AUTO, force = true)
        } else {
            ended = true
            scheduleEngineIdle()
            poll()
        }
    }

    private fun reportError(
        code: Int,
        codeName: String,
        message: String,
    ) {
        Logger.e(TAG, message)
        loadJob?.cancel()
        deck.clear()
        stream.clear()
        onStream = false
        failed = true
        scheduleEngineIdle()
        poll()
        val error = PlayerError(errorCode = code, errorCodeName = codeName, message = message)
        listeners.forEach { it.onPlayerError(error) }
    }

    /** Keeps the cache within its limit, never touching the current, previous and next songs. */
    private fun trimCache() {
        val keep = listOfNotNull(queue.current, queue.previous()?.let(queue.items::get), queue.next()?.let(queue.items::get))
            .map { it.mediaId.removePrefix(MERGING_DATA_TYPE.VIDEO) }
            .toSet()
        scope.launch(Dispatchers.IO) { runCatching { cache.trim(keep) }.onFailure { Logger.w(TAG, "cache trim: $it") } }
    }

    private fun computeState(): Int =
        when {
            ended -> PlayerConstants.STATE_ENDED
            loadedItem == null || failed -> PlayerConstants.STATE_IDLE
            onStream -> if (stream.waiting) PlayerConstants.STATE_BUFFERING else PlayerConstants.STATE_READY
            !deck.hasSource || deck.dry -> PlayerConstants.STATE_BUFFERING
            else -> PlayerConstants.STATE_READY
        }

    private fun poll() {
        if (onStream) stream.failure?.let { return onStreamFailed(it) }
        syncGapless()
        val state = computeState()
        if (state != lastState) {
            lastState = state
            listeners.forEach { it.onPlaybackStateChanged(state) }
        }
        val playing = isPlaying
        // Keeps the frame last heard fresh: an engine that iOS stops reports no render time any more.
        if (playing && !onStream) deck.positionFrames()
        // Only once the current song is loaded: while one is being swapped, the queue's next isn't its next yet.
        if (loadedItem != null && loadedItem?.mediaId == queue.current?.mediaId) {
            prefetch.update(nextItem(), playing, currentPosition, duration, onStream || deck.complete)
        }
        if (playing != lastPlaying) {
            lastPlaying = playing
            listeners.forEach { it.onIsPlayingChanged(playing) }
        }
        val loading = state == PlayerConstants.STATE_BUFFERING
        if (loading != lastLoading) {
            lastLoading = loading
            listeners.forEach { it.onIsLoadingChanged(loading) }
        }
        if (!startLogged && playing && currentPosition > startFrameMs) {
            startLogged = true
            // Only a buffer the engine rendered counts for the launch canary, not the stream deck's AVPlayer.
            if (!onStream) AudioEngineChoice.engineRendered()
            // A joined song is playing before its source is picked: its start is the join, from what was queued.
            val origin = joinedOrigin ?: source?.origin ?: if (onStream) "stream deck" else "none"
            val gapless = joinedOrigin != null
            lastStart = StartInfo(loadedItem?.mediaId.orEmpty(), resolveMs, firstFileMs, firstFileKb, origin, gapless)
            Logger.i(
                TAG,
                "engine start ${loadedItem?.mediaId}: resolve $resolveMs ms, first file $firstFileMs ms ($firstFileKb KB), " +
                    "first render ≤ ${startMark.elapsedNow().inWholeMilliseconds} ms, $origin" + if (gapless) ", gapless join" else "",
            )
        }
    }

    /** What plays after the loaded song, for the prefetch: none on repeat-one or when it's the same song again. */
    private fun nextItem(): GenericMediaItem? {
        if (repeatMode == PlayerConstants.REPEAT_MODE_ONE || loadedItem == null) return null
        return queue.next()?.let(queue.items::getOrNull)?.takeIf { it.mediaId != loadedItem?.mediaId }
    }

    /** A song that ended in a gapless join: its bytes logged (played to [endMs]), and nothing of it counted again. */
    private fun retireLoadedSong(endMs: Long) {
        logSongBytes(endMs)
        source = null
        songBytes = 0
        songHead = null
    }

    /** The per-song network log line (P8), as the song leaves the deck. HLS on the stream deck is AVPlayer's to count. */
    private fun logSongBytes(playedMs: Long? = null) {
        val item = loadedItem ?: return
        if (onStream) return
        val src = source
        val head = songHead?.received?.value ?: 0
        if (src == null && songBytes == 0L && head == 0L) return
        val total = songBytes + head + (src?.fetchedBytes ?: 0)
        val played = playedMs ?: if (deck.hasSource) currentPosition else 0
        lastSongBytes = item.mediaId to total
        Logger.i(
            TAG,
            "bytes ${item.mediaId}: ${total / 1024} KB over the network (head prefetched ${head / 1024} KB), " +
                "played to $played of ${duration.coerceAtLeast(0)} ms, ${src?.origin ?: "not loaded"}",
        )
    }

    private fun notifyTimeline() {
        syncGapless()
        val list = queue.items.toList()
        listeners.forEach { it.onTimelineChanged(list, "TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED") }
    }

    private companion object {
        const val SEEK_STEP_MS = 10_000L
        const val ENGINE_IDLE_MS = 1_000L
        const val ROUTE_SETTLE_MS = 250L
        const val PREVIOUS_THRESHOLD_MS = 3_000L

        // Media3's C.TIME_UNSET, which shared code checks for.
        const val TIME_UNSET = Long.MIN_VALUE + 1

        // Media3's PlaybackException codes, so shared error handling reads them the same way.
        const val ERROR_NO_STREAM = 2005
        const val ERROR_PLAYBACK_FAILED = 2004
    }
}
