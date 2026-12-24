package com.simohypers.limusic.domain.utils

import com.simohypers.limusic.domain.data.model.browse.album.Track
import com.simohypers.limusic.domain.data.model.home.Content
import com.simohypers.limusic.domain.data.model.home.HomeItem
import com.simohypers.limusic.domain.data.model.searchResult.songs.Artist
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BlockedArtistsTest {
    private fun list(vararg e: Pair<String?, String>) = BlockList(e.map { BlockedArtist(it.first, it.second) })

    private fun track(
        id: String,
        vararg artists: Pair<String?, String>,
    ) = Track(
        album = null,
        artists = artists.map { Artist(it.first, it.second) },
        duration = null,
        durationSeconds = null,
        isAvailable = true,
        isExplicit = false,
        likeStatus = null,
        thumbnails = null,
        title = "t",
        videoId = id,
        videoType = null,
        category = null,
        feedbackTokens = null,
        resultType = null,
        year = null,
    )

    private fun card(
        title: String,
        browseId: String? = null,
        videoId: String? = null,
        artists: List<Artist>? = null,
    ) = Content(null, artists, null, null, null, browseId, emptyList(), title, videoId, null)

    @Test
    fun anEmptyListBlocksNothing() {
        val t = listOf(track("a", "UCfoo" to "Foo"))
        assertTrue(list().isEmpty())
        assertEquals(t, t.withoutBlocked(list()))
    }

    @Test
    fun aChannelIdMatchesAfterARename() {
        assertTrue(list("UCfoo" to "Old name").blocks(track("a", "UCfoo" to "New name")))
    }

    @Test
    fun aNameMatchesWhateverTheCaseAndPadding() {
        assertTrue(list(null to "  FOO Bar ").blocks(track("a", null to "foo bar")))
    }

    @Test
    fun aCollabIsBlockedWhenAnyArtistIs() {
        assertTrue(list("UCbar" to "Bar").blocks(track("a", "UCfoo" to "Foo", "UCbar" to "Bar")))
        // An unlinked byline only matches whole.
        assertFalse(list(null to "Bar").blocks(track("a", null to "Foo & Bar")))
    }

    @Test
    fun theSeedStaysEvenWhenBlocked() {
        val songs = listOf(track("seed", "UCfoo" to "Foo"), track("other", "UCfoo" to "Foo"), track("keep", "UCbar" to "Bar"))
        assertEquals(listOf("seed", "keep"), songs.withoutBlocked(list("UCfoo" to "Foo"), "seed").map { it.videoId })
        // The audio twin a video seed was swapped for counts as the seed.
        val twin = listOf(track("twin", "UCfoo" to "Foo"), track("other", "UCfoo" to "Foo"))
        assertEquals(listOf("twin"), twin.withoutBlocked(list("UCfoo" to "Foo"), "seed", "twin").map { it.videoId })
    }

    @Test
    fun cardsMatchByArtistChannelAndByCreditedArtists() {
        val bl = list("UCfoo" to "Foo")
        assertTrue(bl.blocks(card("Renamed", browseId = "UCfoo")))
        assertTrue(bl.blocks(card(" foo ", browseId = "UCother")))
        assertTrue(bl.blocks(card("Some track", videoId = "v", artists = listOf(Artist("UCfoo", "Foo")))))
        // An album titled like the artist, linking nobody, stays.
        assertFalse(bl.blocks(card("Foo", browseId = "MPREx")))
    }

    @Test
    fun aShelfTheFilterEmptiedGoesAndTheRestStay() {
        val bl = list("UCfoo" to "Foo")
        val shelves =
            listOf(
                HomeItem(listOf(card("x", browseId = "UCfoo")), "gone"),
                HomeItem(listOf(card("x", browseId = "UCfoo"), card("y", browseId = "UCbar")), "trimmed"),
                HomeItem(emptyList(), "was empty"),
            )
        val out = shelves.withoutBlockedCards(bl)
        assertEquals(listOf("trimmed", "was empty"), out.map { it.title })
        assertEquals(1, out[0].contents.size)
    }

    @Test
    fun blockingTheSameArtistTwiceKeepsOneEntry() {
        val l = emptyList<BlockedArtist>().plusBlocked(BlockedArtist("UCfoo", "Foo")).plusBlocked(BlockedArtist("UCfoo", "Foo renamed"))
        assertEquals(listOf(BlockedArtist("UCfoo", "Foo")), l)
        assertEquals(1, listOf(BlockedArtist(null, "Foo")).plusBlocked(BlockedArtist(null, " FOO ")).size)
        assertEquals(1, listOf(BlockedArtist("UCfoo", "Foo")).plusBlocked(BlockedArtist(null, "foo")).size)
    }

    @Test
    fun anIdEntryReplacesTheNameOnlyOne() {
        val l = listOf(BlockedArtist(null, "Foo")).plusBlocked(BlockedArtist("UCfoo", " foo "))
        assertEquals(listOf("UCfoo"), l.map { it.key })
    }

    @Test
    fun unblockByIdOrByNameInAnyCase() {
        val l = listOf(BlockedArtist("UCfoo", "Foo"), BlockedArtist(null, "Bar"))
        assertEquals(listOf("Bar"), l.minusBlocked("UCfoo").map { it.key })
        assertEquals(listOf("UCfoo"), l.minusBlocked("bar").map { it.key })
    }
}
