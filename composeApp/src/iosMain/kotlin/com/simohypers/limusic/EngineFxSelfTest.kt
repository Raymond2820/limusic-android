package com.simohypers.limusic

import com.simohypers.limusic.data.mediaservice.engine.EnginePlayerAdapter
import com.simohypers.limusic.domain.data.player.GenericMediaItem
import com.simohypers.limusic.domain.data.player.GenericMediaMetadata
import com.simohypers.limusic.domain.manager.DataStoreManager
import com.simohypers.limusic.domain.mediaservice.handler.MediaPlayerHandler
import com.simohypers.limusic.logger.Logger
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.mp.KoinPlatformTools
import platform.Foundation.NSProcessInfo
import kotlin.math.abs
import kotlin.time.TimeSource

private const val TAG = "EngineFxSelfTest"
private const val ENV = "LIMUSIC_SELFTEST_ENGINE_FX"

// Downloaded in the simulator (QueueSelfTest's first), 213 s long: room for 60 s at 1.5× and the rest.
private const val DEFAULT_ID = "dQw4w9WgXcQ"

/**
 * Speed and pitch on the Advanced engine (7.10), on the handler's player (launch with `LIMUSIC_ENGINE=advanced`):
 * 60 s of song at 1.5× takes 40 s ±0.2 s of wall time (the position stays in song time); 0.75× runs at 0.75;
 * ±12 semitones at 1× set the time-pitch unit to ±1200 cents and leave the speed at 1×; back to 1×/0 bypasses the
 * unit and takes it out of the chain at the next seek (7.14a: in the chain only while speed or pitch is set, going in
 * at once; a non-flat EQ set at +12 goes in ahead of it while playing, and the two leave together after flat and 1×/0);
 * a seek at 1.5× lands where asked. Set through the stored settings, as the speed sheet does (the handler sends
 * them again on every DataStore write, so setting the player alone doesn't hold); the stored speed and pitch are put
 * back at the end. `Engine fx self-test: PASS/FAIL`.
 * `SIMCTL_CHILD_LIMUSIC_ENGINE=advanced SIMCTL_CHILD_LIMUSIC_SELFTEST_ENGINE_FX=1 xcrun simctl launch booted
 * com.raymond.limusic` (or `=<id>` of a song over 100 s), ~80 s.
 */
