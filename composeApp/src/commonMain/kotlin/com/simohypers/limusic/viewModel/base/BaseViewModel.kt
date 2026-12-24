package com.simohypers.limusic.viewModel.base

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Job
import com.simohypers.limusic.common.Connectivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.simohypers.limusic.common.Config
import com.simohypers.limusic.domain.data.model.browse.album.Track
import com.simohypers.limusic.domain.data.model.streams.YouTubeWatchEndpoint
import com.simohypers.limusic.domain.mediaservice.handler.ControlState
import com.simohypers.limusic.domain.mediaservice.handler.MediaPlayerHandler
import com.simohypers.limusic.domain.mediaservice.handler.PlaylistType
import com.simohypers.limusic.domain.mediaservice.handler.QueueData
import com.simohypers.limusic.domain.mediaservice.handler.ShuffleMode
import kotlinx.coroutines.flow.distinctUntilChanged
import com.simohypers.limusic.domain.repository.SongRepository
import com.simohypers.limusic.domain.utils.Resource
import com.simohypers.limusic.domain.utils.isRadioQueueId
import com.simohypers.limusic.logger.LogLevel
import com.simohypers.limusic.logger.Logger
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import multiplatform.network.cmptoast.ToastDuration
import multiplatform.network.cmptoast.ToastGravity
import multiplatform.network.cmptoast.showToast
import org.jetbrains.compose.resources.StringResource
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import org.koin.core.component.inject
import com.simohypers.limusic.domain.manager.DataStoreManager
import com.simohypers.limusic.domain.utils.BlockedArtist
import com.simohypers.limusic.domain.utils.blockArtist
import com.simohypers.limusic.domain.utils.blockList
import com.simohypers.limusic.domain.utils.BlockList
import com.simohypers.limusic.domain.utils.allowAi
import com.simohypers.limusic.domain.utils.markAi
import limusic.composeapp.generated.resources.ai_marked_toast
import limusic.composeapp.generated.resources.ai_shows_again
import limusic.composeapp.generated.resources.Res
import limusic.composeapp.generated.resources.blocked_artist
import limusic.composeapp.generated.resources.error
import limusic.composeapp.generated.resources.loading
import limusic.composeapp.generated.resources.starting_radio

