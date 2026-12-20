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
import platform.AVFAudio.AVAudioUnitEQ
import platform.Foundation.NSError
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * R7 (docs/audio-engine.md): tones rendered offline through `AVAudioUnitEQ` set by [apply] must follow Android's
 * curve, a cascade of RBJ peaking biquads at Q 1.41 after the preamp (`EqualizerAudioProcessor`): ±0.5 dB at the
 * ten centres, ±1 dB at the geometric midpoints between them.
 */
@OptIn(ExperimentalForeignApi::class)
class EqualizerTest {
    // Three presets (composeApp EqualizerPresets.kt) with their derived preamp, and one AutoEq profile:
    // oratory1990 Sennheiser HD 600, FixedBandEQ.txt as published in jaakkopasanen/AutoEq (fetched 2026-12-20).
    private val curves =
        mapOf(
            "Bass booster" to preset(6f, 5.5f, 4.5f, 2.5f, 0.5f, 0f, 0f, 0f, 0f, 0f),
            "Loudness" to preset(6f, 5f, 0f, 0f, -2f, 0f, -1f, -5f, 5f, 1f),
            "Spoken word" to preset(-4f, -3.5f, -2f, 0f, 3f, 4.5f, 5f, 4f, 2f, -1f),
            "AutoEq HD 600" to EqCurve(listOf(6.9f, 3.3f, -1.1f, -1.6f, 0.6f, -0.8f, 0.1f, -1.0f, 3.9f, -6.5f), -7.5f),
        )

    @Test
    fun matchesAndroidCurveAt48k() = checkAll(48_000.0)

    @Test
    fun matchesAndroidCurveAt44k() = checkAll(44_100.0)

    @Test
    fun flatBypassesTheUnit() {
        val eq = AVAudioUnitEQ(numberOfBands = EQ_BANDS_HZ.size.toULong())
        eq.apply(EqCurve.FLAT, 48_000.0)
        assertTrue(eq.bypass)
        eq.apply(EqCurve(List(10) { 0f }, -3f), 48_000.0)
        assertTrue(!eq.bypass, "a preamp alone is not flat")
        eq.apply(EqCurve(listOf(0f, 0f, 0f), 0f), 48_000.0)
        assertTrue(eq.bypass, "a short all-zero list is flat")
    }

    private fun checkAll(sampleRate: Double) {
        val points = EQ_BANDS_HZ.map { it.toDouble() to 0.5 } +
            EQ_BANDS_HZ.toList().zipWithNext { a, b -> sqrt(a.toDouble() * b) to 1.0 }
        val reference = points.associate { (hz, _) -> hz to renderDb(EqCurve.FLAT, hz, sampleRate) }
        val report = StringBuilder()
        var failures = 0
        for ((name, curve) in curves) {
            var worst = 0.0
            for ((hz, tolerance) in points) {
                val measured = renderDb(curve, hz, sampleRate) - reference.getValue(hz)
                val expected = rbjDb(curve, hz, sampleRate)
                val error = measured - expected
                if (abs(error) > abs(worst)) worst = error
                if (abs(error) > tolerance) {
                    failures++
                    report.appendLine("  $name @ ${hz.toInt()} Hz: measured ${measured.f2()} dB, Android ${expected.f2()} dB (±$tolerance)")
                }
            }
            println("EQ ${sampleRate.toInt()} Hz $name: worst error ${worst.f2()} dB")
        }
        if (failures > 0) fail("$failures points off Android's curve at ${sampleRate.toInt()} Hz:\n$report")
    }

    /** Android's response: preamp + Σ |H| of each band's RBJ peaking biquad (bands at or above Nyquist flat). */
    private fun rbjDb(
        curve: EqCurve,
        hz: Double,
        sampleRate: Double,
    ): Double {
        var db = curve.preampDb.toDouble()
        val w = 2 * PI * hz / sampleRate
        EQ_BANDS_HZ.forEachIndexed { i, centre ->
            val gain = if (centre < sampleRate / 2) curve.bandsDb.getOrElse(i) { 0f }.toDouble() else 0.0
            val a = 10.0.pow(gain / 40)
            val w0 = 2 * PI * centre / sampleRate
            val alpha = sin(w0) / (2 * EQ_Q)
            val b = doubleArrayOf(1 + alpha * a, -2 * cos(w0), 1 - alpha * a)
            val d = doubleArrayOf(1 + alpha / a, -2 * cos(w0), 1 - alpha / a)
            db += 20 * log10(magnitude(b, w) / magnitude(d, w))
        }
        return db
    }

    private fun magnitude(
        c: DoubleArray,
        w: Double,
    ): Double = hypot(c[0] + c[1] * cos(w) + c[2] * cos(2 * w), -(c[1] * sin(w) + c[2] * sin(2 * w)))

    /** A −20 dBFS sine at [hz] through player → EQ([curve]) → main mixer, rendered offline; its level in dBFS. */
    private fun renderDb(
        curve: EqCurve,
        hz: Double,
        sampleRate: Double,
    ): Double {
        val format = AVAudioFormat(standardFormatWithSampleRate = sampleRate, channels = 1u)
        val engine = AVAudioEngine()
        val player = AVAudioPlayerNode()
        val eq = AVAudioUnitEQ(numberOfBands = EQ_BANDS_HZ.size.toULong())
        eq.apply(curve, sampleRate)
        engine.attachNode(player)
        engine.attachNode(eq)
        engine.connect(player, to = eq, format = format)
        engine.connect(eq, to = engine.mainMixerNode, format = format)
        check("manual rendering") { engine.enableManualRenderingMode(AVAudioEngineManualRenderingModeOffline, format, 4096u, it) }
        check("engine start") { engine.startAndReturnError(it) }

        // 1 s: the 31 Hz band settles well within the first half, the second half is measured.
        val frames = sampleRate.toInt()
        val input = AVAudioPCMBuffer(pCMFormat = format, frameCapacity = frames.toUInt())!!
        input.frameLength = frames.toUInt()
        val src = input.floatChannelData!![0]!!
        for (n in 0 until frames) src[n] = (0.1 * sin(2 * PI * hz * n / sampleRate)).toFloat()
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

        // Amplitude at [hz] over a whole number of periods in the second half (a single-bin DFT).
        val period = sampleRate / hz
        val start = frames / 2
        val length = ((frames - start) / period).toInt() * period
        var re = 0.0
        var im = 0.0
        val count = length.toInt()
        for (n in start until start + count) {
            val phase = 2 * PI * hz * n / sampleRate
            re += out[n] * cos(phase)
            im += out[n] * sin(phase)
        }
        val amplitude = 2 * hypot(re, im) / count
        return 20 * log10(amplitude)
    }

    private fun check(
        what: String,
        block: (kotlinx.cinterop.CPointer<ObjCObjectVar<NSError?>>) -> Boolean,
    ) = memScoped {
        val err = alloc<ObjCObjectVar<NSError?>>()
        if (!block(err.ptr)) fail("$what failed: ${err.value?.localizedDescription}")
    }

    private fun preset(vararg bands: Float): EqCurve {
        val loudest = bands.max()
        return EqCurve(bands.toList(), if (loudest > 0f) -loudest else 0f)
    }

    private fun Double.f2(): String {
        val r = kotlin.math.round(this * 100) / 100
        return r.toString()
    }
}
