package com.simohypers.limusic

import com.simohypers.limusic.common.Config
import com.simohypers.limusic.domain.data.entities.DownloadState
import com.simohypers.limusic.domain.data.entities.SongEntity
import com.simohypers.limusic.domain.mediaservice.handler.DownloadHandler
import com.simohypers.limusic.domain.repository.CacheRepository
import com.simohypers.limusic.domain.repository.SongRepository
import com.simohypers.limusic.logger.Logger
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.mp.KoinPlatformTools
import platform.Foundation.NSFileManager
import platform.Foundation.NSProcessInfo

private const val TAG = "DownloadSelfTest"
private const val ENV = "LIMUSIC_SELFTEST_DOWNLOAD"
private val VIDEO_IDS = listOf("dQw4w9WgXcQ", "kJQP7kiw5Fk", "fJ9rUzIMcZQ")

/**
 * Drives the iOS download handler as the UI does: two songs downloaded together, then a third paused
 * mid-download and resumed (it must go on from its partial file), then one removed. Each finished file
 * must be one AVFoundation can play. Logs `Download self-test: ...` to app.log, ending in PASS or FAIL.
 * Removes the three songs' downloads first, so it starts from nothing.
 * `SIMCTL_CHILD_LIMUSIC_SELFTEST_DOWNLOAD=1 xcrun simctl launch booted com.raymond.limusic`.
 */
@OptIn(DelicateCoroutinesApi::class, ExperimentalForeignApi::class)
internal fun maybeSelfTestDownload() {
    NSProcessInfo.processInfo.environment[ENV] as? String ?: return
    GlobalScope.launch(Dispatchers.Main) {
        delay(3_000) // the PoToken WebView needs the first window
        val koin = KoinPlatformTools.defaultContext().get()
        val downloads = koin.get<DownloadHandler>()
        val songs = koin.get<SongRepository>()
        val cache = koin.get<CacheRepository>()
        val failures = mutableListOf<String>()
        val dir = "${appSupportDir()}/downloads"

        fun expect(
            ok: Boolean,
            what: String,
        ) {
            if (!ok) failures += what
            Logger.i(TAG, "Download self-test: ${if (ok) "ok" else "FAIL"} $what (queue ${downloads.queue.value})")
        }

        suspend fun state(id: String) = songs.getSongById(id).firstOrNull()?.downloadState

        suspend fun reaches(
            id: String,
            wanted: Int,
            timeoutMs: Long,
        ): Boolean =
            withTimeoutOrNull(timeoutMs) {
                while (state(id) != wanted) delay(250)
                true
            } ?: false

        fun size(path: String): Long =
            (NSFileManager.defaultManager.attributesOfItemAtPath(path, error = null)?.get("NSFileSize") as? Number)?.toLong() ?: 0L

        VIDEO_IDS.forEach(downloads::removeDownload)
        VIDEO_IDS.forEach { expect(reaches(it, DownloadState.STATE_NOT_DOWNLOADED, 10_000), "$it starts not downloaded") }

        val (first, second, third) = VIDEO_IDS.map(::song)
        val refused = downloads.downloadTracks(listOf(first, second))
        expect(refused.isEmpty(), "nothing refused ($refused)")
        expect(reaches(first.videoId, DownloadState.STATE_DOWNLOADED, 180_000), "${first.videoId} downloaded")
        expect(reaches(second.videoId, DownloadState.STATE_DOWNLOADED, 180_000), "${second.videoId} downloaded")
        val keys = cache.getAllCacheKeys(Config.DOWNLOAD_CACHE)
        expect(first.videoId in keys && second.videoId in keys, "both in the download cache keys")
        listOf(first, second).forEach {
            val path = "$dir/${it.videoId}.m4a"
            val playable = avPlayable("file://$path")
            expect(playable.startsWith("playable"), "${it.videoId} file ${size(path) / 1024} KB, AVURLAsset $playable")
        }

        downloads.downloadTracks(listOf(third))
        val part = "$dir/${third.videoId}.part"
        val started = withTimeoutOrNull(60_000) { while (size(part) < 1024 * 1024) delay(100) } != null
        expect(started, "${third.videoId} under way")
        downloads.setPaused(true)
        delay(1_500)
        val pausedAt = size(part)
        expect(downloads.queue.value.paused && downloads.queue.value.remaining == 1, "paused, one left")
        delay(3_000)
        expect(size(part) == pausedAt && pausedAt > 0, "nothing written while paused ($pausedAt bytes kept)")
        expect(state(third.videoId) == DownloadState.STATE_PREPARING, "paused song shows as queued")
        downloads.setPaused(false)
        expect(reaches(third.videoId, DownloadState.STATE_DOWNLOADED, 180_000), "${third.videoId} resumed and downloaded")
        val playable = avPlayable("file://$dir/${third.videoId}.m4a")
        expect(playable.startsWith("playable"), "${third.videoId} AVURLAsset $playable")

        val before = cache.getCacheSize(Config.DOWNLOAD_CACHE)
        downloads.removeDownload(first.videoId)
        expect(reaches(first.videoId, DownloadState.STATE_NOT_DOWNLOADED, 10_000), "${first.videoId} removed")
        val after = cache.getCacheSize(Config.DOWNLOAD_CACHE)
        expect(first.videoId !in cache.getAllCacheKeys(Config.DOWNLOAD_CACHE) && after < before, "file gone ($before -> $after bytes)")
        expect(downloads.queue.value.remaining == 0, "queue empty")

        Logger.i(TAG, "Download self-test: ${if (failures.isEmpty()) "PASS" else "FAIL ${failures.joinToString("; ")}"}")
    }
}

private fun song(videoId: String) =
    SongEntity(
        videoId = videoId,
        duration = "",
        durationSeconds = 0,
        isAvailable = true,
        isExplicit = false,
        likeStatus = "INDIFFERENT",
        title = "Download self-test $videoId",
        videoType = "MUSIC_VIDEO_TYPE_OMV",
        category = null,
        resultType = null,
    )
