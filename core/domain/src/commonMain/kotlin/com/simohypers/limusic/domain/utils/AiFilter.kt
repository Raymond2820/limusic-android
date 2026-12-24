package com.simohypers.limusic.domain.utils

import com.simohypers.limusic.domain.data.entities.SongEntity
import com.simohypers.limusic.domain.data.model.browse.album.Track
import com.simohypers.limusic.domain.data.model.home.Content
import com.simohypers.limusic.domain.data.model.searchResult.songs.Artist
import com.simohypers.limusic.domain.manager.DataStoreManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json

/*
 * Hide AI-generated music, desktop's rule (its D128): off by default. Two community lists, rebuilt
 * daily by the Limusic lyrics server from AiSList (channel ids) and SoundProof (names), say which
 * artists are AI. What Limusic picks (radio, autoplay, Home, new releases, genres, related) loses
 * them at the fetch, beside blocked artists; search and other people's playlists fold them behind
 * a line; the listener's own library only badges them. "Not AI" beats every list for that artist,
 * "Mark as AI" adds one the lists missed.
 *
 * Keys are FNV-1a 64 of a channel id as written, or of a name through [normName]. The server
 * computes the same keys; desktop's test vectors are asserted on both sides.
 */

/** What the filter makes of a row. Ordered: a song takes its strongest artist. */
enum class Ai {
    Clean,

    /** A name match too short to trust on its own ("Aven"): shown, with the AI badge. */
    Mark,

    /** Hidden where Limusic or YouTube picked it, badged where the listener saved it. */
    Hide,
}

/** One decoded list file: keys to hide and keys to mark, each sorted. */
class AiFile(
    val builtAt: Long,
    val hide: LongArray,
    val mark: LongArray,
) {
    val size get() = hide.size + mark.size

    companion object {
        val EMPTY = AiFile(0, LongArray(0), LongArray(0))
        const val CHANNELS = 1
        const val NAMES = 2

        /**
         * `LMAI`, format 1, the expected [kind], two reserved bytes, the build time, the two counts,
         * then both runs of 8-byte keys, all little-endian. Null for anything else, so a damaged or
         * future file is ignored rather than half read.
         */
        fun decode(
            kind: Int,
            b: ByteArray,
        ): AiFile? {
            if (b.size < 24 || b.decodeToString(0, 4) != "LMAI" || b[4].toInt() != 1 || b[5].toInt() != kind) return null
            val nHide = le(b, 16, 4)
            val nMark = le(b, 20, 4)
            if (b.size.toLong() != 24 + 8 * (nHide + nMark)) return null
            fun run(
                from: Int,
                n: Int,
            ) = LongArray(n) { le(b, from + 8 * it, 8) }.apply { sort() }
            return AiFile(le(b, 8, 8), run(24, nHide.toInt()), run(24 + 8 * nHide.toInt(), nMark.toInt()))
        }

        private fun le(
            b: ByteArray,
            at: Int,
            n: Int,
        ): Long = (0 until n).fold(0L) { acc, i -> acc or ((b[at + i].toLong() and 0xff) shl (8 * i)) }
    }
}

/** FNV-1a, 64 bits, over the UTF-8 bytes. */
fun aiKey(s: String): Long = aiKey(s.encodeToByteArray())

fun aiKey(bytes: ByteArray): Long = bytes.fold(0xcbf29ce484222325uL.toLong()) { h, c -> (h xor (c.toLong() and 0xff)) * 0x100000001b3L }

/** The server's ETag for a list file, `"%016x"` of [aiKey] over the body: the copy on disk is its own validator. */
fun aiEtag(body: ByteArray): String = "\"" + aiKey(body).toULong().toString(16).padStart(16, '0') + "\""

/**
 * Lowercase, runs of whitespace as one space, trimmed. The server normalizes the same way. No regex:
 * Android's engine rejects the flag that makes the JVM's `\s` Unicode, and the host tests run on the JVM.
 */
fun normName(s: String): String =
    buildString {
        for (c in s.trim()) {
            if (!c.isWhitespace()) append(c) else if (last() != ' ') append(' ')
        }
    }.lowercase()

