package com.simohypers.limusic.data.mediaservice

import com.simohypers.limusic.common.MERGING_DATA_TYPE
import com.simohypers.limusic.data.download.DownloadFiles
import com.simohypers.limusic.data.download.IosDownloadTwins
import com.simohypers.limusic.domain.data.player.GenericMediaItem
import com.simohypers.limusic.domain.data.player.GenericPlaybackParameters
import com.simohypers.limusic.domain.data.player.PlayerConstants
import com.simohypers.limusic.domain.data.player.PlayerError
import com.simohypers.limusic.domain.manager.DataStoreManager
import com.simohypers.limusic.domain.mediaservice.player.MediaPlayerInterface
import com.simohypers.limusic.domain.mediaservice.player.MediaPlayerListener
import com.simohypers.limusic.domain.repository.StreamRepository
import com.simohypers.limusic.domain.extension.now
import com.simohypers.limusic.logger.Logger
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVMediaTypeAudio
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.asset
import platform.AVFoundation.timeRange
import platform.AVFoundation.tracksWithMediaType
import platform.AVFoundation.automaticallyWaitsToMinimizeStalling
import platform.AVFoundation.playImmediatelyAtRate
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemDidPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerItemFailedToPlayToEndTimeErrorKey
import platform.AVFoundation.AVPlayerItemFailedToPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerItemStatusFailed
import platform.AVFoundation.AVPlayerItemStatusReadyToPlay
import platform.AVFoundation.AVPlayerTimeControlStatusPlaying
import platform.AVFoundation.AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate
import platform.AVFoundation.CMTimeRangeValue
import platform.AVFoundation.currentItem
import platform.AVFoundation.currentTime
import platform.AVFoundation.defaultRate
import platform.AVFoundation.duration
import platform.AVFoundation.error
import platform.AVFoundation.loadedTimeRanges
import platform.AVFoundation.pause
import platform.AVFoundation.play
import platform.AVFoundation.rate
import platform.AVFoundation.replaceCurrentItemWithPlayerItem
import platform.AVFoundation.seekToTime
import platform.AVFoundation.status
import platform.AVFoundation.timeControlStatus
import platform.AVFoundation.volume
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.CoreMedia.CMTimeRangeGetEnd
import platform.CoreMedia.kCMTimeZero
import platform.Foundation.NSError
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.Foundation.NSValue
import platform.darwin.NSObjectProtocol

private const val TAG = "AvPlayerAdapter"

/** Turns a queue entry into something AVPlayer can open: a stream URL, or null when nothing resolves. */
fun interface StreamUrlResolver {
    /** [retry] is true after the last URL failed to play: skip any saved URL and resolve afresh. */
    suspend fun resolve(
        mediaItem: GenericMediaItem,
        retry: Boolean,
    ): String?
}

/**
 * Resolves the way Android's ResolvingDataSource does (Media3ServiceModule): a downloaded song's
 * file first (Android reads its download cache the same way), else the saved format's URL while it
 * is fresh and not 403, else StreamRepository.getStream and its client chain. A retry skips the file,
 * so a damaged one falls back to streaming. iOS plays audio only for now, so a "Video"-prefixed id
 * resolves the song's audio (and its download).
 */
fun streamRepositoryResolver(
    streamRepository: StreamRepository,
    dataStoreManager: DataStoreManager,
): StreamUrlResolver =
    StreamUrlResolver { item, retry ->
        item.uri?.takeIf { it.startsWith("file:") }?.let { return@StreamUrlResolver it }
        val videoId = item.mediaId.removePrefix(MERGING_DATA_TYPE.VIDEO)
        if (!retry) {
            // A twin plays its copy's file.
            DownloadFiles.finishedFile(IosDownloadTwins.saved(videoId))?.let { return@StreamUrlResolver NSURL.fileURLWithPath(it.toString()).absoluteString }
        }
        if (retry) {
            streamRepository.invalidateFormat(videoId)
        } else {
            val format = streamRepository.getNewFormat(videoId).firstOrNull()
            val saved = format?.audioUrl
            if (saved != null && format.expiredTime > now() && streamRepository.is403Url(saved).firstOrNull() == false) {
                return@StreamUrlResolver saved
            }
        }
        streamRepository.getStream(dataStoreManager, videoId, isDownloading = false, isVideo = false).lastOrNull()
    }

