package com.simohypers.limusic.data.spotify

import com.simohypers.limusic.kotlinytmusicscraper.models.Album
import com.simohypers.limusic.kotlinytmusicscraper.models.Artist
import com.simohypers.limusic.kotlinytmusicscraper.models.SongItem
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ported from desktop's `spotify.rs` and `import.rs` tests; fixtures copied from its tests/fixtures/spotify. */
class SpotifyImportTest {
    private fun fixture(name: String) = File("src/commonTest/resources/spotify/$name").readText()

    private fun src(
        title: String,
        artists: List<String>,
        album: String? = null,
        secs: Long? = null,
    ) = SourceTrack(title = title, artists = artists, album = album, durationMs = secs?.times(1000))

    private fun song(
        id: String,
        title: String,
        artists: String,
        album: String? = null,
        duration: String = "",
        explicit: Boolean = false,
    ) = SongItem(
        id = id,
        title = title,
        artists = artists.split(", ").map { Artist(name = it, id = null) },
        album = album?.let { Album(name = it, id = "") },
        duration = duration.split(':').takeIf { it.size == 2 }?.let { (m, s) -> m.toInt() * 60 + s.toInt() },
        thumbnail = "",
        explicit = explicit,
    )

    private fun best(
        s: SourceTrack,
        cands: List<SongItem>,
    ): Pair<Tier, String?> {
        val ranked = ArrayList<Pair<Double, SongItem>>()
        rank(s, cands, ranked)
        ranked.sortByDescending { it.first }
        val a = classify(ranked)
        return a.tier to a.pick?.id
    }

    @Test
    fun normalizing() {
        assertEquals("beyonce dont stop me now", norm("Beyoncé – Don't Stop (Me Now)!"))
        assertEquals("simon and garfunkel", norm("Simon & Garfunkel"))
        assertEquals("夜に駆ける", norm("夜に駆ける"))
        assertEquals("Panama", stripDressing("Panama - 2015 Remaster").first)
        assertEquals("Get Lucky", stripDressing("Get Lucky (feat. Pharrell Williams)").first)
        assertEquals("Mask Off", stripDressing("Mask Off ft. Kendrick Lamar").first)
        assertEquals("(Intro)", stripDressing("(Intro)").first)
        assertEquals(listOf("acoustic"), versions(stripDressing("Creep - Acoustic").second))
        assertEquals(listOf("taylors"), versions(stripDressing("Love Story (Taylor's Version)").second))
        assertTrue(versions(stripDressing("Jump - 2015 Remaster").second).isEmpty())
        assertEquals("Creep acoustic Radiohead", query(src("Creep - Acoustic", listOf("Radiohead"))))
    }

    @Test
    fun remasterMatchesThePlainUpload() {
        val s = src("Panama - 2015 Remaster", listOf("Van Halen"), "1984 (Remastered)", 210)
        assertEquals(Tier.MATCHED to "a", best(s, listOf(song("a", "Panama", "Van Halen", "1984", "3:31"))))
    }

    @Test
    fun liveLosesToStudio() {
        val s = src("Creep", listOf("Radiohead"), "Pablo Honey", 238)
        val cands =
            listOf(
                song("live", "Creep (Live)", "Radiohead", null, "4:20"),
                song("studio", "Creep", "Radiohead", "Pablo Honey", "3:59"),
            )
        assertEquals(Tier.MATCHED to "studio", best(s, cands))
    }

    @Test
    fun coverBySomeoneElseIsNotAMatch() {
        val s = src("Hallelujah", listOf("Jeff Buckley"), "Grace", 414)
        assertNotEquals(Tier.MATCHED, best(s, listOf(song("c", "Hallelujah", "Pentatonix", null, "4:29"))).first)
    }

    @Test
    fun featuredArtistInTheTitle() {
        val s = src("Get Lucky", listOf("Daft Punk", "Pharrell Williams", "Nile Rodgers"), null, 369)
        val c = song("g", "Get Lucky (feat. Pharrell Williams & Nile Rodgers)", "Daft Punk", "Random Access Memories", "6:09")
        assertEquals(Tier.MATCHED to "g", best(s, listOf(c)))
    }

    @Test
    fun wrongLengthNeedsALook() {
        // Right name, right artist, a minute too long: an extended mix or a video with an intro.
        val s = src("Blinding Lights", listOf("The Weeknd"), null, 200)
        assertEquals(Tier.CHECK, best(s, listOf(song("x", "Blinding Lights", "The Weeknd", null, "4:22"))).first)
    }

