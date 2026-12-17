package com.simohypers.limusic

import coil3.PlatformContext
import coil3.SingletonImageLoader
import com.simohypers.limusic.common.Config
import com.simohypers.limusic.common.Connectivity
import com.simohypers.limusic.common.NetworkCost
import com.simohypers.limusic.data.mediaservice.AvPlayerAdapter
import com.simohypers.limusic.data.mediaservice.streamRepositoryResolver
import com.simohypers.limusic.domain.data.entities.DownloadState
import com.simohypers.limusic.domain.data.entities.SongEntity
import com.simohypers.limusic.domain.data.player.GenericMediaItem
import com.simohypers.limusic.domain.data.player.GenericMediaMetadata
import com.simohypers.limusic.domain.data.player.PlayerConstants
import com.simohypers.limusic.domain.mediaservice.handler.MediaPlayerHandler
import com.simohypers.limusic.domain.mediaservice.handler.DownloadHandler
import com.simohypers.limusic.domain.manager.DataStoreManager
import com.simohypers.limusic.domain.repository.CacheRepository
import com.simohypers.limusic.domain.repository.LyricsCanvasRepository
import com.simohypers.limusic.domain.repository.SongRepository
import com.simohypers.limusic.logger.Logger
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.mp.KoinPlatformTools
import platform.Foundation.NSFileManager
import platform.Foundation.NSProcessInfo
import kotlin.math.abs

private const val TAG = "DownloadSelfTest"
private const val ENV = "LIMUSIC_SELFTEST_DOWNLOAD"
private val VIDEO_IDS = listOf("dQw4w9WgXcQ", "kJQP7kiw5Fk", "fJ9rUzIMcZQ")

// Title, artist and real length in seconds, so lyrics can be found and a doubled length caught.
private val SONGS =
    mapOf(
        "dQw4w9WgXcQ" to Triple("Never Gonna Give You Up", "Rick Astley", 213),
        "kJQP7kiw5Fk" to Triple("Despacito", "Luis Fonsi", 282),
        "fJ9rUzIMcZQ" to Triple("Bohemian Rhapsody", "Queen", 359),
    )

/**
 * Drives the iOS download handler as the UI does: two songs downloaded together, then a third paused
 * mid-download and resumed (it must go on from its partial file), then one removed. Each finished file
 * must be one AVFoundation can play. Then offline use (5.4b): the player resolves a downloaded song to
 * its file, reports the real length (not AVFoundation's doubled one) and plays it to its end, and
 * the song's cover and lyrics were saved. Then the network (5.4c1): with Wi-Fi only on, a download
 * waits on a stand-in for cellular and runs once that is gone; cut off mid-download, it stops, keeps
 * its partial file and goes on when a network is back. Logs `Download self-test: ...` to app.log, ending in PASS or FAIL.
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

        // A song with no row yet is not downloaded.
        suspend fun state(id: String) = songs.getSongById(id).firstOrNull()?.downloadState ?: DownloadState.STATE_NOT_DOWNLOADED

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

        val (first, second, third) = VIDEO_IDS.map(::selfTestSong)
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

        checkOffline(second, failures)

        val before = cache.getCacheSize(Config.DOWNLOAD_CACHE)
        downloads.removeDownload(first.videoId)
        expect(reaches(first.videoId, DownloadState.STATE_NOT_DOWNLOADED, 10_000), "${first.videoId} removed")
        val after = cache.getCacheSize(Config.DOWNLOAD_CACHE)
        expect(first.videoId !in cache.getAllCacheKeys(Config.DOWNLOAD_CACHE) && after < before, "file gone ($before -> $after bytes)")
        expect(downloads.queue.value.remaining == 0, "queue empty")

        // The largest of the three, so it can be caught mid-download.
        downloads.removeDownload(third.videoId)
        expect(reaches(third.videoId, DownloadState.STATE_NOT_DOWNLOADED, 10_000), "${third.videoId} removed for the network check")
        checkNetwork(third, downloads, failures, ::reaches, ::size, "$dir/${third.videoId}.part")

        Logger.i(TAG, "Download self-test: ${if (failures.isEmpty()) "PASS" else "FAIL ${failures.joinToString("; ")}"}")
    }
}

/** Wi-Fi only and a lost network hold a download back, and it goes on once they no longer do. */
private suspend fun checkNetwork(
    song: SongEntity,
    downloads: DownloadHandler,
    failures: MutableList<String>,
    reaches: suspend (String, Int, Long) -> Boolean,
    size: (String) -> Long,
    part: String,
) {
    val dataStore = KoinPlatformTools.defaultContext().get().get<DataStoreManager>()

    fun expect(
        ok: Boolean,
        what: String,
    ) {
        if (!ok) failures += what
        Logger.i(TAG, "Download self-test: ${if (ok) "ok" else "FAIL"} $what (queue ${downloads.queue.value})")
    }

    val id = song.videoId
    val network = Connectivity.state.value
    expect(network.validated && !NetworkCost.expensive.value, "path monitor: online, not expensive ($network)")
    val wifiOnly = dataStore.downloadWifiOnly.first()
    dataStore.setDownloadWifiOnly(true)
    NetworkCost.update(true)
    delay(500)
    downloads.downloadTracks(listOf(song))
    delay(5_000)
    expect(downloads.queue.value.waitingForWifi && size(part) == 0L, "$id waits for Wi-Fi (${size(part)} bytes)")
    expect(reaches(id, DownloadState.STATE_PREPARING, 1_000), "$id shows as queued")
    NetworkCost.update(false)
    // A fast network fetches a song in a second or two: cut it off at the first bytes.
    val started = withTimeoutOrNull(60_000) { while (size(part) < 64 * 1024) delay(10) } != null
    Connectivity.update(null, false)
    expect(started && !downloads.queue.value.waitingForWifi, "$id under way on Wi-Fi")
    delay(1_500)
    val cutAt = size(part)
    expect(downloads.queue.value.offline && downloads.queue.value.remaining == 1, "offline, one left")
    delay(3_000)
    expect(size(part) == cutAt && cutAt > 0, "nothing written offline ($cutAt bytes kept)")
    // Another network than the monitor's, as after a switch; its next update puts the real one back.
    Connectivity.update(1L, true)
    expect(reaches(id, DownloadState.STATE_DOWNLOADED, 180_000), "$id went on when back online and downloaded")
    dataStore.setDownloadWifiOnly(wifiOnly == DataStoreManager.Values.TRUE)
}

