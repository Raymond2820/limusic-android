package com.simohypers.limusic.data.mediaservice.engine

import com.simohypers.limusic.domain.data.player.GenericPlaybackParameters
import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVFAudio.AVAudioUnitTimePitch
import kotlin.math.log2
import kotlin.math.roundToInt

private const val MIN_SPEED = 0.2f
private const val MAX_SPEED = 2.0f
private const val UNIT_MAX_CENTS = 2_400f

/**
 * Speed and transpose as the time-pitch unit takes them (docs/audio-engine.md, Effect mapping): [speed] is the
 * unit's `rate`, [cents] its `pitch`. The handler sends Media3's `(speed, 2^(semitones/12))`, so cents =
 * 1200·log2(pitch), rounded to whole cents (the setting moves in semitones).
 */
internal data class PlaybackFx(
    val speed: Float,
    val cents: Float,
) {
    /** 1× and no transpose: the unit is bypassed (no processing; its latency stays, see `AudioGraph.timePitchLatency`). */
    val isIdentity: Boolean get() = speed == 1f && cents == 0f

    override fun toString(): String = if (isIdentity) "1× (bypassed)" else "${speed}×, ${cents.roundToInt()} cents"

    companion object {
        val NORMAL = PlaybackFx(1f, 0f)

        fun of(parameters: GenericPlaybackParameters): PlaybackFx {
            val speed = parameters.speed.takeIf { it.isFinite() && it > 0f }?.coerceIn(MIN_SPEED, MAX_SPEED) ?: 1f
            val pitch = parameters.pitch.takeIf { it.isFinite() && it > 0f } ?: 1f
            val cents = (1200 * log2(pitch)).roundToInt().toFloat().coerceIn(-UNIT_MAX_CENTS, UNIT_MAX_CENTS)
            return PlaybackFx(speed, cents)
        }
    }
}

/** Writes [fx] into the unit; bypassed at 1× and 0 cents. Main thread (or a unit not yet in a running graph). */
@OptIn(ExperimentalForeignApi::class)
internal fun AVAudioUnitTimePitch.apply(fx: PlaybackFx) {
    rate = fx.speed
    pitch = fx.cents
    bypass = fx.isIdentity
}
