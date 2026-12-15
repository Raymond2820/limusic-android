package com.simohypers.limusic.data.mediaservice

import com.simohypers.limusic.domain.data.player.GenericMediaItem
import com.simohypers.limusic.domain.mediaservice.handler.MediaPlayerHandler
import com.simohypers.limusic.domain.mediaservice.handler.PlayerEvent
import com.simohypers.limusic.domain.mediaservice.player.MediaPlayerListener
import com.simohypers.limusic.logger.Logger
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import platform.Foundation.NSURL
import platform.Foundation.NSURLSession
import platform.Foundation.dataTaskWithURL
import platform.MediaPlayer.MPChangePlaybackPositionCommandEvent
import platform.MediaPlayer.MPMediaItemArtwork
import platform.MediaPlayer.MPMediaItemPropertyAlbumTitle
import platform.MediaPlayer.MPMediaItemPropertyArtist
import platform.MediaPlayer.MPMediaItemPropertyArtwork
import platform.MediaPlayer.MPMediaItemPropertyPlaybackDuration
import platform.MediaPlayer.MPMediaItemPropertyTitle
import platform.MediaPlayer.MPNowPlayingInfoCenter
import platform.MediaPlayer.MPNowPlayingInfoMediaTypeAudio
import platform.MediaPlayer.MPNowPlayingInfoPropertyDefaultPlaybackRate
import platform.MediaPlayer.MPNowPlayingInfoPropertyElapsedPlaybackTime
import platform.MediaPlayer.MPNowPlayingInfoPropertyMediaType
import platform.MediaPlayer.MPNowPlayingInfoPropertyPlaybackRate
import platform.MediaPlayer.MPRemoteCommand
import platform.MediaPlayer.MPRemoteCommandCenter
import platform.MediaPlayer.MPRemoteCommandEvent
import platform.MediaPlayer.MPRemoteCommandHandlerStatus
import platform.MediaPlayer.MPRemoteCommandHandlerStatusCommandFailed
import platform.MediaPlayer.MPRemoteCommandHandlerStatusNoActionableNowPlayingItem
import platform.MediaPlayer.MPRemoteCommandHandlerStatusSuccess
import platform.UIKit.UIImage
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * Lock screen, Control Center and headphone controls: iOS's counterpart of the Media3 session and its
 * notification on Android.
 *
 * Publishes the current song to MPNowPlayingInfoCenter (title, artist, album, artwork, duration,
 * position and rate; iOS moves the scrubber on its own from the rate) and answers MPRemoteCommandCenter.
 * As on Android, play, pause and seek go straight to the player and next/previous go through the handler,
 * which owns the queue. Everything runs on the main thread, where the player calls its listeners.
 */
