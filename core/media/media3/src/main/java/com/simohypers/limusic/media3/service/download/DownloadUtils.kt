package com.simohypers.limusic.media3.service.download

import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.net.toUri
import androidx.media3.common.util.NotificationUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.database.DatabaseProvider
import android.os.SystemClock
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Requirements
import coil3.imageLoader
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import com.simohypers.limusic.common.MERGING_DATA_TYPE
import com.simohypers.limusic.domain.data.entities.DownloadState
import com.simohypers.limusic.domain.data.entities.SongEntity
import com.simohypers.limusic.domain.data.model.download.DownloadQueue
import com.simohypers.limusic.domain.data.model.lyrics.LyricsSource
import com.simohypers.limusic.domain.data.player.PlaybackRefusals
import com.simohypers.limusic.domain.data.player.UnreachableStreams
import com.simohypers.limusic.common.Connectivity
import com.simohypers.limusic.common.AudioFiles
import com.simohypers.limusic.common.DownloadFolder
import com.simohypers.limusic.common.DownloadTwins
import com.simohypers.limusic.domain.data.entities.isTwinOf
import com.simohypers.limusic.media3.service.mediasourcefactory.StreamUnreachableException
import com.simohypers.limusic.media3.service.mediasourcefactory.isNetworkFailure
import com.simohypers.limusic.domain.extension.now
import com.simohypers.limusic.domain.manager.DataStoreManager
import com.simohypers.limusic.domain.mediaservice.handler.DownloadHandler
import com.simohypers.limusic.domain.repository.LyricsCanvasRepository
import com.simohypers.limusic.domain.repository.SongRepository
import com.simohypers.limusic.domain.repository.StreamRepository
import com.simohypers.limusic.logger.Logger
import com.simohypers.limusic.media3.R
import com.simohypers.limusic.media3.extension.isFullyCached
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.ByteArrayInputStream
import java.net.Proxy
import java.util.concurrent.Executor

