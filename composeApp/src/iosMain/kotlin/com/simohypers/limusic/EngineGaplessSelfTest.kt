package com.simohypers.limusic

import com.simohypers.limusic.data.mediaservice.engine.EnginePlayerAdapter
import com.simohypers.limusic.data.mediaservice.engine.EngineProof
import com.simohypers.limusic.data.mediaservice.engine.dropFromEngineCache
import com.simohypers.limusic.domain.data.player.GenericMediaItem
import com.simohypers.limusic.domain.data.player.GenericMediaMetadata
import com.simohypers.limusic.domain.data.player.PlayerConstants
import com.simohypers.limusic.domain.mediaservice.handler.MediaPlayerHandler
import com.simohypers.limusic.domain.mediaservice.player.MediaPlayerListener
import com.simohypers.limusic.logger.Logger
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.mp.KoinPlatformTools
import platform.Foundation.NSProcessInfo

private const val TAG = "EngineGaplessSelfTest"
private const val ENV = "LIMUSIC_SELFTEST_ENGINE_GAPLESS"

// Streamed, not downloaded (ENGINE_START's first songs); the first three not downloaded are used.
private val DEFAULT_IDS = listOf("9bZkp7q19f0", "JGwWNGJdvx8", "OPf0YbXqDm0", "hT_nvWreIhg", "RgKAFK5djSk")

/**
 * The gapless join on the Advanced engine (7.8b), on the handler's player (launch with `LIMUSIC_ENGINE=advanced`),
 * three streamed songs with their engine cache dropped. Song 1: once it is on disk and fewer than 50 s are left, the
 * second song's head is queued on the deck; a seek drops it and it is queued again; at the end the song changes
 * (AUTO) with the node never stopped, never paused or buffering, the position from 0 and the second song's length,
 * and the second song's fetch goes on from its head until it is complete. Song 2: the third is queued, repeat-one
 * drops it and repeat-off queues it again, removing it from the queue drops it, and song 2 then ends the queue as
 * before. `Engine gapless self-test: PASS/FAIL`, about a minute and a half.
 * `SIMCTL_CHILD_LIMUSIC_ENGINE=advanced SIMCTL_CHILD_LIMUSIC_SELFTEST_ENGINE_GAPLESS=1 xcrun simctl launch booted
 * com.raymond.limusic` (or `=id1,id2,id3`).
 */
