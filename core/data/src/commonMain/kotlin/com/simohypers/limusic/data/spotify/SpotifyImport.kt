package com.simohypers.limusic.data.spotify

import com.simohypers.limusic.data.db.datasource.LocalDataSource
import com.simohypers.limusic.data.mapping.toTrack
import com.simohypers.limusic.data.repository.playlistCoverKey
import com.simohypers.limusic.domain.data.entities.ImportMatchEntity
import com.simohypers.limusic.domain.data.entities.LocalPlaylistEntity
import com.simohypers.limusic.domain.data.entities.PairSongLocalPlaylist
import com.simohypers.limusic.domain.data.model.searchResult.songs.Thumbnail
import com.simohypers.limusic.domain.data.player.PlaybackRefusals
import com.simohypers.limusic.domain.manager.DataStoreManager
import com.simohypers.limusic.domain.utils.toSongEntity
import com.simohypers.limusic.kotlinytmusicscraper.YouTube
import com.simohypers.limusic.kotlinytmusicscraper.models.AlbumItem
import com.simohypers.limusic.kotlinytmusicscraper.models.Album
import com.simohypers.limusic.kotlinytmusicscraper.models.Artist
import com.simohypers.limusic.kotlinytmusicscraper.models.ArtistItem
import com.simohypers.limusic.kotlinytmusicscraper.models.SongItem
import com.simohypers.limusic.logger.Logger
// `synchronized` is JVM-only; this is the same re-entrant lock on every platform.
import com.simohypers.limusic.common.withLock as synchronized
import io.ktor.client.plugins.ResponseException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlin.time.Clock

// Spotify import: match a Spotify library to YouTube Music and build the playlists. A port of
// desktop's `src-tauri/src/import.rs`; [SpotifyReader] reads the source, this decides what each
// track is on YouTube Music and does the writing. One import at a time, in three phases:
//
// 1. Matching. One song search per distinct track (a song in five playlists is one search),
//    scored by [score], plus a video search when no song is even a plausible guess. Every answer
//    lands in `import_matches`, so a second import, a retry and "Update from Spotify" only search
//    for what is new.
// 2. Review. The job waits while the user changes any pick. Nothing has been written yet.
// 3. Creating. One playlist per list, on the account or on this phone.
//
// Every request to YouTube goes through [beforeYoutube] first (see ImportPacing.kt).
//
// Thanks to @Tomjerri1, who asked for this on desktop (#375) and wrote its first version.

/** A song as the import keeps it: what a row shows, and what a playlist is made of. */
@Serializable
data class Pick(
    val id: String,
    val title: String,
    val artists: List<PickArtist> = emptyList(),
    val album: String? = null,
    val albumId: String? = null,
    /** Seconds. */
    val duration: Int? = null,
    val thumbnail: String = "",
    val explicit: Boolean = false,
    val videoType: String? = null,
) {
    @Serializable
    data class PickArtist(
        val name: String,
        val id: String? = null,
    )

    val artistLine get() = artists.joinToString(", ") { it.name }

    fun toSongItem() =
        SongItem(
            id = id,
            title = title,
            artists = artists.map { Artist(it.name, it.id) },
            album = album?.let { Album(it, albumId.orEmpty()) },
            duration = duration,
            thumbnail = thumbnail,
            explicit = explicit,
            musicVideoType = videoType,
        )
}

/**
 * The song row for an on-phone playlist. A pick has only its thumbnail URL, which `toTrack` drops, and
 * `Track.toSongEntity` takes the last of the track's thumbnails: given none, it threw "List is empty."
 * and every import onto this phone stopped at its first playlist.
 */
internal fun Pick.toSongEntity() =
    toSongItem()
        .toTrack()
        .copy(thumbnails = thumbnail.ifEmpty { null }?.let { listOf(Thumbnail(height = 0, url = it, width = 0)) })
        .toSongEntity()

/**
 * A file error, whichever library threw it. On Native these are separate classes; on the JVM all three are
 * java.io.IOException. DataStore on iOS throws okio's for a failed write, and its CorruptionException (neither
 * okio's nor kotlinx-io's there) for a damaged file, which `edit` reads first (docs/import-backup.md §6).
 */
internal fun isIoError(e: Throwable): Boolean =
    e is okio.IOException || e is kotlinx.io.IOException || e is androidx.datastore.core.CorruptionException

fun SongItem.toPick() =
    Pick(
        id = id,
        title = title,
        artists = artists.map { Pick.PickArtist(it.name, it.id) },
        album = album?.name,
        albumId = album?.id?.takeIf { it.isNotEmpty() },
        duration = duration?.takeIf { it > 0 },
        thumbnail = thumbnail,
        explicit = explicit,
        videoType = musicVideoType,
    )

enum class Phase { MATCHING, REVIEW, CREATING, DONE, FAILED, CANCELLED }

data class ListPreview(
    val kind: ListKind,
    val name: String,
    val owner: String?,
    val cover: String?,
    val count: Int,
    val skipped: Int,
    val truncated: Boolean,
)

data class ListBrief(
    val kind: ListKind,
    val name: String,
    val count: Int,
    val cover: String?,
    /** Read off a link, so it can be kept up to date with Spotify. */
    val linked: Boolean,
)

data class ListResult(
    val kind: ListKind,
    val name: String,
    /** What the UI opens: an account playlist id, or `local:<n>` for one on this phone. */
    val id: String,
    val local: Boolean,
    val added: Int,
    val missing: Int,
    val removed: Int,
    val cover: String? = null,
)

data class Recent(
    val title: String,
    val artists: String,
    val tier: Tier,
    val thumbnail: String?,
)

/** Everything the UI draws from. */
data class Snapshot(
    val gen: Long,
    val phase: Phase,
    val total: Int,
    val done: Int,
    val matched: Int,
    val check: Int,
    val missing: Int,
    val lists: List<ListBrief>,
    val recent: List<Recent>,
    val step: Pair<Int, Int>,
    /** Waiting out the hourly search budget: the unix second it frees up. */
    val waitingUntil: Long?,
    /** Why it failed: a code the UI words (`cooldown:<until>`, `signed_out`, ...) or a message. */
    val message: String?,
    val results: List<ListResult>,
    /** The playlist an "Update from Spotify" is for. */
    val update: String?,
    /** Started by the background check, not by the user. */
    val auto: Boolean,
) {
    val running get() = phase == Phase.MATCHING || phase == Phase.CREATING
}

