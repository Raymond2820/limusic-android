package com.simohypers.limusic.data.download

import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import com.simohypers.limusic.common.Connectivity
import com.simohypers.limusic.common.DownloadTwins
import com.simohypers.limusic.common.NetworkCost
import com.simohypers.limusic.data.mediaservice.urlDuration
import com.simohypers.limusic.domain.data.entities.DownloadState
import com.simohypers.limusic.domain.data.model.lyrics.LyricsSource
import com.simohypers.limusic.domain.data.entities.SongEntity
import com.simohypers.limusic.domain.data.entities.isTwinOf
import com.simohypers.limusic.domain.data.model.download.DownloadQueue
import com.simohypers.limusic.domain.data.player.PlaybackRefusals
import com.simohypers.limusic.domain.extension.now
import com.simohypers.limusic.domain.manager.DataStoreManager
import com.simohypers.limusic.domain.manager.DataStoreManager.Values.TRUE
import com.simohypers.limusic.domain.mediaservice.handler.DownloadHandler
import com.simohypers.limusic.domain.repository.LyricsCanvasRepository
import com.simohypers.limusic.domain.repository.SongRepository
import com.simohypers.limusic.domain.repository.StreamRepository
import com.simohypers.limusic.ktorext.getEngine
import com.simohypers.limusic.logger.Logger
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.use
import kotlin.concurrent.AtomicInt
import kotlin.math.min
import kotlin.time.TimeSource

/**
 * iOS downloads: the counterpart of Android's DownloadUtils (Media3 DownloadManager) without Media3.
 * Each song's AAC stream is fetched into [DownloadFiles] in 4 MiB Range requests (googlevideo
 * throttles whole-file requests to about twice real time; see Android's ChunkedDataSource), three
 * songs at a time, resuming from the partial file after a pause, a failure or a restart.
 *
 * Stream URLs are looked up as Android does: the saved format while it is fresh and answers, else
 * `getStream(isDownloading = true)`, one lookup at a time and [LOOKUP_GAP_MS] apart, never while
 * YouTube pushes back ([PlaybackRefusals.blocked]) and never for a song it refused this run.
 *
 * The queue outlives the process as a list of ids in DataStore; [resumeLeftovers] restarts it.
 * Song rows carry the state the UI reads, written in batches as on Android.
 *
 * A finished song's cover goes into the image disk cache and its lyrics into the lyrics table, as
 * on Android, so both show offline; AvPlayerAdapter plays the file ([streamRepositoryResolver]).
 *
 * Nothing runs without a working network, nor on an expensive one (cellular, a hotspot) while
 * Wi-Fi only is on: what is in flight stops and keeps its partial file, as on a pause. A song that
 * failed on the network keeps its partial file too and is asked for again once a network is back
 * ([Connectivity.reconnects]), or at the next launch.
 *
 * With the app in the background, composeApp's BackgroundDownloads keeps the process running for
 * as long as iOS allows and, when that time is up, holds the queue ([setSuspended]: what is in
 * flight stops and keeps its partial file, as on a pause); it posts the finish notification from [batchEnded].
 *
 * Twins as on Android ([IosDownloadTwins]): a song whose recording is already downloaded under
 * another release plays that copy instead of downloading again, and at launch [mergeTwins] keeps one
 * copy of a recording downloaded twice. Once a run, when the network allows downloads, [saveMissing]
 * fetches the covers and lyrics that downloaded songs and kept collections lack.
 *
 * All state below is touched on the main thread only; the network and file work runs on IO.
 */
