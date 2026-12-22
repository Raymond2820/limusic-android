package com.simohypers.limusic.data.mediaservice.engine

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
import platform.Foundation.NSError
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Normalization (7.12): the formula matches Android's `LoudnessAudioProcessorTest`, and tones rendered offline through
 * player → gain unit → peak limiter → main mixer come out at the gain, with the limiter keeping a lifted loud song
 * off full scale.
 */
@OptIn(ExperimentalForeignApi::class)
class LoudnessTest {
    @Test
    fun gainMatchesAndroid() {
        assertEquals(1f, loudnessGain(null), 0f)
        assertEquals(1f, loudnessGain(25f), 0f)
        assertEquals(0.5012f, loudnessGain(6f), 0.001f)
        assertEquals(1.4125f, loudnessGain(-3f), 0.001f)
        assertEquals(1.9953f, loudnessGain(-12f), 0.001f)
        assertEquals(0f, loudnessGainDb(null), 0f)
        assertEquals(0f, loudnessGainDb(-21f), 0f)
        assertEquals(-6f, loudnessGainDb(6f), 0.01f)
        assertEquals(3f, loudnessGainDb(-3f), 0.01f)
        assertEquals(MAX_LOUDNESS_BOOST_DB, loudnessGainDb(-12f), 0.01f)
    }

    @Test
    fun gainUnitBypassedAtZero() {
        val unit = newGainUnit(0f)
        assertTrue(unit.bypass)
        unit.setGainDb(3f)
        assertTrue(!unit.bypass)
        assertEquals(3f, unit.globalGain, 0f)
        unit.setGainDb(0f)
        assertTrue(unit.bypass)
    }

    @Test
    fun limiterTimesAsCloseToAndroidAsAllowed() {
        val (attack, decay) = newPeakLimiter().limiterTimesMs()
        println("limiter attack $attack ms, decay $decay ms")
        assertEquals(1f, attack, 0.01f)
        assertEquals(60f, decay, 0.01f)
    }

    @Test
    fun quietSongLiftedLoudOneTurnedDown() {
        // −20 dBFS sine: +6 dB → −14, −6 dB → −26; the limiter, on for the lift, leaves it alone below full scale.
        val up = render(0.1, gainDb = 6f, limiter = true)
        val down = render(0.1, gainDb = -6f, limiter = false)
        println("−20 dBFS +6 dB: ${up.rmsDb} dB rms, −6 dB: ${down.rmsDb} dB rms")
        assertEquals(-23.01 + 6, up.rmsDb, 0.3)
        assertEquals(-23.01 - 6, down.rmsDb, 0.3)
    }

    @Test
    fun limiterKeepsLiftedPeaksOffFullScale() {
        // −1 dBFS peaks lifted 6 dB would be +5 dBFS (1.78); the limiter holds them at full scale or under.
        val without = render(0.9, gainDb = 6f, limiter = false)
        val with = render(0.9, gainDb = 6f, limiter = true)
        println("−1 dBFS +6 dB: peak ${without.peak} without the limiter, ${with.peak} with (after its attack)")
        assertTrue(without.peak > 1.7, "the gain lifts the peaks: ${without.peak}")
        assertTrue(with.peak <= 1.0, "the limiter keeps them at or under full scale: ${with.peak}")
    }

    private class Level(
        val peak: Double,
        val rmsDb: Double,
    )

    /** 1 s of a 1 kHz sine of [amplitude] through gain [gainDb] (and the limiter), offline; the second half measured. */
    private fun render(
        amplitude: Double,
        gainDb: Float,
        limiter: Boolean,
    ): Level {
        val sampleRate = 48_000.0
        val format = AVAudioFormat(standardFormatWithSampleRate = sampleRate, channels = 1u)
        val engine = AVAudioEngine()
        val player = AVAudioPlayerNode()
        val gain = newGainUnit(gainDb)
        val peak = newPeakLimiter().also { it.bypass = !limiter }
        engine.attachNode(player)
        engine.attachNode(gain)
        engine.attachNode(peak)
        engine.connect(player, to = gain, format = format)
        engine.connect(gain, to = peak, format = format)
        engine.connect(peak, to = engine.mainMixerNode, format = format)
        check("manual rendering") { engine.enableManualRenderingMode(AVAudioEngineManualRenderingModeOffline, format, 4096u, it) }
        check("engine start") { engine.startAndReturnError(it) }

        val frames = sampleRate.toInt()
        val input = AVAudioPCMBuffer(pCMFormat = format, frameCapacity = frames.toUInt())!!
        input.frameLength = frames.toUInt()
        val src = input.floatChannelData!![0]!!
        for (n in 0 until frames) src[n] = (amplitude * sin(2 * PI * 1000 * n / sampleRate)).toFloat()
        player.scheduleBuffer(input, completionHandler = null)
        player.play()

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
        engine.stop()

        var max = 0.0
        var sum = 0.0
        for (n in frames / 2 until frames) {
            max = maxOf(max, abs(out[n].toDouble()))
            sum += out[n].toDouble() * out[n]
        }
        val rms = kotlin.math.sqrt(sum / (frames - frames / 2))
        return Level(max, 20 * log10(rms))
    }

    private fun check(
        what: String,
        block: (kotlinx.cinterop.CPointer<ObjCObjectVar<NSError?>>) -> Boolean,
    ) = memScoped {
        val err = alloc<ObjCObjectVar<NSError?>>()
        if (!block(err.ptr)) fail("$what failed: ${err.value?.localizedDescription}")
    }
}
