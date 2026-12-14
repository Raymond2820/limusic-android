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

// iOS: the player is AVPlayer (AvPlayerAdapter), but the handler around it isn't ported yet (4.2).
// The handler is created eagerly at Koin start and injected by most view models, so it can't be
// TODO(): it reports an empty, idle state and ignores commands.
actual fun createMediaServiceHandler(
    dataStoreManager: DataStoreManager,
    songRepository: SongRepository,
    streamRepository: StreamRepository,
    localPlaylistRepository: LocalPlaylistRepository,
    coroutineScope: CoroutineScope,
): MediaPlayerHandler = IdleMediaPlayerHandler(AvPlayerAdapter(streamRepositoryResolver(streamRepository, dataStoreManager)))

/** 4.2 replaces this with the real handler. Every command is logged and dropped. */
private class IdleMediaPlayerHandler(
    override val player: MediaPlayerInterface,
) : MediaPlayerHandler {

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