/** Corrections as stored: the channel id when the row linked one, and the name either way. */
class AiList(
    private val channels: AiFile = AiFile.EMPTY,
    private val names: AiFile = AiFile.EMPTY,
    marked: List<BlockedArtist> = emptyList(),
    allowed: List<BlockedArtist> = emptyList(),
    /** The switch: on with no list downloaded yet still offers Mark as AI. */
    val on: Boolean = true,
) {
    private class Side(
        entries: List<BlockedArtist>,
    ) {
        val ids = HashSet<String>()
        val names = HashSet<String>()

        /** Names of id-kept entries, for rows that link no channel (a song saved on this phone). */
        val unlinked = HashSet<String>()

        init {
            for (e in entries) {
                val name = normName(e.name)
                val id = e.id?.takeIf(String::isNotEmpty)
                when {
                    id != null -> {
                        ids += id
                        if (name.isNotEmpty()) unlinked += name
                    }
                    name.isNotEmpty() -> names += name
                }
            }
        }

        fun has(
            id: String?,
            name: String,
        ) = (id != null && id in ids) || name in names || (id == null && name in unlinked)
    }

    private val marked = Side(marked)
    private val allowed = Side(allowed)

    fun isEmpty() = channels.size == 0 && names.size == 0 && marked.ids.isEmpty() && marked.names.isEmpty() && marked.unlinked.isEmpty()

    /** One artist, by its channel id when the row links one and by name either way. */
    fun artist(
        id: String?,
        name: String?,
    ): Ai {
        val channel = id?.takeIf(String::isNotEmpty)
        val n = normName(name.orEmpty())
        if (allowed.has(channel, n)) return Ai.Clean
        if (marked.has(channel, n) || (channel != null && channels.hide.has(aiKey(channel)))) return Ai.Hide
        if (n.isEmpty()) return Ai.Clean
        val k = aiKey(n)
        return when {
            names.hide.has(k) -> Ai.Hide
            names.mark.has(k) -> Ai.Mark
            else -> Ai.Clean
        }
    }

    /** The listener marked this artist themselves (no list to report a mistake to). */
    fun marks(
        id: String?,
        name: String?,
    ) = marked.has(id?.takeIf(String::isNotEmpty), normName(name.orEmpty()))

    /** The strongest verdict over the credited artists. */
    fun song(artists: List<Artist>?): Ai = if (isEmpty()) Ai.Clean else artists.orEmpty().maxOfOrNull { artist(it.id, it.name) } ?: Ai.Clean

    fun song(track: Track) = song(track.artists)

    /** A saved song: its names, with the channel ids stored beside them (empty where none). */
    fun song(song: SongEntity): Ai =
        if (isEmpty()) {
            Ai.Clean
        } else {
            song.artistName.orEmpty().withIndex().maxOfOrNull { (i, name) -> artist(song.artistId?.getOrNull(i), name) } ?: Ai.Clean
        }

    /** An artist card by its own id and title, any other card by its credited artists, as [BlockList.blocks]. */
    fun card(card: Content): Ai =
        when {
            isEmpty() -> Ai.Clean
            card.isArtistCard() -> artist(card.browseId, card.title)
            else -> song(card.artists)
        }

    /** Entries in the two downloaded lists, and the newer build time (seconds), for Settings. */
    val entries get() = channels.size + names.size
    val builtAt get() = maxOf(channels.builtAt, names.builtAt)

    companion object {
        val EMPTY = AiList(on = false)
    }
}

// LongArray.binarySearch is JVM-only (java.util.Arrays), so a plain one for iOS too. The array is sorted.
private fun LongArray.has(k: Long): Boolean {
    var lo = 0
    var hi = size - 1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        val v = this[mid]
        when {
            v < k -> lo = mid + 1
            v > k -> hi = mid - 1
            else -> return true
        }
    }
    return false
}

internal fun Content.isArtistCard() = videoId.isNullOrEmpty() && playlistId == null && browseId?.startsWith("UC") == true

/**
 * The predicate for the current settings, empty while off. Null until the first build after launch;
 * [AiFilter.current] waits for it so a fetch at startup doesn't slip AI rows through.
 */
object AiFilter {
    val list = MutableStateFlow<AiList?>(null)

    val now: AiList get() = list.value ?: AiList.EMPTY

    /** shortcut: gives up after 3 s and filters nothing, so a builder that never ran can't stall a fetch. */
    suspend fun current(): AiList = withTimeoutOrNull(3_000) { list.filterNotNull().first() } ?: AiList.EMPTY
}

const val AI_FILTER_KEY = "ai_filter"
const val AI_MARKED_KEY = "ai_marked"
const val AI_ALLOWED_KEY = "ai_allowed"
const val AI_CHECKED_KEY = "ai_checked_at"

private val aiJson = Json { ignoreUnknownKeys = true }
private val aiWrite = Mutex()

private fun decodeEntries(raw: String?): List<BlockedArtist> =
    raw?.let { runCatching { aiJson.decodeFromString<List<BlockedArtist>>(it) }.getOrNull() }.orEmpty()

fun DataStoreManager.aiFilterOn(): Flow<Boolean> = getString(AI_FILTER_KEY).map { it == DataStoreManager.TRUE }

suspend fun DataStoreManager.setAiFilter(on: Boolean) = putString(AI_FILTER_KEY, if (on) DataStoreManager.TRUE else DataStoreManager.FALSE)

/** Artists the listener marked as AI. */
fun DataStoreManager.aiMarked(): Flow<List<BlockedArtist>> = getString(AI_MARKED_KEY).map(::decodeEntries)

/** Artists the listener said are not AI, whatever the lists say. */
fun DataStoreManager.aiAllowed(): Flow<List<BlockedArtist>> = getString(AI_ALLOWED_KEY).map(::decodeEntries)

private fun same(
    a: BlockedArtist,
    b: BlockedArtist,
) = if (a.id != null && b.id != null) a.id == b.id else normName(a.name) == normName(b.name)

/** Put [entry] on one list and take it off the other: an artist is either marked or allowed. */
private suspend fun DataStoreManager.put(
    on: String,
    off: String,
    entry: BlockedArtist,
) = aiWrite.withLock {
    val clean = BlockedArtist(entry.id?.takeIf(String::isNotEmpty), entry.name.trim())
    putString(off, aiJson.encodeToString(decodeEntries(getString(off).first()).filterNot { same(it, clean) }))
    val list = decodeEntries(getString(on).first())
    if (list.none { same(it, clean) }) putString(on, aiJson.encodeToString(list + clean))
}

suspend fun DataStoreManager.markAi(entry: BlockedArtist) = put(AI_MARKED_KEY, AI_ALLOWED_KEY, entry)

suspend fun DataStoreManager.allowAi(entry: BlockedArtist) = put(AI_ALLOWED_KEY, AI_MARKED_KEY, entry)

/** Take an artist off both lists, by [BlockedArtist.key]: back to whatever the lists say. */
suspend fun DataStoreManager.forgetAi(key: String) =
    aiWrite.withLock {
        for (k in listOf(AI_MARKED_KEY, AI_ALLOWED_KEY)) {
            putString(k, aiJson.encodeToString(decodeEntries(getString(k).first()).filterNot { it.key == key }))
        }
    }
