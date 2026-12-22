package com.simohypers.limusic.data.mediaservice.engine

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.FloatVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.cValue
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.AVFAudio.AVAudioUnitEQ
import platform.AVFAudio.AVAudioUnitEffect
import platform.AudioToolbox.AudioComponentDescription
import platform.AudioToolbox.AudioUnitGetParameter
import platform.AudioToolbox.AudioUnitSetParameter
import platform.AudioToolbox.kAudioUnitManufacturer_Apple
import platform.AudioToolbox.kAudioUnitScope_Global
import platform.AudioToolbox.kAudioUnitSubType_PeakLimiter
import platform.AudioToolbox.kAudioUnitType_Effect
import kotlin.math.log10
import kotlin.math.pow

/**
 * Most a quiet song is lifted. Keep in step with `MAX_LOUDNESS_BOOST_DB` in `:media3`'s `LoudnessAudioProcessor.kt`
 * (Android-only module, so iOS has a copy: docs/audio-engine.md, Normalization).
 */
internal const val MAX_LOUDNESS_BOOST_DB = 6f

/**
 * Volume stabilization's gain for a song with YouTube's `loudnessDb`, as a linear factor: the song is moved to
 * YouTube's -14 LUFS reference, turned down when louder, lifted by at most [MAX_LOUDNESS_BOOST_DB] when quieter. No
 * value, or one outside ±20 dB, leaves the song as it is. Keep in step with Android's `loudnessGain` (`:media3`).
 */
internal fun loudnessGain(loudnessDb: Float?): Float {
    if (loudnessDb == null || loudnessDb !in -20f..20f) return 1f
    return 10f.pow(minOf(-loudnessDb, MAX_LOUDNESS_BOOST_DB) / 20f)
}

/** [loudnessGain] in dB, as the deck's gain unit takes it (`globalGain`); 0 = as it is. */
internal fun loudnessGainDb(loudnessDb: Float?): Float {
    val gain = loudnessGain(loudnessDb)
    return if (gain == 1f) 0f else 20f * log10(gain)
}

/** A deck's gain unit: an `AVAudioUnitEQ` with no bands, its `globalGain` the song's loudness gain. */
@OptIn(ExperimentalForeignApi::class)
internal fun newGainUnit(db: Float): AVAudioUnitEQ = AVAudioUnitEQ(numberOfBands = 0u).also { it.setGainDb(db) }

/** Bypassed at 0 dB (nothing to do). */
@OptIn(ExperimentalForeignApi::class)
internal fun AVAudioUnitEQ.setGainDb(db: Float) {
    globalGain = db.coerceIn(-96f, 24f)
    bypass = db == 0f
}

// AUPeakLimiter's parameters (AudioUnitParameters.h, kLimiterParam_*), all global scope.
private const val LIMITER_ATTACK = 0u
private const val LIMITER_DECAY = 1u

/**
 * Android's limiter has an instant attack and a 100 ms release; AUPeakLimiter takes an attack of 1–30 ms and a
 * decay of 1–60 ms, so the shortest attack and the longest decay it allows. Peaks may sound slightly different.
 */
private const val LIMITER_ATTACK_S = 0.001f
private const val LIMITER_DECAY_S = 0.06f

/** Apple's peak limiter, set as close to Android's as it goes; bypassed until some deck lifts its song. */
@OptIn(ExperimentalForeignApi::class)
internal fun newPeakLimiter(): AVAudioUnitEffect {
    val desc =
        cValue<AudioComponentDescription> {
            componentType = kAudioUnitType_Effect
            componentSubType = kAudioUnitSubType_PeakLimiter
            componentManufacturer = kAudioUnitManufacturer_Apple
            componentFlags = 0u
            componentFlagsMask = 0u
        }
    val limiter = AVAudioUnitEffect(audioComponentDescription = desc)
    AudioUnitSetParameter(limiter.audioUnit, LIMITER_ATTACK, kAudioUnitScope_Global, 0u, LIMITER_ATTACK_S, 0u)
    AudioUnitSetParameter(limiter.audioUnit, LIMITER_DECAY, kAudioUnitScope_Global, 0u, LIMITER_DECAY_S, 0u)
    limiter.bypass = true
    return limiter
}

/** The limiter's attack and decay in ms as it holds them (the unit clamps to its ranges), for the log and tests. */
@OptIn(ExperimentalForeignApi::class)
internal fun AVAudioUnitEffect.limiterTimesMs(): Pair<Float, Float> =
    memScoped {
        val v = alloc<FloatVar>()
        AudioUnitGetParameter(audioUnit, LIMITER_ATTACK, kAudioUnitScope_Global, 0u, v.ptr)
        val attack = v.value * 1000
        AudioUnitGetParameter(audioUnit, LIMITER_DECAY, kAudioUnitScope_Global, 0u, v.ptr)
        attack to v.value * 1000
    }

/** To one decimal, for the log. */
internal fun Float.roundTenth(): Float = kotlin.math.round(this * 10) / 10