internal class IosDownloadHandler(
    private val dataStoreManager: DataStoreManager,
    private val streamRepository: StreamRepository,
    private val songRepository: SongRepository,
    private val lyricsCanvasRepository: LyricsCanvasRepository,
) : DownloadHandler,
    BackgroundDownloads {
    private val ioScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val mainScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val http =
        HttpClient(getEngine()) {
            expectSuccess = false
            install(HttpTimeout) {
                connectTimeoutMillis = 20_000
                socketTimeoutMillis = 30_000
            }
        }

    private val resolveLock = Mutex()
    private val lyricsLock = Mutex()
    private var lastLookupAt: TimeSource.Monotonic.ValueTimeMark? = null

    // Queued and in flight, in the order asked for.
    private val queued = LinkedHashSet<String>()
    private val running = HashMap<String, Job>()

    // Per song in flight: how far, in thousandths, written from IO and read on main.
    private val progress = HashMap<String, AtomicInt>()
    private val inFlightStates = HashMap<String, Int>()
    private var finished = emptySet<String>()

    private var userPaused = false

    // The app's background time ran out: nothing runs until it is in front again.
    private var suspended = false

    // This batch's failures, for the finish notification.
    private val batchFailures = LinkedHashSet<String>()
    private val _batchEnded = MutableSharedFlow<DownloadBatch>(extraBufferCapacity = 4)
    override val batchEnded: SharedFlow<DownloadBatch> = _batchEnded.asSharedFlow()

    // No working network, or Wi-Fi only on an expensive one: nothing starts, what ran stops.
    private var offline = false
    private var waitingForWifi = false

    // Songs whose download failed on the network, not on YouTube: asked for again once a network is
    // back, and no longer counted as failed. Kept in the saved queue, so a restart tries them too.
    private val failedOnNetwork = LinkedHashSet<String>()

    // Leftovers from an earlier run wait for resumeLeftovers (the app in front) or a new download.
    private var held = true

    // saveMissing ran this run.
    private var missingChecked = false

    private val pending = HashMap<String, Int>()
    private var flushJob: Job? = null
    private var ticker: Job? = null
    private val savedQueue = MutableStateFlow<List<String>?>(null)

    private val _queue = MutableStateFlow(DownloadQueue())
    override val queue: StateFlow<DownloadQueue> = _queue.asStateFlow()

    private val ready: Job =
        ioScope.launch {
            val refused = dataStoreManager.getString(REFUSED_DOWNLOADS).first().orEmpty()
            PlaybackRefusals.rememberDownloadRefusals(refused.split(',').filter { it.isNotEmpty() })
            val done = DownloadFiles.finished()
            val left = dataStoreManager.getString(QUEUE).first().orEmpty().split(',').filter { it.isNotEmpty() && it !in done }
            songRepository.reconcileDownloads(active = left, completed = done.toList())
            IosDownloadTwins.load()
            withContext(Dispatchers.Main) {
                finished = done
                queued += left
                left.forEach { inFlightStates[it] = DownloadState.STATE_PREPARING }
                if (left.isNotEmpty()) Logger.i(TAG, "${left.size} download(s) left from an earlier run")
                updateQueue()
            }
        }

    init {
        ioScope.launch {
            ready.join()
            PlaybackRefusals.refusedDownloads.collect { dataStoreManager.putString(REFUSED_DOWNLOADS, it.joinToString(",")) }
        }
        @OptIn(FlowPreview::class)
        ioScope.launch {
            savedQueue.drop(1).debounce(500).collect { ids -> ids?.let { dataStoreManager.putString(QUEUE, it.joinToString(",")) } }
        }
        mainScope.launch {
            ready.join()
            PlaybackRefusals.blocked.collect { reason ->
                if (reason != null) stopAll() else pump()
                updateQueue()
            }
        }
        mainScope.launch {
            ready.join()
            combine(dataStoreManager.downloadWifiOnly, Connectivity.state, NetworkCost.expensive) { wifiOnly, network, expensive ->
                !network.validated to (network.validated && expensive && wifiOnly == TRUE)
            }.distinctUntilChanged().collect { (noNetwork, needWifi) ->
                if (noNetwork != offline || needWifi != waitingForWifi) {
                    Logger.i(TAG, if (noNetwork) "Offline: downloads wait" else if (needWifi) "Not on Wi-Fi: downloads wait" else "Network fine for downloads")
                }
                offline = noNetwork
                waitingForWifi = needWifi
                if (offline || waitingForWifi) stopAll() else pump()
                updateQueue()
                saveMissing()
            }
        }
        mainScope.launch {
            ready.join()
            Connectivity.reconnects().collect { retryNetworkFailures() }
        }
        mainScope.launch {
            ready.join()
            mergeTwins()
        }
    }

    override suspend fun downloadTracks(songs: List<SongEntity>): List<String> {
        if (songs.isEmpty()) return emptyList()
        songRepository.insertSongs(songs)
        ready.join()
        val saved = songRepository.getDownloadedSongs().first().orEmpty()
        return withContext(Dispatchers.Main) {
            val (refused, asked) =
                songs
                    .distinctBy { it.videoId }
                    .filter { songState(it.videoId) == DownloadState.STATE_NOT_DOWNLOADED }
                    .partition { PlaybackRefusals.reasonFor(it.videoId) != null || it.videoId in PlaybackRefusals.refusedDownloads.value }
            val twins = twinsOf(asked, saved)
            if (twins.isNotEmpty()) {
                Logger.i(TAG, "${twins.size} song(s) already saved as another release")
                twins.keys.forEach(::write)
                ioScope.launch { asked.filter { it.videoId in twins }.forEach { saveExtras(it.videoId) } }
            }
            val wanted = asked.filterNot { it.videoId in twins }
            wanted.forEach {
                queued += it.videoId
                inFlightStates[it.videoId] = DownloadState.STATE_PREPARING
                write(it.videoId)
            }
            if (wanted.isNotEmpty()) {
                Logger.i(TAG, "Queued ${wanted.size} download(s)")
                held = false
                queueChanged()
            }
            refused.map { it.videoId }
        }
    }

    override fun removeDownload(videoId: String) {
        mainScope.launch {
            ready.join()
            // A twin has no file of its own: it just stops playing its copy's.
            if (videoId in DownloadTwins.map.value) untwin(listOf(videoId)) else remove(listOf(videoId))
        }
    }

    override suspend fun releaseDownloads(videoIds: List<String>) {
        val kept = songRepository.keptVideoIds()
        ready.join()
        withContext(Dispatchers.Main) {
            // A copy stays while a twin it plays for is kept.
            val serving = DownloadTwins.map.value.filterKeys { it in kept }.values.toSet()
            val (twins, copies) = videoIds.filterNot { it in kept || it in serving }.partition { it in DownloadTwins.map.value }
            untwin(twins)
            remove(copies)
        }
    }

    /**
     * Makes each of [songs] whose recording is already downloaded under another release ([saved],
     * the songs marked downloaded) a twin of that download; returns them, twin to copy. Only a
     * finished copy counts. shortcut: twins queued together both download; the next launch's
     * [mergeTwins] keeps one.
     */
    private fun twinsOf(
        songs: List<SongEntity>,
        saved: List<SongEntity>,
    ): Map<String, String> {
        if (songs.isEmpty()) return emptyMap()
        val copies = saved.filter { it.videoId in finished }.groupBy { it.title.trim().lowercase() }
        return songs
            .mapNotNull { song -> copies[song.title.trim().lowercase()]?.firstOrNull(song::isTwinOf)?.let { song.videoId to it.videoId } }
            .toMap()
            .also(IosDownloadTwins::twin)
    }

    /**
     * At launch (Android's mergeTwins): drops twins whose copy went while the app was closed, and
     * keeps one copy of each recording downloaded more than once, the oldest. The others become its
     * twins and their files go.
     */
    private suspend fun mergeTwins() {
        val saved = songRepository.getDownloadedSongs().first().orEmpty()
        val stale = DownloadTwins.map.value.filterValues { it !in finished }.keys
        IosDownloadTwins.untwin(stale)
        // Stale ones become not downloaded; the rest are marked downloaded again, whatever reset them.
        (stale + DownloadTwins.map.value.keys).forEach(::write)
        val kept = HashMap<String, MutableList<SongEntity>>()
        val merged = HashMap<String, String>()
        saved
            .filter { it.videoId in finished }
            .sortedBy { it.downloadedAt }
            .forEach { song ->
                val same = kept.getOrPut(song.title.trim().lowercase()) { mutableListOf() }
                val copy = same.firstOrNull(song::isTwinOf)
                if (copy != null) merged[song.videoId] = copy.videoId else same += song
            }
        if (merged.isEmpty()) return
        Logger.i(TAG, "${merged.size} song(s) downloaded twice as another release: keeping one copy")
        // Twins first (with those that played a merged copy moved to its keeper), so the removal keeps them downloaded.
        IosDownloadTwins.twin(merged + DownloadTwins.map.value.filterValues { it in merged }.mapValues { merged.getValue(it.value) })
        remove(merged.keys.toList())
    }

    private fun untwin(ids: Collection<String>) {
        IosDownloadTwins.untwin(ids)
        ids.forEach(::write)
    }

    override fun removeAllDownloads() {
        mainScope.launch {
            ready.join()
            val all = queued + finished + failedOnNetwork
            running.values.toList().forEach { it.cancelAndJoin() }
            withContext(Dispatchers.IO) { DownloadFiles.deleteAll() }
            untwin(DownloadTwins.map.value.keys.toList())
            forget(all)
        }
    }

    override fun setPaused(paused: Boolean) {
        mainScope.launch {
            userPaused = paused
            if (paused) {
                stopAll()
            } else {
                PlaybackRefusals.unblock()
                held = false
                pump()
            }
            updateQueue()
        }
    }

    override fun setSuspended(suspended: Boolean) {
        mainScope.launch {
            if (suspended == this@IosDownloadHandler.suspended) return@launch
            Logger.i(TAG, if (suspended) "Held: downloads wait for the app to come back" else "Let go: downloads go on")
            this@IosDownloadHandler.suspended = suspended
            if (suspended) stopAll() else pump()
            updateQueue()
        }
    }

    override fun resumeLeftovers() {
        mainScope.launch {
            ready.join()
            held = false
            pump()
        }
    }

    private suspend fun remove(ids: List<String>) {
        ready.join()
        val gone = ids.filter { it in queued || it in finished || it in failedOnNetwork }
        if (gone.isEmpty()) return
        gone.mapNotNull { running[it] }.forEach { it.cancelAndJoin() }
        withContext(Dispatchers.IO) { gone.forEach(DownloadFiles::delete) }
        forget(gone)
    }

    private fun forget(ids: Collection<String>) {
        queued -= ids.toSet()
        failedOnNetwork -= ids.toSet()
        finished = finished - ids.toSet()
        ids.forEach {
            inFlightStates.remove(it)
            progress.remove(it)
            write(it)
        }
        // The twins these copies played for are downloads no more; a copy merged into its twin
        // (mergeTwins) was moved to the keeper first, so its twins stay.
        untwin(DownloadTwins.map.value.filterValues { it in ids }.keys)
        queueChanged()
    }

    /** Stops what is in flight; it stays queued and later goes on from its partial file. */
    private fun stopAll() {
        running.values.forEach { it.cancel() }
        running.clear()
        progress.clear()
        queued.forEach {
            if (inFlightStates[it] != DownloadState.STATE_PREPARING) {
                inFlightStates[it] = DownloadState.STATE_PREPARING
                write(it)
            }
        }
    }

    private fun pump() {
        if (held || suspended || userPaused || offline || waitingForWifi || PlaybackRefusals.blocked.value != null) return
        queued
            .asSequence()
            .filter { it !in running }
            .take(MAX_PARALLEL - running.size)
            .toList()
            .forEach(::start)
    }

    private fun start(id: String) {
        val done = AtomicInt(0)
        progress[id] = done
        running[id] =
            ioScope.launch {
                val error =
                    try {
                        fetch(id, done)
                        null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        e
                    }
                withContext(Dispatchers.Main) { finish(id, error) }
            }
    }

    private fun finish(
        id: String,
        error: Throwable?,
    ) {
        running.remove(id)
        progress.remove(id)
        inFlightStates.remove(id)
        if (!queued.remove(id)) return
        if (error == null) {
            finished = finished + id
            _queue.update { it.copy(done = it.done + 1) }
            ioScope.launch { saveExtras(id) }
        } else {
            // Never the message: it can hold a stream URL, and that has the IP in it.
            Logger.w(TAG, "$id failed: ${error::class.simpleName}")
            _queue.update { it.copy(failed = it.failed + 1) }
            batchFailures += id
            if (PlaybackRefusals.reasonFor(id) != null && PlaybackRefusals.blocked.value == null) {
                PlaybackRefusals.rememberDownloadRefusals(listOf(id))
            }
            if (isNetworkFailure(error)) {
                // Its partial file stays for the retry.
                failedOnNetwork += id
            } else {
                ioScope.launch { DownloadFiles.delete(id) }
            }
        }
        write(id)
        queueChanged()
    }

    private fun queueChanged() {
        savedQueue.value = (queued + failedOnNetwork).toList()
        updateQueue()
        pump()
    }

    private fun retryNetworkFailures() {
        if (failedOnNetwork.isEmpty()) return
        val again = failedOnNetwork.filter { it !in finished }
        failedOnNetwork.clear()
        Logger.i(TAG, "Back online: retrying ${again.size} download(s) that failed on the network")
        _queue.update { it.copy(failed = (it.failed - again.size).coerceAtLeast(0)) }
        batchFailures -= again.toSet()
        again.forEach {
            queued += it
            inFlightStates[it] = DownloadState.STATE_PREPARING
            write(it)
        }
        held = false
        queueChanged()
    }

    private fun setInFlightState(
        id: String,
        state: Int,
    ) = mainScope.launch {
        if (id in running && inFlightStates[id] != state) {
            inFlightStates[id] = state
            write(id)
        }
    }

    /** The song's stream into its partial file, chunk by chunk, then into place. */
    private suspend fun fetch(
        id: String,
        done: AtomicInt,
    ) {
        var url = resolve(id, fresh = false)
        var renewed = false
        var total: Long? = null
        var position = DownloadFiles.sizeOf(DownloadFiles.part(id))
        var attempt = 0
        setInFlightState(id, DownloadState.STATE_DOWNLOADING)
        while (total == null || position < total) {
            val last = position + CHUNK - 1
            val end = total?.let { min(last, it - 1) } ?: last
            val start = position
            val status =
                try {
                    http.prepareGet(url) { header(HttpHeaders.Range, "bytes=$position-$end") }.execute { response ->
                        val code = response.status
                        when {
                            code == HttpStatusCode.PartialContent -> {
                                total = totalFromContentRange(response.headers[HttpHeaders.ContentRange]) ?: total
                            }
                            code == HttpStatusCode.OK -> {
                                // The range was ignored: this is the whole file, so start it over.
                                DownloadFiles.delete(id)
                                position = 0
                                total = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                            }
                            else -> return@execute code
                        }
                        val channel = response.bodyAsChannel()
                        val buffer = ByteArray(64 * 1024)
                        DownloadFiles.appendTo(id).use { sink ->
                            while (true) {
                                val read = channel.readAvailable(buffer)
                                if (read < 0) break
                                sink.write(buffer, 0, read)
                                position += read
                                total?.let { done.value = (position * 1000 / it).toInt() }
                            }
                        }
                        // No total given: a chunk short of what was asked for is the file's end.
                        if (total == null && (code == HttpStatusCode.OK || position - start < CHUNK)) total = position
                        // An empty answer is a failure like a dropped connection, or this would loop.
                        if (position == start && position < (total ?: Long.MAX_VALUE)) throw EmptyResponseException(position)
                        code
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A dropped connection: what arrived is kept, and the next try goes on from there.
                    if (++attempt > MAX_RETRIES) throw e
                    Logger.i(TAG, "$id: network error at $position, retry $attempt")
                    delay(RETRY_DELAY_MS * attempt)
                    position = DownloadFiles.sizeOf(DownloadFiles.part(id))
                    continue
                }
                when (status) {
                    HttpStatusCode.PartialContent, HttpStatusCode.OK -> attempt = 0
                    HttpStatusCode.Forbidden, HttpStatusCode.Gone -> {
                        // The URL expired or was refused: one fresh lookup, then give up.
                        if (renewed) throw DownloadException("HTTP ${status.value}")
                        renewed = true
                        streamRepository.invalidateFormat(id)
                        url = resolve(id, fresh = true)
                    }
                    HttpStatusCode.TooManyRequests -> {
                        PlaybackRefusals.block(PlaybackRefusals.RATE_LIMITED)
                        throw DownloadException("HTTP 429")
                    }
                    HttpStatusCode.RequestedRangeNotSatisfiable -> {
                        // The partial file is no use (a different file, or already whole): start over once.
                        if (position == 0L || renewed) throw DownloadException("HTTP 416")
                        renewed = true
                        DownloadFiles.delete(id)
                        position = 0
                        total = null
                    }
                    else -> throw DownloadException("HTTP ${status.value}")
                }
        }
        DownloadFiles.finish(id, urlDuration(url))
        Logger.i(TAG, "$id downloaded, ${position / 1024} KB")
    }

    /** A stream URL for [id], or an exception saying why there is none. */
    private suspend fun resolve(
        id: String,
        fresh: Boolean,
    ): String {
        PlaybackRefusals.blocked.value?.let { throw DownloadException("YouTube pushed back: $it") }
        PlaybackRefusals.reasonFor(id)?.let { throw DownloadException("YouTube refused $id") }
        val url =
            resolveLock.withLock {
                if (!fresh) {
                    val format = streamRepository.getNewFormat(id).firstOrNull()
                    val saved = format?.audioUrl
                    if (saved != null && format.expiredTime > now() && streamRepository.is403Url(saved).firstOrNull() == false) {
                        return@withLock saved
                    }
                }
                // A library is a thousand lookups from the listener's IP: at most one per gap.
                lastLookupAt?.let { delay(LOOKUP_GAP_MS - it.elapsedNow().inWholeMilliseconds) }
                if (PlaybackRefusals.blocked.value != null) return@withLock null
                lastLookupAt = TimeSource.Monotonic.markNow()
                streamRepository.getStream(dataStoreManager, id, isDownloading = true, isVideo = false).lastOrNull()
            }
        // A live or cut-off song resolves to a playlist, not a file: nothing to download.
        if (url == null || url.contains(".m3u8") || url.contains("/manifest/")) throw DownloadException("No stream for $id")
        return withoutRangeParam(url)
    }

    /** The finished song's cover and lyrics, so it shows them offline too. */
    private suspend fun saveExtras(id: String) {
        val song = songRepository.getSongById(id).firstOrNull() ?: return
        saveCover(song.thumbnails)
        saveLyrics(song)
    }

    /**
     * The cover into Coil's disk cache under its plain URL, the key every screen reads (Android's
     * saveCover). Coil's iOS disk cache lives in Caches, which iOS may purge when storage runs low.
     */
    private suspend fun saveCover(url: String?) {
        if (url.isNullOrEmpty()) return
        val loader = SingletonImageLoader.get(PlatformContext.INSTANCE)
        // The player falls back to hqdefault when a video has no maxresdefault.
        val fallback = url.replace("maxresdefault", "hqdefault")
        if (setOf(url, fallback).any { key -> loader.diskCache?.openSnapshot(key)?.use { true } == true }) return
        val request = ImageRequest.Builder(PlatformContext.INSTANCE).memoryCachePolicy(CachePolicy.DISABLED)
        if (loader.execute(request.data(url).build()) is ErrorResult && fallback != url) loader.execute(request.data(fallback).build())
    }

    /**
     * Once a run, when the network the downloads may use is there (Android's saveMissing): covers and
     * lyrics of songs downloaded before they were saved, or covers iOS has since purged from Caches.
     * Downloaded albums' and playlists' own covers too.
     */
    private fun saveMissing() {
        if (missingChecked || offline || waitingForWifi || PlaybackRefusals.blocked.value != null) return
        missingChecked = true
        ioScope.launch {
            songRepository.keptCollectionCovers().forEach { runCatching { saveCover(it) }.onFailure { e -> if (e is CancellationException) throw e } }
            val songs = songRepository.getDownloadedSongs().first().orEmpty()
            Logger.i(TAG, "Checking covers and lyrics of ${songs.size} downloaded song(s)")
            songs.forEach { runCatching { saveCover(it.thumbnails) }.onFailure { e -> if (e is CancellationException) throw e } }
            songs.forEach { saveLyrics(it, backfill = true) }
        }
    }

    /**
     * The song's lyrics into the table the player reads first (Android's saveLyrics): only for a song
     * with no row yet, hit or miss, one at a time and [LOOKUP_GAP_MS] apart. The [backfill] of a whole
     * library leaves YouTube Music out, the one source on the user's own IP.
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
            runCatching {
                lyricsCanvasRepository.getLyrics(
                    song.videoId, song.title, artist, song.albumName, song.durationSeconds,
                    if (noYouTube) order.filterNot { it.first == LyricsSource.YOUTUBE } else order,
                )
            }.onFailure { if (it is CancellationException) throw it }
                .getOrNull()
        // A miss without YouTube isn't the user's miss: stamped 0, the player asks the whole list on
        // play, and the backfill still finds a row and passes the song over.
        if (noYouTube && found == null) {
            lyricsCanvasRepository.getSavedLyrics(song.videoId).first()?.takeIf { it.error }?.let {
                lyricsCanvasRepository.insertLyrics(it.copy(fetchedAt = 0))
            }
        }
        delay(LOOKUP_GAP_MS)
    }

    private fun songState(id: String): Int =
        when (id) {
            in DownloadTwins.map.value -> DownloadState.STATE_DOWNLOADED
            in finished -> DownloadState.STATE_DOWNLOADED
            in queued -> inFlightStates[id] ?: DownloadState.STATE_PREPARING
            else -> DownloadState.STATE_NOT_DOWNLOADED
        }

    /** Song states in batches: a 500-song playlist changes state about 1500 times. */
    private fun write(id: String) {
        pending[id] = songState(id)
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

    private fun updateQueue() {
        val remaining = queued.size
        val partial = progress.values.sumOf { it.value / 1000.0 }
        val blocked = PlaybackRefusals.blocked.value
        val ended = queue.value.takeIf { remaining == 0 && it.done + it.failed > 0 }
        _queue.update {
            val total = it.done + it.failed + remaining
            if (remaining == 0) {
                // The batch is over: the next one counts from zero, as Android's does after its notification.
                DownloadQueue(blocked = blocked, paused = userPaused, waitingForWifi = waitingForWifi, offline = offline)
            } else {
                it.copy(
                    remaining = remaining,
                    progress = ((it.done + it.failed + partial) / total).toFloat().coerceIn(0f, 1f),
                    paused = userPaused || blocked != null,
                    waitingForWifi = waitingForWifi,
                    offline = offline,
                    blocked = blocked,
                )
            }
        }
        if (ended != null) {
            val failedIds = batchFailures.toList()
            batchFailures.clear()
            ioScope.launch {
                val titles = failedIds.mapNotNull { songRepository.getSongById(it).firstOrNull()?.title }
                _batchEnded.emit(DownloadBatch(ended.done, ended.failed, titles))
            }
        }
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

    private companion object {
        const val TAG = "Download"
        const val CHUNK = 4L * 1024 * 1024
        const val MAX_PARALLEL = 3
        const val MAX_RETRIES = 3
        const val RETRY_DELAY_MS = 2_000L
        const val LOOKUP_GAP_MS = 3_000L
        const val REFUSED_DOWNLOADS = "refused_downloads"
        const val QUEUE = "ios_download_queue"
    }
}

/**
 * A failure the network caused, so worth trying again once one is back: no working network when
 * it failed, or a connection error, timeout or cut-off answer on the way (Ktor's and Darwin's are
 * kotlinx.io IOExceptions; a full disk is okio's and is not one).
 */
private fun isNetworkFailure(error: Throwable): Boolean =
    !Connectivity.state.value.validated ||
        generateSequence(error) { it.cause }.take(8).any { it is kotlinx.io.IOException || it is EmptyResponseException }

private class EmptyResponseException(
    position: Long,
) : Exception("Empty response at $position")

private class DownloadException(
    message: String,
) : Exception(message)

private val RANGE_PARAM = Regex("([?&])range=\\d+-\\d*(&?)")

/** The URL without its `range=a-b` query parameter, so the Range header is the only one (as Android's ChunkedDataSource). */
internal fun withoutRangeParam(url: String): String = RANGE_PARAM.replace(url) { m -> if (m.groupValues[2].isNotEmpty()) m.groupValues[1] else "" }

/** The total in `bytes 0-4194303/7654321`, or null when absent or `*`. */
internal fun totalFromContentRange(value: String?): Long? = value?.substringAfterLast('/', "")?.toLongOrNull()