data class ReviewRow(
    val key: String,
    val title: String,
    val artists: String,
    val album: String?,
    val durationMs: Long?,
    val tier: Tier,
    val pick: Pick?,
    /** Left empty for matched rows: there can be thousands, and they rarely need a second look. */
    val candidates: List<Pick>,
)

data class SourceInfo(
    val url: String,
    val auto: Boolean,
)

/** What a Spotify link shared to Limusic is on YouTube Music. */
sealed interface Resolved {
    data class Song(
        val song: Pick,
    ) : Resolved

    data class AlbumPage(
        val browseId: String,
    ) : Resolved

    data class ArtistPage(
        val channelId: String,
    ) : Resolved

    /** A playlist or an album is imported, not opened. */
    data object Import : Resolved
}

/** Why a step stopped short. */
private sealed class Halt : Exception() {
    /** Stopped by the user, or replaced by a newer import: nothing to say. */
    data object Cancelled : Halt()

    /** YouTube pushed back, now or within the cooldown. The unix second it ends. */
    data class Cooldown(
        val until: Long,
    ) : Halt()

    data class Failed(
        val why: String,
    ) : Halt()

    fun code() =
        when (this) {
            Cancelled -> "gone"
            is Cooldown -> "cooldown:$until"
            is Failed -> why
        }
}

/** What a playlist imported from a link remembers: the link, and the Spotify tracks it held. */
@Serializable
private data class Source(
    val url: String,
    val keys: List<String>,
    /** Updated by itself in the background. */
    val auto: Boolean = false,
    /** The account it is on (dataSyncId); null for a playlist on this phone. */
    val account: String? = null,
    /** Unix second of the last background check. */
    val checked: Long = 0,
)

