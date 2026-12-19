package com.simohypers.limusic

import com.simohypers.limusic.data.mediaservice.engine.EnginePlayerAdapter
import com.simohypers.limusic.data.mediaservice.engine.EngineProof
import com.simohypers.limusic.data.mediaservice.engine.dropFromEngineCache
import com.simohypers.limusic.domain.data.player.GenericMediaItem
import com.simohypers.limusic.domain.data.player.GenericMediaMetadata
import com.simohypers.limusic.domain.mediaservice.handler.MediaPlayerHandler
import com.simohypers.limusic.domain.repository.StreamRepository
import com.simohypers.limusic.logger.Logger
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.mp.KoinPlatformTools
import platform.Foundation.NSProcessInfo
import kotlin.time.TimeSource

private const val TAG = "EnginePrefetchSelfTest"
private const val ENV = "LIMUSIC_SELFTEST_ENGINE_PREFETCH"

// Streamed, not downloaded (ENGINE_START's first songs); the first three not downloaded are used.
private val DEFAULT_IDS = listOf("9bZkp7q19f0", "JGwWNGJdvx8", "OPf0YbXqDm0", "hT_nvWreIhg", "RgKAFK5djSk")

/**
 * Prefetch on the Advanced engine (7.8a), on the handler's player (launch with `LIMUSIC_ENGINE=advanced`), three
 * streamed songs with their engine cache dropped and the next one's saved URL expired: nothing is prefetched in
 * the first seconds; the next song resolves once 30 s have played and not its head yet; its head arrives once
 * fewer than 45 s are left; the auto-advance then starts it from the prefetched URL (no resolve) and the head on
 * disk (first file open at once); going back plays the first song from the engine cache. The `bytes <id>:` lines in
 * app.log give each song's network bytes. `Engine prefetch self-test: PASS/FAIL`, about a minute.
 * `SIMCTL_CHILD_LIMUSIC_ENGINE=advanced SIMCTL_CHILD_LIMUSIC_SELFTEST_ENGINE_PREFETCH=1 xcrun simctl launch booted
 * com.raymond.limusic` (or `=id1,id2,id3`).
 */
@OptIn(DelicateCoroutinesApi::class)
internal fun maybeSelfTestEnginePrefetch() {
    val value = NSProcessInfo.processInfo.environment[ENV] as? String ?: return
    GlobalScope.launch(Dispatchers.Main) {
        delay(3_000) // the PoToken WebView needs the first window
        val koin = KoinPlatformTools.defaultContext().get()
        val player = koin.get<MediaPlayerHandler>().player
        val engine = player as? EnginePlayerAdapter
        if (engine == null) {
            Logger.i(TAG, "Engine prefetch self-test: FAIL (not on the Advanced engine; launch with LIMUSIC_ENGINE=advanced)")
            return@launch
        }
        val given = value.split(',').filter { it.length == 11 }.takeIf { it.size == 3 }
        val ids = given ?: DEFAULT_IDS.filterNot { EngineProof.isDownloaded(it) }.take(3)
        if (ids.size < 3) {
            Logger.i(TAG, "Engine prefetch self-test: FAIL (fewer than three songs that aren't downloaded)")
            return@launch
        }
        ids.forEach(::dropFromEngineCache)
        expireSavedFormat(koin.get<StreamRepository>(), ids[1])
        val failures = mutableListOf<String>()

        fun state() =
            "pos ${player.currentPosition} of ${player.duration} ms, playing ${player.isPlaying}, index ${player.currentMediaItemIndex}, " +
                "resolved ${engine.prefetchResolvedId}, head ${engine.prefetchHeadId}"

        fun expect(
            ok: Boolean,
            what: String,
        ) {
            if (!ok) failures += what
            Logger.i(TAG, "Engine prefetch self-test: ${if (ok) "ok" else "FAIL"} $what (${state()})")
        }

        suspend fun until(
            timeoutMs: Long,
            check: () -> Boolean,
        ): Boolean =
            withTimeoutOrNull(timeoutMs) {
                while (!check()) delay(50)
                true
            } ?: false

        fun playingAt(index: Int) = player.currentMediaItemIndex == index && player.isPlaying && player.currentPosition > 300

        ids.forEachIndexed { i, id ->
            val item = GenericMediaItem(id, id, GenericMediaMetadata(title = "Prefetch self-test ${i + 1}"))
            if (i == 0) player.setMediaItem(item) else player.addMediaItem(item)
        }
        player.play()
        if (!until(60_000) { playingAt(0) }) {
            Logger.i(TAG, "Engine prefetch self-test: FAIL (never started playing; ${engine.diagnostics()})")
            return@launch
        }
        delay(3_000)
        expect(engine.prefetchResolvedId == null, "nothing prefetched in the first seconds")

        // 30 s played: the next resolves, its head not yet.
        player.seekTo(26_000)
        var resolvedAt = -1L
        val resolved =
            until(20_000) {
                (engine.prefetchResolvedId == ids[1]).also { if (it) resolvedAt = player.currentPosition }
            }
        expect(resolved && resolvedAt >= 29_900, "next resolved once 30 s had played (at $resolvedAt ms)")
        expect(engine.prefetchHeadId == null, "no head while more than 45 s are left")

        // Fewer than 45 s left (and the current song all on disk): the head comes.
        expect(until(60_000) { engine.diagnostics().contains("(complete)") }, "current song all on disk")
        val total = player.duration
        player.seekTo(total - 50_000)
        var headLeft = -1L
        val gotHead =
            until(25_000) {
                (engine.prefetchHeadId == ids[1]).also { if (it) headLeft = total - player.currentPosition }
            }
        expect(gotHead && headLeft in 20_000..45_000, "head on disk once fewer than 45 s were left ($headLeft ms left)")

        // The auto-advance starts it from the prefetch: no resolve, the head opens at once.
        player.seekTo(total - 3_000)
        expect(until(10_000) { player.currentMediaItemIndex == 1 }, "auto-advance to the second song")
        val advanced = TimeSource.Monotonic.markNow()
        val second = until(20_000) { playingAt(1) }
        val start = engine.lastStart
        expect(
            second && start?.mediaId == ids[1] && start.resolveMs <= 100 && start.firstFileMs <= 300,
            "second song started from the prefetch (resolve ${start?.resolveMs} ms, first file ${start?.firstFileMs} ms, " +
                "${start?.firstFileKb} KB, ${start?.origin}; playing ${advanced.elapsedNow().inWholeMilliseconds} ms after the transition)",
        )
        delay(2_000)

        // Back to the first song: from the engine cache.
        player.seekToPreviousMediaItem()
        val back = until(10_000) { playingAt(0) }
        val again = engine.lastStart
        expect(
            back && again?.mediaId == ids[0] && again.origin == "engine cache" && again.firstFileMs <= 300,
            "previous song from the engine cache (${again?.origin}, first file ${again?.firstFileMs} ms)",
        )
        delay(1_000)

        player.pause()
        Logger.i(
            TAG,
            "Engine prefetch self-test: ${if (failures.isEmpty()) "PASS" else "FAIL (${failures.joinToString("; ")})"}; ${engine.diagnostics()}",
        )
    }
}
