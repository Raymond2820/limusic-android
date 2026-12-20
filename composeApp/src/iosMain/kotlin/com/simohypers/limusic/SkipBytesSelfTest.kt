package com.simohypers.limusic

import com.simohypers.limusic.data.mediaservice.StreamUrlResolver
import com.simohypers.limusic.data.mediaservice.engine.EnginePlayerAdapter
import com.simohypers.limusic.data.mediaservice.engine.EngineProof
import com.simohypers.limusic.data.mediaservice.engine.dropFromEngineCache
import com.simohypers.limusic.data.mediaservice.streamRepositoryResolver
import com.simohypers.limusic.domain.data.player.GenericMediaItem
import com.simohypers.limusic.domain.data.player.GenericMediaMetadata
import com.simohypers.limusic.domain.mediaservice.handler.MediaPlayerHandler
import com.simohypers.limusic.domain.mediaservice.handler.PlayerEvent
import com.simohypers.limusic.domain.repository.StreamRepository
import com.simohypers.limusic.logger.Logger
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.Koin
import org.koin.mp.KoinPlatformTools
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemAccessLogEvent
import platform.AVFoundation.accessLog
import platform.AVFoundation.automaticallyWaitsToMinimizeStalling
import platform.AVFoundation.currentTime
import platform.AVFoundation.duration
import platform.AVFoundation.pause
import platform.AVFoundation.play
import platform.AVFoundation.rate
import platform.AVFoundation.replaceCurrentItemWithPlayerItem
import platform.CoreMedia.CMTimeGetSeconds
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSURL

private const val TAG = "SkipBytesSelfTest"
private const val ENV = "LIMUSIC_SELFTEST_SKIP_BYTES"

// 4–6 min songs: a skip after a few seconds costs the most on a long song. Downloaded ones are left out.
private val SKIP_IDS = listOf("fJ9rUzIMcZQ", "1w7OgIMMRc4", "hTWKbfoikeg", "YlUKcNNmywk", "9bZkp7q19f0", "kJQP7kiw5Fk")
private const val TARGET_KB = 1024L // P8: ≤ 1 MB more than Standard
private const val SETTLE_MS = 3_000L

/**
 * P8 (7.8c): what a song skipped after a few seconds costs on each engine, on the iPhone.
 *
 * `LIMUSIC_SELFTEST_SKIP_BYTES=[n][:seconds]` (default 3 songs, 5 s): each song plays cold on both engines,
 * taking turns on which goes first: saved URL expired, engine cache's copy dropped. Heard (position > 0), then
 * [seconds] more, then skipped. Standard is a plain `AVPlayerItem(URL)` on its own `AVPlayer`, as
 * `AvPlayerAdapter` loads it, and its bytes are the item's access log (`numberOfBytesTransferred`) at the skip
 * and [SETTLE_MS] later. Advanced is its own `EnginePlayerAdapter`, stopped at the skip, and its bytes are the
 * engine's `bytes <id>:` count. The handler's player is stopped first. app.log gets one line per run and
 * `Skip bytes: PASS/FAIL` (Advanced ≤ Standard + 1 MB for every song).
 */
@OptIn(DelicateCoroutinesApi::class)
internal fun maybeSelfTestSkipBytes() {
    val value = NSProcessInfo.processInfo.environment[ENV] as? String ?: return
    GlobalScope.launch(Dispatchers.Main) {
        delay(3_000) // the PoToken WebView needs the first window
        skipBytes(KoinPlatformTools.defaultContext().get(), value)
    }
}

