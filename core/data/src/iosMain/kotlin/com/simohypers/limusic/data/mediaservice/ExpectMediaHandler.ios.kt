package com.simohypers.limusic.data.mediaservice

import com.simohypers.limusic.domain.data.entities.NewFormatEntity
import com.simohypers.limusic.domain.data.model.browse.album.Track
import com.simohypers.limusic.domain.data.player.GenericCastState
import com.simohypers.limusic.domain.data.player.GenericCommandButton
import com.simohypers.limusic.domain.data.player.GenericMediaItem
import com.simohypers.limusic.domain.data.player.GenericPlaybackParameters
import com.simohypers.limusic.domain.data.player.PlayerError
import com.simohypers.limusic.domain.manager.DataStoreManager
import com.simohypers.limusic.domain.mediaservice.handler.ControlState
import com.simohypers.limusic.domain.mediaservice.handler.MediaPlayerHandler
import com.simohypers.limusic.domain.mediaservice.handler.NowPlayingTrackState
import com.simohypers.limusic.domain.mediaservice.handler.PlayerEvent
import com.simohypers.limusic.domain.mediaservice.handler.QueueData
import com.simohypers.limusic.domain.mediaservice.handler.RepeatState
import com.simohypers.limusic.domain.mediaservice.handler.ShuffleMode
import com.simohypers.limusic.domain.mediaservice.handler.SimpleMediaState
import com.simohypers.limusic.domain.mediaservice.handler.SleepTimerState
import com.simohypers.limusic.domain.mediaservice.handler.ToastType
import com.simohypers.limusic.domain.mediaservice.player.MediaPlayerInterface
import com.simohypers.limusic.domain.mediaservice.player.MediaPlayerListener
import com.simohypers.limusic.domain.repository.LocalPlaylistRepository
import com.simohypers.limusic.domain.repository.SongRepository
import com.simohypers.limusic.domain.repository.StreamRepository
import com.simohypers.limusic.logger.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

// iOS: no player yet (AVPlayer is phase 4). The handler is created eagerly at Koin start and injected
// by most view models, so it can't be TODO(): it reports an empty, idle player and ignores commands.
actual fun createMediaServiceHandler(
    dataStoreManager: DataStoreManager,
    songRepository: SongRepository,
    streamRepository: StreamRepository,
    localPlaylistRepository: LocalPlaylistRepository,
    coroutineScope: CoroutineScope,
): MediaPlayerHandler = IdleMediaPlayerHandler()

/** Phase 4 replaces this with the AVPlayer handler. Every command is logged and dropped. */
private class IdleMediaPlayerHandler : MediaPlayerHandler {
    override val player: MediaPlayerInterface = IdlePlayer()

    override val simpleMediaState: StateFlow<SimpleMediaState> = MutableStateFlow(SimpleMediaState.Initial)
    override val nowPlaying: StateFlow<GenericMediaItem?> = MutableStateFlow(null)
    override val queueData: StateFlow<QueueData?> = MutableStateFlow(null)
    override val controlState: StateFlow<ControlState> =
        MutableStateFlow(
            ControlState(
                isPlaying = false,
                isShuffle = false,
                repeatState = RepeatState.None,
                isLiked = false,
                isNextAvailable = false,
                isPreviousAvailable = false,
                isCrossfading = false,
                volume = 1f,
            ),
        )
    override val nowPlayingState: StateFlow<NowPlayingTrackState> = MutableStateFlow(NowPlayingTrackState.initial())
    override val sleepTimerState: StateFlow<SleepTimerState> = MutableStateFlow(SleepTimerState(isDone = false, timeRemaining = 0))
    override val format: StateFlow<NewFormatEntity?> = MutableStateFlow(null)
    override val currentSongIndex: StateFlow<Int> = MutableStateFlow(0)
    override val castState: StateFlow<GenericCastState> = MutableStateFlow(GenericCastState.NOT_CASTING)

    override var onUpdateNotification: (List<GenericCommandButton>) -> Unit = {}
    override var pushPlayerError: (PlayerError) -> Unit = {}
    override var showToast: (ToastType) -> Unit = {}
    override var followingRoom: Boolean = false

    private fun ignored(what: String) = Logger.d(TAG, "no player on iOS yet, ignoring $what")

    override suspend fun onPlayerEvent(playerEvent: PlayerEvent) = ignored("$playerEvent")

    override fun toggleRadio() = ignored("toggleRadio")

    override fun switchVersion() = ignored("switchVersion")

    override fun learnTwin(row: Track) {}

    override fun toggleLike() = ignored("toggleLike")

    override fun like(liked: Boolean) = ignored("like")

