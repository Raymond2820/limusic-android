package com.simohypers.limusic.kotlinytmusicscraper.extractor

import kotlin.test.Test
import kotlin.test.assertEquals

private data class Fmt(
    val itag: Int,
    val mimeType: String,
    val bitrate: Int,
    val isAudio: Boolean = true,
)

private val FORMATS =
    listOf(
        Fmt(251, "audio/webm; codecs=\"opus\"", 160_000),
        Fmt(774, "audio/webm; codecs=\"opus\"", 300_000),
        Fmt(140, "audio/mp4; codecs=\"mp4a.40.2\"", 130_000),
        Fmt(141, "audio/mp4; codecs=\"mp4a.40.2\"", 260_000),
        Fmt(248, "video/webm; codecs=\"vp9\"", 2_000_000, isAudio = false),
    )

private fun List<Fmt>.playable(playsWebm: Boolean) = playableAudio(playsWebm, { it.isAudio }) { it.mimeType }

class PlayableAudioTest {
    @Test
    fun webmPlayerKeepsEverything() {
        assertEquals(FORMATS, FORMATS.playable(playsWebm = true))
    }

    @Test
    fun withoutWebmBestAudioIs141Then140() {
        val playable = FORMATS.playable(playsWebm = false)
        assertEquals(listOf(140, 141, 248), playable.map { it.itag })
        assertEquals(141, playable.filter { it.isAudio }.maxByOrNull { it.bitrate }?.itag)
        val no141 = FORMATS.filter { it.itag != 141 }.playable(playsWebm = false)
        assertEquals(140, no141.filter { it.isAudio }.maxByOrNull { it.bitrate }?.itag)
    }

    @Test
    fun withoutWebmAndNoAacThereIsNoAudio() {
        val webmOnly = FORMATS.filter { it.itag != 140 && it.itag != 141 }.playable(playsWebm = false)
        assertEquals(emptyList(), webmOnly.filter { it.isAudio })
    }
}
