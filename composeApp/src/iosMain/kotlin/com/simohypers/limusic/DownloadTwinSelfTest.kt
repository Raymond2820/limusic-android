package com.simohypers.limusic

import coil3.PlatformContext
import coil3.SingletonImageLoader
import com.simohypers.limusic.common.Config
import com.simohypers.limusic.data.mediaservice.streamRepositoryResolver
import com.simohypers.limusic.domain.data.entities.DownloadState
import com.simohypers.limusic.domain.data.entities.SongEntity
import com.simohypers.limusic.domain.data.player.GenericMediaItem
import com.simohypers.limusic.domain.data.player.GenericMediaMetadata
import com.simohypers.limusic.domain.mediaservice.handler.DownloadHandler
import com.simohypers.limusic.domain.repository.CacheRepository
import com.simohypers.limusic.domain.repository.LyricsCanvasRepository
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
import kotlinx.datetime.LocalDateTime
import okio.FileSystem
import okio.Path.Companion.toPath
import org.koin.mp.KoinPlatformTools
import platform.Foundation.NSProcessInfo

private const val TAG = "DownloadTwinSelfTest"
private const val ENV = "LIMUSIC_SELFTEST_DOWNLOAD_TWINS"
private const val COPY = "dQw4w9WgXcQ"

// Made-up ids for other releases of the same recording: never resolved, they only ever twin.
// The twins copy the copy's stored row, which other self-tests may have written their own way.
private const val TWIN = "LmTwinTest3"
private const val DUPLICATE = "LmTwinTest4"
private const val GONE_COPY = "LmGoneCopy1"

/**
 * Twins and the backfill (5.4c3), over two launches. `=1`: downloads [COPY]; another release of it
 * ([TWIN], same title, artist, type and length) asked for then becomes its twin at once (downloaded,
 * no file, plays [COPY]'s file, in the cache keys); removing the twin leaves the copy, and removing
 * the copy takes the twin with it. Then it plants what the next launch must clean up: a second file
 * of the recording ([DUPLICATE], downloaded later), a twin whose copy is gone, and [COPY]'s cover and
 * lyrics deleted. `=2` (relaunched): the duplicate is merged into [COPY] (its file gone, still
 * downloaded, plays [COPY]'s), the stale twin is dropped, and the cover and lyrics are back.
 * `Download twin self-test (n): PASS/FAIL` in app.log.
 */
