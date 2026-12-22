package com.simohypers.limusic.data.mediaservice.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 7.11: the crossfade's length, start frame, ramp and album rule (Android's `fadeDueMs`, `startCrossfade`, `isWithinAlbum`). */
class CrossfadeTest {
    @Test
    fun fadeIsTheSettingBoundedByHalfOfEachSong() {
        assertEquals(5_000L, Crossfade.fadeMs(5_000, 200_000, 180_000))
        assertEquals(4_000L, Crossfade.fadeMs(10_000, 8_000, 180_000))
        assertEquals(3_000L, Crossfade.fadeMs(10_000, 200_000, 6_000))
        // The next's length unknown: only the current one bounds it.
        assertEquals(10_000L, Crossfade.fadeMs(10_000, 200_000, 0))
        assertNull(Crossfade.fadeMs(5_000, 1_000, 200_000))
        assertNull(Crossfade.fadeMs(0, 200_000, 200_000))
    }

    @Test
    fun startFrameCountsTheFadeInSourceFramesAtTheSpeed() {
        assertEquals(1_000_000L - 220_500L, Crossfade.startFrame(1_000_000, 5_000, 1.0, 44_100.0))
        // 1.5×: 5 s of wall time is 7.5 s of song.
        assertEquals(1_000_000L - 360_000L, Crossfade.startFrame(1_000_000, 5_000, 1.5, 48_000.0))
        assertEquals(0L, Crossfade.startFrame(100_000, 5_000, 1.0, 48_000.0))
        assertEquals(5_000L, Crossfade.wallMs(360_000, 1.5, 48_000.0))
        assertEquals(10_000L, Crossfade.wallMs(441_000, 1.0, 44_100.0))
    }

    @Test
    fun rampIsLinearInFiftyMillisecondSteps() {
        assertEquals(100L, Crossfade.steps(5_000))
        assertEquals(1L, Crossfade.steps(20))
        assertEquals(0f to 1f, Crossfade.ramp(100, 100))
        assertEquals(0.75f to 0.25f, Crossfade.ramp(25, 100))
        assertEquals(0.5f to 0.5f, Crossfade.ramp(50, 100))
        val (out, into) = Crossfade.ramp(33, 100)
        assertEquals(1f, out + into, 1e-6f)
    }

    @Test
    fun skipInsideAlbumsNeedsBothSongsInTheAlbum() {
        val album = setOf("a1", "a2", "a3")
        assertTrue(Crossfade.withinAlbum(true, album, "a1", "a2"))
        assertFalse(Crossfade.withinAlbum(true, album, "a3", "x"), "the album's last track into what follows still fades")
        assertFalse(Crossfade.withinAlbum(false, album, "a1", "a2"))
        assertFalse(Crossfade.withinAlbum(true, emptySet(), "a1", "a2"))
    }
}