private suspend fun skipBytes(
    koin: Koin,
    value: String,
) {
    val parts = value.split(':')
    val n = parts.getOrNull(0)?.toIntOrNull() ?: 3
    val seconds = parts.getOrNull(1)?.toLongOrNull() ?: 5L
    val ids = SKIP_IDS.filterNot { EngineProof.isDownloaded(it) }.take(n)
    if (ids.size < n) Logger.w(TAG, "Skip bytes: only ${ids.size} songs not downloaded")
    koin.get<MediaPlayerHandler>().onPlayerEvent(PlayerEvent.Stop)
    val streams = koin.get<StreamRepository>()
    val resolver = streamRepositoryResolver(streams, koin.get())
    val engine = EnginePlayerAdapter(resolver)
    val rows = mutableListOf<String>()
    var ok = ids.isNotEmpty()
    ids.forEachIndexed { i, id ->
        val order = if (i % 2 == 0) listOf("standard", "advanced") else listOf("advanced", "standard")
        val kb = mutableMapOf<String, Long?>()
        order.forEach { which ->
            kb[which] = if (which == "standard") standardSkip(resolver, streams, id, seconds) else advancedSkip(engine, streams, id, seconds)
            delay(2_000)
        }
        val std = kb["standard"]
        val adv = kb["advanced"]
        val more = if (std != null && adv != null) adv - std else null
        if (more == null || more > TARGET_KB) ok = false
        rows += "$id Standard ${std ?: "failed"} KB, Advanced ${adv ?: "failed"} KB, ${more?.let { "${if (it >= 0) "+" else ""}$it KB" } ?: "?"}"
    }
    engine.release()
    rows.forEach { Logger.i(TAG, "Skip bytes: $it") }
    Logger.i(TAG, "Skip bytes: ${if (ok) "PASS" else "FAIL"} (skip after $seconds s heard, target Advanced ≤ Standard + $TARGET_KB KB)")
}

/** Standard: the song's KB from AVPlayer's access log, at the skip and [SETTLE_MS] after it; the later one counts. */
@OptIn(ExperimentalForeignApi::class)
private suspend fun standardSkip(
    resolver: StreamUrlResolver,
    streams: StreamRepository,
    id: String,
    seconds: Long,
): Long? {
    expireSavedFormat(streams, id)
    val url = resolver.resolve(GenericMediaItem(id, id, GenericMediaMetadata(title = "Skip $id")), false)
    val nsUrl = url?.let { NSURL.URLWithString(it) }
    if (nsUrl == null || nsUrl.fileURL) {
        Logger.w(TAG, "Skip bytes: standard $id: no stream URL ($url)")
        return null
    }
    val player = AVPlayer()
    player.automaticallyWaitsToMinimizeStalling = true
    val item = AVPlayerItem(uRL = nsUrl)
    player.replaceCurrentItemWithPlayerItem(item)
    player.play()
    val heard = withTimeoutOrNull(30_000) {
        while (!(player.rate > 0f && CMTimeGetSeconds(player.currentTime()) > 0.0)) delay(5)
    } != null
    if (!heard) {
        player.replaceCurrentItemWithPlayerItem(null)
        Logger.w(TAG, "Skip bytes: standard $id never played")
        return null
    }
    delay(seconds * 1_000)
    val atSkip = accessLogBytes(item)
    val position = CMTimeGetSeconds(player.currentTime())
    player.pause()
    player.replaceCurrentItemWithPlayerItem(null) // what a skip does to the old item in AvPlayerAdapter
    delay(SETTLE_MS)
    val after = accessLogBytes(item)
    Logger.i(
        TAG,
        "Skip bytes: standard $id ${atSkip / 1024} KB at the skip, ${after / 1024} KB ${SETTLE_MS / 1000} s later " +
            "(played to ${(position * 1000).toLong()} ms of ${(CMTimeGetSeconds(item.duration) * 1000).toLong()} ms)",
    )
    return after / 1024
}

private fun accessLogBytes(item: AVPlayerItem): Long =
    item.accessLog()?.events?.sumOf { (it as? AVPlayerItemAccessLogEvent)?.numberOfBytesTransferred ?: 0L } ?: 0L

/** Advanced: the engine's own count for the song (its `bytes` line) when it is stopped at the skip. */
private suspend fun advancedSkip(
    engine: EnginePlayerAdapter,
    streams: StreamRepository,
    id: String,
    seconds: Long,
): Long? {
    expireSavedFormat(streams, id)
    dropFromEngineCache(id)
    engine.setMediaItem(GenericMediaItem(id, id, GenericMediaMetadata(title = "Skip $id")))
    engine.play()
    val heard = withTimeoutOrNull(30_000) {
        while (!(engine.currentMediaItem?.mediaId == id && engine.isPlaying && engine.currentPosition > 0)) delay(5)
    } != null
    if (!heard) {
        engine.stop()
        Logger.w(TAG, "Skip bytes: advanced $id never played")
        return null
    }
    delay(seconds * 1_000)
    engine.stop() // logs `bytes <id>:` and cancels the fetch
    val (song, bytes) = engine.lastSongBytes ?: return null
    if (song != id) return null
    Logger.i(TAG, "Skip bytes: advanced $id ${bytes / 1024} KB at the skip")
    return bytes / 1024
}
