package com.simohypers.limusic

import com.simohypers.limusic.data.mediaservice.engine.EnginePlayerAdapter
import com.simohypers.limusic.data.mediaservice.engine.EngineProof
import com.simohypers.limusic.data.mediaservice.engine.dropFromEngineCache
import com.simohypers.limusic.domain.data.player.GenericMediaItem
import com.simohypers.limusic.domain.data.player.GenericMediaMetadata
import com.simohypers.limusic.domain.data.player.PlayerConstants
import com.simohypers.limusic.domain.manager.DataStoreManager
import com.simohypers.limusic.domain.mediaservice.handler.MediaPlayerHandler
import com.simohypers.limusic.domain.mediaservice.player.MediaPlayerListener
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

private const val TAG = "EngineCrossfadeSelfTest"
private const val ENV = "LIMUSIC_SELFTEST_ENGINE_CROSSFADE"
private const val FADE_MS = 5_000

// Streamed, not downloaded (ENGINE_GAPLESS's); the first three not downloaded are used.
private val DEFAULT_IDS = listOf("9bZkp7q19f0", "JGwWNGJdvx8", "OPf0YbXqDm0", "hT_nvWreIhg", "RgKAFK5djSk")

/**
 * Crossfade on the Advanced engine (7.11a), on the handler's player (launch with `LIMUSIC_ENGINE=advanced`), four
 * streamed songs with their engine cache dropped, crossfade set on at 5 s (the settings are put back after).
 * Song 1: once on disk with 20 s left, the second song is cued on the second deck (not queued gaplessly); the fade
 * starts on its planned frame (end − 5 s), the old and new decks' frames as it starts agree with that to the sample's
 * grain, the song changes (AUTO) at fade start, the volumes cross mid-way, the fade ends with the old deck stopped and
 * the new one at full, with no pause or buffering, and the new song's fetch goes on from its head. Song 2: repeat-one,
 * "skip inside albums" (with the album set) and a Listen Together room each drop the cue (the latter two queue it
 * gaplessly instead) and it comes back when undone; then a fade cut by a pause: the new song at full, paused, and it
 * plays on from there. Song 3: a fade cut by a seek: the fourth song at full, at the seek's target. Song 4, the last:
 * nothing cued, the queue ends. `Engine crossfade self-test: PASS/FAIL`, about three minutes. `SIMCTL_CHILD_LIMUSIC_ENGINE=advanced SIMCTL_CHILD_LIMUSIC_SELFTEST_ENGINE_CROSSFADE=1 xcrun simctl
 * launch booted com.raymond.limusic` (or `=id1,id2,id3,id4`).
 */
