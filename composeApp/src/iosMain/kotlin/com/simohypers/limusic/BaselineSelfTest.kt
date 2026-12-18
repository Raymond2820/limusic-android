package com.simohypers.limusic

import com.simohypers.limusic.common.Config
import com.simohypers.limusic.data.mediaservice.engine.EngineProof
import com.simohypers.limusic.domain.mediaservice.handler.MediaPlayerHandler
import com.simohypers.limusic.domain.mediaservice.handler.PlayerEvent
import com.simohypers.limusic.domain.mediaservice.handler.PlaylistType
import com.simohypers.limusic.domain.mediaservice.handler.QueueData
import com.simohypers.limusic.domain.repository.StreamRepository
import com.simohypers.limusic.logger.Logger
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.Koin
import org.koin.mp.KoinPlatformTools
import platform.Foundation.NSProcessInfo
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private const val TAG = "BaselineSelfTest"
private const val START_ENV = "LIMUSIC_SELFTEST_ENGINE_START"
private const val STEADY_ENV = "LIMUSIC_SELFTEST_STEADY"

// Well-known songs, each played once per run so every start is cold. Downloaded ones are skipped; the
// last four (some of them the other self-tests' songs) are only reached when earlier ones are.
private val START_IDS =
    listOf(
        "9bZkp7q19f0", "JGwWNGJdvx8", "OPf0YbXqDm0", "hT_nvWreIhg", "RgKAFK5djSk", "YQHsXMglC9A",
        "CevxZvSJLk8", "2Vv-BfVoq4g", "kXYiU_JCYtU", "60ItHLz5WEA", "pRpeEdMmmQ0", "lp-EO5I60KA",
        "e-ORhEE9VVg", "nfWlot6h_JM", "hLQl3WQQoQ0", "09R8_2nJtjg", "YykjpeuMNEk", "uelHwf8o7_U",
        "7wtfhZwyrcc", "fRh_vgS2dFE", "dQw4w9WgXcQ", "fJ9rUzIMcZQ", "kJQP7kiw5Fk",
    )
private const val WARM_UP_ID = "SlPhMPnQ58k" // resolved once first, not counted: PoToken and player JS
// 5–6 min songs, so three 60 s windows fit without a restart; the first one not downloaded plays.
private val STEADY_IDS = listOf("fJ9rUzIMcZQ", "1w7OgIMMRc4", "hTWKbfoikeg", "YlUKcNNmywk")
private const val STEADY_SECONDS = 600L

/**
 * Phase 7.2's baselines, on the iPhone in Release (docs/audio-engine.md, Performance targets).
 *
 * `LIMUSIC_SELFTEST_ENGINE_START=both|standard|proof[:n]` (default both, n = 10 songs each): cold
 * starts, each song once, never a downloaded one. Standard goes through the handler as a tap does
 * (saved format dropped first; tap → playing with the position past 0, polled every 5 ms); proof is
 * [EngineProof.start] (resolve, 256 KB head, open, first render). One uncounted resolve comes first
 * (PoToken mint, player JS), so the first song pays nothing the others don't. With both, the two take
 * turns and swap who goes first each round, so network changes hit both alike. Logs `Engine start: ...` per song and median and p90 per engine.
 *
 * `LIMUSIC_SELFTEST_STEADY=standard|proof[:seconds][:videoId]` (default 600 s of the first of
 * [STEADY_IDS] not downloaded, the same for both engines): plays one stream steadily for a time profile
 * (P1), from the top again at its end. Lock the phone and record.
 */
@OptIn(DelicateCoroutinesApi::class)
internal fun maybeSelfTestBaseline() {
    val env = NSProcessInfo.processInfo.environment
    val start = env[START_ENV] as? String
    val steady = env[STEADY_ENV] as? String
    if (start == null && steady == null) return
    GlobalScope.launch(Dispatchers.Main) {
        delay(3_000) // the PoToken WebView needs the first window
        val koin = KoinPlatformTools.defaultContext().get()
        if (start != null) startDelays(koin, start)
        if (steady != null) steadyPlayback(koin, steady)
    }
}