    @Test
    fun explicitBreaksTheTie() {
        val s = src("HUMBLE.", listOf("Kendrick Lamar"), null, 177).copy(explicit = true)
        val clean = song("clean", "HUMBLE.", "Kendrick Lamar", null, "2:57", explicit = false)
        val dirty = song("dirty", "HUMBLE.", "Kendrick Lamar", null, "2:57", explicit = true)
        assertEquals("dirty", best(s, listOf(clean, dirty)).second)
    }

    @Test
    fun nonLatinTitles() {
        val s = src("夜に駆ける", listOf("YOASOBI"), null, 261)
        assertEquals(Tier.MATCHED to "y", best(s, listOf(song("y", "夜に駆ける", "YOASOBI", null, "4:21"))))
    }

    @Test
    fun nothingCloseIsMissing() {
        val s = src("Some Obscure Demo", listOf("Nobody Known"), null, 100)
        assertEquals(Tier.MISSING, best(s, listOf(song("z", "Bohemian Rhapsody", "Queen", null, "5:55"))).first)
        assertEquals(Tier.MISSING, best(s, emptyList()).first)
    }

    @Test
    fun budget() {
        val now = 10_000L
        assertNull(overBudget(0L to 0, now))
        assertNull(overBudget(now - 10 to SEARCHES_PER_HOUR - 1, now))
        assertEquals(now - 10 + HOUR, overBudget(now - 10 to SEARCHES_PER_HOUR, now))
        // An hour on, the window starts over.
        assertNull(overBudget(now - HOUR to SEARCHES_PER_HOUR, now))
        assertEquals(now - 10 to 6, spend(now - 10 to 5, now))
        assertEquals(now to 1, spend(now - HOUR to SEARCHES_PER_HOUR, now))
    }

    @Test
    fun requestsQueueBehindEachOther() {
        val p = Pacer()
        val now = 1_000L
        assertEquals(now, p.reserve(now, 2_000))
        // Two more asked for at the same moment get consecutive slots, not the same one.
        assertEquals(now + 2_000, p.reserve(now, 2_000))
        assertEquals(now + 4_000, p.reserve(now, 2_000))
        // After a long idle the next one goes straight away.
        assertEquals(now + 60_000, p.reserve(now + 60_000, 2_000))
    }

    /** Rows from letters: video "a" has handle "A". */
    private fun rows(videos: String) = videos.map { it.toString() to it.uppercase() }

    private fun videos(rows: List<Pair<String, String>>) = rows.joinToString("") { it.first }

    private fun order(videos: String) = videos.map { it.toString() }

    /** What YouTube does with the moves: one after another, each in front of its successor. */
    private fun apply(
        start: List<String>,
        moves: List<Pair<String, String?>>,
    ): List<String> {
        val list = start.toMutableList()
        for ((h, before) in moves) {
            list.remove(h)
            list.add(before?.let { list.indexOf(it) } ?: list.size, h)
        }
        return list
    }

    @Test
    fun followsSpotifyOrder() {
        // Desktop #525: D went to the top on Spotify, the update appended it.
        val now = rows("abcd")
        val sorted = spotifyOrder(now, order("dabc"))
        assertEquals("dabc", videos(sorted))
        assertEquals(listOf("D" to "A"), moves(now.map { it.second }, sorted.map { it.second }), "one move, not four")
        // x was added here by hand: it keeps its place, Spotify's songs fill the others.
        assertEquals("dxcba", videos(spotifyOrder(rows("axbcd"), order("dcba"))))
        // A second copy of a Spotify song is the user's.
        assertEquals("baab", videos(spotifyOrder(rows("abab"), order("ba"))))
        // A song YouTube wouldn't take is simply not there to place.
        assertEquals("ba", videos(spotifyOrder(rows("ab"), order("bza"))))
    }

    @Test
    fun movesReachAnyOrder() {
        val from = (0 until 40).map { it.toString() }
        val rnd = java.util.Random(7)
        repeat(200) {
            val to = from.shuffled(rnd)
            assertEquals(to, apply(from, moves(from, to)))
        }
        assertTrue(moves(from, from).isEmpty())
        // Just added, wherever YouTube put it: at the end, or at the top with "add to top" set.
        val to = listOf("new", "0", "1", "2")
        val old = listOf("0", "1", "2")
        for (start in listOf(listOf("0", "1", "2", "new"), listOf("new", "0", "1", "2"))) {
            assertEquals(to, apply(start, moves(old, to)))
        }
        assertEquals(from.size - 1, moves(from, from.reversed()).size)
    }

    // --- the reader ------------------------------------------------------------------------------