@OptIn(DelicateCoroutinesApi::class)
internal fun maybeSelfTestEngineGapless() {
    val value = NSProcessInfo.processInfo.environment[ENV] as? String ?: return
    GlobalScope.launch(Dispatchers.Main) {
        delay(3_000) // the PoToken WebView needs the first window
        val koin = KoinPlatformTools.defaultContext().get()
        val player = koin.get<MediaPlayerHandler>().player
        val engine = player as? EnginePlayerAdapter
        if (engine == null) {
            Logger.i(TAG, "Engine gapless self-test: FAIL (not on the Advanced engine; launch with LIMUSIC_ENGINE=advanced)")
            return@launch
        }
        val given = value.split(',').filter { it.length == 11 }.takeIf { it.size == 3 }
        val ids = given ?: DEFAULT_IDS.filterNot { EngineProof.isDownloaded(it) }.take(3)
        if (ids.size < 3) {
            Logger.i(TAG, "Engine gapless self-test: FAIL (fewer than three songs that aren't downloaded)")
            return@launch
        }
        ids.forEach(::dropFromEngineCache)
        val failures = mutableListOf<String>()

        fun state() =
            "pos ${player.currentPosition} of ${player.duration} ms, playing ${player.isPlaying}, index ${player.currentMediaItemIndex}, " +
                "queued ${engine.gaplessQueuedId}, deck stops ${engine.deckStops}"

        fun expect(
            ok: Boolean,
            what: String,
        ) {
            if (!ok) failures += what
            Logger.i(TAG, "Engine gapless self-test: ${if (ok) "ok" else "FAIL"} $what (${state()})")
        }

        suspend fun until(
            timeoutMs: Long,
            check: () -> Boolean,
        ): Boolean =
            withTimeoutOrNull(timeoutMs) {
                while (!check()) delay(50)
                true
            } ?: false

        class Transition(
            val id: String?,
            val reason: Int,
            val positionMs: Long,
            val durationMs: Long,
        )

        val transitions = mutableListOf<Transition>()
        var pauses = 0
        var bufferings = 0
        val listener =
            object : MediaPlayerListener {
                override fun onMediaItemTransition(
                    mediaItem: GenericMediaItem?,
                    reason: Int,
                ) {
                    transitions += Transition(mediaItem?.mediaId, reason, player.currentPosition, player.duration)
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (!isPlaying) pauses++
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == PlayerConstants.STATE_BUFFERING) bufferings++
                }
            }

        fun playingAt(index: Int) = player.currentMediaItemIndex == index && player.isPlaying && player.currentPosition > 300

        ids.forEachIndexed { i, id ->
            val item = GenericMediaItem(id, id, GenericMediaMetadata(title = "Gapless self-test ${i + 1}"))
            if (i == 0) player.setMediaItem(item) else player.addMediaItem(item)
        }
        player.repeatMode = PlayerConstants.REPEAT_MODE_OFF
        player.play()
        if (!until(60_000) { playingAt(0) }) {
            Logger.i(TAG, "Engine gapless self-test: FAIL (never started playing; ${engine.diagnostics()})")
            return@launch
        }

        // Song 1, all on disk, fewer than 50 s left: the second song's head is queued after it.
        expect(until(60_000) { engine.diagnostics().contains("(complete)") }, "first song all on disk")
        val first = player.duration
        player.seekTo(first - 50_000)
        expect(until(30_000) { engine.gaplessQueuedId == ids[1] }, "second song queued on the deck")

        // A seek drops it (the node restarts); the next poll queues it again.
        player.seekTo(first - 6_000)
        expect(engine.gaplessQueuedId == null, "a seek drops the queued song")
        expect(until(2_000) { engine.gaplessQueuedId == ids[1] }, "queued again after the seek")
        val stops = engine.deckStops
        player.addListener(listener)

        // The join: AUTO at the end, on the same node, no pause or buffering, the new song from 0 with its length.
        expect(until(15_000) { transitions.isNotEmpty() }, "the song changed at the end")
        val t = transitions.firstOrNull()
        val join = engine.lastJoin
        expect(
            t != null && t.id == ids[1] && t.reason == PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_AUTO,
            "transition to the second song, AUTO (${t?.id}, reason ${t?.reason})",
        )
        expect(
            join != null && join.fromId == ids[0] && join.toId == ids[1],
            "gapless join ${join?.fromId} → ${join?.toId} at frame ${join?.endFrame} (${join?.endMs} of $first ms), ${join?.origin}",
        )
        expect(
            t != null && t.positionMs in 0..500 && t.durationMs > 0 && t.durationMs != first,
            "position ${t?.positionMs} ms and duration ${t?.durationMs} ms at the transition are the second song's",
        )
        delay(3_000)
        expect(engine.deckStops == stops, "the node never stopped across the join (stops $stops → ${engine.deckStops})")
        expect(pauses == 0 && bufferings == 0, "no pause or buffering across the join ($pauses paused, $bufferings buffering)")
        expect(player.currentMediaItemIndex == 1 && player.currentPosition in 2_500..3_800, "second song plays on from 0")
        val start = engine.lastStart
        expect(
            start?.mediaId == ids[1] && start.gapless,
            "start logged as a gapless join (${start?.mediaId}, resolve ${start?.resolveMs} ms, ${start?.firstFileKb} KB, ${start?.origin})",
        )
        expect(until(60_000) { engine.diagnostics().contains("(complete)") }, "the second song's fetch went on from its head to the end")
        player.removeListener(listener)

        // Song 2: the third is queued; repeat-one drops it, repeat-off queues it again.
        val second = player.duration
        player.seekTo(second - 50_000)
        expect(until(30_000) { engine.gaplessQueuedId == ids[2] }, "third song queued on the deck")
        player.repeatMode = PlayerConstants.REPEAT_MODE_ONE
        expect(engine.gaplessQueuedId == null, "repeat-one drops the queued song")
        player.repeatMode = PlayerConstants.REPEAT_MODE_OFF
        expect(until(2_000) { engine.gaplessQueuedId == ids[2] }, "repeat-off queues it again")

        // Removed from the queue: dropped, and song 2 ends the queue as before.
        transitions.clear()
        player.addListener(listener)
        player.removeMediaItem(2)
        expect(engine.gaplessQueuedId == null, "removing the next song drops it")
        player.seekTo(second - 3_000)
        expect(
            until(10_000) { player.playbackState == PlayerConstants.STATE_ENDED } && player.currentMediaItemIndex == 1 && transitions.isEmpty(),
            "the queue ended after the second song (state ${player.playbackState}, ${transitions.size} transitions)",
        )
        player.removeListener(listener)

        player.pause()
        Logger.i(
            TAG,
            "Engine gapless self-test: ${if (failures.isEmpty()) "PASS" else "FAIL (${failures.joinToString("; ")})"}; ${engine.diagnostics()}",
        )
    }
}