private suspend fun startDelays(
    koin: Koin,
    value: String,
) {
    val parts = value.split(':')
    val which = parts[0].takeIf { it == "standard" || it == "proof" } ?: "both"
    val n = parts.getOrNull(1)?.toIntOrNull() ?: 10
    val engines = if (which == "both") listOf("standard", "proof") else listOf(which)
    val ids = START_IDS.filterNot { EngineProof.isDownloaded(it) }
    if (ids.size < n * engines.size) Logger.w(TAG, "Engine start: only ${ids.size} songs not downloaded for ${n * engines.size} starts")
    val handler = koin.get<MediaPlayerHandler>()
    val streams = koin.get<StreamRepository>()
    val proof = EngineProof(streams, koin.get())
    val warmUp = TimeSource.Monotonic.markNow()
    val warmed = withTimeoutOrNull(60_000) { streams.getStream(koin.get(), WARM_UP_ID, isDownloading = false, isVideo = false).lastOrNull() }
    Logger.i(TAG, "Engine start: warm-up resolve ${if (warmed != null) "done" else "failed"} in ${warmUp.elapsedNow().inWholeMilliseconds} ms")
    val results = engines.associateWith { mutableListOf<Long>() }
    val failed = engines.associateWith { mutableListOf<String>() }
    ids.take(n * engines.size).forEachIndexed { i, id ->
        val round = i / engines.size
        val engine = (if (round % 2 == 0) engines else engines.reversed())[i % engines.size]
        val ms =
            when (engine) {
                "standard" -> standardStart(handler, streams, id)
                else -> proof.start(id)
            }
        Logger.i(TAG, "Engine start: $engine ${round + 1}/$n $id ${ms?.let { "$it ms" } ?: "failed"}")
        if (ms != null) results.getValue(engine) += ms else failed.getValue(engine) += id
        delay(2_000)
    }
    proof.close()
    engines.forEach { engine ->
        val sorted = results.getValue(engine).sorted()
        Logger.i(
            TAG,
            "Engine start: $engine ${sorted.size} of $n started, median ${percentile(sorted, 50)} ms, p90 ${percentile(sorted, 90)} ms " +
                "(all: ${sorted.joinToString()}; failed: ${failed.getValue(engine).joinToString().ifEmpty { "none" }})",
        )
    }
    val ok = engines.all { results.getValue(it).size == n }
    Logger.i(TAG, "Engine start: ${if (ok) "PASS" else "FAIL (not every song started)"}")
}

/** Tap → playing on the Standard engine, through the handler the way the UI loads a song. */
private suspend fun standardStart(
    handler: MediaPlayerHandler,
    streams: StreamRepository,
    id: String,
): Long? {
    streams.invalidateFormat(id)
    val track = selfTestTrack(id, "Start $id")
    val mark = TimeSource.Monotonic.markNow()
    handler.setQueueData(
        QueueData.Data(
            listTracks = arrayListOf(track),
            firstPlayedTrack = track,
            playlistId = "self-test-start",
            playlistName = "Start self-test",
            playlistType = PlaylistType.PLAYLIST,
        ),
    )
    handler.loadMediaItem(track, Config.PLAYLIST_CLICK, 0)
    val playing =
        withTimeoutOrNull(30_000) {
            while (!(handler.nowPlaying.value?.mediaId == id && handler.player.isPlaying && handler.player.currentPosition > 0)) delay(5)
            true
        } == true
    val ms = mark.elapsedNow().inWholeMilliseconds
    handler.onPlayerEvent(PlayerEvent.Stop)
    return ms.takeIf { playing }
}

private suspend fun steadyPlayback(
    koin: Koin,
    value: String,
) {
    val parts = value.split(':')
    val engine = parts[0]
    val seconds = parts.getOrNull(1)?.toLongOrNull() ?: STEADY_SECONDS
    val id =
        parts.getOrNull(2)?.takeIf { it.length == 11 } ?: STEADY_IDS.firstOrNull { !EngineProof.isDownloaded(it) }
            ?: return Logger.w(TAG, "Steady: every steady song is downloaded; pass one that isn't (<engine>:$seconds:<videoId>)")
    if (EngineProof.isDownloaded(id)) {
        Logger.w(TAG, "Steady: $id is downloaded, so Standard would play the file; pass another id (<engine>:$seconds:<videoId>)")
        return
    }
    Logger.i(TAG, "Steady: $engine, $id for $seconds s")
    when (engine) {
        "proof" -> EngineProof(koin.get(), koin.get()).run { steady(id, seconds).also { close() } }
        "standard" -> {
            val handler = koin.get<MediaPlayerHandler>()
            koin.get<StreamRepository>().invalidateFormat(id)
            val track = selfTestTrack(id, "Steady $id")
            handler.setQueueData(
                QueueData.Data(
                    listTracks = arrayListOf(track),
                    firstPlayedTrack = track,
                    playlistId = "self-test-steady",
                    playlistName = "Steady self-test",
                    playlistType = PlaylistType.PLAYLIST,
                ),
            )
            handler.loadMediaItem(track, Config.PLAYLIST_CLICK, 0)
            val end = TimeSource.Monotonic.markNow() + seconds.seconds
            var restarts = 0
            while (end.hasNotPassedNow()) {
                delay(1_000)
                val duration = handler.player.duration
                if (duration > 10_000 && handler.player.currentPosition > duration - 3_000) {
                    handler.player.seekTo(0)
                    Logger.i(TAG, "Steady: from the top (${++restarts})")
                }
            }
            Logger.i(TAG, "Steady: done after $seconds s at ${handler.player.currentPosition} ms, $restarts restarts")
            handler.onPlayerEvent(PlayerEvent.Stop)
        }
        else -> Logger.w(TAG, "Steady: unknown engine '$engine' (standard or proof)")
    }
}

private fun percentile(
    sorted: List<Long>,
    p: Int,
): Long? = sorted.takeIf { it.isNotEmpty() }?.let { it[((it.size - 1) * p + 50) / 100] }