/** A downloaded song as it is used offline: played from its file at its real length, cover and lyrics saved. */
private suspend fun checkOffline(
    song: SongEntity,
    failures: MutableList<String>,
) {
    val koin = KoinPlatformTools.defaultContext().get()
    val player = koin.get<MediaPlayerHandler>().player
    val av = player as? AvPlayerAdapter

    fun expect(
        ok: Boolean,
        what: String,
    ) {
        if (!ok) failures += what
        Logger.i(TAG, "Download self-test: ${if (ok) "ok" else "FAIL"} $what")
    }

    suspend fun waitFor(
        timeoutMs: Long,
        condition: suspend () -> Boolean,
    ): Boolean =
        withTimeoutOrNull(timeoutMs) {
            while (!condition()) delay(250)
            true
        } ?: false

    val id = song.videoId
    val item = GenericMediaItem(id, id, GenericMediaMetadata(title = song.title))
    val url = streamRepositoryResolver(koin.get(), koin.get()).resolve(item, retry = false)
    expect(url?.startsWith("file://") == true && url.endsWith("/$id.m4a"), "$id resolves to its file (${url?.take(8)}...)")

    player.setMediaItem(item)
    player.play()
    expect(waitFor(15_000) { player.isPlaying }, "$id plays from the file")
    val real = song.durationSeconds * 1000L
    val duration = player.duration
    expect(abs(duration - real) < 3_000, "$id duration $duration ms, real $real ms; ${av?.avDiagnostics()}")
    if (duration > 10_000) {
        player.seekTo(duration - 4_000)
        expect(waitFor(20_000) { player.playbackState == PlayerConstants.STATE_ENDED }, "$id ends at its real end (${player.currentPosition} ms)")
    }
    player.stop()

    // The handler saves the cover of the song's row, which an earlier run may have saved differently.
    val cover = koin.get<SongRepository>().getSongById(id).firstOrNull()?.thumbnails ?: song.thumbnails!!
    val keys = setOf(cover, cover.replace("maxresdefault", "hqdefault"))
    val loader = SingletonImageLoader.get(PlatformContext.INSTANCE)
    expect(
        waitFor(30_000) { keys.any { loader.diskCache?.openSnapshot(it)?.use { true } == true } },
        "$id cover in the image disk cache (${cover.substringAfterLast('/')}, cache ${loader.diskCache?.size} bytes)",
    )
    val lyrics = koin.get<LyricsCanvasRepository>()
    expect(waitFor(30_000) { lyrics.getSavedLyrics(id).firstOrNull() != null }, "$id lyrics row saved")
    val saved = lyrics.getSavedLyrics(id).firstOrNull()
    Logger.i(TAG, "Download self-test: $id lyrics ${if (saved?.error == false) "found" else "missed"}")
}

/** One of the self-test songs ([SONGS]) as the UI would hand it to the download handler. */
internal fun selfTestSong(videoId: String) =
    SongEntity(
        videoId = videoId,
        duration = "",
        durationSeconds = SONGS.getValue(videoId).third,
        artistName = listOf(SONGS.getValue(videoId).second),
        thumbnails = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
        isAvailable = true,
        isExplicit = false,
        likeStatus = "INDIFFERENT",
        title = SONGS.getValue(videoId).first,
        videoType = "MUSIC_VIDEO_TYPE_OMV",
        category = null,
        resultType = null,
    )
