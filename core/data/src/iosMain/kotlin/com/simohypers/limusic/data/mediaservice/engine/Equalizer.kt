package com.simohypers.limusic.data.mediaservice.engine

import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVFAudio.AVAudioUnitEQ
import platform.AVFAudio.AVAudioUnitEQFilterParameters
import platform.AVFAudio.AVAudioUnitEQFilterTypeParametric
import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.ln
import kotlin.math.sin

/** The ten band centres, in Hz: Android's `EQUALIZER_BANDS_HZ` (and desktop's), so one stored curve means the same. */
internal val EQ_BANDS_HZ = intArrayOf(31, 62, 125, 250, 500, 1_000, 2_000, 4_000, 8_000, 16_000)

/** Android's Q (`EQUALIZER_Q`, ffmpeg's `width=1.41`, AutoEq's √2). */
internal const val EQ_Q = 1.41

private const val UNIT_MIN_DB = -96f
private const val UNIT_MAX_DB = 24f

/** One equalizer setting as the handler sends it: dB per band (a short list leaves the rest flat) and the preamp. */
internal data class EqCurve(
    val bandsDb: List<Float>,
    val preampDb: Float,
) {
    /** Android's `EqualizerCurve.isFlat`: no gain anywhere, so the unit can be bypassed. */
    val isFlat: Boolean get() = preampDb == 0f && bandsDb.all { it == 0f }

    companion object {
        val FLAT = EqCurve(emptyList(), 0f)
    }
}

/**
 * The bandwidth, in octaves, that `AVAudioUnitEQ`'s parametric band needs at [centreHz] to be Android's peaking
 * biquad of Q [EQ_Q] (docs/audio-engine.md, Effects). Android sets alpha = sin(w0)/(2Q); Apple's band follows the
 * cookbook's bandwidth form, alpha = sin(w0)·sinh(ln2/2 · BW · w0/sin(w0)), which warps for the bilinear transform.
 * So the analog BW = 2/ln2 · asinh(1/(2Q)) (1.003 octaves) is scaled by sin(w0)/w0: 1.00 at 31 Hz, 0.34 at 16 kHz in
 * 44.1 kHz. A constant 1.0 octave was measured 2–3 dB off around 8–16 kHz (EqualizerTest).
 */
internal fun eqBandwidthOctaves(
    centreHz: Double,
    sampleRate: Double,
): Float {
    val analog = 2.0 / ln(2.0) * asinh(1.0 / (2.0 * EQ_Q))
    val w0 = 2.0 * PI * centreHz / sampleRate
    return (analog * sin(w0) / w0).toFloat()
}

/**
 * Writes [curve] into a 10-band [eq] running at [sampleRate]: parametric bands at [EQ_BANDS_HZ], gain per band,
 * preamp as `globalGain`, the whole unit bypassed when flat. A band at or above Nyquist stays flat, as on Android.
 * Main thread (or a unit not yet in a running graph).
 */
@OptIn(ExperimentalForeignApi::class)
internal fun AVAudioUnitEQ.apply(
    curve: EqCurve,
    sampleRate: Double,
) {
    val nyquist = sampleRate / 2
    EQ_BANDS_HZ.forEachIndexed { i, hz ->
        val band = bands[i] as AVAudioUnitEQFilterParameters
        val gain = if (hz < nyquist) curve.bandsDb.getOrElse(i) { 0f } else 0f
        band.filterType = AVAudioUnitEQFilterTypeParametric
        band.frequency = hz.toFloat()
        band.bandwidth = eqBandwidthOctaves(hz.toDouble(), sampleRate)
        band.gain = gain.coerceIn(UNIT_MIN_DB, UNIT_MAX_DB)
        // Never toggled: a 0 dB band is already the identity, and switching a band in or out while playing could click.
        band.bypass = false
    }
    globalGain = curve.preampDb.coerceIn(UNIT_MIN_DB, UNIT_MAX_DB)
    bypass = curve.isFlat
}