class SpotifyImport internal constructor(
    private val youTube: YouTube,
    private val dataStore: DataStoreManager,
    private val local: LocalDataSource,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pacer = Pacer()
    private val json = Json { ignoreUnknownKeys = true }
    private val sourcesLock = Mutex()

    private val _state = MutableStateFlow<Snapshot?>(null)

    /** The import or update in the slot, if any. */
    val state: StateFlow<Snapshot?> = _state.asStateFlow()

    /** The last source read, kept until the next one so a failed import can be started again. */
    private var pending: List<SourceList>? = null
    private var job: ImportJob? = null
    private var lastPicked: List<Int> = emptyList()
    private var gen = 0L

    private fun now() = Clock.System.now().toEpochMilliseconds() / 1000

    // --- the job ---------------------------------------------------------------------------------

    private class Row(
        val key: String,
        val track: SourceTrack,
        var tier: Tier = Tier.PENDING,
        var pick: Pick? = null,
        var candidates: List<Pick> = emptyList(),
    )

    private class Picked(
        val kind: ListKind,
        val name: String,
        val cover: String?,
        val url: String?,
        val keys: List<String>,
    )

    private class ImportJob(
        val gen: Long,
        sources: List<SourceList>,
    ) {
        var phase = Phase.MATCHING
        val rows = ArrayList<Row>()
        val index = HashMap<String, Int>()
        val lists: List<Picked> =
            sources.map { l ->
                val keys = ArrayList<String>()
                val seen = HashSet<String>()
                for (t in l.tracks) {
                    val k = key(t)
                    // Twice in one playlist goes in once: YouTube refuses the second copy anyway.
                    if (!seen.add(k)) continue
                    index.getOrPut(k) {
                        rows += Row(k, t)
                        rows.size - 1
                    }
                    keys += k
                }
                Picked(l.kind, l.name, l.cover, l.url, keys)
            }
        var updateOf: String? = null
        var auto = false
        var step = 0 to 0
        var waitingUntil: Long? = null
        var message: String? = null
        val results = ArrayList<ListResult>()
        val created = HashSet<Int>()
        val recent = ArrayDeque<Recent>()
        var lastEmit = 0L

        val running get() = phase == Phase.MATCHING || phase == Phase.CREATING

        fun resolve(
            i: Int,
            a: Answer,
        ) {
            val row = rows[i]
            recent.addFirst(Recent(row.track.title, row.track.artists.joinToString(", "), a.tier, a.pick?.thumbnail))
            while (recent.size > 5) recent.removeLast()
            row.tier = a.tier
            row.pick = a.pick
            row.candidates = a.candidates
        }

        fun snapshot(): Snapshot {
            val counts = rows.groupingBy { it.tier }.eachCount()
            return Snapshot(
                gen = gen,
                phase = phase,
                total = rows.size,
                done = rows.size - (counts[Tier.PENDING] ?: 0),
                matched = counts[Tier.MATCHED] ?: 0,
                check = counts[Tier.CHECK] ?: 0,
                missing = counts[Tier.MISSING] ?: 0,
                lists = lists.map { ListBrief(it.kind, it.name, it.keys.size, it.cover, it.url != null) },
                recent = recent.toList(),
                step = step,
                waitingUntil = waitingUntil,
                message = message,
                results = results.toList(),
                update = updateOf,
                auto = auto,
            )
        }
    }

    /** Run [f] on the job if it is still generation [g] and still running. */
    private fun <R> withJob(
        g: Long,
        f: (ImportJob) -> R,
    ): R? = synchronized(this) { job?.takeIf { it.gen == g && it.running }?.let(f) }

    private fun alive(g: Long) = withJob(g) {} != null

    private fun emit(
        g: Long,
        force: Boolean,
    ) {
        // Built and published under one lock, so a stale snapshot can't land on top of Stop's.
        synchronized(this) {
            val j = job?.takeIf { it.gen == g } ?: return
            val t = Clock.System.now().toEpochMilliseconds()
            if (!force && t - j.lastEmit < 250) return
            j.lastEmit = t
            _state.value = j.snapshot()
        }
    }

    private fun setWaiting(
        g: Long,
        until: Long?,
    ) {
        val changed =
            withJob(g) {
                val was = it.waitingUntil
                it.waitingUntil = until
                was != until
            }
        if (changed == true) emit(g, true)
    }

    private fun finish(
        g: Long,
        phase: Phase,
        message: String? = null,
    ) {
        val done =
            withJob(g) {
                it.phase = phase
                it.waitingUntil = null
                it.message = message
            }
        if (done != null) emit(g, true)
    }

    /** End the job for a [Halt]. A cancelled one already says so. */
    private fun halt(
        g: Long,
        h: Halt,
    ) {
        if (h !is Halt.Cancelled) finish(g, Phase.FAILED, h.code())
    }

    /** A job's coroutine: anything unexpected (a database error) fails the job instead of leaving it holding the slot. */
    private suspend fun guarded(
        g: Long,
        block: suspend () -> Unit,
    ) {
        try {
            block()
        } catch (e: Exception) {
            halt(g, haltFor(e))
        }
    }

    // --- staying welcome on YouTube --------------------------------------------------------------

    private suspend fun setting(key: String) = dataStore.getString(key).first()

    private suspend fun cooldownSetting() = setting(COOLDOWN_KEY)?.toLongOrNull() ?: 0L

    /** Start the cooldown, or stretch one already running, from [from]. Answers when it ends. */
    private suspend fun startCooldown(from: Long): Long {
        val until = from + COOLDOWN_SECS
        val current = cooldownSetting()
        if (until > current) dataStore.putString(COOLDOWN_KEY, until.toString())
        return maxOf(until, current)
    }

    /**
     * When the cooldown ends, if one is running. A bot check anywhere in the app (the breaker
     * downloads stop on) means the IP is already on thin ice, whatever the import is doing.
     */
    suspend fun cooldown(): Long? {
        val until = if (PlaybackRefusals.blocked.value != null) startCooldown(now()) else cooldownSetting()
        return until.takeIf { it > now() }
    }

    private suspend fun budget(): Pair<Long, Int> {
        val v = setting(BUDGET_KEY)?.split(' ') ?: return 0L to 0
        return (v.getOrNull(0)?.toLongOrNull() ?: 0L) to (v.getOrNull(1)?.toIntOrNull() ?: 0)
    }

    /** YouTube telling us to slow down: a 429, or the 403 it answers a throttled search with. */
    private fun pushedBack(e: Throwable) = (e as? ResponseException)?.response?.status?.value.let { it == 429 || it == 403 }

    private suspend fun haltFor(e: Throwable): Halt {
        if (e is CancellationException) throw e
        if (e is Halt) return e
        if (pushedBack(e)) {
            Logger.w(TAG, "YouTube pushed back, cooling down")
            return Halt.Cooldown(startCooldown(now()))
        }
        if ((e as? ResponseException)?.response?.status?.value == 401) return Halt.Failed("signed_out")
        // Not one of ours: the screen shows its bare message, so keep where it came from.
        Logger.w(TAG, "import stopped: ${e.stackTraceToString()}")
        return Halt.Failed(e.message ?: e.toString())
    }

    /**
     * Wait until the next request to YouTube is welcome, or throw why there won't be one. Every
     * import request goes through here. [g] ties the wait to a job, so a stopped import stops waiting.
     */
    private suspend fun beforeYoutube(
        g: Long?,
        write: Boolean,
    ) {
        suspend fun check() {
            cooldown()?.let { throw Halt.Cooldown(it) }
            if (g != null && !alive(g)) throw Halt.Cancelled
        }
        check()
        if (!write) {
            while (true) {
                val at = overBudget(budget(), now()) ?: break
                g?.let { setWaiting(it, at) }
                delay(5_000)
                check()
            }
            g?.let { setWaiting(it, null) }
        }
        val at = pacer.reserve(Clock.System.now().toEpochMilliseconds(), pacer.gap(write))
        delay(at - Clock.System.now().toEpochMilliseconds())
        check()
        if (!write) {
            val (start, count) = spend(budget(), now())
            dataStore.putString(BUDGET_KEY, "$start $count")
        }
    }

    /**
     * Search for one track: songs first, then videos when no song is even a plausible guess
     * (covers, live sets and releases that never got an official upload only exist as videos).
     * Best first, at most six.
     */
    private suspend fun search(
        g: Long?,
        src: SourceTrack,
    ): List<Pair<Double, SongItem>> {
        val q = query(src)
        val out = ArrayList<Pair<Double, SongItem>>()
        beforeYoutube(g, write = false)
        val songs = youTube.search(q, YouTube.SearchFilter.FILTER_SONG).getOrElse { throw haltFor(it) }
        rank(src, songs.items.filterIsInstance<SongItem>(), out)
        if (out.all { it.first < CHECK }) {
            beforeYoutube(g, write = false)
            // A failed fallback is a failed search: read as "missing", it would be cached for a week.
            val videos = youTube.search(q, YouTube.SearchFilter.FILTER_VIDEO).getOrElse { throw haltFor(it) }
            rank(src, videos.items.filterIsInstance<SongItem>(), out)
        }
        return out.sortedByDescending { it.first }.take(6)
    }

    // --- the cache -------------------------------------------------------------------------------

    private suspend fun cached(key: String): Answer? {
        val m = local.getImportMatch(key) ?: return null
        val tier = Tier.entries.firstOrNull { it.name.lowercase() == m.tier } ?: return null
        // A song YouTube Music didn't have a week ago may be there now.
        if (tier == Tier.MISSING && !m.manual && now() - m.updatedAt > MISSING_TTL) return null
        val pick = m.songJson?.let { runCatching { json.decodeFromString<Pick>(it) }.getOrNull() }
        // A row whose song no longer parses is asked again.
        if (tier != Tier.MISSING && pick == null) return null
        val candidates = m.candidatesJson?.let { runCatching { json.decodeFromString<List<Pick>>(it) }.getOrNull() }.orEmpty()
        return Answer(tier, pick, candidates)
    }

    private suspend fun remember(
        key: String,
        a: Answer,
        manual: Boolean,
    ) {
        local.upsertImportMatch(
            ImportMatchEntity(
                key = key,
                videoId = a.pick?.id,
                songJson = a.pick?.let { json.encodeToString(Pick.serializer(), it) },
                tier = a.tier.name.lowercase(),
                candidatesJson =
                    a.candidates.takeIf { a.tier != Tier.MATCHED && it.isNotEmpty() }?.let {
                        json.encodeToString(ListSerializer(Pick.serializer()), it)
                    },
                manual = manual,
                updatedAt = now(),
            ),
        )
    }

    // --- reading ---------------------------------------------------------------------------------

    private fun keep(lists: List<SourceList>): List<ListPreview> {
        synchronized(this) { pending = lists }
        return lists.map { ListPreview(it.kind, it.name, it.owner, it.cover, it.tracks.size, it.skipped, it.truncated) }
    }

    /** Read a playlist or album link. Throws [SpotifyError]. */
    suspend fun readLink(link: String): List<ListPreview> {
        val (kind, id) = SpotifyReader.parseLink(link) ?: throw SpotifyError("not_spotify")
        return keep(listOf(SpotifyReader.readLink(kind, id)))
    }

    /** Read a picked file: the export zip, one of its JSON files, or a CSV. Throws [SpotifyError]. */
    fun readFile(
        bytes: ByteArray,
        name: String,
    ): List<ListPreview> = keep(SpotifyReader.readFile(bytes, name))

    // --- matching --------------------------------------------------------------------------------

    /** Start matching the picked lists (indices into the last preview). Throws [SpotifyError]. */
    suspend fun start(picked: List<Int>) {
        cooldown()?.let { throw SpotifyError(Halt.Cooldown(it).code()) }
        val g =
            synchronized(this) {
                if (job?.running == true) throw SpotifyError("busy")
                val lists = pending ?: throw SpotifyError("nothing_read")
                lastPicked = picked
                gen++
                job = ImportJob(gen, picked.mapNotNull { lists.getOrNull(it) })
                gen
            }
        emit(g, true)
        scope.launch { guarded(g) { runMatching(g) } }
    }

    /** Start the last import again: the songs found so far come from the cache at once. */
    suspend fun retry() {
        // Lists the failed go already made are left out, so they aren't made twice.
        val picked =
            synchronized(this) {
                val made = job?.created.orEmpty()
                lastPicked.filterIndexed { i, _ -> i !in made }
            }
        cancel()
        start(picked)
    }

    private suspend fun runMatching(g: Long) {
        val todo = withJob(g) { j -> j.rows.withIndex().filter { it.value.tier == Tier.PENDING }.map { it.index to it.value } }.orEmpty()
        // Everything already known first, so a re-import fills in at once.
        val network = ArrayList<Pair<Int, Row>>()
        for ((i, row) in todo) {
            val a = cached(row.key)
            if (a != null) withJob(g) { it.resolve(i, a) } else network += i to row
        }
        emit(g, true)

        var failures = 0
        for ((i, row) in network) {
            try {
                val a = classify(search(g, row.track))
                failures = 0
                remember(row.key, a, manual = false)
                withJob(g) { it.resolve(i, a) }
            } catch (h: Halt) {
                // Signed out fails every search after it. An update stops too: it would save the
                // Spotify list as applied and never add that track.
                if (h !is Halt.Failed || h.why == "signed_out" || withJob(g) { it.updateOf } != null) return halt(g, h)
                Logger.w(TAG, "search failed: ${h.why}")
                if (++failures >= 3) return finish(g, Phase.FAILED, h.why)
                // Not remembered: a failed search is not an answer.
                withJob(g) { it.resolve(i, Answer(Tier.MISSING, null, emptyList())) }
            }
            emit(g, false)
        }

        val update = withJob(g) { it.updateOf }
        if (update != null) {
            withJob(g) { it.phase = Phase.CREATING }
            emit(g, true)
            runUpdate(g, update)
        } else if (withJob(g) { it.phase = Phase.REVIEW } != null) {
            emit(g, true)
        }
    }

    // --- review ----------------------------------------------------------------------------------

    fun rows(tier: Tier): List<ReviewRow> =
        synchronized(this) {
            job?.rows.orEmpty().filter { it.tier == tier }.map {
                ReviewRow(
                    key = it.key,
                    title = it.track.title,
                    artists = it.track.artists.joinToString(", "),
                    album = it.track.album,
                    durationMs = it.track.durationMs,
                    tier = it.tier,
                    pick = it.pick,
                    candidates = if (tier == Tier.MATCHED) emptyList() else it.candidates,
                )
            }
        }

    /**
     * The user's call on one row: a song (theirs from now on, in every later import too) or null
     * to leave the track out.
     */
    suspend fun pick(
        key: String,
        song: Pick?,
    ) {
        val (g, answer) =
            synchronized(this) {
                val j = job?.takeIf { it.phase == Phase.REVIEW } ?: throw SpotifyError("gone")
                val row = j.rows[j.index[key] ?: throw SpotifyError("gone")]
                row.tier = if (song != null) Tier.MATCHED else Tier.MISSING
                row.pick = song
                j.gen to Answer(row.tier, song, row.candidates)
            }
        if (song != null) remember(key, answer, manual = true)
        synchronized(this) { job?.takeIf { it.gen == g }?.let { _state.value = it.snapshot() } }
    }

    /** The review picker's own search: songs, paced and budgeted like the import's. */
    suspend fun searchSongs(query: String): List<Pick> {
        try {
            beforeYoutube(null, write = false)
        } catch (h: Halt) {
            throw SpotifyError(h.code())
        }
        return youTube
            .search(query, YouTube.SearchFilter.FILTER_SONG)
            .getOrElse { throw SpotifyError(haltFor(it).code()) }
            .items
            .filterIsInstance<SongItem>()
            .map { it.toPick() }
    }

    /**
     * A pasted YouTube or YouTube Music link as a pick: the song search can't find a video-only
     * upload by hand, the link can.
     */
    suspend fun songById(videoId: String): Pick {
        try {
            beforeYoutube(null, write = false)
        } catch (h: Halt) {
            throw SpotifyError(h.code())
        }
        return youTube
            .queue(listOf(videoId))
            .getOrElse { throw SpotifyError(haltFor(it).code()) }
            .firstOrNull()
            ?.toPick() ?: throw SpotifyError("not_found")
    }

    /** Stop a running import (what was written stays written), or put away a finished one. */
    fun cancel() {
        val g =
            synchronized(this) {
                val j = job
                when {
                    // A background update has no Stop button, and putting the previous one away
                    // must not stop the next.
                    j != null && j.running && j.auto -> return
                    j != null && j.running -> {
                        j.phase = Phase.CANCELLED
                        j.waitingUntil = null
                        j.gen
                    }
                    else -> {
                        job = null
                        _state.value = null
                        return
                    }
                }
            }
        emit(g, true)
    }

    // --- creating --------------------------------------------------------------------------------

    private suspend fun loggedIn() = dataStore.loggedIn.first() == DataStoreManager.TRUE

    private suspend fun account() = dataStore.dataSyncId.first().takeIf { it.isNotEmpty() }

    /**
     * Build the playlists. [names] is a new name per list (its index in the job), when the user
     * changed one; [local] puts them on this phone (forced when signed out); [auto] keeps the
     * lists read off a link up to date with Spotify on their own.
     */
    suspend fun create(
        names: Map<Int, String>,
        local: Boolean,
        auto: Boolean,
    ) {
        val onPhone = local || !loggedIn()
        // On this phone nothing goes to YouTube, so only the account needs to wait.
        if (!onPhone) cooldown()?.let { throw SpotifyError(Halt.Cooldown(it).code()) }
        val g =
            synchronized(this) {
                val j = job?.takeIf { it.phase == Phase.REVIEW } ?: throw SpotifyError("gone")
                j.phase = Phase.CREATING
                j.gen
            }
        emit(g, true)
        scope.launch { guarded(g) { runCreate(g, names, onPhone, auto) } }
    }

    private class Plan(
        val kind: ListKind,
        val name: String,
        val cover: String?,
        val url: String?,
        val keys: List<String>,
        val songs: List<Pick>,
        val missing: Int,
        // Its index in the job, and whether its list is complete once this is made (the loop
        // runs backwards, so the first part is made last).
        val list: Int,
        val closes: Boolean,
    )

    /**
     * The songs a list becomes, in order, without a video twice (two Spotify versions of one song
     * can land on the same upload), and how many of its tracks have none.
     */
    private fun songsFor(
        j: ImportJob,
        keys: List<String>,
    ): Pair<List<Pick>, Int> {
        val seen = HashSet<String>()
        val songs = ArrayList<Pick>()
        var missing = 0
        for (k in keys) {
            val row = j.index[k]?.let { j.rows[it] }
            val p = row?.pick
            if (row != null && (row.tier == Tier.MATCHED || row.tier == Tier.CHECK) && p != null) {
                if (seen.add(p.id)) songs += p
            } else {
                missing++
            }
        }
        return songs to missing
    }

    private suspend fun runCreate(
        g: Long,
        names: Map<Int, String>,
        onPhone: Boolean,
        auto: Boolean,
    ) {
        val plan =
            withJob(g) { j ->
                val plan = ArrayList<Plan>()
                j.lists.forEachIndexed { i, l ->
                    val (songs, missing) = songsFor(j, l.keys)
                    val name = names[i]?.trim()?.takeIf { it.isNotEmpty() } ?: l.name
                    val parts = if (onPhone || songs.size <= YTM_PLAYLIST_MAX) listOf(songs) else songs.chunked(YTM_PLAYLIST_MAX)
                    parts.forEachIndexed { n, part ->
                        plan +=
                            Plan(
                                kind = l.kind,
                                name = if (n == 0) name else "$name (${n + 1})",
                                cover = l.cover,
                                // A split list can't be updated as one, so it isn't offered.
                                url = l.url?.takeIf { n == 0 && missing + songs.size <= YTM_PLAYLIST_MAX },
                                keys = l.keys,
                                songs = part,
                                missing = if (n == 0) missing else 0,
                                list = i,
                                closes = n == 0,
                            )
                    }
                }
                j.step = 0 to plan.size
                plan
            } ?: return
        emit(g, true)
        // Read once, up front: what the playlists are made on, whatever the user switches to meanwhile.
        val account = if (onPhone) null else account()

        // Last list first: the library shows the newest playlist on top, so this is what puts
        // them there in Spotify's order. The results go back the right way round.
        for (p in plan.asReversed()) {
            // Stopped: nothing more is made (on this phone no request is there to notice it).
            if (!alive(g)) return
            if (p.songs.isNotEmpty()) {
                try {
                    val (id, added) = makePlaylist(g, p, onPhone)
                    if (p.url != null) {
                        saveSource(id, Source(p.url, p.keys, auto, account, now()))
                    }
                    val result = ListResult(p.kind, p.name, id, onPhone, added, p.missing + p.songs.size - added, 0, p.cover)
                    withJob(g) { it.results.add(0, result) }
                } catch (e: Exception) {
                    return halt(g, haltFor(e))
                }
            }
            withJob(g) {
                if (p.closes) it.created += p.list
                it.step = it.step.first + 1 to it.step.second
            }
            emit(g, true)
        }
        finish(g, Phase.DONE)
    }

    private fun songEntities(songs: List<Pick>) = songs.map { it.toSongEntity() }

    /** Create the playlist and fill it. Answers the id the UI opens and how many went in. */
    private suspend fun makePlaylist(
        g: Long,
        p: Plan,
        onPhone: Boolean,
    ): Pair<String, Int> {
        if (onPhone) {
            // The song rows go through the batch insert's repair, like the backup import's.
            local.insertSongs(songEntities(p.songs))
            if (!alive(g)) throw Halt.Cancelled
            val ids = p.songs.map { it.id }
            val id = local.insertLocalPlaylistWithTracks(LocalPlaylistEntity(title = p.name, thumbnail = p.cover, tracks = ids), ids)
            if (id == -1L) throw Halt.Failed("local_write")
            return localKey(id) to ids.size
        }
        beforeYoutube(g, write = true)
        val id = youTube.createPlaylist(p.name, null).getOrElse { throw haltFor(it) }.playlistId
        val added = addAll(g, id, p.songs.map { it.id })
        // Kept on the phone as well, like an edited cover: the upload below can be refused or skipped.
        // A failed write must not fail the import: a retry would create the playlist again.
        p.cover?.let {
            try {
                dataStore.putString(playlistCoverKey(id), it)
            } catch (e: Exception) {
                if (!isIoError(e)) throw e
                Logger.w(TAG, "cover not kept: ${e.message}")
            }
        }
        // The Spotify cover is three more requests (the upload), so it waits its turn like any
        // write, and is skipped rather than pushed through a cooldown. Best effort.
        if (p.cover != null && runCatching { beforeYoutube(g, write = true) }.isSuccess) {
            SpotifyReader.download(p.cover)?.let { bytes ->
                youTube.setPlaylistCustomThumbnail(id, bytes).onFailure {
                    Logger.w(TAG, "cover not set: ${it.message}")
                    // Pushback still starts the cooldown, so the next playlist waits for it.
                    if (pushedBack(it)) startCooldown(now())
                }
            }
        }
        return id to added.size
    }

    /**
     * Add [ids] to an account playlist, answering `(video, setVideoId)` for the ones that went in.
     * YouTube applies a batch whole or not at all, so a refused one is halved until the track it
     * won't take (taken down, blocked in the region) is alone. Pushback stops it at once.
     */
    private suspend fun addAll(
        g: Long?,
        playlistId: String,
        ids: List<String>,
    ): List<Pair<String, String>> {
        val added = ArrayList<Pair<String, String>>()
        val todo = ArrayDeque(ids.chunked(100))
        while (todo.isNotEmpty()) {
            val piece = todo.removeFirst()
            beforeYoutube(g, write = true)
            youTube
                .addPlaylistItems(playlistId, piece)
                .onSuccess { added += it }
                .onFailure { e ->
                    val status = (e as? ResponseException)?.response?.status?.value
                    when {
                        // A server error isn't a refused track: halving would only spend writes on it.
                        e is CancellationException || pushedBack(e) || status == 401 || (status ?: 0) >= 500 -> throw haltFor(e)
                        piece.size == 1 -> Logger.w(TAG, "YouTube won't take ${piece[0]}: ${e.message}")
                        else -> {
                            todo.addFirst(piece.subList(piece.size / 2, piece.size))
                            todo.addFirst(piece.subList(0, piece.size / 2))
                        }
                    }
                }
        }
        return added
    }

    // --- "Update from Spotify" -------------------------------------------------------------------

    private fun isLocal(playlistId: String) = playlistId.startsWith(LOCAL_PREFIX)

    private fun localRowId(playlistId: String) = playlistId.removePrefix(LOCAL_PREFIX).toLongOrNull()

    /** One spelling per playlist: the account id without "VL", or `local:<n>`. */
    private fun canonical(playlistId: String) = playlistId.removePrefix("VL")

    private suspend fun sources(): Map<String, Source> =
        setting(SOURCES_KEY)?.let { runCatching { json.decodeFromString<Map<String, Source>>(it) }.getOrNull() }.orEmpty()

    private suspend fun editSources(f: (MutableMap<String, Source>) -> Unit) =
        sourcesLock.withLock {
            val all = sources().toMutableMap()
            f(all)
            dataStore.putString(SOURCES_KEY, json.encodeToString(MapSerializer(String.serializer(), Source.serializer()), all))
        }

    private suspend fun source(playlistId: String) = sources()[canonical(playlistId)]

    private suspend fun saveSource(
        playlistId: String,
        src: Source,
    ) = editSources { it[canonical(playlistId)] = src }

    /** Change the record as it is when the lock is held: nothing newer is lost, a forgotten one stays forgotten. */
    private suspend fun editSource(
        playlistId: String,
        f: (Source) -> Source,
    ) = editSources { all -> all[canonical(playlistId)]?.let { all[canonical(playlistId)] = f(it) } }

    /** The playlist was deleted: nothing left to update. */
    suspend fun forgetSource(playlistId: String) {
        if (source(playlistId) != null) editSources { it.remove(canonical(playlistId)) }
    }

    /** The Spotify link a playlist was imported from, and whether it updates by itself. */
    suspend fun sourceInfo(playlistId: String): SourceInfo? = source(playlistId)?.let { SourceInfo(it.url, it.auto) }

    /**
     * Turn updating by itself on or off. Turned on from the playlist's page, the playlist is the
     * signed-in account's (the page only offers it on one you own), so that is the account noted.
     */
    suspend fun setAuto(
        playlistId: String,
        on: Boolean,
    ) {
        if (source(playlistId) == null) throw SpotifyError("gone")
        val account = if (on && !isLocal(playlistId)) account() else null
        editSource(playlistId) { it.copy(auto = on, account = account ?: it.account) }
    }

    /**
     * Read the playlist's link again. Only the embed's first 100 tracks is no basis for an update:
     * everything past them would read as gone from Spotify.
     */
    private suspend fun readSource(src: Source): SourceList {
        val (kind, id) = SpotifyReader.parseLink(src.url) ?: throw SpotifyError("not_spotify")
        val list = SpotifyReader.readLink(kind, id)
        if (list.truncated) throw SpotifyError("spotify_changed")
        return list
    }

    /**
     * Take the import slot for an update of [playlistId] from [list]. By hand it waits only for a
     * running import or one in review; in the background it never takes the slot from anything
     * but a finished update, so it can't replace the results of the user's own import either.
     */
    private fun beginUpdate(
        playlistId: String,
        list: SourceList,
        auto: Boolean,
    ): Long? =
        synchronized(this) {
            val j = job
            val free =
                when {
                    j == null -> true
                    auto -> j.updateOf != null && !j.running
                    else -> !j.running && j.phase != Phase.REVIEW
                }
            if (!free) return null
            gen++
            job =
                ImportJob(gen, listOf(list)).also {
                    it.updateOf = playlistId
                    it.auto = auto
                }
            gen
        }

    /** "Update from Spotify" by hand. Throws [SpotifyError]. */
    suspend fun update(playlistId: String) {
        if (!isLocal(playlistId)) cooldown()?.let { throw SpotifyError(Halt.Cooldown(it).code()) }
        if (synchronized(this) { job?.running == true }) throw SpotifyError("busy")
        val src = source(playlistId) ?: throw SpotifyError("gone")
        val list = readSource(src)
        val g = beginUpdate(playlistId, list, auto = false) ?: throw SpotifyError("busy")
        emit(g, true)
        scope.launch { guarded(g) { runMatching(g) } }
    }

    /**
     * What the playlist holds right now: each track's video and its row handle (the setVideoId a
     * removal or a move needs; on this phone, the video itself).
     */
    private suspend fun currentRows(
        g: Long,
        playlistId: String,
    ): List<Pair<String, String>> {
        localRowId(playlistId)?.let { id ->
            return local.getAllPlaylistPairSongByPosition(id).map { it.songId to it.songId }
        }
        // Reads, so paced like the searches, and the same budget.
        beforeYoutube(g, write = false)
        val page = youTube.playlist(canonical(playlistId)).getOrElse { throw haltFor(it) }
        val out = page.songs.mapTo(ArrayList()) { it.id to it.setVideoId.orEmpty() }
        var token = page.songsContinuation
        while (token != null) {
            beforeYoutube(g, write = false)
            val more = youTube.playlistContinuation(token).getOrElse { throw haltFor(it) }
            more.songs.mapTo(out) { it.id to it.setVideoId.orEmpty() }
            token = more.continuation
        }
        return out
    }

    /**
     * Apply an update: append what is new on Spotify, take out what left it, then put the songs
     * from Spotify in Spotify's order. Anything added here by hand stays where it is.
     */
    private suspend fun runUpdate(
        g: Long,
        playlistId: String,
    ) {
        val old = source(playlistId) ?: return finish(g, Phase.FAILED, "gone")
        val (name, newKeys, songs, missing) =
            withJob(g) { j ->
                val l = j.lists[0]
                val (songs, missing) = songsFor(j, l.keys)
                Quad(l.name, l.keys, songs, missing)
            } ?: return
        // Same songs in the same order: nothing to ask YouTube.
        if (newKeys == old.keys) return finish(g, Phase.DONE)
        try {
            val current = currentRows(g, playlistId)
            val have = current.map { it.first }.toHashSet()
            val oldKeys = old.keys.toHashSet()
            val kept = newKeys.toHashSet()
            // New on Spotify and not here already, in Spotify's order.
            val add =
                withJob(g) { j ->
                    val seen = HashSet<String>()
                    newKeys
                        .filter { it !in oldKeys }
                        .mapNotNull { k -> j.index[k]?.let { j.rows[it] } }
                        .filter { it.tier == Tier.MATCHED || it.tier == Tier.CHECK }
                        .mapNotNull { it.pick }
                        .filter { it.id !in have && seen.add(it.id) }
                }.orEmpty()
            // Gone from Spotify: their videos, unless a track still there maps to the same one.
            val still = songs.map { it.id }.toHashSet()
            val goneVideos =
                old.keys
                    .filter { it !in kept }
                    .mapNotNull { local.getImportMatch(it)?.videoId }
                    .filter { it !in still }
                    .toHashSet()
            val remove = current.filter { it.first in goneVideos }
            val order = songs.map { it.id }
            val added =
                localRowId(playlistId)?.let { applyLocal(it, current, add, remove, order) }
                    ?: applyAccount(g, canonical(playlistId), current, add, remove, order)
            // Not `old`: the user may have flipped `auto` while this ran.
            editSource(playlistId) { it.copy(keys = newKeys) }
            val result = ListResult(ListKind.PLAYLIST, name, playlistId, isLocal(playlistId), added, missing, remove.size)
            withJob(g) { it.results += result }
            finish(g, Phase.DONE)
        } catch (e: Exception) {
            halt(g, haltFor(e))
        }
    }

    private data class Quad(
        val name: String,
        val keys: List<String>,
        val songs: List<Pick>,
        val missing: Int,
    )

    private suspend fun applyLocal(
        id: Long,
        current: List<Pair<String, String>>,
        add: List<Pick>,
        remove: List<Pair<String, String>>,
        order: List<String>,
    ): Int {
        val gone = remove.map { it.first }.toHashSet()
        gone.forEach { local.deletePairSongLocalPlaylist(id, it) }
        local.insertSongs(songEntities(add))
        val rows = current.filter { it.first !in gone } + add.map { it.id to it.id }
        add.forEachIndexed { n, p ->
            local.insertPairSongLocalPlaylist(
                PairSongLocalPlaylist(playlistId = id, songId = p.id, position = rows.size - add.size + n),
            )
        }
        val sorted = spotifyOrder(rows, order).map { it.first }
        sorted.forEachIndexed { i, v -> local.editPositionOfSongInPlaylist(id, v, i) }
        local.updateLocalPlaylistTracks(sorted, id)
        return add.size
    }

    private suspend fun applyAccount(
        g: Long,
        playlistId: String,
        current: List<Pair<String, String>>,
        add: List<Pick>,
        remove: List<Pair<String, String>>,
        order: List<String>,
    ): Int {
        // A row without its handle can't be removed, and one bad entry would sink the whole batch.
        val removable = remove.filter { it.second.isNotEmpty() }
        if (removable.isNotEmpty()) {
            beforeYoutube(g, write = true)
            youTube.removePlaylistItems(playlistId, removable).getOrElse { throw haltFor(it) }
        }
        val added = addAll(g, playlistId, add.map { it.id })
        // The playlist as it stands now, in YouTube's order: new rows went in at the end.
        val goneHandles = removable.map { it.second }.toHashSet()
        val rows = current.filter { it.second !in goneHandles } + added
        // A row with no handle can't be moved, nor have anything moved in front of it.
        if (rows.any { it.second.isEmpty() }) {
            Logger.w(TAG, "a row has no handle, playlist left in its order")
            return added.size
        }
        val known = rows.dropLast(added.size).map { it.second }
        val steps = moves(known, spotifyOrder(rows, order).map { it.second })
        if (steps.isNotEmpty()) {
            beforeYoutube(g, write = true)
            youTube.movePlaylistItems(playlistId, steps).onFailure { e ->
                if (e is CancellationException || pushedBack(e)) throw haltFor(e)
                // The songs are in, only out of order: not worth failing the update over.
                Logger.w(TAG, "playlist not reordered: ${e.message}")
            }
        }
        return added.size
    }

    // --- updating by itself ----------------------------------------------------------------------

    /**
     * One background pass (the periodic worker's): each playlist that follows its Spotify playlist
     * and is due a check is read from Spotify; YouTube hears nothing unless it changed there, and
     * then it is the same update as the button's, paced and budgeted like any other.
     */
    suspend fun autoPass() {
        val due =
            sources()
                .filter { (_, s) -> s.auto && now() - s.checked >= AUTO_EVERY }
                .entries
                .sortedBy { it.value.checked }
                .map { it.key }
        for (id in due) {
            // Spotify reads spaced out, not one after another for a long list of playlists.
            delay(5_000)
            if (cooldown() != null || !slotFree()) return
            // The record as it is now: an update by hand or the switch may have changed it since.
            val src = source(id)?.takeIf { it.auto } ?: continue
            val localId = localRowId(id)
            if (localId != null) {
                if (local.getLocalPlaylist(localId) == null) {
                    forgetSource(id)
                    continue
                }
            } else if (!loggedIn() || account() != src.account) {
                continue
            }
            editSource(id) { it.copy(checked = now()) }
            val list =
                try {
                    readSource(src)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Logger.i(TAG, "background check couldn't read Spotify: ${e.message}")
                    continue
                }
            // Switched off, updated by hand or signed into another account while Spotify answered.
            val nowSrc = source(id)
            if (nowSrc?.auto != true || nowSrc.keys != src.keys || (localId == null && account() != src.account) || listKeys(list) == src.keys) continue
            val g = beginUpdate(id, list, auto = true) ?: return
            emit(g, true)
            try {
                runMatching(g)
            } finally {
                // Put away here: the UI may not be there to do it, and a worker stopped mid-way
                // must not leave a job that looks running and holds the slot for good.
                synchronized(this) {
                    if (job?.gen == g) {
                        job = null
                        _state.value = null
                    }
                }
            }
        }
    }

    /** No import of the user's in the way: nothing held, or only a finished update. */
    private fun slotFree() = synchronized(this) { job.let { it == null || (it.updateOf != null && !it.running) } }

    // --- Spotify links shared to Limusic ---------------------------------------------------------

    private fun albumScore(
        title: String,
        artist: String,
        card: AlbumItem,
    ): Double {
        val t = titleScore(stripDressing(title).first, stripDressing(card.title).first)
        val a = norm(artist)
        val by = a.isNotEmpty() && " ${norm(card.artists.orEmpty().joinToString(" ") { it.name })} ".contains(" $a ")
        return 0.7 * t + if (by) 0.3 else 0.0
    }

    /**
     * What a shared Spotify link is on YouTube Music: the song a track link plays, the album or
     * artist page an album or artist link opens. Paced and budgeted like an import's searches.
     * Throws [SpotifyError].
     */
    suspend fun resolve(link: String): Resolved {
        val (kind, id) = SpotifyReader.parseLink(link) ?: throw SpotifyError("not_spotify")
        try {
            return when (kind) {
                LinkKind.PLAYLIST -> Resolved.Import
                LinkKind.TRACK -> {
                    val track = SpotifyReader.readTrack(id)
                    val k = key(track)
                    val answer = cached(k) ?: classify(search(null, track)).also { remember(k, it, manual = false) }
                    Resolved.Song(answer.pick ?: throw SpotifyError("not_found"))
                }
                LinkKind.ALBUM -> {
                    val (title, artist) = SpotifyReader.readName(kind, id)
                    beforeYoutube(null, write = false)
                    val cards =
                        youTube
                            .search("$title ${artist.orEmpty()}".trim(), YouTube.SearchFilter.FILTER_ALBUM)
                            .getOrElse { throw haltFor(it) }
                            .items
                            .filterIsInstance<AlbumItem>()
                    val best =
                        cards
                            .map { albumScore(title, artist.orEmpty(), it) to it }
                            .filter { it.first >= 0.75 }
                            .maxByOrNull { it.first }
                            ?.second ?: throw SpotifyError("not_found")
                    Resolved.AlbumPage(best.browseId)
                }
                LinkKind.ARTIST -> {
                    val (name, _) = SpotifyReader.readName(kind, id)
                    beforeYoutube(null, write = false)
                    val cards =
                        youTube
                            .search(name, YouTube.SearchFilter.FILTER_ARTIST)
                            .getOrElse { throw haltFor(it) }
                            .items
                            .filterIsInstance<ArtistItem>()
                    val want = norm(name)
                    val card = cards.firstOrNull { norm(it.title) == want } ?: cards.firstOrNull() ?: throw SpotifyError("not_found")
                    Resolved.ArtistPage(card.id)
                }
            }
        } catch (h: Halt) {
            throw SpotifyError(h.code())
        }
    }

    companion object {
        private const val TAG = "SpotifyImport"
        private const val BUDGET_KEY = "import_search_budget"
        private const val COOLDOWN_KEY = "import_cooldown_until"
        private const val SOURCES_KEY = "spotify_sources"
        private const val MISSING_TTL = 7 * 86_400L
        private const val AUTO_EVERY = 6 * HOUR
        const val LOCAL_PREFIX = "local:"

        fun localKey(id: Long) = "$LOCAL_PREFIX$id"
    }
}