    @Test
    fun links() {
        val want = LinkKind.PLAYLIST to "37i9dQZF1DX4UtSsGT1Sbe"
        for (s in listOf(
            "https://open.spotify.com/playlist/37i9dQZF1DX4UtSsGT1Sbe?si=abc123",
            "open.spotify.com/playlist/37i9dQZF1DX4UtSsGT1Sbe",
            "https://open.spotify.com/intl-de/playlist/37i9dQZF1DX4UtSsGT1Sbe",
            "https://open.spotify.com/embed/playlist/37i9dQZF1DX4UtSsGT1Sbe",
            "https://open.spotify.com/user/spotify/playlist/37i9dQZF1DX4UtSsGT1Sbe",
            "  spotify:playlist:37i9dQZF1DX4UtSsGT1Sbe ",
            // The Spotify app's share text.
            "Check out this playlist https://open.spotify.com/playlist/37i9dQZF1DX4UtSsGT1Sbe?si=x",
        )) {
            assertEquals(want, SpotifyReader.parseLink(s), s)
        }
        assertEquals(LinkKind.TRACK to "05RgAMGypEvqhNs5hPCbMS", SpotifyReader.parseLink("https://open.spotify.com/track/05RgAMGypEvqhNs5hPCbMS"))
        assertNull(SpotifyReader.parseLink("https://music.youtube.com/playlist?list=PL123"))
        assertNull(SpotifyReader.parseLink("https://open.spotify.com/show/abc"))
        assertNull(SpotifyReader.parseLink("https://open.spotify.com/playlist/"))
        assertNull(SpotifyReader.parseLink("not a link"))
    }

    @Test
    fun embedPlaylistPage() {
        val e = SpotifyReader.parseEmbed(fixture("embed_playlist.html"))
        assertEquals("ANON-TOKEN", e.token)
        val list = SpotifyReader.embedList(LinkKind.PLAYLIST, "37i9dQZF1DX4UtSsGT1Sbe", e.entity)
        assertEquals("All Out 80s", list.name)
        assertEquals("Spotify", list.owner)
        assertTrue(list.cover!!.startsWith("https://"))
        assertEquals(3, list.tracks.size)
        val t = list.tracks[0]
        assertEquals("La Isla Bonita", t.title)
        assertEquals(listOf("Madonna"), t.artists)
        assertEquals(242733L, t.durationMs)
        assertEquals("6r8k1vznHrzlEKYxL4dZEe", t.id)
        assertNull(t.album)
    }

    @Test
    fun embedPrivatePage() {
        val html = """<script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"status":404,"title":"Page not found"}}}</script>"""
        assertEquals("private", assertFailsWith<SpotifyError> { SpotifyReader.parseEmbed(html) }.code)
    }

    @Test
    fun embedAlbumAndTrack() {
        val list = SpotifyReader.embedList(LinkKind.ALBUM, "3REUXdj5OPKhuDTrTtCBU0", SpotifyReader.parseEmbed(fixture("embed_album.html")).entity)
        assertEquals(ListKind.ALBUM, list.kind)
        assertEquals("Van Halen", list.owner)
        assertTrue(list.tracks.all { it.album == "1984 (Remastered)" })
        val t = SpotifyReader.embedTrack(SpotifyReader.parseEmbed(fixture("embed_track.html")).entity)!!
        assertEquals("Panama - 2015 Remaster", t.title)
        assertEquals(listOf("Van Halen"), t.artists)
        assertEquals(210226L, t.durationMs)
    }

    @Test
    fun pathfinderRows() {
        val (total, rows) = SpotifyReader.parsePage(Json.parseToJsonElement(fixture("pathfinder_playlist_page.json")))!!
        assertEquals(150, total)
        assertEquals(3, rows.size)
        assertEquals("Panama - 2015 Remaster", rows[0]!!.title)
        assertEquals("1984 (Remastered)", rows[0]!!.album)
        assertEquals(false, rows[0]!!.explicit)
        assertEquals(true, rows[1]!!.explicit)
        assertNull(rows[2], "an episode is not a song")
    }

    @Test
    fun localFiles() {
        val t = SpotifyReader.parseLocalUri("spotify:local:Daft+Punk:Discovery:One+More+Time:320")!!
        assertEquals("One More Time", t.title)
        assertEquals(listOf("Daft Punk"), t.artists)
        assertEquals("Discovery", t.album)
        assertEquals(320_000L, t.durationMs)
        assertEquals("Été", SpotifyReader.parseLocalUri("spotify:local:::%C3%89t%C3%A9:0")!!.title)
        assertNull(SpotifyReader.parseLocalUri("spotify:local:a:b"))
    }