abstract class BaseViewModel :
    ViewModel(),
    KoinComponent {
    protected val mediaPlayerHandler: MediaPlayerHandler by inject<MediaPlayerHandler>()
    private val _nowPlayingVideoId: MutableStateFlow<String> = MutableStateFlow("")

    /**
     * Get now playing video id
     * If empty, no video is playing
     */
    val nowPlayingVideoId: StateFlow<String> get() = _nowPlayingVideoId

    /**
     * Tag for logging
     */
    protected val tag: String = this::class.simpleName ?: "BaseViewModel"

    private var reloadJob: Job? = null

    /**
     * The page could not load: [reload] runs by itself the next time a network comes back (or the
     * phone moves to another one), if [stillFailed] by then. Called where a page records its
     * error; a later call replaces the earlier one.
     */
    protected fun reloadWhenOnline(
        stillFailed: () -> Boolean,
        reload: () -> Unit,
    ) {
        reloadJob?.cancel()
        reloadJob =
            viewModelScope.launch {
                Connectivity.reconnects().first()
                if (stillFailed()) {
                    log("Back online: loading the page again")
                    reload()
                }
            }
    }

    /**
     * Log with viewModel tag
     */
    protected fun log(
        message: String,
        logType: LogLevel = LogLevel.DEBUG,
    ) {
        when (logType) {
            LogLevel.DEBUG -> Logger.d(tag, message)
            LogLevel.INFO -> Logger.i(tag, message)
            LogLevel.WARN -> Logger.w(tag, message)
            LogLevel.ERROR -> Logger.e(tag, message)
        }
    }

    /**
     * Cancel all jobs
     */
    override fun onCleared() {
        super.onCleared()
        viewModelScope.cancel()
        log("ViewModel cleared")
    }

    init {
        getNowPlayingVideoId()
    }

    companion object {
        private val waits = MutableStateFlow<List<StringResource>>(emptyList())

        /** What the app is fetching behind a closed menu, newest last, for the pill above the mini player. */
        val busyLabels: StateFlow<List<StringResource>> = waits

        private val plays = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

        /** A play the user asked for (a tapped song, Play, Shuffle, a radio), for the open-player setting. */
        val userPlays: SharedFlow<Unit> = plays
    }

    /** Runs [block] with the pill above the mini player saying [label]. */
    protected suspend fun <T> busy(
        label: StringResource,
        block: suspend () -> T,
    ): T {
        waits.update { it + label }
        try {
            return block()
        } finally {
            waits.update { it - label }
        }
    }

    /** This flow, with the pill above the mini player saying [label] until it ends. */
    protected fun <T> Flow<T>.busy(label: StringResource): Flow<T> =
        onStart { waits.update { it + label } }.onCompletion { waits.update { it - label } }

    /**
     * Block artist: left out of what Limusic picks from now on, their upcoming songs out of the
     * queue, and the song playing skipped if it's theirs.
     */
    fun blockArtist(
        id: String?,
        name: String,
    ) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        val store = get<DataStoreManager>()
        viewModelScope.launch {
            store.blockArtist(BlockedArtist(id?.takeIf { it.isNotBlank() }, clean))
            mediaPlayerHandler.purgeBlocked(store.blockList())
            makeToast(org.jetbrains.compose.resources.getString(Res.string.blocked_artist, clean))
        }
    }

    /**
     * Mark as AI (offered while the AI filter is on): hidden from what Limusic picks, and their
     * upcoming songs out of the queue, skipping the one playing if it's theirs, like a block.
     */
    fun markAi(
        id: String?,
        name: String,
    ) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        val channel = id?.takeIf { it.isNotBlank() }
        val store = get<DataStoreManager>()
        viewModelScope.launch {
            store.markAi(BlockedArtist(channel, clean))
            // By channel id only: a name would take another artist of the same name with it, so a
            // row that links no channel leaves the queue alone.
            channel?.let { mediaPlayerHandler.purgeBlocked(BlockList(listOf(BlockedArtist(it, "")))) }
            makeToast(org.jetbrains.compose.resources.getString(Res.string.ai_marked_toast, clean))
        }
    }

    /** Not AI, from an AI artist's page: beats every list for them. */
    fun allowAi(
        id: String?,
        name: String,
    ) {
        val store = get<DataStoreManager>()
        viewModelScope.launch {
            store.allowAi(BlockedArtist(id?.takeIf { it.isNotBlank() }, name.trim()))
            makeToast(org.jetbrains.compose.resources.getString(Res.string.ai_shows_again, name.trim()))
        }
    }

    fun makeToast(message: String?) {
        showToast(
            message = message ?: "NO MESSAGE",
            duration = ToastDuration.Short,
            gravity = ToastGravity.Bottom,
        )
    }

    protected fun getString(resId: StringResource): String =
        runBlocking {
            org.jetbrains.compose.resources
                .getString(resId)
        }

    // Loading dialog
    private val _showLoadingDialog: MutableStateFlow<Pair<Boolean, String>> = MutableStateFlow(false to getString(Res.string.loading))
    val showLoadingDialog: StateFlow<Pair<Boolean, String>> get() = _showLoadingDialog

    fun showLoadingDialog(message: String? = null) {
        _showLoadingDialog.value = true to (message ?: getString(Res.string.loading))
    }

    fun hideLoadingDialog() {
        _showLoadingDialog.value = false to getString(Res.string.loading)
    }

    private fun getNowPlayingVideoId() {
        viewModelScope.launch {
            combine(mediaPlayerHandler.nowPlayingState, mediaPlayerHandler.controlState) { nowPlayingState, controlState ->
                Pair(nowPlayingState, controlState)
            }.collect { (nowPlayingState, controlState) ->
                if (controlState.isPlaying) {
                    _nowPlayingVideoId.value = nowPlayingState.songEntity?.videoId ?: ""
                } else {
                    _nowPlayingVideoId.value = ""
                }
            }
        }
    }

    /**
     * The shuffle mode the queue plays [sourceId] in while it's the one playing (started from it,
     * and autoplay hasn't moved on past its end), or null when it isn't: a page's Shuffle lights up
     * and ticks its menu from this.
     */
    fun shuffleModeFor(sourceId: String?): Flow<ShuffleMode?> =
        combine(mediaPlayerHandler.queueData, mediaPlayerHandler.currentSongIndex, mediaPlayerHandler.controlState) { queue, index, control ->
            pageShuffleMode(queue, index, control, sourceId)
        }.distinctUntilChanged()

    /**
     * A playlist or album page's shuffle menu pick. While the queue plays that page the mode changes
     * in place and the song carries on (the mode it's already in does nothing); otherwise [start]
     * starts the page in it, given whether that's dynamic.
     */
    protected fun shuffleFrom(
        mode: ShuffleMode,
        sourceId: String?,
        start: (dynamic: Boolean) -> Unit,
    ) {
        val current = pageShuffleMode(mediaPlayerHandler.queueData.value, mediaPlayerHandler.currentSongIndex.value, mediaPlayerHandler.controlState.value, sourceId)
        when {
            current == mode -> Unit
            current != null -> mediaPlayerHandler.setShuffle(mode)
            else -> start(mode == ShuffleMode.Dynamic)
        }
    }

    private fun pageShuffleMode(
        queue: QueueData?,
        index: Int,
        control: ControlState,
        sourceId: String?,
    ): ShuffleMode? {
        val data = queue?.data ?: return null
        val row = data.listTracks.getOrNull(index)
        return when {
            sourceId == null || row == null || row.autoplay || data.playlistId != sourceId -> null
            !control.isShuffle -> ShuffleMode.Off
            control.isDynamicShuffle -> ShuffleMode.Dynamic
            else -> ShuffleMode.On
        }
    }

    /**
     * Communicate with SimpleMediaServiceHandler to load media item
     */
    fun setQueueData(queueData: QueueData.Data) {
        mediaPlayerHandler.setQueueData(queueData)
    }

    fun <T> loadMediaItem(
        anyTrack: T,
        type: String,
        index: Int? = null,
    ) {
        viewModelScope.launch {
            mediaPlayerHandler.loadMediaItem(
                anyTrack = anyTrack,
                type = type,
                index = index,
            )
            plays.tryEmit(Unit)
        }
    }

    private val playbackSongRepository: SongRepository by inject<SongRepository>()

    /**
     * Plays what a YouTube play button points at, as the queue `/next` returns for it: a song's
     * radio (an `RD…` id), or a playlist, an album, a shelf's "Play all" as a plain list. Used by
     * Home's card play buttons and shelf headers, so they never need to open a page first.
     */
    fun playFromEndpoint(
        endpoint: YouTubeWatchEndpoint,
        name: String,
    ) {
        val isRadio = endpoint.playlistId?.isRadioQueueId() == true
        viewModelScope.launch {
            playbackSongRepository.getRadioFromEndpoint(endpoint).busy(if (isRadio) Res.string.starting_radio else Res.string.loading).collectLatest { res ->
                val tracks = res.data?.first
                if (res is Resource.Success && !tracks.isNullOrEmpty()) {
                    setQueueData(
                        QueueData.Data(
                            listTracks = tracks.toCollection(arrayListOf<Track>()),
                            firstPlayedTrack = tracks.first(),
                            playlistId = endpoint.playlistId,
                            playlistName = name,
                            playlistType = if (isRadio) PlaylistType.RADIO else PlaylistType.PLAYLIST,
                            continuation = res.data?.second,
                            nextContinuation = true,
                        ),
                    )
                    loadMediaItem(tracks.first(), if (isRadio) Config.RADIO_CLICK else Config.PLAYLIST_CLICK, 0)
                } else {
                    makeToast(res.message ?: getString(Res.string.error))
                }
            }
        }
    }
}