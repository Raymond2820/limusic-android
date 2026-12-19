package com.simohypers.limusic

import com.simohypers.limusic.common.Config
import com.simohypers.limusic.domain.data.model.browse.album.Track
import com.simohypers.limusic.domain.data.model.searchResult.songs.Artist
import com.simohypers.limusic.domain.mediaservice.handler.MediaPlayerHandler
import com.simohypers.limusic.domain.mediaservice.handler.PlayerEvent
import com.simohypers.limusic.domain.mediaservice.handler.PlaylistType
import com.simohypers.limusic.domain.mediaservice.handler.QueueData
import com.simohypers.limusic.logger.Logger
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.mp.KoinPlatformTools
import platform.Foundation.NSProcessInfo

private const val TAG = "QueueSelfTest"
private const val ENV = "LIMUSIC_SELFTEST_QUEUE"
private val VIDEO_IDS = listOf("dQw4w9WgXcQ", "fJ9rUzIMcZQ", "kJQP7kiw5Fk")

/**
 * Drives the shared handler (MediaServiceHandlerImpl over AvPlayerAdapter) the way the UI does: a
 * three-song queue, then Next, Next, SkipToPrevious, Previous at the start of a song, and auto-advance
 * when a song ends. Each step logs `Queue self-test: ...` to app.log and the run ends with PASS or FAIL.
 * `SIMCTL_CHILD_LIMUSIC_SELFTEST_QUEUE=1 xcrun simctl launch booted com.raymond.limusic` (or `=id1,id2,id3`).
 */
@OptIn(DelicateCoroutinesApi::class)
internal fun maybeSelfTestQueue() {
    val value = NSProcessInfo.processInfo.environment[ENV] as? String ?: return
    // `=id1,id2,id3` plays other songs (e.g. ones not downloaded, to stream them).
    val ids = value.split(',').filter { it.length == 11 }.takeIf { it.size == 3 } ?: VIDEO_IDS
    GlobalScope.launch(Dispatchers.Main) {
        delay(3_000) // the PoToken WebView needs the first window
        val handler = KoinPlatformTools.defaultContext().get().get<MediaPlayerHandler>()
        val failures = mutableListOf<String>()

        fun current() = handler.nowPlaying.value?.mediaId
        fun state() =
            "now ${current()}, index ${handler.currentSongIndex.value}, playing ${handler.controlState.value.isPlaying}, " +
                "next ${handler.controlState.value.isNextAvailable}, prev ${handler.controlState.value.isPreviousAvailable}, " +
                "queue ${handler.queueData.value?.data?.listTracks?.size}, pos ${handler.player.currentPosition} ms"

        fun expect(
            ok: Boolean,
            what: String,
        ) {
            if (!ok) failures += what
            Logger.i(TAG, "Queue self-test: ${if (ok) "ok" else "FAIL"} $what ($TAG: ${state()})")
        }

        suspend fun playingSong(
            videoId: String,
            timeoutMs: Long = 60_000,
        ): Boolean =
            withTimeoutOrNull(timeoutMs) {
                while (!(current() == videoId && handler.player.isPlaying && handler.player.currentPosition > 500)) delay(100)
                true
            } ?: false

        val tracks = ids.mapIndexed { i, id -> selfTestTrack(id, "Self-test ${i + 1}") }
        handler.setQueueData(
            QueueData.Data(
                listTracks = ArrayList(tracks),
                firstPlayedTrack = tracks.first(),
                playlistId = "self-test",
                playlistName = "Queue self-test",
                playlistType = PlaylistType.PLAYLIST,
            ),
        )
        handler.loadMediaItem(tracks.first(), Config.PLAYLIST_CLICK, 0)
        expect(playingSong(ids[0]), "first song plays")
        expect(handler.controlState.value.isNextAvailable, "next is available on the first song")
        expect((handler.queueData.value?.data?.listTracks?.size ?: 0) >= 3, "queue holds the three songs")

        handler.onPlayerEvent(PlayerEvent.Next)
        expect(playingSong(ids[1]), "Next plays the second song")
        expect(handler.controlState.value.isPreviousAvailable, "previous is available on the second song")

        handler.onPlayerEvent(PlayerEvent.Next)
        expect(playingSong(ids[2]), "Next plays the third song")

        handler.onPlayerEvent(PlayerEvent.SkipToPrevious)
        expect(playingSong(ids[1]), "SkipToPrevious goes back to the second song")

        // Previous within the first 3 s goes to the song before; later it restarts the song.
        delay(4_000)
        handler.onPlayerEvent(PlayerEvent.Previous)
        delay(1_500)
        expect(current() == ids[1] && handler.player.currentPosition < 3_000, "Previous after 3 s restarts the song")
        handler.onPlayerEvent(PlayerEvent.Previous)
        expect(playingSong(ids[0]), "Previous at the start goes to the first song")

        val duration = handler.player.duration
        if (duration > 10_000) {
            handler.player.seekTo(duration - 3_000)
            expect(playingSong(ids[1], 30_000), "the first song ends and the second one starts on its own")
        } else {
            expect(false, "duration known ($duration)")
        }

        Logger.i(TAG, "Queue self-test: ${if (failures.isEmpty()) "PASS" else "FAIL (${failures.joinToString("; ")})"}")
        handler.onPlayerEvent(PlayerEvent.Stop)
    }
}

internal fun selfTestTrack(
    videoId: String,
    title: String,
) = Track(
    album = null,
    artists = listOf(Artist(id = null, name = "Self-test")),
    duration = null,
    durationSeconds = null,
    isAvailable = true,
    isExplicit = false,
    likeStatus = null,
    thumbnails = null,
    title = title,
    videoId = videoId,
    videoType = "MUSIC_VIDEO_TYPE_ATV",
    category = null,
    feedbackTokens = null,
    resultType = null,
)