@UnstableApi
internal class DownloadUtils(
    private val context: Context,
    private val playerCache: SimpleCache,
    private val downloadCache: SimpleCache,
    private val dataStoreManager: DataStoreManager,
    private val streamRepository: StreamRepository,
    private val songRepository: SongRepository,
    private val lyricsCanvasRepository: LyricsCanvasRepository,
    databaseProvider: DatabaseProvider,
    proxy: Proxy?,
) : DownloadHandler {
    private val coroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val mainScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val resolveLock = Mutex()
    private var lastLookupAt = 0L
    private val audioFiles = AudioFileSaver(context, downloadCache, songRepository)

    private val dataSourceFactory =
        ResolvingDataSource.Factory(
            CacheDataSource
                .Factory()
                .setCache(playerCache)
                .setUpstreamDataSourceFactory(
                    ChunkedDataSource.Factory(
                        OkHttpDataSource.Factory(
                            // The user's proxy, like the player: the stream URL is good only from
                            // the IP that looked it up, and the lookup goes through the proxy.
                            OkHttpClient
                                .Builder()
                                .proxy(proxy)
                                .build(),
                        ),
                    ),
                ),
        ) { dataSpec ->
            val mediaId = dataSpec.key ?: error("No media id")
            Logger.d("Stream", mediaId)
            // Already downloaded in full: hand the DataSpec back untouched so the enclosing
            // CacheDataSource reads straight off disk. Safe precisely because the whole track
            // is there — it never needs the upstream, which is the only thing the bare media id
            // in the URI cannot survive. Re-resolving here would re-fetch a track the user
            // already has.
            if (downloadCache.isFullyCached(mediaId, dataSpec.position)) {
                Logger.d("Stream", "Already downloaded $mediaId")
                return@Factory dataSpec
            }
            // Anything short of a full copy must resolve a real URL, and must never hand back
            // the incoming DataSpec: its URI is the bare media id. Skipping the bytes already on
            // disk is not this resolver's job — CacheWriter does that via cache.getCachedLength(),
            // and the CacheDataSource wrapping this resolver still serves whatever playerCache
            // holds.
            //
            // The upstream here is OkHttpDataSource (not DefaultDataSource, as on the playback
            // side), so a scheme-less URI dies in HttpUrl.parse as
            // HttpDataSourceException("Malformed URL", ERROR_CODE_FAILED_RUNTIME_CHECK) — a
            // misleading error for what is really "we could not get a stream URL". Fail loudly
            // instead, and let DownloadManager mark the download failed for the true reason.
            // Refused once this run: the downloader's retries would only ask again for the same no.
            // Pushed back on altogether: ask nothing until the user resumes.
            PlaybackRefusals.blocked.value?.let { throw PushedBackException(it) }
            PlaybackRefusals.reasonFor(mediaId)?.let {
                throw java.io.IOException("YouTube refused $mediaId: $it")
            }
            var dataSpecReturn: DataSpec = dataSpec
            var resolved = false
            runBlocking(Dispatchers.IO) {
                // One lookup at a time: three downloads in flight never mean three /player calls at once.
                resolveLock.withLock {
                    streamRepository.getNewFormat(mediaId).lastOrNull()?.let {
                        val audioUrl = it.audioUrl
                        if (audioUrl != null && it.expiredTime > now()) {
                            Logger.d("Stream", audioUrl)
                            Logger.d("Stream", "Audio from format")
                            val is403Url = streamRepository.is403Url(audioUrl).firstOrNull() != false
                            if (!is403Url) {
                                dataSpecReturn = dataSpec.withUri(audioUrl.toUri())
                                resolved = true
                                return@withLock
                            }
                        }
                    }
                    // At most one lookup per LOOKUP_GAP_MS however fast the songs come in: a library
                    // is a thousand of them from the listener's IP.
                    val wait = lastLookupAt + LOOKUP_GAP_MS - SystemClock.elapsedRealtime()
                    if (wait > 0) delay(wait)
                    if (PlaybackRefusals.blocked.value != null) return@withLock
                    lastLookupAt = SystemClock.elapsedRealtime()
                    streamRepository
                        .getStream(
                            dataStoreManager,
                            mediaId,
                            isDownloading = true,
                            isVideo = false,
                        ).lastOrNull()
                        ?.let {
                            if (it.contains("MPD")) {
                                DashManifestParser().parse(
                                    it.toUri(),
                                    ByteArrayInputStream(it.toByteArray()),
                                )
                            }
                            dataSpecReturn = dataSpec.withUri(it.toUri())
                            resolved = true
                        }
                }
            }
            if (!resolved) {
                Logger.e("Stream", "Failed to resolve download stream URL for $mediaId")
                if (mediaId in UnreachableStreams) throw StreamUnreachableException(mediaId)
                throw NoStreamException(mediaId)
            }
            return@Factory dataSpecReturn
        }
    val downloadManager: DownloadManager =
        DownloadManager(
            context,
            databaseProvider,
            downloadCache,
            dataSourceFactory,
            Executor(Runnable::run),
        ).apply {
            maxParallelDownloads = 3
            minRetryCount = 3
        }

    // Main thread only, like every DownloadManager callback: song id to its Media3 state.
    private val states = HashMap<String, Int>()

    // Song states waiting for the next batched write.
    private val pending = HashMap<String, Int>()
    private var flushJob: Job? = null
    private var ticker: Job? = null
    private var missingChecked = false
    private val lyricsLock = Mutex()

    private val refusalsLoaded =
        coroutineScope.launch {
            val saved = dataStoreManager.getString(REFUSED_DOWNLOADS).first().orEmpty()
            PlaybackRefusals.rememberDownloadRefusals(saved.split(',').filter { it.isNotEmpty() })
        }

    private val _queue = MutableStateFlow(DownloadQueue())
    override val queue: StateFlow<DownloadQueue> = _queue.asStateFlow()

    /**
     * Audio only, even while "play video instead of audio" is on: a music video is often ten times
     * the song, and playback streams it next to the downloaded audio on a working network and plays
     * the audio alone otherwise (MergingMediaSourceFactory.isVideoUnreachable).
     */
    override suspend fun downloadTracks(songs: List<SongEntity>): List<String> {
        if (songs.isEmpty()) return emptyList()
        // A download's state lives on its song row, and a playlist page may not have saved every one.
        songRepository.insertSongs(songs)
        refusalsLoaded.join()
        val (refused, wanted) =
            withContext(Dispatchers.Main) {
                songs
                    .distinctBy { it.videoId }
                    .filter { songState(it.videoId) == DownloadState.STATE_NOT_DOWNLOADED && it.videoId !in DownloadTwins.map.value }
                    .partition { PlaybackRefusals.reasonFor(it.videoId) != null || it.videoId in PlaybackRefusals.refusedDownloads.value }
            }
        val twins = twinsOf(wanted)
        if (twins.isNotEmpty()) {
            Logger.i("Download", "${twins.size} song(s) already saved as another release")
            songRepository.updateDownloadStates(twins.keys.toList(), DownloadState.STATE_DOWNLOADED)
            coroutineScope.launch {
                wanted.filter { it.videoId in twins }.forEach { song ->
                    saveCover(song.thumbnails)
                    saveLyrics(song)
                }
            }
        }
        val fetched = wanted.filterNot { it.videoId in twins }
        if (fetched.isNotEmpty()) {
            val requests = fetched.map { request(it.videoId, it.title) }
            withContext(Dispatchers.Main) { requests.forEach(downloadManager::addDownload) }
            // Added straight to the manager; the service only has to be up to keep them going in the background.
            DownloadService.start(context, MusicDownloadService::class.java)
        }
        return refused.map { it.videoId }
    }

    /**
     * Makes each of [songs] whose recording is already downloaded under another release a twin of
     * that download; returns them. On the main thread, so no copy goes between the match and the twin.
     * shortcut: twins queued together both download; the next launch's [mergeTwins] keeps one.
     */
    private suspend fun twinsOf(songs: List<SongEntity>): Map<String, String> {
        if (songs.isEmpty()) return emptyMap()
        val saved = songRepository.getDownloadedSongs().first().orEmpty()
        return withContext(Dispatchers.Main) {
            val copies = saved.filter { states[it.videoId] == Download.STATE_COMPLETED }.groupBy { it.title.trim().lowercase() }
            songs
                .mapNotNull { song -> copies[song.title.trim().lowercase()]?.firstOrNull(song::isTwinOf)?.let { song.videoId to it.videoId } }
                .toMap()
                .also(DownloadFolder::twin)
        }
    }

    /**
     * At launch: drops twins whose copy went while the app was closed, and keeps one copy of each
     * recording downloaded more than once, the oldest. The others become its twins and their copies go.
     */
    private suspend fun mergeTwins() {
        val saved = songRepository.getDownloadedSongs().first().orEmpty()
        withContext(Dispatchers.Main) {
            val stale = DownloadTwins.map.value.filterValues { states[it] != Download.STATE_COMPLETED }.keys
            DownloadFolder.untwin(stale)
            // Stale ones become not downloaded; the rest are marked downloaded again, whatever reset them.
            (stale + DownloadTwins.map.value.keys).forEach(::write)
            val kept = HashMap<String, MutableList<SongEntity>>()
            val merged = HashMap<String, String>()
            saved
                .filter { states[it.videoId] == Download.STATE_COMPLETED }
                .sortedBy { it.downloadedAt }
                .forEach { song ->
                    val same = kept.getOrPut(song.title.trim().lowercase()) { mutableListOf() }
                    val copy = same.firstOrNull(song::isTwinOf)
                    if (copy != null) merged[song.videoId] = copy.videoId else same += song
                }
            if (merged.isEmpty()) return@withContext
            Logger.i("Download", "${merged.size} song(s) downloaded twice as another release: keeping one copy")
            // Twins first, so the removals below keep these songs downloaded.
            DownloadFolder.twin(merged + DownloadTwins.map.value.filterValues { it in merged }.mapValues { merged.getValue(it.value) })
            merged.keys.forEach(downloadManager::removeDownload)
        }
    }

    private fun request(
        id: String,
        title: String,
    ) = DownloadRequest
        .Builder(id, id.toUri())
        .setData(title.toByteArray())
        .setCustomCacheKey(id)
        .build()

    override fun removeDownload(videoId: String) {
        if (videoId in DownloadTwins.map.value) {
            mainScope.launch {
                DownloadFolder.untwin(listOf(videoId))
                write(videoId)
            }
            return
        }
        DownloadService.sendRemoveDownload(
            context,
            MusicDownloadService::class.java,
            videoId,
            false,
        )
    }

    override suspend fun releaseDownloads(videoIds: List<String>) {
        val kept = songRepository.keptVideoIds()
        withContext(Dispatchers.Main) {
            // A copy stays while a twin it plays for is kept. Read here, where twins are made.
            val serving = DownloadTwins.map.value.filterKeys { it in kept }.values.toSet()
            val released = videoIds.filterNot { it in kept || it in serving }
            val (twins, copies) = released.partition { it in DownloadTwins.map.value }
            DownloadFolder.untwin(twins)
            twins.forEach(::write)
            copies.forEach(downloadManager::removeDownload)
        }
    }

    override fun removeAllDownloads() {
        downloadManager.removeAllDownloads()
    }

    // The manager starts every process paused until the service comes up; only the user's Pause
    // should keep it that way.
    private var userPaused = false

    override fun setPaused(paused: Boolean) {
        userPaused = paused
        if (!paused) PlaybackRefusals.unblock()
        if (paused) {
            DownloadService.sendPauseDownloads(context, MusicDownloadService::class.java, false)
        } else {
            DownloadService.sendResumeDownloads(context, MusicDownloadService::class.java, false)
        }
    }

    override fun resumeLeftovers() {
        if (!userPaused && PlaybackRefusals.blocked.value == null && downloadManager.downloadsPaused && queue.value.remaining > 0) {
            DownloadService.start(context, MusicDownloadService::class.java)
        }
    }

    private fun updateQueue() {
        val remaining =
            states.values.count { it != Download.STATE_COMPLETED && it != Download.STATE_FAILED && it != Download.STATE_REMOVING }
        // How far the songs in flight got; unknown (-1) until a song's length is known.
        val partial = downloadManager.currentDownloads.sumOf { it.percentDownloaded.coerceAtLeast(0f) / 100.0 }
        val notMet = downloadManager.notMetRequirements
        _queue.update {
            val total = it.done + it.failed + remaining
            it.copy(
                remaining = remaining,
                progress = if (total == 0) 0f else ((it.done + it.failed + partial) / total).toFloat().coerceIn(0f, 1f),
                paused = downloadManager.downloadsPaused,
                waitingForWifi = notMet and Requirements.NETWORK_UNMETERED != 0,
                offline = notMet == Requirements.NETWORK,
                blocked = PlaybackRefusals.blocked.value,
            )
        }
        // The manager reports no progress between state changes: read it once a second while anything is queued.
        if (remaining > 0 && ticker?.isActive != true) {
            ticker =
                mainScope.launch {
                    while (queue.value.remaining > 0) {
                        delay(1000)
                        updateQueue()
                    }
                }
        }
    }

    /** The song's state in [DownloadState] terms. A twin is downloaded, even while its own old copy goes. */
    private fun songState(songId: String): Int =
        if (songId in DownloadTwins.map.value) {
            DownloadState.STATE_DOWNLOADED
        } else {
            when (states[songId]) {
                null, Download.STATE_FAILED -> DownloadState.STATE_NOT_DOWNLOADED
                Download.STATE_COMPLETED -> DownloadState.STATE_DOWNLOADED
                Download.STATE_DOWNLOADING -> DownloadState.STATE_DOWNLOADING
                else -> DownloadState.STATE_PREPARING
            }
        }

    /**
     * Collects song states and writes them in batches. A 500-song playlist changes state about
     * 1500 times; one write each would make every open song list re-query 1500 times.
     */
    private fun write(songId: String) {
        pending[songId] = songState(songId)
        if (flushJob?.isActive == true) return
        flushJob =
            mainScope.launch {
                while (pending.isNotEmpty()) {
                    delay(500)
                    val batch = pending.toMap()
                    pending.clear()
                    batch.entries
                        .groupBy({ it.value }, { it.key })
                        .forEach { (state, ids) -> songRepository.updateDownloadStates(ids, state) }
                }
            }
    }

    // Main thread only: songs whose download failed on the network, not on YouTube. Asked for again,
    // and no longer counted as failed, once a network is back.
    private val failedOnNetwork = HashSet<String>()

    private fun retryNetworkFailures() {
        if (failedOnNetwork.isEmpty()) return
        val again = failedOnNetwork.toList()
        failedOnNetwork.clear()
        again.forEach(failures::remove)
        Logger.i("Download", "Back online: retrying ${again.size} download(s) that failed on the network")
        _queue.update { it.copy(failed = (it.failed - again.size).coerceAtLeast(0)) }
        again.forEach { id -> runCatching { downloadManager.downloadIndex.getDownload(id) }.getOrNull()?.request?.let(downloadManager::addDownload) }
        // Started from the background this can be refused; the next app start resumes them then.
        runCatching { DownloadService.start(context, MusicDownloadService::class.java) }
    }

    // Main thread only: this batch's failed songs, id to (title, why), for the notification at its end.
    private val failures = LinkedHashMap<String, Pair<String, String>>()

    /** Why a download failed, in words a listener can act on. Never the raw message: it can hold a URL with the IP. */
    private fun failureReason(
        id: String,
        error: Exception?,
    ): String {
        val chain = generateSequence(error as Throwable?) { it.cause }.take(8).toList()
        // The block's reason only when the block failed this song, not a full disk that failed meanwhile.
        val youtube = PlaybackRefusals.reasonFor(id) ?: chain.firstNotNullOfOrNull { (it as? PushedBackException)?.reason }
        val code = chain.firstNotNullOfOrNull { (it as? HttpDataSource.InvalidResponseCodeException)?.responseCode }
        return when {
            youtube != null -> context.getString(R.string.download_error_youtube, youtube)
            error?.isNetworkFailure() == true -> context.getString(R.string.download_error_network)
            chain.any { it is NoStreamException } -> context.getString(R.string.download_error_no_stream)
            code != null -> context.getString(R.string.download_error_http, code)
            chain.any { it.message?.contains("ENOSPC") == true } -> context.getString(R.string.download_error_storage)
            else -> context.getString(R.string.download_error_unknown)
        }
    }

    private fun postNotification(
        id: Int,
        icon: Int,
        title: String,
        lines: List<String>,
    ) = NotificationUtil.setNotification(
        context,
        id,
        NotificationCompat
            .Builder(context, MusicDownloadService.CHANNEL_ID)
            .setSmallIcon(icon)
            .setContentTitle(title)
            .setContentText(lines.firstOrNull())
            .setStyle(lines.takeIf { it.size > 1 }?.let { NotificationCompat.BigTextStyle().bigText(it.joinToString("\n")) })
            .setContentIntent(context.openDownloads())
            .setAutoCancel(true)
            .build(),
    )

    // Once the queue runs dry, not when a pause idles it.
    private fun notifyFinished() {
        val (finished, failed, remaining) = queue.value
        if (remaining > 0 || finished + failed == 0) return
        val songs = failures.values.toList()
        failures.clear()
        val single = songs.singleOrNull()?.takeIf { finished == 0 && failed == 1 }
        val title =
            if (single != null) {
                context.getString(R.string.download_failed_song, single.first)
            } else {
                listOfNotNull(
                    finished.takeIf { it > 0 }?.let { context.resources.getQuantityString(R.plurals.downloads_finished, it, it) },
                    failed.takeIf { it > 0 }?.let { context.resources.getQuantityString(R.plurals.downloads_failed, it, it) },
                ).joinToString(" · ")
            }
        val lines =
            if (single != null) {
                listOf(single.second)
            } else {
                songs.take(MAX_FAILED_LINES).map { (song, why) -> "$song: $why" } +
                    listOfNotNull(
                        (songs.size - MAX_FAILED_LINES).takeIf { it > 0 }?.let { context.resources.getQuantityString(R.plurals.downloads_failed_more, it, it) },
                    )
            }
        postNotification(
            MusicDownloadService.NOTIFICATION_ID + 1,
            if (failed > 0) R.drawable.baseline_error_outline_24 else R.drawable.baseline_downloaded,
            title,
            lines,
        )
        _queue.update { it.copy(done = 0, failed = 0) }
    }

    init {
        val videos = mutableListOf<String>()
        downloadManager.downloadIndex.getDownloads().use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.download.request.id
                if (id.startsWith(MERGING_DATA_TYPE.VIDEO)) videos += id else states[id] = cursor.download.state
            }
        }
        // Video parts older builds downloaded next to the audio go, done or queued.
        videos.forEach(downloadManager::removeDownload)
        updateQueue()
        mainScope.launch {
            var wasBlocked = false
            PlaybackRefusals.blocked.collect { reason ->
                if (reason != null) {
                    downloadManager.pauseDownloads()
                    postNotification(
                        MusicDownloadService.NOTIFICATION_ID + 2,
                        R.drawable.baseline_error_outline_24,
                        context.getString(R.string.downloads_paused_title),
                        listOf(context.getString(R.string.download_error_youtube, reason)),
                    )
                } else if (wasBlocked) {
                    // Lifted: a lookup got an answer again, or the user resumed (who resumes them too).
                    NotificationUtil.setNotification(context, MusicDownloadService.NOTIFICATION_ID + 2, null)
                    if (!userPaused) {
                        // Refused from the background, the manager still resumes; the service comes back with the next download.
                        runCatching { DownloadService.sendResumeDownloads(context, MusicDownloadService::class.java, false) }
                            .onFailure { downloadManager.resumeDownloads() }
                    }
                }
                wasBlocked = reason != null
                updateQueue()
            }
        }
        mainScope.launch { Connectivity.reconnects().collect { retryNetworkFailures() } }
        coroutineScope.launch {
            // A file deleted or renamed outside the app takes its download with it.
            audioFiles.gone().takeIf { it.isNotEmpty() }?.let { ids ->
                Logger.i("Download", "${ids.size} audio file(s) gone from their folder")
                withContext(Dispatchers.Main) { ids.forEach(downloadManager::removeDownload) }
            }
            mergeTwins()
            // At launch and on each new pick: the downloads that aren't where downloads live.
            AudioFiles.folder.collectLatest { audioFiles.moveAll() }
        }
        mainScope.launch {
            dataStoreManager.downloadWifiOnly.distinctUntilChanged().collect {
                downloadManager.requirements =
                    Requirements(if (it == DataStoreManager.Values.TRUE) Requirements.NETWORK_UNMETERED else Requirements.NETWORK)
                // Setting the same requirements again reports no change, so check here as well.
                saveMissing()
            }
        }
        coroutineScope.launch {
            refusalsLoaded.join()
            PlaybackRefusals.refusedDownloads.collect { dataStoreManager.putString(REFUSED_DOWNLOADS, it.joinToString(",")) }
        }
        val bySong = states.keys.groupBy { songState(it) }
        coroutineScope.launch {
            songRepository.reconcileDownloads(
                active = bySong[DownloadState.STATE_PREPARING].orEmpty() + bySong[DownloadState.STATE_DOWNLOADING].orEmpty(),
                completed = bySong[DownloadState.STATE_DOWNLOADED].orEmpty(),
            )
        }
        downloadManager.addListener(
            object : DownloadManager.Listener {
                override fun onDownloadChanged(
                    downloadManager: DownloadManager,
                    download: Download,
                    finalException: Exception?,
                ) {
                    val id = download.request.id
                    if (id.startsWith(MERGING_DATA_TYPE.VIDEO)) return
                    states[id] = download.state
                    if (download.state != Download.STATE_FAILED) failures -= id
                    when (download.state) {
                        Download.STATE_COMPLETED -> {
                            coroutineScope.launch {
                                playerCache.removeResource(id)
                                val song = songRepository.getSongById(id).firstOrNull()
                                saveCover(song?.thumbnails)
                                song?.let { audioFiles.move(it) }
                                song?.let { saveLyrics(it) }
                            }
                            _queue.update { it.copy(done = it.done + 1) }
                        }
                        Download.STATE_FAILED -> {
                            _queue.update { it.copy(failed = it.failed + 1) }
                            failures[id] = Util.fromUtf8Bytes(download.request.data) to failureReason(id, finalException)
                            if (finalException?.isNetworkFailure() == true) failedOnNetwork += id
                            // Refused outright, not pushed back on (a bot check is recorded as a refusal too).
                            if (PlaybackRefusals.reasonFor(id) != null && PlaybackRefusals.blocked.value == null) {
                                PlaybackRefusals.rememberDownloadRefusals(listOf(id))
                            }
                            // googlevideo itself saying too many requests.
                            val rateLimited =
                                generateSequence(finalException as Throwable?) { it.cause }
                                    .any { (it as? HttpDataSource.InvalidResponseCodeException)?.responseCode == 429 }
                            if (rateLimited) PlaybackRefusals.block(PlaybackRefusals.RATE_LIMITED)
                        }
                    }
                    updateQueue()
                    write(id)
                }

                override fun onDownloadRemoved(
                    downloadManager: DownloadManager,
                    download: Download,
                ) {
                    val id = download.request.id
                    if (id.startsWith(MERGING_DATA_TYPE.VIDEO)) return
                    states.remove(id)
                    coroutineScope.launch { audioFiles.delete(id) }
                    updateQueue()
                    // The twins this copy played for are downloads no more; a copy merged into its
                    // twin (mergeTwins) stays downloaded.
                    val orphans = DownloadTwins.map.value.filterValues { it == id }.keys
                    DownloadFolder.untwin(orphans)
                    orphans.forEach(::write)
                    write(id)
                }

                override fun onIdle(downloadManager: DownloadManager) = notifyFinished()

                override fun onDownloadsPausedChanged(
                    downloadManager: DownloadManager,
                    downloadsPaused: Boolean,
                ) {
                    // The service resumes the manager when it first comes up, so a block set before
                    // the first download of a run would not hold. Posted: this runs inside the resume.
                    if (!downloadsPaused && PlaybackRefusals.blocked.value != null) {
                        mainScope.launch { if (PlaybackRefusals.blocked.value != null) downloadManager.pauseDownloads() }
                    }
                    updateQueue()
                }

                override fun onRequirementsStateChanged(
                    downloadManager: DownloadManager,
                    requirements: Requirements,
                    notMetRequirements: Int,
                ) {
                    updateQueue()
                    saveMissing()
                }
            },
        )
    }

    /**
     * Once a run, when the network the downloads may use is there: covers and lyrics of songs
     * downloaded before they were saved, or covers the image cache has since evicted. Downloaded
     * albums' and playlists' own covers too; their pages drew them online, but the cache may not
     * have kept them.
     */
    private fun saveMissing() {
        if (missingChecked || downloadManager.notMetRequirements != 0) return
        missingChecked = true
        coroutineScope.launch {
            songRepository.keptCollectionCovers().forEach { saveCover(it) }
            val songs = songRepository.getDownloadedSongs().first().orEmpty()
            songs.forEach { saveCover(it.thumbnails) }
            songs.forEach { saveLyrics(it, backfill = true) }
        }
    }

    /**
     * The song's lyrics into the cache the player reads first, so a download has them offline.
     * Only a song with no row at all, hit or miss, and one at a time a lookup gap apart. The
     * [backfill] of a whole library leaves YouTube Music out, the one source on the user's own IP.
     * shortcut: a music video is saved under its own id, so a queue pairing it with its song looks
     * for the song's row and shows none offline; upgrade if downloads learn the pairing.
     */
    private suspend fun saveLyrics(
        song: SongEntity,
        backfill: Boolean = false,
    ) = lyricsLock.withLock {
        if (PlaybackRefusals.blocked.value != null || lyricsCanvasRepository.getSavedLyrics(song.videoId).first() != null) return@withLock
        val artist = song.artistName?.firstOrNull { !it.contains("Various Artists") }.orEmpty()
        val order = LyricsSource.order(dataStoreManager.lyricsProviders.first())
        val noYouTube = backfill && order.any { it.first == LyricsSource.YOUTUBE && it.second }
        val found =
            lyricsCanvasRepository.getLyrics(
                song.videoId, song.title, artist, song.albumName, song.durationSeconds,
                if (noYouTube) order.filterNot { it.first == LyricsSource.YOUTUBE } else order,
            )
        // A miss without YouTube isn't the user's miss: stamped 0, the player asks the whole list on
        // play, and the backfill still finds a row and passes the song over.
        if (noYouTube && found == null) {
            lyricsCanvasRepository.getSavedLyrics(song.videoId).first()?.takeIf { it.error }?.let {
                lyricsCanvasRepository.insertLyrics(it.copy(fetchedAt = 0))
            }
        }
        delay(LOOKUP_GAP_MS)
    }

    /**
     * The cover into the image disk cache under its plain URL, the key every screen reads, so a
     * downloaded song has it offline too. The image cache is a 512 MB LRU in the app's cache dir,
     * so a cover can still be evicted; saveMissing fetches it again on the next run.
     */
    private suspend fun saveCover(url: String?) {
        if (url.isNullOrEmpty()) return
        val loader = context.imageLoader
        // The player falls back to hqdefault when a video has no maxresdefault.
        val fallback = url.replace("maxresdefault", "hqdefault")
        if (setOf(url, fallback).any { key -> loader.diskCache?.openSnapshot(key)?.use { true } == true }) return
        val request = ImageRequest.Builder(context).memoryCachePolicy(CachePolicy.DISABLED)
        if (loader.execute(request.data(url).build()) is ErrorResult && fallback != url) loader.execute(request.data(fallback).build())
    }

    private companion object {
        const val LOOKUP_GAP_MS = 3000L
        const val MAX_FAILED_LINES = 8
        const val REFUSED_DOWNLOADS = "refused_downloads"
    }
}

/** The download resolver found no stream URL for [videoId]: YouTube answered, but with nothing to download. */
private class NoStreamException(
    videoId: String,
) : java.io.IOException("Failed to resolve stream URL for $videoId")

/** Downloads are paused because YouTube pushed back on the IP ([PlaybackRefusals.blocked]), with what it said. */
private class PushedBackException(
    val reason: String,
) : java.io.IOException("YouTube pushed back: $reason")
