package com.simohypers.limusic.domain.utils

import com.simohypers.limusic.domain.data.model.browse.album.Track
import com.simohypers.limusic.domain.data.model.home.Content
import com.simohypers.limusic.domain.data.model.home.HomeItem
import com.simohypers.limusic.domain.data.model.searchResult.songs.Artist
import com.simohypers.limusic.domain.manager.DataStoreManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/*
 * Blocked artists, desktop's rule: a blocked artist never appears in anything Limusic picks for
 * you (radio, autoplay, Home, new releases, genres, an artist's related shelf). Anything you
 * picked yourself still plays: search, playlists and albums you open, an artist's own songs,
 * history. A playlist page that says 50 songs and queues 47 is a bug report, and a name collision
 * in search would make a track vanish with no explanation.
 *
 * Stored the way desktop stores it, one JSON array of {id?, name}, so a later device link sync can
 * send it as is.
 */

@Serializable
data class BlockedArtist(
    /** The channel id (`UC…`) when the row that was blocked linked one. */
    val id: String? = null,
    val name: String,
) {
    /** What unblocks this one: the channel id when there is one, else the name. */
    val key: String get() = id ?: name
}

/** Trimmed and lowercased. Nothing cleverer: a fuzzy match is a false positive on a real artist. */
private fun norm(s: String) = s.trim().lowercase()

/**
 * Channel ids and names, both: the id survives a rename, the name survives a re-upload under a
 * fresh channel, which is what the slop channels this exists for keep doing.
 */
class BlockList(
    entries: List<BlockedArtist>,
    /** At a fetch, what the AI filter hides goes with the blocks ([pickFilter]); a queue purge leaves it out. */
    private val ai: AiList = AiList.EMPTY,
) {
    private val ids = entries.mapNotNullTo(HashSet()) { it.id?.takeIf(String::isNotEmpty) }
    private val names = entries.mapNotNullTo(HashSet()) { norm(it.name).takeIf(String::isNotEmpty) }

    fun isEmpty() = ids.isEmpty() && names.isEmpty() && ai.isEmpty()

    fun blocksArtist(
        id: String?,
        name: String?,
    ) = (id != null && id in ids) || (name != null && norm(name) in names) || ai.artist(id, name) == Ai.Hide

    /**
     * Any credited artist. shortcut: an unlinked collab byline ("Foo & Bar" as one entry) only
     * matches whole, so blocking "Bar" alone misses it; splitting would over-match real names.
     * Upgrade only if that leak is reported.
     */
    fun blocks(artists: List<Artist>?) = artists.orEmpty().any { blocksArtist(it.id, it.name) }

    fun blocks(track: Track) = blocks(track.artists)

    /**
     * An artist card by its own channel id and title, any other card by its credited artists. The
     * description is never read: on album and playlist cards it is a composed line.
     */
    fun blocks(card: Content): Boolean {
        return (card.isArtistCard() && blocksArtist(card.browseId, card.title)) || blocks(card.artists)
    }
}

/**
 * Drop blocked songs, always keeping [keep]: a radio still opens on the song it was started from
 * (or its audio twin, when radio plays audio only).
 */
fun List<Track>.withoutBlocked(
    blocks: BlockList,
    vararg keep: String?,
): List<Track> = if (blocks.isEmpty()) this else filter { it.videoId in keep || !blocks.blocks(it) }

/** Drop blocked cards, and a shelf the filter emptied, so it doesn't show as a bare heading. */
fun List<HomeItem>.withoutBlockedCards(blocks: BlockList): List<HomeItem> =
    if (blocks.isEmpty()) {
        this
    } else {
        mapNotNull { shelf ->
            val kept = shelf.contents.filter { it == null || !blocks.blocks(it) }
            when {
                kept.size == shelf.contents.size -> shelf
                kept.none { it != null } -> null
                else -> shelf.copy(contents = kept)
            }
        }
    }

/**
 * [entry] added, or this list when the artist is already blocked. An entry with a channel id
 * replaces a name-only one of the same name: keeping both would leave two rows for one artist.
 */
fun List<BlockedArtist>.plusBlocked(entry: BlockedArtist): List<BlockedArtist> {
    val name = norm(entry.name)
    val id = entry.id?.takeIf(String::isNotEmpty)
    val clean = BlockedArtist(id, entry.name.trim())
    if (id != null) {
        if (any { it.id == id }) return this
        return filter { it.id != null || norm(it.name) != name } + clean
    }
    // Names match whatever the row's id, so a name already here is already blocked.
    return if (any { norm(it.name) == name }) this else this + clean
}

/** Without the entry [key] names; a name-only entry matches however the name is cased. */
fun List<BlockedArtist>.minusBlocked(key: String): List<BlockedArtist> = filter { it.key != key && !(it.id == null && norm(it.name) == norm(key)) }

const val BLOCKED_ARTISTS_KEY = "blocked_artists"

private val blockedJson = Json { ignoreUnknownKeys = true }
private val blockedWrite = Mutex()

private fun decodeBlocked(raw: String?): List<BlockedArtist> =
    raw?.let { runCatching { blockedJson.decodeFromString<List<BlockedArtist>>(it) }.getOrNull() }.orEmpty()

fun DataStoreManager.blockedArtists(): Flow<List<BlockedArtist>> = getString(BLOCKED_ARTISTS_KEY).map(::decodeBlocked)

suspend fun DataStoreManager.blockList(): BlockList = BlockList(blockedArtists().first())

/** What Limusic's picks leave out: blocked artists, and what the AI filter hides while it is on. */
suspend fun DataStoreManager.pickFilter(): BlockList = BlockList(blockedArtists().first(), AiFilter.current())

/** Read, change and write under one lock, so two quick blocks don't drop one. False when nothing changed. */
private suspend fun DataStoreManager.editBlocked(change: (List<BlockedArtist>) -> List<BlockedArtist>): Boolean =
    blockedWrite.withLock {
        val now = blockedArtists().first()
        val next = change(now)
        if (next == now) return@withLock false
        putString(BLOCKED_ARTISTS_KEY, blockedJson.encodeToString(next))
        true
    }

suspend fun DataStoreManager.blockArtist(entry: BlockedArtist): Boolean = editBlocked { it.plusBlocked(entry) }

suspend fun DataStoreManager.unblockArtist(key: String): Boolean = editBlocked { it.minusBlocked(key) }
