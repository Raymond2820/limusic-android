package com.simohypers.limusic

import com.simohypers.limusic.data.mediaservice.AvPlayerAdapter
import com.simohypers.limusic.data.mediaservice.engine.EnginePlayerAdapter
import com.simohypers.limusic.domain.data.player.GenericMediaItem
import com.simohypers.limusic.domain.data.player.GenericMediaMetadata
import com.simohypers.limusic.domain.data.player.PlayerConstants
import com.simohypers.limusic.domain.data.player.PlayerError
import com.simohypers.limusic.domain.mediaservice.handler.MediaPlayerHandler
import com.simohypers.limusic.domain.mediaservice.player.MediaPlayerListener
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

private const val TAG = "PlayerSelfTest"
private const val ENV = "LIMUSIC_SELFTEST_PLAYER"
private const val DEFAULT_VIDEO_ID = "dQw4w9WgXcQ"

/**
 * Drives the player (AvPlayerAdapter, or EnginePlayerAdapter with `LIMUSIC_ENGINE=advanced`) directly, under the handler: play, seek, pause,
 * resume, then a seek near the end to see the song finish. Each step logs `Player self-test: ...`
 * to app.log and the run ends with PASS or FAIL.
 * `SIMCTL_CHILD_LIMUSIC_SELFTEST_PLAYER=1 xcrun simctl launch booted com.raymond.limusic` (or `=<videoId>`).
 */
@OptIn(DelicateCoroutinesApi::class)
internal fun maybeSelfTestPlayer() {
    val value = NSProcessInfo.processInfo.environment[ENV] as? String ?: return
    val videoId = value.takeIf { it.length == 11 } ?: DEFAULT_VIDEO_ID
    GlobalScope.launch(Dispatchers.Main) {
        delay(3_000) // the PoToken WebView needs the first window
        val player = KoinPlatformTools.defaultContext().get().get<MediaPlayerHandler>().player
        val av = player as? AvPlayerAdapter
        val engine = player as? EnginePlayerAdapter
        fun diagnostics() = av?.avDiagnostics() ?: engine?.diagnostics()
        val failures = mutableListOf<String>()
        fun log(step: String) = Logger.i(TAG, "Player self-test: $step (pos ${player.currentPosition} ms, state ${player.playbackState}, playing ${player.isPlaying})")
        fun expect(ok: Boolean, what: String) {
            if (!ok) failures += what
            Logger.i(TAG, "Player self-test: ${if (ok) "ok" else "FAIL"} $what")
        }
        val events = mutableListOf<String>()
        player.addListener(
            object : MediaPlayerListener {
                override fun onPlaybackStateChanged(playbackState: Int) { events += "state $playbackState" }
                override fun onIsPlayingChanged(isPlaying: Boolean) { events += "playing $isPlaying" }
                override fun onPlayerError(error: PlayerError) { events += "error ${error.message}" }
                override fun onSeeked(positionMs: Long) { events += "seeked $positionMs" }
            },
        )
        suspend fun waitFor(timeoutMs: Long, condition: () -> Boolean): Boolean =
            withTimeoutOrNull(timeoutMs) {
                while (!condition()) delay(100)
                true
            } ?: false

        val started = kotlin.time.TimeSource.Monotonic.markNow()
        player.setMediaItem(GenericMediaItem(videoId, videoId, GenericMediaMetadata(title = "self-test")))
        player.play()
        expect(waitFor(60_000) { player.isPlaying }, "starts playing (${started.elapsedNow().inWholeMilliseconds} ms)")
        log("playing; duration ${player.duration} ms; ${diagnostics()}")

        delay(3_000)
        expect(player.currentPosition in 2_000..5_000, "position advances, ${player.currentPosition} ms after 3 s")

        player.seekTo(60_000)
        expect(waitFor(15_000) { player.isPlaying && player.currentPosition in 60_000..62_000 }, "seek to 60 s lands (${player.currentPosition} ms)")
        delay(2_000)
        expect(player.currentPosition in 61_000..64_000, "plays on after seek (${player.currentPosition} ms)")
        log("after seek; buffered ${player.bufferedPosition} ms; ${diagnostics()}")

        player.pause()
        delay(1_000)
        val pausedAt = player.currentPosition
        delay(1_500)
        expect(!player.isPlaying && abs(player.currentPosition - pausedAt) < 100, "pause holds position ($pausedAt -> ${player.currentPosition} ms)")
        expect(player.playbackState == PlayerConstants.STATE_READY, "paused state is READY (${player.playbackState})")

        player.play()
        expect(waitFor(10_000) { player.isPlaying }, "resumes")
        delay(2_000)
        expect(player.currentPosition > pausedAt + 1_000, "position advances after resume (${player.currentPosition} ms)")

        val duration = player.duration
        if (duration > 10_000) {
            player.seekTo(duration - 5_000)
            expect(
                waitFor(20_000) { player.playbackState == PlayerConstants.STATE_ENDED },
                "song ends after seeking to 5 s before its end (${player.currentPosition}/$duration ms)",
            )
            log("end; ${diagnostics()}")
        } else {
            expect(false, "duration known ($duration)")
        }

        Logger.i(TAG, "Player self-test events: ${events.joinToString()}")
        Logger.i(TAG, "Player self-test: ${if (failures.isEmpty()) "PASS" else "FAIL (${failures.joinToString("; ")})"}")
        player.stop()
    }
}