    private fun exportZip(): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            fun file(
                name: String,
                body: String,
            ) {
                z.putNextEntry(ZipEntry("Spotify Account Data/$name"))
                z.write(body.toByteArray())
                z.closeEntry()
            }
            file(
                "YourLibrary.json",
                """{"tracks":[{"artist":"Madonna","album":"True Blue","track":"La Isla Bonita","uri":"spotify:track:6r8k1vznHrzlEKYxL4dZEe"}],
                   "albums":[{"artist":"Van Halen","album":"1984","uri":"spotify:album:x"}],"artists":[],"shows":[],"episodes":[]}""",
            )
            file(
                "Playlist1.json",
                """{"playlists":[{"name":"Road trip","items":[
                    {"track":{"trackName":"Panama","artistName":"Van Halen","albumName":"1984","trackUri":"spotify:track:05RgAMGypEvqhNs5hPCbMS"},"episode":null,"localTrack":null},
                    {"track":null,"episode":{"episodeName":"Pod"},"localTrack":null},
                    {"track":null,"episode":null,"localTrack":{"uri":"spotify:local:Daft+Punk:Discovery:One+More+Time:320"}}
                ]},{"name":"Empty","items":[]}]}""",
            )
            // Big exports split across files; zipped in name order, Playlist10 before Playlist2.
            for ((f, name) in listOf("Playlist10" to "Tenth", "Playlist2" to "Second")) {
                file(
                    "$f.json",
                    """{"playlists":[{"name":"$name","items":[{"track":{"trackName":"Jump","artistName":"Van Halen","albumName":"1984","trackUri":"spotify:track:7N3PAbqfTjSEU1edb2tY8j"}}]}]}""",
                )
            }
            file("Userdata.json", "{}")
        }
        return out.toByteArray()
    }

    @Test
    fun pickSongRow() {
        // An on-phone playlist's song rows: a pick has no thumbnail list, and this threw "List is empty.".
        val pick = Pick(id = "djV11Xbc914", title = "Take On Me", artists = listOf(Pick.PickArtist("a-ha", "UC1")), album = "Hunting High and Low")
        val row = pick.copy(thumbnail = "https://lh3.googleusercontent.com/x=w120-h120").toSongEntity()
        assertEquals("djV11Xbc914", row.videoId)
        assertEquals(listOf("a-ha"), row.artistName)
        assertEquals("https://lh3.googleusercontent.com/x=w544-h544", row.thumbnails, "kept, at the larger size")
        assertNull(pick.toSongEntity().thumbnails)
    }

    @Test
    fun dataExport() {
        val lists = SpotifyReader.readFile(exportZip(), "my_spotify_data.zip")
        assertEquals(listOf("Liked Songs", "Road trip", "Second", "Tenth"), lists.map { it.name }, "the empty one is dropped")
        assertEquals(ListKind.LIKED, lists[0].kind)
        assertEquals("6r8k1vznHrzlEKYxL4dZEe", lists[0].tracks[0].id)
        assertEquals(2, lists[1].tracks.size)
        assertEquals(1, lists[1].skipped)
        assertEquals("One More Time", lists[1].tracks[1].title)
    }

    @Test
    fun csvExports() {
        val exportify =
            "﻿Track URI,Track Name,Artist Name(s),Album Name,Duration (ms),Explicit\n" +
                "spotify:track:05RgAMGypEvqhNs5hPCbMS,Panama,\"Van Halen\",1984,210226,false\n" +
                "spotify:track:abc,Collab,\"Future, Metro Boomin\",We Don't Trust You,183000,true\n"
        val lists = SpotifyReader.readFile(exportify.toByteArray(), "Road Trip.csv")
        assertEquals(1, lists.size)
        assertEquals("Road Trip", lists[0].name)
        val t = lists[0].tracks
        assertEquals("05RgAMGypEvqhNs5hPCbMS", t[0].id)
        assertEquals(210226L, t[0].durationMs)
        assertEquals(listOf("Future", "Metro Boomin"), t[1].artists)
        assertEquals(true, t[1].explicit)
        // TuneMyMusic: several playlists in one file, told apart by a column.
        val tmm = "Track name,Artist name,Album,Playlist name\nPanama,Van Halen,1984,Rock\nJump,Van Halen,1984,Party\nHot for Teacher,Van Halen,1984,Rock\n"
        val two = SpotifyReader.readFile(tmm.toByteArray(), "export.csv")
        assertEquals(listOf("Rock" to 2, "Party" to 1), two.map { it.name to it.tracks.size })
        assertEquals("csv_columns", assertFailsWith<SpotifyError> { SpotifyReader.readFile("a,b\n1,2\n".toByteArray(), "x.csv") }.code)
    }
}
