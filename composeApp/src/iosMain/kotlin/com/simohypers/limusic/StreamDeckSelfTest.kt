package com.simohypers.limusic

import com.simohypers.limusic.data.mediaservice.StreamUrlResolver
import com.simohypers.limusic.data.mediaservice.engine.EnginePlayerAdapter
import com.simohypers.limusic.data.mediaservice.streamRepositoryResolver
import com.simohypers.limusic.domain.data.player.GenericMediaItem
import com.simohypers.limusic.domain.data.player.GenericMediaMetadata
import com.simohypers.limusic.domain.data.player.GenericPlaybackParameters
import com.simohypers.limusic.domain.data.player.PlayerConstants
import com.simohypers.limusic.domain.data.player.PlayerError
import com.simohypers.limusic.domain.mediaservice.handler.MediaPlayerHandler
import com.simohypers.limusic.domain.mediaservice.handler.PlayerEvent
import com.simohypers.limusic.domain.mediaservice.player.MediaPlayerListener
import com.simohypers.limusic.domain.repository.StreamRepository
import com.simohypers.limusic.logger.Logger
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.mp.KoinPlatformTools
import platform.Foundation.NSProcessInfo
import kotlin.math.abs
import kotlin.time.TimeSource

private const val TAG = "StreamDeckSelfTest"
private const val ENV = "LIMUSIC_SELFTEST_STREAM_DECK"
private const val LIVE_ID = "jfKfPfyJRdk" // a 24/7 live broadcast

// Apple's public HLS example (fragmented MP4, has an audio rendition): a forced playlist when no YouTube one is at hand.
private const val FORCED_HLS = "https://devstreaming-cdn.apple.com/videos/streaming/examples/img_bipbop_adv_example_fmp4/master.m3u8"

/**
 * The Advanced engine's [StreamDeck][com.simohypers.limusic.data.mediaservice.engine.StreamDeck] (7.4b), on its own
 * EnginePlayerAdapter whatever engine the app launched with (the handler's player is stopped first).
 * `LIMUSIC_SELFTEST_STREAM_DECK=live[:videoId]` resolves a live broadcast the app's way (default [LIVE_ID]);
 * `=hls[:url]` hands the player a playlist URL as the resolver's answer (default [FORCED_HLS]), as an HLS audio
 * fallback reaches it. Play, position advances, pause holds, resume, 1.5× (+3 semitones, not applied) and back
 * to 1× (7.10b); for a playlist with a length also a seek and
 * the end. Logs `Stream deck self-test: ...` and PASS or FAIL.
 */
@OptIn(DelicateCoroutinesApi::class)
internal fun maybeSelfTestStreamDeck() {
    val value = NSProcessInfo.processInfo.environment[ENV] as? String ?: return
    val mode = value.substringBefore(':')
    val arg = value.substringAfter(':', "").ifEmpty { null }
    GlobalScope.launch(Dispatchers.Main) {
        delay(3_000) // the PoToken WebView needs the first window
        val koin = KoinPlatformTools.defaultContext().get()
        koin.get<MediaPlayerHandler>().onPlayerEvent(PlayerEvent.Stop)
        val id: String
        val resolver: StreamUrlResolver
        if (mode == "hls") {
            val url = arg ?: FORCED_HLS
            id = "forcedHls01"
            resolver = StreamUrlResolver { _, _ -> url }
        } else {
            id = arg ?: LIVE_ID
            expireSavedFormat(koin.get<StreamRepository>(), id)
            resolver = streamRepositoryResolver(koin.get(), koin.get())
        }
        val player = EnginePlayerAdapter(resolver)
        val failures = mutableListOf<String>()
        fun log(step: String) =
            Logger.i(TAG, "Stream deck self-test: $step (pos ${player.currentPosition} ms, state ${player.playbackState}, playing ${player.isPlaying})")
        fun expect(ok: Boolean, what: String) {
            if (!ok) failures += what
            Logger.i(TAG, "Stream deck self-test: ${if (ok) "ok" else "FAIL"} $what")
        }
        val events = mutableListOf<String>()
        player.addListener(
            object : MediaPlayerListener {
                override fun onPlayerError(error: PlayerError) { events += "error ${error.message}" }
                override fun onPlaybackStateChanged(playbackState: Int) { events += "state $playbackState" }
            },
        )
        suspend fun waitFor(timeoutMs: Long, condition: () -> Boolean): Boolean =
            withTimeoutOrNull(timeoutMs) {
                while (!condition()) delay(100)
                true
            } ?: false

        Logger.i(TAG, "Stream deck self-test: $mode, $id")
        val started = TimeSource.Monotonic.markNow()
        player.setMediaItem(GenericMediaItem(id, id, GenericMediaMetadata(title = "Stream deck self-test")))
        player.play()
        expect(waitFor(30_000) { player.isPlaying }, "starts playing (${started.elapsedNow().inWholeMilliseconds} ms)")
        expect(player.diagnostics().contains("stream deck"), "on the stream deck (${player.diagnostics()})")
        log("playing; duration ${player.duration} ms")

        val from = player.currentPosition
        delay(4_000)
        expect(player.currentPosition - from in 2_500..5_500, "position advances, ${player.currentPosition - from} ms in 4 s")

        player.pause()
        delay(500)
        val pausedAt = player.currentPosition
        delay(2_000)
        expect(!player.isPlaying && abs(player.currentPosition - pausedAt) < 300, "pause holds (${player.currentPosition} vs $pausedAt ms)")
        player.play()
        expect(waitFor(10_000) { player.isPlaying }, "resumes")

        // 7.10b: speed applies on the stream deck (AVPlayer's rate), a transpose doesn't (it has no time-pitch unit).
        player.playbackParameters = GenericPlaybackParameters(1.5f, 1.1892071f) // 1.5×, +3 semitones
        delay(1_000)
        val fastFrom = player.currentPosition
        delay(4_000)
        expect(player.currentPosition - fastFrom in 5_000..7_000, "1.5× (+3 ignored) plays at 1.5: ${player.currentPosition - fastFrom} ms in 4 s")
        player.playbackParameters = GenericPlaybackParameters.DEFAULT
        delay(1_000)
        val backFrom = player.currentPosition
        delay(4_000)
        expect(player.currentPosition - backFrom in 3_000..5_000, "back to 1×: ${player.currentPosition - backFrom} ms in 4 s")

        val duration = player.duration
        if (duration > 0) {
            val target = (duration / 2).coerceAtMost(60_000)
            player.seekTo(target)
            expect(waitFor(10_000) { player.isPlaying && player.currentPosition in target..target + 3_000 }, "seek to $target ms lands (${player.currentPosition} ms)")
            player.seekTo(duration - 4_000)
            expect(
                waitFor(20_000) { player.playbackState == PlayerConstants.STATE_ENDED },
                "ends on its own (${player.currentPosition} of $duration ms, state ${player.playbackState})",
            )
        } else {
            log("no length (live), no seek or end")
        }
        log("events: ${events.joinToString()}")
        expect(events.none { it.startsWith("error") }, "no player error")
        player.stop()
        player.release()
        Logger.i(TAG, "Stream deck self-test: ${if (failures.isEmpty()) "PASS" else "FAIL (${failures.joinToString("; ")})"}")
    }
}