/**
 * AVPlayer behind [MediaPlayerInterface]. One AVPlayer, one AVPlayerItem at a time: the playlist is
 * kept here and each entry is resolved to a stream URL when it becomes current.
 *
 * AVFoundation is driven from the main thread (as ExoPlayer is on Android), so every method is
 * expected to be called there. Playback state, playing and loading are read by a 250 ms poll and
 * reported on change; KVO from Kotlin/Native is not worth its weight for that. The position is not
 * polled: [currentPosition] reads AVPlayer's clock on every call (the handler's 50 ms tick).
 *
 * Duration comes from the stream URL's `dur` parameter when it has one, or for a downloaded file the
 * length saved beside it: AVFoundation reports twice the real length for googlevideo's itag 140,
 * streamed or downloaded (see PROGRESS.md, Known issues).
 */
@OptIn(ExperimentalForeignApi::class)
class AvPlayerAdapter(
    private val resolver: StreamUrlResolver,
) : MediaPlayerInterface {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val player = AVPlayer()
    private val listeners = mutableListOf<MediaPlayerListener>()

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
        )

    private val items = mutableListOf<GenericMediaItem>()
    private var index = 0

    // Play order while shuffle is on: position -> playlist index. Empty while it's off.
    private var shuffleOrder = listOf<Int>()

    private var loadJob: Job? = null
    private var loadedItem: GenericMediaItem? = null
    private var resolving = false
    private var retried = false
    private var ended = false
    private var urlDurationMs = 0L
    private var pendingSeekMs = 0L
    private var itemObservers = listOf<NSObjectProtocol>()

    private var lastState = PlayerConstants.STATE_IDLE
    private var lastPlaying = false
    private var lastLoading = false

    init {
        player.automaticallyWaitsToMinimizeStalling = true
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
        unload()
        audioSession.deactivate()
    }

    override fun seekTo(positionMs: Long) {
        val target = positionMs.coerceAtLeast(0)
        ended = false
        if (player.currentItem == null || resolving) {
            pendingSeekMs = target
            if (loadedItem == null && currentMediaItem != null) load()
            return
        }
        seekPlayer(target)
        listeners.forEach { it.onSeeked(target) }
    }

    override fun seekTo(
        mediaItemIndex: Int,
        positionMs: Long,
    ) {
        if (mediaItemIndex !in items.indices) return
        if (mediaItemIndex == index && loadedItem == items[index]) {
            seekTo(positionMs)
            return
        }
        moveTo(mediaItemIndex, positionMs, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_SEEK)
    }

    override fun seekBack() = seekTo((currentPosition - SEEK_STEP_MS).coerceAtLeast(0))

    override fun seekForward() = seekTo(currentPosition + SEEK_STEP_MS)

    override fun seekToNext() {
        nextIndex(wrap = repeatMode == PlayerConstants.REPEAT_MODE_ALL)?.let {
            moveTo(it, 0, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        }
    }

    override fun seekToPrevious() {
        if (currentPosition > PREVIOUS_THRESHOLD_MS || !hasPreviousMediaItem()) seekTo(0) else seekToPreviousMediaItem()
    }

    override fun seekToPreviousMediaItem() {
        previousIndex(wrap = repeatMode == PlayerConstants.REPEAT_MODE_ALL)?.let {
            moveTo(it, 0, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        }
    }

    override fun prepare() {
        if (loadedItem == null && currentMediaItem != null) load()
    }

    // Media item management

    override fun setMediaItem(mediaItem: GenericMediaItem) {
        items.clear()
        items.add(mediaItem)
        index = 0
        rebuildShuffle()
        notifyTimeline()
        unload()
        listeners.forEach { it.onMediaItemTransition(mediaItem, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) }
    }

    override fun addMediaItem(mediaItem: GenericMediaItem) = addMediaItem(items.size, mediaItem)

    override fun addMediaItem(
        index: Int,
        mediaItem: GenericMediaItem,
    ) {
        val at = index.coerceIn(0, items.size)
        val wasEmpty = items.isEmpty()
        items.add(at, mediaItem)
        if (!wasEmpty && at <= this.index) this.index++
        if (shuffleModeEnabled) {
            val shifted = shuffleOrder.map { if (it >= at) it + 1 else it }.toMutableList()
            val currentPos = shifted.indexOf(this.index)
            shifted.add((currentPos + 1).coerceIn(0, shifted.size), at)
            shuffleOrder = shifted
        }
        notifyTimeline()
        if (wasEmpty) {
            listeners.forEach { it.onMediaItemTransition(mediaItem, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) }
        }
    }

    override fun removeMediaItem(index: Int) {
        if (index !in items.indices) return
        val removingCurrent = index == this.index
        items.removeAt(index)
        if (shuffleModeEnabled) shuffleOrder = shuffleOrder.filter { it != index }.map { if (it > index) it - 1 else it }
        if (index < this.index) this.index--
        notifyTimeline()
        if (removingCurrent) {
            if (items.isEmpty()) {
                this.index = 0
                unload()
                listeners.forEach { it.onMediaItemTransition(null, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) }
            } else {
                moveTo(this.index.coerceAtMost(items.lastIndex), 0, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED, force = true)
            }
        }
    }

    override fun moveMediaItem(
        fromIndex: Int,
        toIndex: Int,
    ) {
        if (fromIndex !in items.indices || toIndex !in items.indices || fromIndex == toIndex) return
        val current = items[index]
        val currentIndex = index
        items.add(toIndex, items.removeAt(fromIndex))
        index =
            when {
                currentIndex == fromIndex -> toIndex
                fromIndex < currentIndex && toIndex >= currentIndex -> currentIndex - 1
                fromIndex > currentIndex && toIndex <= currentIndex -> currentIndex + 1
                else -> currentIndex
            }
        check(items[index] == current)
        rebuildShuffle()
        notifyTimeline()
    }

    /**
     * The handler mirrors its queue here on every change (autoplay appending, Play next, moves), so
     * the song already loaded keeps playing when it is still the current one, as on Android
     * (CrossfadeExoPlayerAdapter.setQueue). Otherwise, or with [reload], the current entry loads.
     */
    override fun setQueue(
        items: List<GenericMediaItem>,
        currentIndex: Int,
        startPositionMs: Long,
        reload: Boolean,
        playWhenReady: Boolean?,
    ) {
        if (currentIndex !in items.indices) return
        val playingId = loadedItem?.mediaId
        this.items.clear()
        this.items.addAll(items)
        index = currentIndex
        rebuildShuffle()
        notifyTimeline()
        if (reload || items[currentIndex].mediaId != playingId) {
            moveTo(currentIndex, startPositionMs, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED, force = true)
        } else {
            // The same song, maybe as a new object (queue flags changed): keep load()'s identity check true.
            loadedItem = items[currentIndex]
        }
        playWhenReady?.let { this.playWhenReady = it }
    }

    override fun clearMediaItems() {
        items.clear()
        index = 0
        shuffleOrder = emptyList()
        unload()
        notifyTimeline()
        listeners.forEach { it.onMediaItemTransition(null, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) }
    }

    override fun replaceMediaItem(
        index: Int,
        mediaItem: GenericMediaItem,
    ) {
        if (index !in items.indices) return
        val old = items[index]
        items[index] = mediaItem
        notifyTimeline()
        // Same song with new metadata keeps playing; a different song at the current slot loads.
        if (index == this.index && old.mediaId != mediaItem.mediaId) {
            moveTo(index, 0, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED, force = true)
        } else if (index == this.index) {
            loadedItem = mediaItem
        }
    }

    override fun getMediaItemAt(index: Int): GenericMediaItem? = items.getOrNull(index)

    override fun getCurrentMediaTimeLine(): List<GenericMediaItem> = items.toList()

    override fun getUnshuffledIndex(shuffledIndex: Int): Int = if (shuffleModeEnabled) shuffleOrder.getOrElse(shuffledIndex) { shuffledIndex } else shuffledIndex

    // Playback state

    override val isPlaying: Boolean get() = player.timeControlStatus == AVPlayerTimeControlStatusPlaying

    override val currentPosition: Long
        get() {
            if (player.currentItem == null || resolving) return pendingSeekMs
            val ms = secondsToMs(CMTimeGetSeconds(player.currentTime()))
            val total = duration
            return if (total > 0) ms.coerceAtMost(total) else ms
        }

    override val duration: Long
        get() {
            if (urlDurationMs > 0) return urlDurationMs
            val item = player.currentItem ?: return TIME_UNSET
            return secondsToMs(CMTimeGetSeconds(item.duration)).takeIf { it > 0 } ?: TIME_UNSET
        }

    override val bufferedPosition: Long
        get() {
            val item = player.currentItem ?: return 0
            val end =
                item.loadedTimeRanges
                    .mapNotNull { (it as? NSValue)?.CMTimeRangeValue }
                    .maxOfOrNull { secondsToMs(CMTimeGetSeconds(CMTimeRangeGetEnd(it))) } ?: 0
            val total = duration
            return if (total > 0) end.coerceAtMost(total) else end
        }

    override val bufferedPercentage: Int
        get() = duration.takeIf { it > 0 }?.let { (bufferedPosition * 100 / it).toInt().coerceIn(0, 100) } ?: 0

    override val currentMediaItem: GenericMediaItem? get() = items.getOrNull(index)
    override val currentMediaItemIndex: Int get() = index
    override val mediaItemCount: Int get() = items.size
    override val contentPosition: Long get() = currentPosition
    override val playbackState: Int get() = computeState()

    override fun hasNextMediaItem(): Boolean = nextIndex(wrap = repeatMode == PlayerConstants.REPEAT_MODE_ALL) != null

    override fun hasPreviousMediaItem(): Boolean = previousIndex(wrap = repeatMode == PlayerConstants.REPEAT_MODE_ALL) != null

    // Playback modes

    override var shuffleModeEnabled: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            rebuildShuffle()
            val list = if (value) shuffleOrder.map { items[it] } else items.toList()
            listeners.forEach { it.onShuffleModeEnabledChanged(value, list) }
            notifyTimeline()
        }

    override var repeatMode: Int = PlayerConstants.REPEAT_MODE_OFF
        set(value) {
            if (field == value) return
            field = value
            listeners.forEach { it.onRepeatModeChanged(value) }
        }

    override var playWhenReady: Boolean = false
        set(value) {
            field = value
            if (value) {
                resumeAfterInterruption = false
                audioSession.activate()
                if (ended) {
                    ended = false
                    seekPlayer(0)
                }
                if (loadedItem == null && currentMediaItem != null) load()
                if (player.currentItem != null && !resolving) player.playImmediatelyAtRate(playbackParameters.speed)
            } else {
                player.pause()
            }
            poll()
        }

    override var playbackParameters: GenericPlaybackParameters = GenericPlaybackParameters.DEFAULT
        set(value) {
            field = value
            player.defaultRate = value.speed
            if (player.rate != 0f) player.rate = value.speed
        }

    override val audioSessionId: Int = PlayerConstants.AUDIO_SESSION_ID_UNSET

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

    // Crossfade, skip silence and EQ are out of scope on iOS; kept only so callers can set them.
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
        unload()
        listeners.clear()
        scope.cancel()
        audioSession.release()
    }

    /** What AVFoundation itself says about the current item, for self-tests and logs. */
    fun avDiagnostics(): String {
        val item = player.currentItem ?: return "no item"
        val track = item.asset.tracksWithMediaType(AVMediaTypeAudio).firstOrNull() as? AVAssetTrack
        val trackRange = track?.timeRange?.let { "${CMTimeGetSeconds(CMTimeRangeGetEnd(it))} s" } ?: "?"
        return "AV item duration ${CMTimeGetSeconds(item.duration)} s, audio track ends $trackRange, AV time ${CMTimeGetSeconds(player.currentTime())} s"
    }

    // Internals

    private fun applyVolume() {
        player.volume = volume * sleepFadeFactor
    }

    private fun order(): List<Int> = if (shuffleModeEnabled && shuffleOrder.size == items.size) shuffleOrder else items.indices.toList()

    private fun nextIndex(wrap: Boolean): Int? {
        val order = order()
        val pos = order.indexOf(index)
        if (pos < 0) return null
        return order.getOrNull(pos + 1) ?: order.firstOrNull()?.takeIf { wrap }
    }

    private fun previousIndex(wrap: Boolean): Int? {
        val order = order()
        val pos = order.indexOf(index)
        if (pos < 0) return null
        return order.getOrNull(pos - 1) ?: order.lastOrNull()?.takeIf { wrap }
    }

    /** The current entry first, then the rest at random, as ExoPlayerAdapter does. */
    private fun rebuildShuffle() {
        shuffleOrder =
            if (!shuffleModeEnabled || items.isEmpty()) {
                emptyList()
            } else {
                listOf(index) + items.indices.filter { it != index }.shuffled()
            }
    }

    private fun moveTo(
        newIndex: Int,
        positionMs: Long,
        reason: Int,
        force: Boolean = false,
    ) {
        if (newIndex !in items.indices) return
        if (newIndex == index && !force && loadedItem == items[newIndex]) {
            seekTo(positionMs)
            return
        }
        index = newIndex
        unload()
        pendingSeekMs = positionMs.coerceAtLeast(0)
        listeners.forEach { it.onMediaItemTransition(items[newIndex], reason) }
        if (playWhenReady) load()
        poll()
    }

    /** Drops the AVPlayerItem; the playlist and its index stay. */
    private fun unload() {
        loadJob?.cancel()
        loadJob = null
        loadedItem = null
        resolving = false
        retried = false
        ended = false
        urlDurationMs = 0
        pendingSeekMs = 0
        removeItemObservers()
        player.pause()
        player.replaceCurrentItemWithPlayerItem(null)
        poll()
    }

    /** Resolves the current entry and hands it to AVPlayer. */
    private fun load(retry: Boolean = false) {
        val item = currentMediaItem ?: return
        loadJob?.cancel()
        removeItemObservers()
        player.replaceCurrentItemWithPlayerItem(null)
        loadedItem = item
        resolving = true
        ended = false
        poll()
        loadJob =
            scope.launch {
                val url =
                    try {
                        resolver.resolve(item, retry)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        Logger.e(TAG, "resolve ${item.mediaId}: $e")
                        null
                    }
                // A newer load (maybe of an equal item) cancelled this one; the repository may have
                // swallowed the cancellation and returned null, which is not "no stream".
                ensureActive()
                if (loadedItem?.mediaId != item.mediaId) return@launch
                resolving = false
                val nsUrl = url?.let { NSURL.URLWithString(it) }
                if (nsUrl == null) {
                    reportError(ERROR_NO_STREAM, "ERROR_CODE_IO_FILE_NOT_FOUND", "No stream for ${item.mediaId}")
                    return@launch
                }
                urlDurationMs = if (nsUrl.fileURL) nsUrl.path?.let(DownloadFiles::lengthMsOf) ?: 0 else urlDuration(url)
                val source = if (nsUrl.fileURL) "downloaded file" else "itag ${queryParam(url, "itag")}"
                Logger.i(TAG, "loading ${item.mediaId}${if (retry) " (retry)" else ""}, $source, dur ${urlDurationMs} ms")
                val playerItem = AVPlayerItem(uRL = nsUrl)
                observe(playerItem)
                player.replaceCurrentItemWithPlayerItem(playerItem)
                applyVolume()
                if (pendingSeekMs > 0) seekPlayer(pendingSeekMs)
                pendingSeekMs = 0
                if (playWhenReady) player.playImmediatelyAtRate(playbackParameters.speed)
                poll()
            }
    }

    private fun observe(item: AVPlayerItem) {
        val center = NSNotificationCenter.defaultCenter
        itemObservers =
            listOf(
                center.addObserverForName(AVPlayerItemDidPlayToEndTimeNotification, item, NSOperationQueue.mainQueue) { _ ->
                    if (player.currentItem == item) onItemEnded("end of stream")
                },
                center.addObserverForName(AVPlayerItemFailedToPlayToEndTimeNotification, item, NSOperationQueue.mainQueue) { note ->
                    val error = note?.userInfo?.get(AVPlayerItemFailedToPlayToEndTimeErrorKey) as? NSError
                    if (player.currentItem == item) onItemFailed(error)
                },
            )
    }

    private fun removeItemObservers() {
        itemObservers.forEach { NSNotificationCenter.defaultCenter.removeObserver(it) }
        itemObservers = emptyList()
    }

    private fun onItemEnded(why: String) {
        if (ended) return
        Logger.i(TAG, "ended ${loadedItem?.mediaId} at $currentPosition ms ($why)")
        if (repeatMode == PlayerConstants.REPEAT_MODE_ONE) {
            seekPlayer(0)
            if (playWhenReady) player.playImmediatelyAtRate(playbackParameters.speed)
            listeners.forEach { it.onMediaItemTransition(currentMediaItem, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_REPEAT) }
            return
        }
        val next = nextIndex(wrap = repeatMode == PlayerConstants.REPEAT_MODE_ALL)
        if (next != null) {
            moveTo(next, 0, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_AUTO, force = true)
        } else {
            ended = true
            player.pause()
            poll()
        }
    }

    /** A URL that fails is resolved once more from scratch (another client may serve it), then reported. */
    private fun onItemFailed(error: NSError?) {
        val message = error?.localizedDescription ?: "AVPlayerItem failed"
        Logger.e(TAG, "playback failed for ${loadedItem?.mediaId}: $message (code ${error?.code})")
        if (!retried && loadedItem != null) {
            retried = true
            pendingSeekMs = currentPosition
            load(retry = true)
            return
        }
        reportError(ERROR_PLAYBACK_FAILED, "ERROR_CODE_IO_BAD_HTTP_STATUS", message)
    }

    private fun reportError(
        code: Int,
        codeName: String,
        message: String,
    ) {
        Logger.e(TAG, message)
        removeItemObservers()
        player.replaceCurrentItemWithPlayerItem(null)
        resolving = false
        poll()
        val error = PlayerError(errorCode = code, errorCodeName = codeName, message = message)
        listeners.forEach { it.onPlayerError(error) }
    }

    private fun seekPlayer(positionMs: Long) {
        val time = CMTimeMakeWithSeconds(positionMs / 1000.0, preferredTimescale = 1000)
        player.seekToTime(time, toleranceBefore = kCMTimeZero.readValue(), toleranceAfter = kCMTimeZero.readValue())
    }

    private fun computeState(): Int {
        val item = player.currentItem
        return when {
            ended -> PlayerConstants.STATE_ENDED
            resolving -> PlayerConstants.STATE_BUFFERING
            item == null -> PlayerConstants.STATE_IDLE
            item.status == AVPlayerItemStatusFailed -> PlayerConstants.STATE_IDLE
            item.status != AVPlayerItemStatusReadyToPlay -> PlayerConstants.STATE_BUFFERING
            player.timeControlStatus == AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate -> PlayerConstants.STATE_BUFFERING
            else -> PlayerConstants.STATE_READY
        }
    }

    private fun poll() {
        val item = player.currentItem
        if (item != null && item.status == AVPlayerItemStatusFailed && item == player.currentItem && itemObservers.isNotEmpty()) {
            onItemFailed(item.error)
            return
        }
        // AVFoundation may run past the real end of a stream whose length it misjudges: stop at `dur`.
        if (urlDurationMs > 0 && !ended && isPlaying && currentPosition >= urlDurationMs) onItemEnded("reached dur")

        val state = computeState()
        if (state != lastState) {
            lastState = state
            listeners.forEach { it.onPlaybackStateChanged(state) }
        }
        val playing = isPlaying
        if (playing != lastPlaying) {
            lastPlaying = playing
            listeners.forEach { it.onIsPlayingChanged(playing) }
        }
        val loading = state == PlayerConstants.STATE_BUFFERING
        if (loading != lastLoading) {
            lastLoading = loading
            listeners.forEach { it.onIsLoadingChanged(loading) }
        }
    }

    private fun notifyTimeline() {
        val list = items.toList()
        listeners.forEach { it.onTimelineChanged(list, "TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED") }
    }

    private companion object {
        const val SEEK_STEP_MS = 10_000L
        const val PREVIOUS_THRESHOLD_MS = 3_000L

        // Media3's C.TIME_UNSET, which shared code checks for.
        const val TIME_UNSET = Long.MIN_VALUE + 1

        // Media3's PlaybackException codes, so shared error handling reads them the same way.
        const val ERROR_NO_STREAM = 2005
        const val ERROR_PLAYBACK_FAILED = 2004

        fun secondsToMs(seconds: Double): Long = if (seconds.isNaN() || seconds.isInfinite() || seconds < 0) 0 else (seconds * 1000).toLong()
    }
}

internal fun queryParam(
    url: String,
    name: String,
): String? =
    url
        .substringAfter('?', "")
        .split('&')
        .firstOrNull { it.startsWith("$name=") }
        ?.substringAfter('=')

/** The stream URL's `dur` parameter in ms, or 0 when it has none. */
internal fun urlDuration(url: String): Long = queryParam(url, "dur")?.toDoubleOrNull()?.let { (it * 1000).toLong() } ?: 0
