package com.simohypers.limusic.domain.utils

import com.simohypers.limusic.domain.data.entities.SongEntity
import com.simohypers.limusic.domain.data.model.browse.album.Track
import com.simohypers.limusic.domain.data.model.home.Content
import com.simohypers.limusic.domain.data.model.searchResult.songs.Artist
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Desktop's `ailist.rs` and `ai.rs` tests, same vectors. */
class AiFilterTest {
    private val real = "UCrealrealrealrealrealre"
    private val slop = "UCslopslopslopslopslopsl"

    private fun track(
        id: String,
        vararg artists: Pair<String?, String>,
    ) = Track(null, artists.map { Artist(it.first, it.second) }, null, null, true, false, null, null, "t", id, null, null, null, null)

    private fun saved(
        names: List<String>,
        ids: List<String>? = null,
    ) = SongEntity(videoId = "v", artistId = ids, artistName = names, duration = "", durationSeconds = 0, isAvailable = true, isExplicit = false, likeStatus = "", title = "t", videoType = "", category = null, resultType = null)

    private fun lists(
        marked: List<BlockedArtist> = emptyList(),
        allowed: List<BlockedArtist> = emptyList(),
    ) = AiList(
        AiFile(5, longArrayOf(aiKey(slop)), LongArray(0)),
        AiFile(9, longArrayOf(aiKey("cara bloom"), aiKey("velvet sundown")).apply { sort() }, longArrayOf(aiKey("aven"))),
        marked,
        allowed,
    )

    @Test
    fun keyMatchesTheServersTestVectors() {
        assertEquals(0xcbf29ce484222325uL.toLong(), aiKey(""))
        assertEquals(0xaf63dc4c8601ec8cuL.toLong(), aiKey("a"))
        assertEquals(aiKey("velvet sundown"), aiKey(normName("  Velvet   SUNDOWN ")))
        assertEquals("velvet sundown", normName("\tVelvet\u00a0\n Sundown\u2003"))
        assertEquals("", normName(" \t "))
        assertEquals("\"af63dc4c8601ec8c\"", aiEtag("a".encodeToByteArray()))
    }

    @Test
    fun offIsCleanEverywhere() = assertEquals(Ai.Clean, AiList.EMPTY.song(track("v", slop to "Slop")))

    @Test
    fun aListedChannelHidesWhateverItIsCalledNow() {
        assertEquals(Ai.Hide, lists().song(track("v", slop to "Renamed")))
        assertEquals(Ai.Clean, lists().song(track("v", real to "Real")))
    }

    @Test
    fun namesHideOrOnlyMarkWhenShort() {
        assertEquals(Ai.Hide, lists().song(track("v", real to "Cara  BLOOM")))
        assertEquals(Ai.Mark, lists().song(track("v", real to "Aven")))
    }

    @Test
    fun aCollabTakesTheStrongestArtist() = assertEquals(Ai.Hide, lists().song(track("v", real to "Real", slop to "x")))

    @Test
    fun notAiBeatsEveryListForThatArtistOnly() {
        val ai = lists(allowed = listOf(BlockedArtist(slop, "Slop"), BlockedArtist(null, "Cara Bloom")))
        assertEquals(Ai.Clean, ai.song(track("v", slop to "Slop")))
        assertEquals(Ai.Clean, ai.song(track("v", null to "cara bloom")))
        assertEquals(Ai.Hide, ai.song(track("v", null to "Velvet Sundown")))
    }

    @Test
    fun aCorrectionByChannelReachesRowsThatLinkNoneByItsName() {
        val ai = lists(marked = listOf(BlockedArtist(real, "Real")), allowed = listOf(BlockedArtist("UCcara", "Cara Bloom")))
        assertEquals(Ai.Hide, ai.song(saved(listOf("Real"))))
        assertEquals(Ai.Clean, ai.song(track("v", null to "Cara Bloom")))
        assertEquals(Ai.Clean, ai.song(track("v", "UCsomeoneelse" to "Real")), "a row with another channel keeps its own id")
        // The stored row: ids beside the names, empty where the byline linked none.
        assertEquals(Ai.Hide, ai.song(saved(listOf("Other", "x"), listOf("", slop))))
    }

    @Test
    fun markedByTheListenerHidesWithNoListDownloaded() =
        assertEquals(Ai.Hide, AiList(marked = listOf(BlockedArtist(real, "Real"))).song(track("v", real to "Real")))

    @Test
    fun anArtistCardIsJudgedByItsOwnId() {
        val artist = Content(null, null, "Cara Bloom", null, null, slop, emptyList(), "Whatever", null, null)
        assertEquals(Ai.Hide, lists().card(artist))
        val album = Content(null, null, "Cara Bloom", null, null, "MPRE1", emptyList(), "Whatever", null, null)
        assertEquals(Ai.Clean, lists().card(album), "the description is never matched")
    }

    @Test
    fun theFetchFilterKeepsTheSeedAndPurgeLeavesAiAlone() {
        val items = listOf(track("seed", slop to "Slop"), track("next", slop to "Slop"), track("ok", real to "Real"))
        assertEquals(listOf("seed", "ok"), items.withoutBlocked(BlockList(emptyList(), lists()), "seed").map { it.videoId })
        // Mark as AI's purge: one channel id, no name, no lists.
        val one = BlockList(listOf(BlockedArtist(slop, "")))
        assertTrue(one.blocks(track("x", slop to "Anything")))
        assertEquals(false, one.blocks(track("x", "UCother" to "")))
    }

    @Test
    fun decodeReadsTheServersLayoutAndRefusesTheWrongKind() {
        val b = "LMAI".encodeToByteArray() + byteArrayOf(1, 2, 0, 0) + le(7, 8) + le(1, 4) + le(1, 4) + le(3, 8) + le(4, 8)
        val f = AiFile.decode(2, b)!!
        assertEquals(7L, f.builtAt)
        assertEquals(listOf(3L), f.hide.toList())
        assertEquals(listOf(4L), f.mark.toList())
        assertNull(AiFile.decode(1, b))
        assertNull(AiFile.decode(2, b.copyOf(30)))
    }

    private fun le(
        v: Long,
        n: Int,
    ) = ByteArray(n) { (v shr (8 * it)).toByte() }
}
