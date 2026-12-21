package com.simohypers.limusic.data.mediaservice.engine

import com.simohypers.limusic.domain.data.player.GenericPlaybackParameters
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.set
import kotlinx.cinterop.value
import platform.AVFAudio.AVAudioEngine
import platform.AVFAudio.AVAudioEngineManualRenderingModeOffline
import platform.AVFAudio.AVAudioEngineManualRenderingStatusSuccess
import platform.AVFAudio.AVAudioFormat
import platform.AVFAudio.AVAudioPCMBuffer
import platform.AVFAudio.AVAudioPlayerNode
import platform.AVFAudio.AVAudioUnitTimePitch
import platform.Foundation.NSError
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

private const val RATE = 48_000.0
private const val TONE_HZ = 440.0

/**
 * 7.10: a 440 Hz tone rendered offline through `AVAudioUnitTimePitch` set by [apply]. ±12 semitones move it an
 * octave at 1×; 1.5× keeps it at 440 Hz while the player node consumes 1.5 source frames per output frame (its
 * player time, which the deck's position reads, stays in song time). Plus the handler's parameters → [PlaybackFx].
 */
@OptIn(ExperimentalForeignApi::class)
class TimePitchTest {
    @Test
    fun handlerParametersMapToCents() {
        for (semitones in -12..12) {
            val fx = PlaybackFx.of(GenericPlaybackParameters(1f, 2f.pow(semitones / 12f)))
            assertEquals(semitones * 100f, fx.cents, "$semitones semitones")
        }
        assertTrue(PlaybackFx.of(GenericPlaybackParameters.DEFAULT).isIdentity)
        assertTrue(!PlaybackFx.of(GenericPlaybackParameters(1.5f, 1f)).isIdentity)
        assertEquals(2.0f, PlaybackFx.of(GenericPlaybackParameters(5f, 1f)).speed, "speed clamped to the setting's range")
        assertEquals(PlaybackFx.NORMAL, PlaybackFx.of(GenericPlaybackParameters(Float.NaN, 0f)))
    }

    @Test
    fun identityBypassesTheUnit() {
        val unit = AVAudioUnitTimePitch()
        unit.apply(PlaybackFx(1.5f, 0f))
        assertTrue(!unit.bypass)
        unit.apply(PlaybackFx(1f, -300f))
        assertTrue(!unit.bypass)
        unit.apply(PlaybackFx.NORMAL)
        assertTrue(unit.bypass)
        assertEquals(1f, unit.rate)
        assertEquals(0f, unit.pitch)
    }

    @Test
    fun twelveUpIsAnOctaveUp() = checkTone(PlaybackFx(1f, 1200f), expectHz = 880.0)

    @Test
    fun twelveDownIsAnOctaveDown() = checkTone(PlaybackFx(1f, -1200f), expectHz = 220.0)

    @Test
    fun speedKeepsThePitchAndConsumesSourceFramesAtItsRate() {
        val result = render(PlaybackFx(1.5f, 0f))
        assertTrue(result.levelDb(TONE_HZ) > -26, "440 Hz kept at 1.5×: ${result.levelDb(TONE_HZ)} dBFS")
        // 1 s of output at 1.5× is 1.5 s of song, plus what the unit reads ahead of its output (measured ~95 ms of
        // source at 1.5×): the node renders ahead of what is heard, as it does by the output's latency.
        for (speed in listOf(1.5, 0.75, 2.0)) {
            val consumed = render(PlaybackFx(speed.toFloat(), 0f)).playerFrames / RATE
            println("TimePitchTest: 1 s of output at $speed× consumed $consumed s of source (read-ahead ${consumed - speed} s)")
            assertTrue(consumed - speed in 0.0..0.15, "player time after 1 s of output at $speed×: $consumed s")
        }
    }

    private fun checkTone(
        fx: PlaybackFx,
        expectHz: Double,
    ) {
        val result = render(fx)
        val at = result.levelDb(expectHz)
        val original = result.levelDb(TONE_HZ)
        assertTrue(at > -26, "$fx: $expectHz Hz at $at dBFS")
        assertTrue(original < at - 20, "$fx: 440 Hz left at $original dBFS against $at")
        assertTrue(abs(result.playerFrames / RATE - 1.0) < 0.2, "$fx: speed unchanged, player time ${result.playerFrames / RATE} s")
    }

    private class Rendered(
        val out: FloatArray,
        val playerFrames: Long,
    ) {
        /** Level in dBFS at [hz] over the second half (a single-bin DFT over whole periods). */
        fun levelDb(hz: Double): Double {
            val start = out.size / 2
            val count = (((out.size - start) / (RATE / hz)).toInt() * (RATE / hz)).toInt()
            var re = 0.0
            var im = 0.0
            for (n in start until start + count) {
                val phase = 2 * PI * hz * n / RATE
                re += out[n] * cos(phase)
                im += out[n] * sin(phase)
            }
            return 20 * log10(2 * hypot(re, im) / count)
        }
    }

    /** 3 s of a −20 dBFS 440 Hz sine through player → time-pitch([fx]) → main mixer; 1 s of output rendered offline. */
    private fun render(fx: PlaybackFx): Rendered {
        val format = AVAudioFormat(standardFormatWithSampleRate = RATE, channels = 1u)
        val engine = AVAudioEngine()
        val player = AVAudioPlayerNode()
        val unit = AVAudioUnitTimePitch()
        unit.apply(fx)
        engine.attachNode(player)
        engine.attachNode(unit)
        engine.connect(player, to = unit, format = format)
        engine.connect(unit, to = engine.mainMixerNode, format = format)
        check("manual rendering") { engine.enableManualRenderingMode(AVAudioEngineManualRenderingModeOffline, format, 4096u, it) }
        check("engine start") { engine.startAndReturnError(it) }

        val inputFrames = (RATE * 3).toInt()
        val input = AVAudioPCMBuffer(pCMFormat = format, frameCapacity = inputFrames.toUInt())!!
        input.frameLength = inputFrames.toUInt()
        val src = input.floatChannelData!![0]!!
        for (n in 0 until inputFrames) src[n] = (0.1 * sin(2 * PI * TONE_HZ * n / RATE)).toFloat()
        player.scheduleBuffer(input, completionHandler = null)
        player.play()

        val frames = RATE.toInt()
        val out = FloatArray(frames)
        val chunk = AVAudioPCMBuffer(pCMFormat = format, frameCapacity = 4096u)!!
        var done = 0
        while (done < frames) {
            val want = minOf(4096, frames - done).toUInt()
            val status =
                memScoped {
                    val err = alloc<ObjCObjectVar<NSError?>>()
                    engine.renderOffline(want, toBuffer = chunk, error = err.ptr)
                }
            assertEquals(AVAudioEngineManualRenderingStatusSuccess, status, "render at frame $done")
            val got = chunk.floatChannelData!![0]!!
            for (n in 0 until chunk.frameLength.toInt()) out[done + n] = got[n]
            done += chunk.frameLength.toInt()
        }
        val nodeTime = player.lastRenderTime ?: fail("no render time")
        val playerTime = player.playerTimeForNodeTime(nodeTime) ?: fail("no player time")
        engine.stop()
        return Rendered(out, playerTime.sampleTime)
    }

    private fun check(
        what: String,
        block: (kotlinx.cinterop.CPointer<ObjCObjectVar<NSError?>>) -> Boolean,
    ) = memScoped {
        val err = alloc<ObjCObjectVar<NSError?>>()
        if (!block(err.ptr)) fail("$what failed: ${err.value?.localizedDescription}")
    }
}
