package com.simohypers.limusic.data.mediaservice.engine

import com.simohypers.limusic.logger.Logger
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readValue
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemDidPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerItemFailedToPlayToEndTimeErrorKey
import platform.AVFoundation.AVPlayerItemFailedToPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerItemStatusFailed
import platform.AVFoundation.AVPlayerItemStatusReadyToPlay
import platform.AVFoundation.AVPlayerTimeControlStatusPlaying
import platform.AVFoundation.AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate
import platform.AVFoundation.CMTimeRangeValue
import platform.AVFoundation.automaticallyWaitsToMinimizeStalling
import platform.AVFoundation.currentItem
import platform.AVFoundation.currentTime
import platform.AVFoundation.duration
import platform.AVFoundation.error
import platform.AVFoundation.loadedTimeRanges
import platform.AVFoundation.pause
import platform.AVFoundation.playImmediatelyAtRate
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

private const val TAG = "Engine"

/**
 * The Advanced player's deck for what the engine can't read (docs/audio-engine.md, Architecture): live broadcasts
 * and HLS audio fallbacks (#802) play from their playlist through an `AVPlayer`, as on Standard. Effects off and no
 * crossfade, as Android does for live/HLS; [speed] applies (AVPlayer's rate, no transpose), as on Standard. Main thread only; [onChange] is called on the item's end or failure.
 */
@OptIn(ExperimentalForeignApi::class)
internal class StreamDeck(
    private val onChange: () -> Unit,
) {
    private var player = newPlayer()
    private var observers: List<NSObjectProtocol> = emptyList()
    private var wantPlaying = false
    private var failedToEnd: String? = null

    val hasItem: Boolean get() = player.currentItem != null

    /** The rate it plays at; changed while playing, it applies at once. */
    var speed: Float = 1f
        set(value) {
            field = value
            if (wantPlaying && hasItem && !ended) player.playImmediatelyAtRate(value)
        }

    /** The item played to its end (a VOD playlist; a live one doesn't end while it is on air). */
    var ended = false
        private set

    val isPlaying: Boolean get() = hasItem && player.timeControlStatus == AVPlayerTimeControlStatusPlaying

    /** Not ready yet, or stalled waiting for segments. */
    val waiting: Boolean
        get() {
            val item = player.currentItem ?: return false
            return item.status != AVPlayerItemStatusReadyToPlay ||
                (wantPlaying && player.timeControlStatus == AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate)
        }

    /** Why the item failed, or null while it hasn't. */
    val failure: String?
        get() {
            failedToEnd?.let { return it }
            val item = player.currentItem ?: return null
            return if (item.status == AVPlayerItemStatusFailed) item.error?.describe() ?: "AVPlayerItem failed" else null
        }

    var volume: Float
        get() = player.volume
        set(value) {
            player.volume = value
        }

    fun load(
        url: String,
        startMs: Long,
        playing: Boolean,
    ): Boolean {
        clear()
        val nsUrl = NSURL.URLWithString(url) ?: return false
        val item = AVPlayerItem(uRL = nsUrl)
        observe(item)
        player.replaceCurrentItemWithPlayerItem(item)
        if (startMs > 0) seek(startMs)
        if (playing) play() else wantPlaying = false
        return true
    }

    fun play() {
        wantPlaying = true
        if (hasItem && !ended) player.playImmediatelyAtRate(speed)
    }

    fun pause() {
        wantPlaying = false
        player.pause()
    }

    fun seek(ms: Long) {
        if (!hasItem) return
        ended = false
        val time = CMTimeMakeWithSeconds(ms.coerceAtLeast(0) / 1000.0, preferredTimescale = 1000)
        player.seekToTime(time, toleranceBefore = kCMTimeZero.readValue(), toleranceAfter = kCMTimeZero.readValue())
        if (wantPlaying) player.playImmediatelyAtRate(speed)
    }

    /** After a media services reset the player is dead: drops the item and makes a new one. */
    fun rebuild() {
        clear()
        val volume = player.volume
        player = newPlayer().also { it.volume = volume }
    }

    private fun newPlayer() = AVPlayer().apply { automaticallyWaitsToMinimizeStalling = true }

    /** Drops the item. */
    fun clear() {
        observers.forEach { NSNotificationCenter.defaultCenter.removeObserver(it) }
        observers = emptyList()
        wantPlaying = false
        ended = false
        failedToEnd = null
        if (hasItem) {
            player.pause()
            player.replaceCurrentItemWithPlayerItem(null)
        }
    }

    fun positionMs(): Long = if (hasItem) toMs(CMTimeGetSeconds(player.currentTime())) else 0

    /** The playlist's length, 0 while unknown and for a live one (indefinite). */
    fun durationMs(): Long = player.currentItem?.let { toMs(CMTimeGetSeconds(it.duration)) } ?: 0

    fun bufferedMs(): Long =
        player.currentItem
            ?.loadedTimeRanges
            ?.mapNotNull { (it as? NSValue)?.CMTimeRangeValue }
            ?.maxOfOrNull { toMs(CMTimeGetSeconds(CMTimeRangeGetEnd(it))) } ?: 0

    private fun observe(item: AVPlayerItem) {
        val center = NSNotificationCenter.defaultCenter
        observers =
            listOf(
                center.addObserverForName(AVPlayerItemDidPlayToEndTimeNotification, item, NSOperationQueue.mainQueue) { _ ->
                    if (player.currentItem == item) {
                        ended = true
                        onChange()
                    }
                },
                center.addObserverForName(AVPlayerItemFailedToPlayToEndTimeNotification, item, NSOperationQueue.mainQueue) { note ->
                    if (player.currentItem == item) {
                        val error = note?.userInfo?.get(AVPlayerItemFailedToPlayToEndTimeErrorKey) as? NSError
                        failedToEnd = error?.describe() ?: "AVPlayerItem failed to play to its end"
                        Logger.e(TAG, "stream deck: $failedToEnd")
                        onChange()
                    }
                },
            )
    }

    private fun NSError.describe() = "$localizedDescription (code $code)"

    private fun toMs(seconds: Double): Long = if (seconds.isNaN() || seconds.isInfinite() || seconds < 0) 0 else (seconds * 1000).toLong()
}