@OptIn(DelicateCoroutinesApi::class)
internal fun maybeSelfTestEngineFx() {
    val value = NSProcessInfo.processInfo.environment[ENV] as? String ?: return
    val id = value.takeIf { it.length == 11 } ?: DEFAULT_ID
    GlobalScope.launch(Dispatchers.Main) {
        delay(3_000) // the PoToken WebView needs the first window
        val koin = KoinPlatformTools.defaultContext().get()
        val player = koin.get<MediaPlayerHandler>().player
        val settings = koin.get<DataStoreManager>()
        val engine = player as? EnginePlayerAdapter
        if (engine == null) {
            Logger.i(TAG, "Engine fx self-test: FAIL (not on the Advanced engine; launch with LIMUSIC_ENGINE=advanced)")
            return@launch
        }
        val failures = mutableListOf<String>()

        fun unit(): String =
            engine.timePitchState.let { (rate, cents, bypassed) -> "unit rate $rate, $cents cents, bypassed $bypassed, chain ${engine.chainUnits}" }

        fun timePitchIn(): Boolean = "time-pitch" in engine.chainUnits

        fun expect(
            ok: Boolean,
            what: String,
        ) {
            if (!ok) failures += what
            Logger.i(TAG, "Engine fx self-test: ${if (ok) "ok" else "FAIL"} $what (pos ${player.currentPosition} ms, ${unit()})")
        }

        fun set(
            speed: Float,
            semitones: Int,
        ) {
            settings.setPlaybackSpeed(speed)
            settings.setPitch(semitones)
        }

        val storedSpeed = settings.playbackSpeed.first()
        val storedPitch = settings.pitch.first()
        set(1f, 0)
        delay(500)

        // Song time per wall time over [wallMs], after a settle: the speed the position really moves at.
        suspend fun measuredSpeed(wallMs: Long): Double {
            delay(500)
            val start = TimeSource.Monotonic.markNow()
            val from = player.currentPosition
            delay(wallMs)
            val songMs = player.currentPosition - from
            return songMs.toDouble() / start.elapsedNow().inWholeMilliseconds
        }

        player.setMediaItem(GenericMediaItem(id, id, GenericMediaMetadata(title = "Fx self-test")))
        player.play()
        val started =
            withTimeoutOrNull(60_000) {
                while (!(player.isPlaying && player.currentPosition > 500)) delay(50)
                true
            } ?: false
        if (!started) {
            set(storedSpeed, storedPitch)
            Logger.i(TAG, "Engine fx self-test: FAIL (never started playing; ${engine.diagnostics()})")
            return@launch
        }
        expect(engine.timePitchState.third, "1×/0 at the start: unit bypassed")
        expect(!timePitchIn(), "1×/0 at the start: unit out of the chain")
        player.seekTo(5_000)
        delay(1_000)

        // 60 s of song at 1.5×: the wall time it takes, from the moment the position passes a mark.
        set(1.5f, 0)
        delay(1_000)
        expect(engine.timePitchState.let { it.first == 1.5f && it.second == 0f && !it.third }, "1.5×: unit at rate 1.5, not bypassed")
        expect(timePitchIn(), "1.5×: unit in the chain (went in while playing)")
        val mark = player.currentPosition + 200
        while (player.currentPosition < mark) delay(5)
        val from = player.currentPosition
        val wall = TimeSource.Monotonic.markNow()
        while (player.currentPosition < from + 60_000 && wall.elapsedNow().inWholeSeconds < 70) delay(5)
        val wallMs = wall.elapsedNow().inWholeMilliseconds
        val songMs = player.currentPosition - from
        val for60 = wallMs * 60_000.0 / songMs
        Logger.i(TAG, "Engine fx self-test: 1.5×: $songMs ms of song in $wallMs ms of wall time (60 s of song in ${for60.toLong()} ms)")
        expect(abs(for60 - 40_000) <= 200, "60 s of song at 1.5× takes 40 s ±0.2 s of wall time (${for60.toLong()} ms)")

        // A seek at 1.5× lands where asked, in song time.
        player.seekTo(150_000)
        delay(1_000)
        val afterSeek = player.currentPosition
        expect(afterSeek in 150_000..152_200, "a seek to 150 s at 1.5× reads $afterSeek ms 1 s later (150–151.5 s + slack)")

        // 0.75×.
        set(0.75f, 0)
        val slow = measuredSpeed(6_000)
        expect(abs(slow - 0.75) <= 0.2 / 6, "0.75×: position moves at $slow (0.75 ±0.2 s over 6 s)")

        // ±12 semitones at 1×: transpose only.
        player.seekTo(60_000)
        set(1f, 12)
        delay(500)
        expect(engine.timePitchState.let { it.first == 1f && it.second == 1200f && !it.third }, "+12: unit at 1200 cents, rate 1")
        val up = measuredSpeed(5_000)
        expect(abs(up - 1.0) <= 0.2 / 5, "+12: speed stays 1× ($up)")
        // An EQ set while the time-pitch unit is in: it goes in ahead of it, live (7.14a).
        engine.setEqualizer(listOf(6f, 5.5f, 4.5f, 2.5f, 0.5f), -6f)
        delay(300)
        expect(engine.chainUnits == listOf("eq", "time-pitch"), "a non-flat EQ at +12: chain eq → time-pitch, live")
        expect(player.isPlaying, "plays on after the EQ went in")
        set(1f, -12)
        delay(500)
        expect(engine.timePitchState.let { it.first == 1f && it.second == -1200f && !it.third }, "−12: unit at −1200 cents, rate 1")
        val down = measuredSpeed(5_000)
        expect(abs(down - 1.0) <= 0.2 / 5, "−12: speed stays 1× ($down)")

        // Back to 1×/0 and a flat EQ: bypassed, plays at 1×.
        engine.setEqualizer(emptyList(), 0f)
        set(1f, 0)
        delay(500)
        expect(engine.timePitchState.third, "1×/0: unit bypassed")
        expect(timePitchIn(), "1×/0 while playing: unit still in the chain (leaves when nothing sounds)")
        val normal = measuredSpeed(5_000)
        expect(abs(normal - 1.0) <= 0.2 / 5, "1×/0: plays at 1× ($normal)")
        player.seekTo(90_000)
        delay(1_000)
        expect(engine.chainUnits.isEmpty(), "1×/0 and a flat EQ after a seek: chain empty")
        val afterOut = player.currentPosition
        expect(player.isPlaying && afterOut in 90_000..91_500, "plays on after the unit left: $afterOut ms 1 s after a seek to 90 s")
        val normalOut = measuredSpeed(5_000)
        expect(abs(normalOut - 1.0) <= 0.2 / 5, "1×/0 out of the chain: plays at 1× ($normalOut)")

        player.pause()
        set(storedSpeed, storedPitch)
        Logger.i(
            TAG,
            "Engine fx self-test: ${if (failures.isEmpty()) "PASS" else "FAIL (${failures.joinToString("; ")})"}; ${engine.diagnostics()}",
        )
    }
}