@OptIn(DelicateCoroutinesApi::class)
internal fun maybeSelfTestEngineCrossfade() {
    val value = NSProcessInfo.processInfo.environment[ENV] as? String ?: return
    GlobalScope.launch(Dispatchers.Main) {
        delay(3_000) // the PoToken WebView needs the first window
        val koin = KoinPlatformTools.defaultContext().get()
        val player = koin.get<MediaPlayerHandler>().player
        val settings = koin.get<DataStoreManager>()
        val engine = player as? EnginePlayerAdapter
        if (engine == null) {
            Logger.i(TAG, "Engine crossfade self-test: FAIL (not on the Advanced engine; launch with LIMUSIC_ENGINE=advanced)")
            return@launch
        }
        val given = value.split(',').filter { it.length == 11 }.takeIf { it.size == 4 }
        val ids = given ?: DEFAULT_IDS.filterNot { EngineProof.isDownloaded(it) }.take(4)
        if (ids.size < 4) {
            Logger.i(TAG, "Engine crossfade self-test: FAIL (fewer than four songs that aren't downloaded)")
            return@launch
        }
        ids.forEach(::dropFromEngineCache)
        val wasOn = settings.crossfadeEnabled.first() == DataStoreManager.TRUE
        val wasMs = settings.crossfadeDuration.first()
        val wasSkipAlbum = settings.crossfadeSkipAlbum.first() == DataStoreManager.TRUE
        settings.setCrossfadeEnabled(true)
        settings.setCrossfadeDuration(FADE_MS)
        settings.setCrossfadeSkipAlbum(false)
        val failures = mutableListOf<String>()

        fun state() =
            "pos ${player.currentPosition} of ${player.duration} ms, playing ${player.isPlaying}, index ${player.currentMediaItemIndex}, " +
                "cued ${engine.crossfadeCuedId}, armed ${engine.crossfadeArmed}, fading ${engine.crossfading}, " +
                "volumes ${engine.deckVolumes}, queued ${engine.gaplessQueuedId}"

        fun expect(
            ok: Boolean,
            what: String,
        ) {
            if (!ok) failures += what
            Logger.i(TAG, "Engine crossfade self-test: ${if (ok) "ok" else "FAIL"} $what (${state()})")
        }

        suspend fun until(
            timeoutMs: Long,
            check: () -> Boolean,
        ): Boolean =
            withTimeoutOrNull(timeoutMs) {
                while (!check()) delay(20)
                true
            } ?: false

        class Transition(
            val id: String?,
            val reason: Int,
            val positionMs: Long,
            val fading: Boolean,
        )

        val transitions = mutableListOf<Transition>()
        val fadeStates = mutableListOf<Boolean>()
        var pauses = 0
        var bufferings = 0
        val listener =
            object : MediaPlayerListener {
                override fun onMediaItemTransition(
                    mediaItem: GenericMediaItem?,
                    reason: Int,
                ) {
                    transitions += Transition(mediaItem?.mediaId, reason, player.currentPosition, engine.crossfading)
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (!isPlaying) pauses++
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == PlayerConstants.STATE_BUFFERING) bufferings++
                }

                override fun onCrossfadeStateChanged(isCrossfading: Boolean) {
                    fadeStates += isCrossfading
                }
            }

        fun playingAt(index: Int) = player.currentMediaItemIndex == index && player.isPlaying && player.currentPosition > 300

        ids.forEachIndexed { i, id ->
            val item = GenericMediaItem(id, id, GenericMediaMetadata(title = "Crossfade self-test ${i + 1}"))
            if (i == 0) player.setMediaItem(item) else player.addMediaItem(item)
        }
        player.repeatMode = PlayerConstants.REPEAT_MODE_OFF
        player.crossfadeSuppressed = false
        player.albumTrackIds = emptySet()
        player.play()
        if (!until(60_000) { playingAt(0) }) {
            Logger.i(TAG, "Engine crossfade self-test: FAIL (never started playing; ${engine.diagnostics()})")
            return@launch
        }

        // Song 1, on disk, 20 s left: the second song is cued on the second deck, not queued gaplessly.
        expect(until(60_000) { engine.diagnostics().contains("(complete)") }, "first song all on disk")
        val first = player.duration
        player.seekTo(first - 20_000)
        expect(until(30_000) { engine.crossfadeCuedId == ids[1] }, "second song cued on the second deck")
        delay(1_000)
        expect(engine.gaplessQueuedId == null && !engine.crossfadeArmed, "not queued gaplessly, not armed 19 s out")
        player.addListener(listener)

        // The fade: armed a second ahead, starts on its frame, the song changes at its start.
        expect(until(20_000) { transitions.isNotEmpty() }, "the song changed")
        val t = transitions.firstOrNull()
        val x = engine.lastCrossfade
        expect(
            t != null && t.id == ids[1] && t.reason == PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_AUTO && t.fading,
            "transition to the second song, AUTO, at fade start (${t?.id}, reason ${t?.reason}, fading ${t?.fading})",
        )
        expect(
            x != null && x.fromId == ids[0] && x.toId == ids[1] && x.fadeMs == FADE_MS.toLong() &&
                abs(x.plannedStartMs - (x.fromLengthMs - FADE_MS)) <= 30 && x.armedAheadMs >= 500,
            "fade ${x?.fadeMs} ms planned at ${x?.plannedStartMs} of ${x?.fromLengthMs} ms, armed ${x?.armedAheadMs} ms ahead",
        )
        // Both decks' frames read in one go on main: the old one past the planned start by what the new one has played.
        val drift = x?.let { (it.outRenderedMs - it.plannedStartMs) - it.inRenderedMs }
        expect(
            drift != null && abs(drift) <= 25,
            "the overlap began on the planned frame: old deck ${x?.outRenderedMs} ms, new deck ${x?.inRenderedMs} ms, drift $drift ms",
        )
        expect(t != null && t.positionMs in 0..400, "the new song's position at the transition ${t?.positionMs} ms")
        delay(2_400)
        val (outMid, inMid) = engine.deckVolumes
        expect(
            engine.crossfading && outMid != null && outMid in 0.3f..0.7f && inMid in 0.3f..0.7f,
            "volumes cross mid-way (going out $outMid, coming in $inMid)",
        )
        expect(until(4_000) { !engine.crossfading }, "the fade ended")
        val (outEnd, inEnd) = engine.deckVolumes
        expect(outEnd == null && inEnd == 1f, "the old deck gone, the new one at full ($outEnd, $inEnd)")
        expect(fadeStates == listOf(true, false), "onCrossfadeStateChanged true then false ($fadeStates)")
        expect(pauses == 0 && bufferings == 0, "no pause or buffering through the fade ($pauses paused, $bufferings buffering)")
        expect(player.currentMediaItemIndex == 1 && player.currentPosition in 4_800..6_500, "second song plays on")
        val start = engine.lastStart
        expect(
            start?.mediaId == ids[1] && start.crossfade,
            "start logged as a crossfade (${start?.mediaId}, ${start?.firstFileKb} KB, ${start?.origin})",
        )
        expect(until(60_000) { engine.diagnostics().contains("(complete)") }, "the second song's fetch went on from its head to the end")
        player.removeListener(listener)

        // Song 2: the third is cued; repeat-one, skip inside albums and a Listen Together room each drop it.
        val second = player.duration
        player.seekTo(second - 20_000)
        expect(until(30_000) { engine.crossfadeCuedId == ids[2] }, "third song cued")
        player.repeatMode = PlayerConstants.REPEAT_MODE_ONE
        expect(until(1_000) { engine.crossfadeCuedId == null }, "repeat-one drops the cue")
        player.repeatMode = PlayerConstants.REPEAT_MODE_OFF
        expect(until(3_000) { engine.crossfadeCuedId == ids[2] }, "repeat-off cues it again")
        player.albumTrackIds = setOf(ids[1], ids[2])
        settings.setCrossfadeSkipAlbum(true)
        expect(
            until(3_000) { engine.crossfadeCuedId == null && engine.gaplessQueuedId == ids[2] },
            "inside an album kept continuous: queued gaplessly instead",
        )
        settings.setCrossfadeSkipAlbum(false)
        expect(until(3_000) { engine.crossfadeCuedId == ids[2] && engine.gaplessQueuedId == null }, "skip-album off: cued again")
        player.albumTrackIds = emptySet()
        player.crossfadeSuppressed = true
        expect(
            until(3_000) { engine.crossfadeCuedId == null && engine.gaplessQueuedId == ids[2] },
            "in a Listen Together room: queued gaplessly instead",
        )
        player.crossfadeSuppressed = false
        expect(until(3_000) { engine.crossfadeCuedId == ids[2] }, "out of the room: cued again")

        // A fade cut by a pause: the third song at full, paused; it plays on from there.
        transitions.clear()
        fadeStates.clear()
        player.addListener(listener)
        player.seekTo(second - 7_000)
        expect(until(3_000) { engine.crossfadeCuedId == ids[2] }, "cued again after the seek")
        expect(until(8_000) { engine.crossfading }, "the fade into the third song began")
        delay(1_000)
        player.pause()
        val (outCut, inCut) = engine.deckVolumes
        expect(
            !engine.crossfading && outCut == null && inCut == 1f && player.currentMediaItemIndex == 2 && !player.isPlaying,
            "a pause cuts the fade: the third song at full, paused ($outCut, $inCut)",
        )
        val pausedAt = player.currentPosition
        delay(500)
        player.play()
        expect(until(3_000) { player.isPlaying && player.currentPosition > pausedAt + 300 }, "plays on from $pausedAt ms")
        expect(fadeStates == listOf(true, false), "onCrossfadeStateChanged true then false ($fadeStates)")
        player.removeListener(listener)

        // Song 3: a fade cut by a seek keeps the song coming in, at full, at the seek's target.
        expect(until(60_000) { engine.diagnostics().contains("(complete)") }, "third song all on disk")
        val third = player.duration
        player.seekTo(third - 20_000)
        expect(until(30_000) { engine.crossfadeCuedId == ids[3] }, "fourth song cued")
        player.seekTo(third - 7_000)
        expect(until(8_000) { engine.crossfading && player.currentMediaItemIndex == 3 }, "the fade into the fourth song began")
        delay(1_500)
        player.seekTo(10_000)
        val (outSeek, inSeek) = engine.deckVolumes
        expect(
            !engine.crossfading && outSeek == null && inSeek == 1f && player.currentMediaItemIndex == 3,
            "a seek cuts the fade: the fourth song at full ($outSeek, $inSeek)",
        )
        expect(
            until(3_000) { player.isPlaying && player.currentPosition in 10_200..12_000 },
            "the fourth song plays on from the seek's target",
        )

        // Song 4, the last: nothing to fade into, the queue ends.
        expect(until(60_000) { engine.diagnostics().contains("(complete)") }, "fourth song all on disk")
        val fourth = player.duration
        player.seekTo(fourth - 15_000)
        delay(3_000)
        expect(engine.crossfadeCuedId == null && engine.gaplessQueuedId == null, "the last song: nothing cued")
        transitions.clear()
        player.addListener(listener)
        player.seekTo(fourth - 3_000)
        expect(
            until(10_000) { player.playbackState == PlayerConstants.STATE_ENDED } && transitions.isEmpty(),
            "the queue ended after the fourth song (state ${player.playbackState}, ${transitions.size} transitions)",
        )
        player.removeListener(listener)

        player.pause()
        settings.setCrossfadeEnabled(wasOn)
        settings.setCrossfadeDuration(wasMs)
        settings.setCrossfadeSkipAlbum(wasSkipAlbum)
        Logger.i(
            TAG,
            "Engine crossfade self-test: ${if (failures.isEmpty()) "PASS" else "FAIL (${failures.joinToString("; ")})"}; ${engine.diagnostics()}",
        )
    }
}
