package com.simohypers.limusic.data.mediaservice.engine

import kotlin.math.roundToLong

/**
 * The crossfade's rules and sums (docs/audio-engine.md, Crossfade timing), as Android's `CrossfadeExoPlayerAdapter`
 * has them: the fade is `min(setting, current / 2, next / 2)` in wall time (the next's half only when its length is
 * known), none for a song of a second or less; it starts on the source frame `end − fade × speed × rate`. Linear ramp
 * in 50 ms steps.
 */
internal object Crossfade {
    const val STEP_MS = 50L

    /** The fade is armed (its start put on the output's clock) this long before it starts. */
    const val ARM_AHEAD_MS = 1_000L

    /** Less than this left when a fade would start (a seek into its last moments): no fade, the song just ends. */
    const val MIN_FADE_MS = 300L

    /** The fade's wall-time length for songs of [currentWallMs] and [nextWallMs] (≤ 0: unknown), or null for none. */
    fun fadeMs(
        settingMs: Long,
        currentWallMs: Long,
        nextWallMs: Long,
    ): Long? {
        if (settingMs <= 0 || currentWallMs <= 1_000L) return null
        var fade = minOf(settingMs, currentWallMs / 2)
        if (nextWallMs > 0) fade = minOf(fade, nextWallMs / 2)
        return fade.takeIf { it > 0 }
    }

    /** The source frame of the song going out at which a fade of [fadeMs] starts, the song ending at [endFrame]. */
    fun startFrame(
        endFrame: Long,
        fadeMs: Long,
        speed: Double,
        sampleRate: Double,
    ): Long = (endFrame - (fadeMs / 1000.0 * speed * sampleRate).roundToLong()).coerceAtLeast(0)

    /** Source frames of a song at [sampleRate] played at [speed] → wall milliseconds. */
    fun wallMs(
        frames: Long,
        speed: Double,
        sampleRate: Double,
    ): Long = (frames * 1000.0 / (sampleRate * speed)).roundToLong()

    /** The number of 50 ms steps of a fade of [fadeMs], at least one. */
    fun steps(fadeMs: Long): Long = (fadeMs / STEP_MS).coerceAtLeast(1)

    /** The volumes (going out, coming in) after [step] of [steps]: linear, as Android's (equal power held the old song too long). */
    fun ramp(
        step: Long,
        steps: Long,
    ): Pair<Float, Float> {
        val t = (step.toFloat() / steps).coerceIn(0f, 1f)
        return (1f - t) to t
    }

    /**
     * "Skip inside albums": a move from one track of the loaded album to another one of it doesn't fade. Both sides must be
     * in it, so the album's last track into what follows still fades.
     */
    fun withinAlbum(
        skipInAlbum: Boolean,
        albumTrackIds: Set<String>,
        currentId: String,
        nextId: String,
    ): Boolean = skipInAlbum && albumTrackIds.isNotEmpty() && currentId in albumTrackIds && nextId in albumTrackIds
}