    override fun resetSongAndQueue() {}

    override fun sleepStart(minutes: Int) = ignored("sleepStart")

    override fun sleepStop() {}

    override fun removeMediaItem(position: Int) {}

    override fun playMediaItemInMediaSource(index: Int) = ignored("playMediaItemInMediaSource")

    override fun currentOrderIndex(): Int = 0

    override fun moveInQueue(
        from: Int,
        to: Int,
    ) {}

    override fun resetCrossfade() {}

    override fun setQueueData(queueData: QueueData.Data) {}

    override fun getCurrentMediaItem(): GenericMediaItem? = null

    override suspend fun moveItemToPlayNext(position: Int) {}

    override suspend fun playNext(
        tracks: List<Track>,
        from: String?,
    ) = ignored("playNext")

    override suspend fun addToQueue(
        tracks: List<Track>,
        from: String?,
    ) = ignored("addToQueue")

    override fun clearQueued() {}

    override fun backToPrevious() {}

    override fun setShuffle(mode: ShuffleMode) {}

    override fun playRoomQueue(
        tracks: List<Track>,
        playWhenReady: Boolean,
        positionMs: Long,
    ) = ignored("playRoomQueue")

    override suspend fun <T> loadMediaItem(
        anyTrack: T,
        type: String,
        index: Int?,
    ) = ignored("loadMediaItem ($type)")

    override fun getPlayerDuration(): Long = 0L

    override fun getProgress(): Long = 0L

    override fun startProgressUpdate() {}

    override fun stopProgressUpdate() {}

    override fun startBufferedUpdate() {}

    override fun stopBufferedUpdate() {}

    override fun mayBeSaveRecentSong(runBlocking: Boolean) {}

    override fun mayBeSavePlaybackState() {}

    override fun mayBeRestoreQueue() {}

    override suspend fun restoreQueueAndPlay(): Boolean = false

    override fun shouldReleaseOnTaskRemoved(): Boolean = false

    override fun release() {}

    private companion object {
        const val TAG = "IdleMediaPlayerHandler"
    }
}

/** An empty player that never plays. */
private class IdlePlayer : MediaPlayerInterface {
    override fun play() {}

    override fun pause() {}

    override fun stop() {}

    override fun seekTo(positionMs: Long) {}

    override fun seekTo(
        mediaItemIndex: Int,
        positionMs: Long,
    ) {}

    override fun seekBack() {}

    override fun seekForward() {}

    override fun seekToNext() {}

    override fun seekToPrevious() {}

    override fun seekToPreviousMediaItem() {}

    override fun prepare() {}

    override fun setMediaItem(mediaItem: GenericMediaItem) {}

    override fun addMediaItem(mediaItem: GenericMediaItem) {}

    override fun addMediaItem(
        index: Int,
        mediaItem: GenericMediaItem,
    ) {}

    override fun removeMediaItem(index: Int) {}

    override fun moveMediaItem(
        fromIndex: Int,
        toIndex: Int,
    ) {}

    override fun clearMediaItems() {}

    override fun replaceMediaItem(
        index: Int,
        mediaItem: GenericMediaItem,
    ) {}

    override fun getMediaItemAt(index: Int): GenericMediaItem? = null

    override fun getCurrentMediaTimeLine(): List<GenericMediaItem> = emptyList()

    override fun getUnshuffledIndex(shuffledIndex: Int): Int = shuffledIndex

    override val isPlaying: Boolean = false
    override val currentPosition: Long = 0L
    override val duration: Long = 0L
    override val bufferedPosition: Long = 0L
    override val bufferedPercentage: Int = 0
    override val currentMediaItem: GenericMediaItem? = null
    override val currentMediaItemIndex: Int = 0
    override val mediaItemCount: Int = 0
    override val contentPosition: Long = 0L

    // Media3's Player.STATE_IDLE.
    override val playbackState: Int = 1

    override fun hasNextMediaItem(): Boolean = false

    override fun hasPreviousMediaItem(): Boolean = false

    override var shuffleModeEnabled: Boolean = false
    override var repeatMode: Int = 0
    override var playWhenReady: Boolean = false
    override var playbackParameters: GenericPlaybackParameters = GenericPlaybackParameters()
    override val audioSessionId: Int = 0
    override var volume: Float = 1f
    override var sleepFadeFactor: Float = 1f
    override var crossfadeSuppressed: Boolean = false
    override var albumTrackIds: Set<String> = emptySet()
    override var skipSilenceEnabled: Boolean = false

    override fun addListener(listener: MediaPlayerListener) {}

    override fun removeListener(listener: MediaPlayerListener) {}

    override fun release() {}
}
