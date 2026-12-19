package com.simohypers.limusic

import com.simohypers.limusic.data.mediaservice.engine.EnginePlayerAdapter
import com.simohypers.limusic.data.mediaservice.engine.EnginePlayerAdapter.SimulatedEvent
import com.simohypers.limusic.domain.data.player.GenericMediaItem
import com.simohypers.limusic.domain.data.player.GenericMediaMetadata
import com.simohypers.limusic.domain.mediaservice.handler.MediaPlayerHandler
import com.simohypers.limusic.logger.Logger
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.mp.KoinPlatformTools
import platform.Foundation.NSProcessInfo

private const val TAG = "EngineSessionSelfTest"
private const val ENV = "LIMUSIC_SELFTEST_ENGINE_SESSION"

// Downloaded in the simulator (QueueSelfTest's first two), so the run doesn't depend on the network.
private val DEFAULT_IDS = listOf("dQw4w9WgXcQ", "fJ9rUzIMcZQ")

/**
 * Session and system on the Advanced engine (7.6), on the handler's player (launch with `LIMUSIC_ENGINE=advanced`):
 * the engine pauses 1 s after a pause and resumes where it was; an interruption (iOS stops the engine) resumes on
 * "ended + shouldResume"; a configuration change (iOS stops the engine) while playing resumes in place, while paused
 * stays paused; headphones out (configuration change, then the route change) stays paused without resuming; a media
 * services reset rebuilds the engine and plays on; the engine keeps running across a change of song while playing.
 * The events are posted as iOS posts them (`EnginePlayerAdapter.simulate`). `Engine session self-test: PASS/FAIL`.
 * `SIMCTL_CHILD_LIMUSIC_ENGINE=advanced SIMCTL_CHILD_LIMUSIC_SELFTEST_ENGINE_SESSION=1 xcrun simctl launch booted
 * com.raymond.limusic` (or `=id1,id2`).
 */
@OptIn(DelicateCoroutinesApi::class)
internal fun maybeSelfTestEngineSession() {
    val value = NSProcessInfo.processInfo.environment[ENV] as? String ?: return
    val ids = value.split(',').filter { it.length == 11 }.takeIf { it.size == 2 } ?: DEFAULT_IDS
    GlobalScope.launch(Dispatchers.Main) {
        delay(3_000) // the PoToken WebView needs the first window
        val player = KoinPlatformTools.defaultContext().get().get<MediaPlayerHandler>().player
        val engine = player as? EnginePlayerAdapter
        if (engine == null) {
            Logger.i(TAG, "Engine session self-test: FAIL (not on the Advanced engine; launch with LIMUSIC_ENGINE=advanced)")
            return@launch
        }
        val failures = mutableListOf<String>()

        fun state() =
            "pos ${player.currentPosition} ms, playing ${player.isPlaying}, playWhenReady ${player.playWhenReady}, " +
                "engine running ${engine.engineRunning}, index ${player.currentMediaItemIndex}"

        fun expect(
            ok: Boolean,
            what: String,
        ) {
            if (!ok) failures += what
            Logger.i(TAG, "Engine session self-test: ${if (ok) "ok" else "FAIL"} $what (${state()})")
        }

        suspend fun playing(timeoutMs: Long = 60_000): Boolean =
            withTimeoutOrNull(timeoutMs) {
                while (!(player.isPlaying && player.currentPosition > 500)) delay(50)
                true
            } ?: false

        // Played on from [from] for about [waitedMs]: not back at the start, not jumped ahead.
        fun resumedNear(
            from: Long,
            waitedMs: Long,
        ): Boolean {
            val pos = player.currentPosition
            return player.isPlaying && engine.engineRunning && pos in (from + waitedMs / 3)..(from + waitedMs + 600)
        }

        player.setMediaItem(GenericMediaItem(ids[0], ids[0], GenericMediaMetadata(title = "Session self-test 1")))
        player.addMediaItem(GenericMediaItem(ids[1], ids[1], GenericMediaMetadata(title = "Session self-test 2")))
        player.play()
        if (!playing()) {
            Logger.i(TAG, "Engine session self-test: FAIL (never started playing; ${engine.diagnostics()})")
            return@launch
        }
        delay(3_000)

        // Pause: engine paused after 1 s, position held; play resumes in place.
        player.pause()
        delay(200)
        val paused = player.currentPosition
        expect(engine.engineRunning, "engine still running just after the pause")
        delay(1_300)
        expect(!engine.engineRunning && player.currentPosition == paused, "engine paused 1 s after the pause, position held at $paused")
        player.play()
        delay(2_000)
        expect(resumedNear(paused, 2_000), "play after the idle pause resumes from $paused")

        // Interruption: iOS stops the engine, we pause; "ended + shouldResume" plays on from there.
        engine.simulate(SimulatedEvent.INTERRUPTION_BEGAN)
        delay(300)
        val interrupted = player.currentPosition
        expect(!player.playWhenReady && !player.isPlaying, "interruption began pauses")
        delay(1_500)
        engine.simulate(SimulatedEvent.INTERRUPTION_ENDED)
        delay(2_000)
        expect(resumedNear(interrupted, 2_000), "interruption ended resumes from $interrupted")

        // Configuration change while playing (AirPods connected, sample rate): reschedule and play on.
        val beforeChange = player.currentPosition
        engine.simulate(SimulatedEvent.CONFIGURATION_CHANGE)
        delay(2_000)
        expect(resumedNear(beforeChange, 2_000), "configuration change while playing plays on from $beforeChange")

        // Configuration change while paused: stays paused, resumes in place on play.
        player.pause()
        delay(200)
        val pausedAt = player.currentPosition
        engine.simulate(SimulatedEvent.CONFIGURATION_CHANGE)
        delay(1_000)
        expect(!player.isPlaying && !engine.engineRunning && player.currentPosition == pausedAt, "configuration change while paused stays paused")
        player.play()
        delay(2_000)
        expect(resumedNear(pausedAt, 2_000), "play after it resumes from $pausedAt")

        // Headphones out: the engine's configuration change, then the session's route change, as on the phone.
        engine.simulate(SimulatedEvent.CONFIGURATION_CHANGE)
        delay(50)
        engine.simulate(SimulatedEvent.OUTPUT_LOST)
        delay(1_500)
        expect(!player.playWhenReady && !player.isPlaying && !engine.engineRunning, "headphones out pauses and never resumes")
        val outAt = player.currentPosition
        player.play()
        delay(2_000)
        expect(resumedNear(outAt, 2_000), "play after headphones out resumes from $outAt")

        // Media services reset: a new engine, same song, same place.
        val beforeReset = player.currentPosition
        engine.simulate(SimulatedEvent.MEDIA_SERVICES_RESET)
        delay(2_000)
        expect(resumedNear(beforeReset, 2_000), "media services reset plays on from $beforeReset")
        player.pause()
        delay(1_500)
        expect(!engine.engineRunning, "the rebuilt engine pauses 1 s after a pause")
        player.play()
        delay(1_000)

        // Change of song while playing: the engine never stops.
        var stopped = false
        player.seekToNext()
        val moved =
            withTimeoutOrNull(30_000) {
                while (!(player.currentMediaItemIndex == 1 && player.isPlaying && player.currentPosition > 500)) {
                    if (!engine.engineRunning) stopped = true
                    delay(10)
                }
                true
            } ?: false
        expect(moved && !stopped, "engine kept running into the next song")

        player.pause()
        Logger.i(
            TAG,
            "Engine session self-test: ${if (failures.isEmpty()) "PASS" else "FAIL (${failures.joinToString("; ")})"}; ${engine.diagnostics()}",
        )
    }
}