@OptIn(ExperimentalForeignApi::class)
class NowPlayingCenter(
    private val handler: MediaPlayerHandler,
) : MediaPlayerListener {
    private val player get() = handler.player
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val infoCenter = MPNowPlayingInfoCenter.defaultCenter()
    private val commands = MPRemoteCommandCenter.sharedCommandCenter()
    private var started = false

    private var shownItem: GenericMediaItem? = null
    private var artworkUrl: String? = null
    private var artwork: MPMediaItemArtwork? = null

    /** Remote commands iOS can send, by name; the self-test calls them the same way. */
    enum class Command { Play, Pause, Toggle, Next, Previous }

    fun start() {
        if (started) return
        started = true
        player.addListener(this)
        register(commands.playCommand) { run(Command.Play) }
        register(commands.pauseCommand) { run(Command.Pause) }
        register(commands.togglePlayPauseCommand) { run(Command.Toggle) }
        register(commands.nextTrackCommand) { run(Command.Next) }
        register(commands.previousTrackCommand) { run(Command.Previous) }
        register(commands.changePlaybackPositionCommand) { event ->
            val seconds = (event as? MPChangePlaybackPositionCommandEvent)?.positionTime
            if (seconds == null || player.currentMediaItem == null) {
                MPRemoteCommandHandlerStatusCommandFailed
            } else {
                seekTo((seconds * 1000).toLong())
                MPRemoteCommandHandlerStatusSuccess
            }
        }
        // No ±15 s skip buttons: with them iOS shows those instead of next/previous.
        commands.skipForwardCommand.enabled = false
        commands.skipBackwardCommand.enabled = false
        update()
        Logger.i(TAG, "lock screen controls registered")
    }

    fun run(command: Command): MPRemoteCommandHandlerStatus {
        if (player.currentMediaItem == null) return MPRemoteCommandHandlerStatusNoActionableNowPlayingItem
        Logger.i(TAG, "remote command $command")
        when (command) {
            Command.Play -> player.play()
            Command.Pause -> player.pause()
            Command.Toggle -> if (player.playWhenReady) player.pause() else player.play()
            Command.Next -> scope.launch { handler.onPlayerEvent(PlayerEvent.Next) }
            Command.Previous -> scope.launch { handler.onPlayerEvent(PlayerEvent.Previous) }
        }
        return MPRemoteCommandHandlerStatusSuccess
    }

    fun seekTo(positionMs: Long) {
        Logger.i(TAG, "remote seek to $positionMs ms")
        player.seekTo(positionMs.coerceAtLeast(0))
    }

    /** What the lock screen shows now, for the self-test. */
    fun currentInfo(): Map<Any?, *>? = infoCenter.nowPlayingInfo

    // MediaPlayerListener: anything that moves the title, the duration, the position or the rate.

    override fun onMediaItemTransition(
        mediaItem: GenericMediaItem?,
        reason: Int,
    ) = update()

    override fun onTimelineChanged(
        list: List<GenericMediaItem>,
        reason: String,
    ) = update()

    override fun onIsPlayingChanged(isPlaying: Boolean) = update()

    override fun onPlaybackStateChanged(playbackState: Int) = update()

    override fun onSeeked(positionMs: Long) = update(positionMs)

    private fun update(positionMs: Long = player.currentPosition) {
        val item = player.currentMediaItem
        if (item == null) {
            if (shownItem != null) infoCenter.nowPlayingInfo = null
            shownItem = null
            return
        }
        shownItem = item
        val meta = item.metadata
        if (meta.artworkUri != artworkUrl) loadArtwork(meta.artworkUri)
        val info = mutableMapOf<Any?, Any?>()
        info[MPMediaItemPropertyTitle] = meta.title ?: ""
        meta.artist?.let { info[MPMediaItemPropertyArtist] = it }
        meta.albumTitle?.let { info[MPMediaItemPropertyAlbumTitle] = it }
        player.duration.takeIf { it > 0 }?.let { info[MPMediaItemPropertyPlaybackDuration] = it / 1000.0 }
        info[MPNowPlayingInfoPropertyElapsedPlaybackTime] = positionMs.coerceAtLeast(0) / 1000.0
        val speed = player.playbackParameters.speed.toDouble()
        info[MPNowPlayingInfoPropertyPlaybackRate] = if (player.isPlaying) speed else 0.0
        info[MPNowPlayingInfoPropertyDefaultPlaybackRate] = speed
        info[MPNowPlayingInfoPropertyMediaType] = MPNowPlayingInfoMediaTypeAudio.toLong()
        artwork?.let { info[MPMediaItemPropertyArtwork] = it }
        infoCenter.nowPlayingInfo = info
    }

    private fun loadArtwork(url: String?) {
        artworkUrl = url
        artwork = null
        // App Transport Security refuses plain http, and some saved thumbnails are http.
        val nsUrl = url?.replaceFirst("http://", "https://")?.let { NSURL.URLWithString(it) } ?: return
        NSURLSession.sharedSession
            .dataTaskWithURL(nsUrl) { data, _, error ->
                val image = data?.let { UIImage.imageWithData(it) }
                if (image == null) {
                    Logger.w(TAG, "artwork failed: ${error?.localizedDescription}")
                    // Forget the URL so the next update (play, pause, seek, next song) tries again.
                    dispatch_async(dispatch_get_main_queue()) { if (artworkUrl == url) artworkUrl = null }
                    return@dataTaskWithURL
                }
                dispatch_async(dispatch_get_main_queue()) {
                    if (artworkUrl != url) return@dispatch_async
                    artwork = MPMediaItemArtwork(boundsSize = image.size, requestHandler = { _ -> image })
                    update()
                }
            }.resume()
    }

    private fun register(
        command: MPRemoteCommand,
        block: (MPRemoteCommandEvent?) -> MPRemoteCommandHandlerStatus,
    ) {
        command.enabled = true
        command.addTargetWithHandler { event -> block(event) }
    }

    private companion object {
        const val TAG = "NowPlaying"
    }
}