@OptIn(DelicateCoroutinesApi::class, ExperimentalForeignApi::class)
internal fun maybeSelfTestDownloadTwins() {
    val phase = NSProcessInfo.processInfo.environment[ENV] as? String ?: return
    GlobalScope.launch(Dispatchers.Main) {
        delay(3_000)
        val koin = KoinPlatformTools.defaultContext().get()
        val downloads = koin.get<DownloadHandler>()
        val songs = koin.get<SongRepository>()
        val cache = koin.get<CacheRepository>()
        val lyrics = koin.get<LyricsCanvasRepository>()
        val resolver = streamRepositoryResolver(koin.get(), koin.get())
        val fs = FileSystem.SYSTEM
        val dir = "${appSupportDir()}/downloads"
        val failures = mutableListOf<String>()

        fun expect(
            ok: Boolean,
            what: String,
        ) {
            if (!ok) failures += what
            Logger.i(TAG, "Download twin self-test: ${if (ok) "ok" else "FAIL"} $what")
        }

        suspend fun state(id: String) = songs.getSongById(id).firstOrNull()?.downloadState ?: DownloadState.STATE_NOT_DOWNLOADED

        suspend fun waitFor(
            timeoutMs: Long,
            condition: suspend () -> Boolean,
        ): Boolean =
            withTimeoutOrNull(timeoutMs) {
                while (!condition()) delay(250)
                true
            } ?: false

        suspend fun reaches(
            id: String,
            wanted: Int,
            timeoutMs: Long = 10_000,
        ) = waitFor(timeoutMs) { state(id) == wanted }

        suspend fun plays(id: String) = resolver.resolve(GenericMediaItem(id, id, GenericMediaMetadata(title = id)), retry = false)

        fun file(id: String) = "$dir/$id.m4a".toPath()

        val copy = selfTestSong(COPY)
        songs.insertSongs(listOf(copy))
        // Another self-test's row has no length, and a song with none is nobody's twin.
        if ((songs.getSongById(COPY).firstOrNull()?.durationSeconds ?: 0) <= 0) songs.updateDurationSeconds(copy.durationSeconds, COPY)
        // Nor a cover that can be fetched (".../vi/null/..."), and the backfill check needs one.
        if (songs.getSongById(COPY).firstOrNull()?.thumbnails?.contains(COPY) != true) songs.updateThumbnailsSongEntity(copy.thumbnails!!, COPY).firstOrNull()
        val stored = songs.getSongById(COPY).firstOrNull() ?: copy
        val twin = stored.copy(videoId = TWIN, downloadState = DownloadState.STATE_NOT_DOWNLOADED)
        val loader = SingletonImageLoader.get(PlatformContext.INSTANCE)
        val cover = stored.thumbnails ?: copy.thumbnails!!
        val coverKeys = setOf(cover, cover.replace("maxresdefault", "hqdefault"))

        if (phase == "2") {
            expect(reaches(DUPLICATE, DownloadState.STATE_DOWNLOADED), "$DUPLICATE still downloaded after the merge")
            expect(waitFor(10_000) { !fs.exists(file(DUPLICATE)) }, "$DUPLICATE's own file gone")
            expect(fs.exists(file(COPY)), "$COPY's file kept (the older copy)")
            expect(plays(DUPLICATE)?.endsWith("/$COPY.m4a") == true, "$DUPLICATE plays $COPY's file")
            val keys = cache.getAllCacheKeys(Config.DOWNLOAD_CACHE)
            expect(DUPLICATE in keys && TWIN !in keys, "cache keys: merged twin in, stale twin out")
            expect(reaches(TWIN, DownloadState.STATE_NOT_DOWNLOADED), "$TWIN (copy gone) no longer downloaded")
            expect(
                waitFor(60_000) { coverKeys.any { loader.diskCache?.openSnapshot(it)?.use { true } == true } },
                "$COPY cover back in the image disk cache",
            )
            expect(waitFor(60_000) { lyrics.getSavedLyrics(COPY).firstOrNull() != null }, "$COPY lyrics row back")
            val saved = lyrics.getSavedLyrics(COPY).firstOrNull()
            Logger.i(TAG, "Download twin self-test: $COPY lyrics ${if (saved?.error == false) "found" else "missed (fetchedAt ${saved?.fetchedAt})"}")
            downloads.removeDownload(DUPLICATE)
            expect(reaches(DUPLICATE, DownloadState.STATE_NOT_DOWNLOADED) && fs.exists(file(COPY)), "$DUPLICATE removed, $COPY kept")
            Logger.i(TAG, "Download twin self-test (2): ${if (failures.isEmpty()) "PASS" else "FAIL ${failures.joinToString("; ")}"}")
            return@launch
        }

        listOf(TWIN, DUPLICATE, COPY).forEach(downloads::removeDownload)
        listOf(TWIN, DUPLICATE, COPY).forEach { expect(reaches(it, DownloadState.STATE_NOT_DOWNLOADED), "$it starts not downloaded") }

        downloads.downloadTracks(listOf(copy))
        expect(reaches(COPY, DownloadState.STATE_DOWNLOADED, 180_000), "$COPY downloaded")

        // Another release of the same recording: a twin, at once and without a download.
        expect(downloads.downloadTracks(listOf(twin)).isEmpty(), "$TWIN not refused")
        expect(reaches(TWIN, DownloadState.STATE_DOWNLOADED, 3_000), "$TWIN marked downloaded")
        expect(downloads.queue.value.remaining == 0, "nothing queued for $TWIN (${downloads.queue.value})")
        expect(!fs.exists(file(TWIN)) && !fs.exists("$dir/$TWIN.part".toPath()), "$TWIN has no file of its own")
        expect(plays(TWIN)?.endsWith("/$COPY.m4a") == true, "$TWIN plays $COPY's file")
        expect(TWIN in cache.getAllCacheKeys(Config.DOWNLOAD_CACHE), "$TWIN in the download cache keys")

        downloads.removeDownload(TWIN)
        expect(reaches(TWIN, DownloadState.STATE_NOT_DOWNLOADED), "$TWIN removed")
        expect(state(COPY) == DownloadState.STATE_DOWNLOADED && fs.exists(file(COPY)), "$COPY kept when its twin goes")

        downloads.downloadTracks(listOf(twin))
        expect(reaches(TWIN, DownloadState.STATE_DOWNLOADED, 3_000), "$TWIN twinned again")
        downloads.removeDownload(COPY)
        expect(reaches(COPY, DownloadState.STATE_NOT_DOWNLOADED), "$COPY removed")
        expect(reaches(TWIN, DownloadState.STATE_NOT_DOWNLOADED), "$TWIN goes with its copy")

        // For the next launch. The copy again, then a second file of the recording, downloaded later.
        downloads.downloadTracks(listOf(copy))
        expect(reaches(COPY, DownloadState.STATE_DOWNLOADED, 180_000), "$COPY downloaded again")
        val duplicate = twin.copy(videoId = DUPLICATE, downloadedAt = LocalDateTime(2099, 1, 1, 0, 0))
        songs.insertSongs(listOf(duplicate))
        fs.copy(file(COPY), file(DUPLICATE))
        fs.copy("$dir/$COPY.dur".toPath(), "$dir/$DUPLICATE.dur".toPath())
        songs.updateDownloadStates(listOf(DUPLICATE), DownloadState.STATE_DOWNLOADED)
        // A twin whose copy went while the app was closed.
        songs.insertSongs(listOf(twin))
        songs.updateDownloadStates(listOf(TWIN), DownloadState.STATE_DOWNLOADED)
        val twins = "${appSupportDir()}/download_twins.tsv".toPath()
        fs.write(twins) { writeUtf8("$TWIN\t$GONE_COPY\n") }
        // The backfill must fetch these again. First let the download's own save of them finish.
        expect(
            waitFor(60_000) { lyrics.getSavedLyrics(COPY).firstOrNull() != null && coverKeys.any { loader.diskCache?.openSnapshot(it)?.use { true } == true } },
            "$COPY cover and lyrics saved after its download",
        )
        delay(10_000)
        coverKeys.forEach { loader.diskCache?.remove(it) }
        lyrics.forgetLyrics(COPY)
        delay(2_000)
        expect(coverKeys.none { loader.diskCache?.openSnapshot(it)?.use { true } == true }, "$COPY cover removed")
        expect(lyrics.getSavedLyrics(COPY).firstOrNull() == null, "$COPY lyrics removed")
        Logger.i(
            TAG,
            "Download twin self-test (1): ${if (failures.isEmpty()) "PASS, relaunch with $ENV=2" else "FAIL ${failures.joinToString("; ")}"}",
        )
    }
}
