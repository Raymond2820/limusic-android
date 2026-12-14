package com.simohypers.limusic.data.spotify

import com.simohypers.limusic.ktorext.getEngine
import com.simohypers.limusic.logger.Logger
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import io.ktor.http.Url
import io.ktor.http.decodeURLPart
import io.ktor.http.decodeURLQueryComponent
import kotlin.concurrent.Volatile

// Reading a Spotify library without Spotify's Web API (desktop's `src-tauri/src/spotify.rs`).
//
// The Web API is out for an app like this one: since February 2026 a development-mode app is
// capped at five users, and it only sees the tracks of playlists the user owns. So this reads what
// Spotify hands anyone, and nothing here needs a Spotify account:
// - a link. The embed page (`open.spotify.com/embed/<kind>/<id>`) carries the first 100 tracks and
//   an anonymous token, which `pathfinder` (the GraphQL API Spotify's web player pages playlists
//   out of) takes for the rest;
// - the data export ("Account data" on spotify.com/account/privacy): a zip of JSON with every
//   playlist, private ones included, and Liked Songs, read entirely offline;
// - a CSV from Exportify, TuneMyMusic, Soundiiz and the like.
//
// `pathfinder` is private the way InnerTube is: the one value that rotates (the persisted-query
// hash) is re-read from the web player's bundle when the built-in one stops working, and a failure
// past that keeps the embed's 100 tracks with `truncated` set instead of failing the import.
//
// Errors are short codes ([SpotifyError.code]: `private`, `not_spotify`, ...) the UI words.

/**
 * One song as the source describes it. Everything but the title is optional because the sources
 * disagree on what they know: the export has no duration, the embed has no album.
 */
@Serializable
data class SourceTrack(
    /** Spotify's track id, when the source names one. The match cache is filed under it. */
    val id: String? = null,
    val title: String,
    val artists: List<String> = emptyList(),
    val album: String? = null,
    val durationMs: Long? = null,
    val explicit: Boolean? = null,
)

enum class ListKind { PLAYLIST, ALBUM, LIKED }

data class SourceList(
    val kind: ListKind,
    val name: String,
    /** The playlist's owner, or the album's artist. */
    val owner: String? = null,
    val cover: String? = null,
    /** The share link, for a list read off one: what "Update from Spotify" reads again. */
    val url: String? = null,
    val tracks: List<SourceTrack>,
    /** Rows that aren't songs (podcast episodes, audiobooks) or carry no title. */
    val skipped: Int = 0,
    /** Only the embed's first 100 tracks could be read. */
    val truncated: Boolean = false,
)

enum class LinkKind(
    val path: String,
) {
    PLAYLIST("playlist"),
    ALBUM("album"),
    TRACK("track"),
    ARTIST("artist"),
}

class SpotifyError(
    val code: String,
) : Exception(code)

object SpotifyReader {
    private const val TAG = "SpotifyReader"
    private const val WEB_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private val json = Json { ignoreUnknownKeys = true }

    private val http by lazy {
        HttpClient(getEngine()) {
            expectSuccess = false
            followRedirects = true
            install(HttpTimeout) { requestTimeoutMillis = 20_000 }
        }
    }

    // --- links -----------------------------------------------------------------------------------

    /**
     * Null for anything that isn't a Spotify playlist, album, track or artist. Takes what people
     * actually paste or share: `open.spotify.com/playlist/<id>?si=…`, the `/intl-de/` and `/embed/`
     * forms, the old `/user/<name>/playlist/<id>`, a bare host with no scheme, `spotify:playlist:<id>`,
     * and the Spotify app's share text, which wraps the link in a sentence.
     */
    fun parseLink(input: String): Pair<LinkKind, String>? = input.trim().split(Regex("\\s+")).firstNotNullOfOrNull(::parseOne)

    private fun parseOne(text: String): Pair<LinkKind, String>? {
        val segments =
            if (text.startsWith("spotify:")) {
                text.removePrefix("spotify:").split(':')
            } else {
                val uri = runCatching { Url(if ("://" in text) text else "https://$text") }.getOrNull() ?: return null
                if (uri.host !in setOf("open.spotify.com", "play.spotify.com")) return null
                uri.encodedPath.split('/').filter { it.isNotEmpty() }.map { it.decodeURLPart() }
            }
        // The kind is whichever known word comes first; the id is the segment after it. That skips
        // `intl-xx`, `embed` and `user/<name>` without listing them.
        return segments.zipWithNext().firstNotNullOfOrNull { (word, id) ->
            val kind = LinkKind.entries.firstOrNull { it.path == word } ?: return@firstNotNullOfOrNull null
            if (id.isNotEmpty() && id.length <= 64 && id.all { it.isLetterOrDigit() && it.code < 128 }) kind to id else null
        }
    }

    fun shareUrl(
        kind: LinkKind,
        id: String,
    ) = "https://open.spotify.com/${kind.path}/$id"

    // --- the embed page --------------------------------------------------------------------------

    private suspend fun getText(url: String): String {
        val resp = http.get(url) { header(HttpHeaders.UserAgent, WEB_UA) }
        // A private or deleted playlist is a 404 on the embed page, the same as a mistyped id.
        if (resp.status == HttpStatusCode.NotFound) throw SpotifyError("private")
        if (!resp.status.isSuccess()) throw SpotifyError("HTTP ${resp.status.value}")
        return resp.bodyAsText()
    }

    /** The JSON a Next.js page boots from. Everything the embed shows is in it. */
    private fun nextData(html: String): JsonElement? {
        val open = """<script id="__NEXT_DATA__" type="application/json">"""
        val start = html.indexOf(open).takeIf { it >= 0 }?.plus(open.length) ?: return null
        val end = html.indexOf("</script>", start).takeIf { it >= 0 } ?: return null
        return runCatching { json.parseToJsonElement(html.substring(start, end)) }.getOrNull()
    }

    internal class Embed(
        val entity: JsonElement,
        val token: String?,
    )

    internal fun parseEmbed(html: String): Embed {
        val data = nextData(html) ?: throw SpotifyError("spotify_changed")
        // A private or deleted playlist is usually not a real 404: the page is a 200 whose props
        // say `status: 404` and carry no `state`.
        if (data.at("props", "pageProps", "status").long() == 404L) throw SpotifyError("private")
        val state = data.at("props", "pageProps", "state") ?: throw SpotifyError("spotify_changed")
        val entity = state.at("data", "entity") ?: throw SpotifyError("private")
        return Embed(entity, state.at("settings", "session", "accessToken").str())
    }

    private suspend fun embed(
        kind: LinkKind,
        id: String,
    ) = parseEmbed(getText("https://open.spotify.com/embed/${kind.path}/$id"))

    /**
     * The largest picture the entity offers: `visualIdentity.image` (`maxWidth`) or
     * `coverArt.sources` (`width`), whichever this entity type carries.
     */
    private fun largestImage(entity: JsonElement): String? {
        fun pick(
            list: JsonElement?,
            width: String,
        ) = (list as? JsonArray)
            ?.mapNotNull { i -> i.at("url").str()?.let { (i.at(width).long() ?: 0L) to it } }
            ?.maxByOrNull { it.first }
            ?.second
        return pick(entity.at("visualIdentity", "image"), "maxWidth") ?: pick(entity.at("coverArt", "sources"), "width")
    }

    /**
     * The embed's artist line is the names joined with ", ". Splitting it back breaks a name that
     * has a comma in it ("Tyler, The Creator"); the matcher only uses it for overlap, where half a
     * name still counts, and `pathfinder` replaces it with the real list for playlists.
     */
    private fun splitArtists(line: String) = line.split(", ").map { it.trim() }.filter { it.isNotEmpty() }

    private fun trackId(uri: String?) = uri?.takeIf { it.startsWith("spotify:track:") }?.removePrefix("spotify:track:")

    internal fun embedList(
        kind: LinkKind,
        id: String,
        entity: JsonElement,
    ): SourceList {
        val name = entity.at("name").str() ?: entity.at("title").str() ?: ""
        val album = if (kind == LinkKind.ALBUM) name else null
        var skipped = 0
        val tracks =
            (entity.at("trackList") as? JsonArray).orEmpty().mapNotNull { t ->
                val title = t.at("title").str()?.takeIf { (t.at("entityType").str() ?: "track") == "track" }
                if (title == null) {
                    skipped++
                    return@mapNotNull null
                }
                SourceTrack(
                    id = trackId(t.at("uri").str()),
                    title = title,
                    artists = t.at("subtitle").str()?.let(::splitArtists).orEmpty(),
                    album = album,
                    durationMs = t.at("duration").long()?.takeIf { it > 0 },
                    explicit = t.at("isExplicit").bool(),
                )
            }
        return SourceList(
            kind = if (kind == LinkKind.ALBUM) ListKind.ALBUM else ListKind.PLAYLIST,
            name = name,
            owner = entity.at("subtitle").str(),
            cover = largestImage(entity),
            url = shareUrl(kind, id),
            tracks = tracks,
            skipped = skipped,
        )
    }

    /** A single track off its embed page: what a shared track link resolves from. */
    internal fun embedTrack(entity: JsonElement): SourceTrack? =
        SourceTrack(
            id = trackId(entity.at("uri").str()),
            title = entity.at("name").str() ?: entity.at("title").str() ?: return null,
            artists = (entity.at("artists") as? JsonArray).orEmpty().mapNotNull { it.at("name").str() },
            durationMs = entity.at("duration").long()?.takeIf { it > 0 },
            explicit = entity.at("isExplicit").bool(),
        )

    // --- pathfinder ------------------------------------------------------------------------------

    private const val PATHFINDER = "https://api-partner.spotify.com/pathfinder/v2/query"

    /**
     * `fetchPlaylistContents`, as Spotify's web player bundle named it on 2026-10-04. Old hashes
     * keep working for a while after a new one ships, which is why one baked in here is worth having.
     */
    private const val PLAYLIST_HASH = "8964e8eafb21aa992a7d951d256d83285c04be2105d209262901de70cb97584a"
    private const val PAGE = 100

    // shortcut: process memory only. A stale built-in hash costs two requests per run to heal;
    // persist it if that ever matters.
    @Volatile private var healedHash: String? = null

    private fun playlistHash() = healedHash ?: PLAYLIST_HASH

    /** Read the current `fetchPlaylistContents` hash out of the web player's main bundle. */
    private suspend fun healHash(): String? =
        runCatching {
            val shell = getText("https://open.spotify.com/")
            val bundle =
                Regex("""https://open\.spotifycdn\.com/cdn/build/web-player/web-player\.[0-9a-f]+\.js""").find(shell)?.value
                    ?: return null
            val hash =
                Regex(""""fetchPlaylistContents","query","([0-9a-f]{64})"""").find(getText(bundle))?.groupValues?.get(1)
                    ?: return null
            Logger.i(TAG, "re-read the playlist query hash")
            healedHash = hash
            hash
        }.getOrNull()

    private suspend fun pathfinderPage(
        token: String,
        uri: String,
        offset: Int,
        hash: String,
    ): JsonElement? =
        runCatching {
            val body =
                buildJsonObject {
                    putJsonObject("variables") {
                        put("uri", uri)
                        put("offset", offset)
                        put("limit", PAGE)
                    }
                    put("operationName", "fetchPlaylistContents")
                    putJsonObject("extensions") {
                        putJsonObject("persistedQuery") {
                            put("version", 1)
                            put("sha256Hash", hash)
                        }
                    }
                }
            val resp =
                http.post(PATHFINDER) {
                    bearerAuth(token)
                    header(HttpHeaders.UserAgent, WEB_UA)
                    header("app-platform", "WebPlayer")
                    contentType(ContentType.Application.Json)
                    setBody(body.toString())
                }
            json.parseToJsonElement(resp.bodyAsText()).takeIf { it.at("data", "playlistV2", "content") != null }
        }.getOrNull()

    /** One page: the playlist's total, and its rows (null for an episode or anything else that is not a song). */
    internal fun parsePage(v: JsonElement): Pair<Int, List<SourceTrack?>>? {
        val content = v.at("data", "playlistV2", "content") ?: return null
        val total = content.at("totalCount").long()?.toInt() ?: return null
        val items = content.at("items") as? JsonArray ?: return null
        val rows =
            items.map { item ->
                val d = item.at("itemV2", "data") ?: return@map null
                val uri = d.at("uri").str().orEmpty()
                if (uri.startsWith("spotify:local:")) return@map parseLocalUri(uri)
                if (d.at("__typename").str() != "Track") return@map null
                SourceTrack(
                    id = trackId(uri),
                    title = d.at("name").str() ?: return@map null,
                    artists = (d.at("artists", "items") as? JsonArray).orEmpty().mapNotNull { it.at("profile", "name").str() },
                    album = d.at("albumOfTrack", "name").str(),
                    durationMs = d.at("trackDuration", "totalMilliseconds").long(),
                    explicit = d.at("contentRating", "label").str()?.let { it == "EXPLICIT" },
                )
            }
        return total to rows
    }

    /**
     * Every track of a playlist, page by page. Null when pathfinder won't answer even with a
     * freshly read hash, and the caller keeps what the embed had.
     */
    private suspend fun pathfinderPlaylist(
        token: String,
        id: String,
    ): Pair<List<SourceTrack>, Int>? {
        val uri = "spotify:playlist:$id"
        var hash = playlistHash()
        val tracks = ArrayList<SourceTrack>()
        var skipped = 0
        var offset = 0
        while (true) {
            // Paced like the web player paging as you scroll, not as fast as the network allows.
            if (offset > 0) delay(400L + (0L until 400L).random())
            val page =
                pathfinderPage(token, uri, offset, hash)
                    ?: if (offset == 0 && hash == playlistHash()) {
                        // Once per read, and only before anything came back: a failure halfway
                        // through a long playlist is the network, not the hash.
                        hash = healHash()?.takeIf { it != hash } ?: return null
                        pathfinderPage(token, uri, offset, hash) ?: return null
                    } else {
                        // One more try after a pause, so a single dropped page doesn't cut a long
                        // playlist down to the embed's 100.
                        delay(3_000)
                        pathfinderPage(token, uri, offset, hash) ?: return null
                    }
            val (total, rows) = parsePage(page) ?: return null
            rows.forEach { if (it != null) tracks += it else skipped++ }
            offset += rows.size
            if (rows.isEmpty() || offset >= total) return tracks to skipped
        }
    }

    /** Read a playlist or an album off its link. */
    suspend fun readLink(
        kind: LinkKind,
        id: String,
    ): SourceList {
        if (kind != LinkKind.PLAYLIST && kind != LinkKind.ALBUM) throw SpotifyError("not_a_list")
        val embed = embed(kind, id)
        var list = embedList(kind, id, embed.entity)
        if (kind == LinkKind.PLAYLIST) {
            // From the first page rather than only past the embed's 100: pathfinder knows each
            // track's album, which the embed doesn't, and the album is one more thing to match on.
            val full = embed.token?.let { pathfinderPlaylist(it, id) }
            list =
                if (full != null) {
                    list.copy(tracks = full.first, skipped = full.second)
                } else {
                    // The embed stops at exactly 100, so a full one may well have had more.
                    list.copy(truncated = list.tracks.size + list.skipped >= PAGE)
                }
        }
        if (list.tracks.isEmpty()) throw SpotifyError("empty")
        return list
    }

    /** A track link, for Spotify links shared to Limusic. */
    suspend fun readTrack(id: String): SourceTrack = embedTrack(embed(LinkKind.TRACK, id).entity) ?: throw SpotifyError("spotify_changed")

    /** An album or artist link: just the name (and the artist line, for an album). */
    suspend fun readName(
        kind: LinkKind,
        id: String,
    ): Pair<String, String?> {
        val entity = embed(kind, id).entity
        val name = entity.at("name").str() ?: throw SpotifyError("spotify_changed")
        return name to (if (kind == LinkKind.ALBUM) entity.at("subtitle").str() else null)
    }

    /** The playlist cover, for carrying it over. Null on any failure: a playlist without it is still the playlist. */
    suspend fun download(url: String): ByteArray? =
        runCatching {
            http.get(url).takeIf { it.status.isSuccess() }?.bodyAsBytes()
        }.getOrNull()

    // --- the data export -------------------------------------------------------------------------

    private fun nonEmpty(s: String?) = s?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * `spotify:local:<artist>:<album>:<title>:<seconds>`, form-encoded: a file the user added to a
     * playlist from their own disk. It is still a song, and often one YouTube Music has.
     */
    internal fun parseLocalUri(uri: String): SourceTrack? {
        val fields =
            uri.removePrefix("spotify:local:").split(':').map {
                runCatching { it.decodeURLQueryComponent(plusIsSpace = true) }.getOrDefault("")
            }
        if (fields.size != 4) return null
        val (artist, album, title, secs) = fields
        return SourceTrack(
            title = nonEmpty(title) ?: return null,
            artists = listOfNotNull(nonEmpty(artist)),
            album = nonEmpty(album),
            durationMs = secs.toLongOrNull()?.takeIf { it > 0 }?.times(1000),
        )
    }

    private fun exportList(
        kind: ListKind,
        name: String,
        rows: List<SourceTrack?>,
    ) = SourceList(kind = kind, name = name, tracks = rows.filterNotNull(), skipped = rows.count { it == null })

    private fun readPlaylistsJson(
        root: JsonElement,
        lists: MutableList<SourceList>,
    ) {
        (root.at("playlists") as? JsonArray).orEmpty().forEach { p ->
            val rows =
                (p.at("items") as? JsonArray).orEmpty().map { i ->
                    val t = i.at("track")?.takeIf { it is JsonObject }
                    val local = i.at("localTrack")?.takeIf { it is JsonObject }
                    when {
                        t != null ->
                            nonEmpty(t.at("trackName").str())?.let { title ->
                                SourceTrack(
                                    id = trackId(t.at("trackUri").str()),
                                    title = title,
                                    artists = listOfNotNull(nonEmpty(t.at("artistName").str())),
                                    album = nonEmpty(t.at("albumName").str()),
                                )
                            }
                        local != null -> local.at("uri").str()?.let(::parseLocalUri)
                        // An episode, an audiobook chapter, or a row Spotify exported blank.
                        else -> null
                    }
                }
            lists += exportList(ListKind.PLAYLIST, p.at("name").str().orEmpty(), rows)
        }
    }

    /**
     * `YourLibrary.json`. It also lists saved albums and followed artists, which are deliberately
     * not brought over: following or saving hundreds at once is the bulk engagement YouTube's spam
     * filters look for.
     */
    private fun readLibraryJson(
        root: JsonElement,
        lists: MutableList<SourceList>,
    ) {
        val tracks = (root.at("tracks") as? JsonArray).orEmpty()
        if (tracks.isEmpty()) return
        val rows =
            tracks.map { t ->
                nonEmpty(t.at("track").str())?.let { title ->
                    SourceTrack(
                        id = trackId(t.at("uri").str()),
                        title = title,
                        artists = listOfNotNull(nonEmpty(t.at("artist").str())),
                        album = nonEmpty(t.at("album").str()),
                    )
                }
            }
        // First, ahead of the playlists: it's the list someone switching cares about most.
        lists.add(0, exportList(ListKind.LIKED, "Liked Songs", rows))
    }

    /** What a JSON file from the export holds, told apart by its keys rather than its name, so a renamed file still works. */
    private fun readJson(
        bytes: ByteArray,
        lists: MutableList<SourceList>,
    ) {
        val v = runCatching { json.parseToJsonElement(bytes.decodeToString()) }.getOrNull() as? JsonObject ?: throw SpotifyError("unreadable")
        when {
            "playlists" in v -> readPlaylistsJson(v, lists)
            "tracks" in v || "artists" in v -> readLibraryJson(v, lists)
            else -> throw SpotifyError("unreadable")
        }
    }

    private fun readZip(
        bytes: ByteArray,
        lists: MutableList<SourceList>,
    ) {
        // Playlist1.json, Playlist2.json, … and YourLibrary.json, under a folder whose name has
        // changed over the years ("MyData", "Spotify Account Data").
        val files =
            unzipEntries(bytes) { name ->
                val base = name.substringAfterLast('/')
                (base.startsWith("Playlist") && base.endsWith(".json")) || base == "YourLibrary.json"
            }
        if (files.isEmpty()) throw SpotifyError("unreadable")
        // By number, so Playlist10 comes after Playlist9 and the playlists keep Spotify's order.
        // Liked Songs is read last so it ends up first whatever order the zip lists things in.
        fun number(n: String) = n.substringAfterLast('/').removePrefix("Playlist").removeSuffix(".json").toIntOrNull() ?: 0
        files.keys
            .sortedWith(compareBy<String>({ it.endsWith("YourLibrary.json") }, ::number, { it }))
            .forEach { readJson(files.getValue(it), lists) }
    }

    // --- CSV -------------------------------------------------------------------------------------

    /** Header names lowercased with everything but letters dropped: "Artist Name(s)" → "artistnames". */
    private fun headerKey(h: String) = h.filter { it in 'a'..'z' || it in 'A'..'Z' }.lowercase()

    /** "3:45", "225000" (ms) or "225" (seconds). */
    internal fun parseDuration(s: String): Long? {
        val t = s.trim()
        if (':' in t) {
            val m = t.substringBefore(':').trim().toLongOrNull() ?: return null
            val sec = t.substringAfter(':').trim().toLongOrNull() ?: return null
            return (m * 60 + sec) * 1000
        }
        val n = t.toDoubleOrNull()?.toLong() ?: return null
        return if (n > 0) (if (n > 10_000) n else n * 1000) else null
    }

    /** RFC 4180 records: quoted fields may hold commas, doubled quotes and line breaks. */
    internal fun csvRecords(text: String): List<List<String>> {
        val records = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val field = StringBuilder()
        var quoted = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                quoted && c == '"' && text.getOrNull(i + 1) == '"' -> {
                    field.append('"')
                    i++
                }
                c == '"' -> quoted = !quoted
                !quoted && c == ',' -> {
                    row += field.toString()
                    field.clear()
                }
                !quoted && (c == '\n' || c == '\r') -> {
                    if (c == '\r' && text.getOrNull(i + 1) == '\n') i++
                    row += field.toString()
                    field.clear()
                    if (row.any { it.isNotEmpty() }) records += row
                    row = ArrayList()
                }
                else -> field.append(c)
            }
            i++
        }
        row += field.toString()
        if (row.any { it.isNotEmpty() }) records += row
        return records
    }

    private fun readCsv(
        bytes: ByteArray,
        fileName: String,
        lists: MutableList<SourceList>,
    ) {
        val records = csvRecords(bytes.decodeToString().removePrefix("﻿"))
        val headers = records.firstOrNull()?.map(::headerKey) ?: throw SpotifyError("unreadable")
        fun column(vararg names: String) = names.firstNotNullOfOrNull { n -> headers.indexOf(n).takeIf { it >= 0 } }
        val title = column("trackname", "title", "songname", "name", "song", "track") ?: throw SpotifyError("csv_columns")
        val artist = column("artistnames", "artistname", "artists", "artist")
        val album = column("albumname", "album")
        val duration = column("durationms", "trackdurationms", "duration", "length", "time")
        val explicit = column("explicit")
        val uri = column("trackuri", "spotifyid", "spotifyuri", "uri")
        val playlist = column("playlistname", "playlist")
        val fallback = fileName.substringAfterLast('/').substringBeforeLast('.').ifBlank { "Imported playlist" }

        // One CSV can hold several playlists (TuneMyMusic's column), kept in first-seen order.
        val byName = LinkedHashMap<String, MutableList<SourceTrack?>>()
        for (record in records.drop(1)) {
            fun get(i: Int?) = i?.let { record.getOrNull(it) }?.trim().orEmpty()
            val name = nonEmpty(get(playlist)) ?: fallback
            val row =
                nonEmpty(get(title))?.let { t ->
                    val artists = get(artist)
                    val sep = if (';' in artists) ';' else ','
                    val id = get(uri)
                    SourceTrack(
                        id = trackId(id) ?: id.takeIf { it.length == 22 && it.all { c -> c.isLetterOrDigit() && c.code < 128 } },
                        title = t,
                        artists = artists.split(sep).mapNotNull(::nonEmpty),
                        album = nonEmpty(get(album)),
                        durationMs = parseDuration(get(duration)),
                        explicit =
                            when (get(explicit).lowercase()) {
                                "true", "yes", "1" -> true
                                "false", "no", "0" -> false
                                else -> null
                            },
                    )
                }
            byName.getOrPut(name) { ArrayList() } += row
        }
        byName.forEach { (n, rows) -> lists += exportList(ListKind.PLAYLIST, n, rows) }
    }

    /** Read a picked file: the export zip, one of its JSON files, or a CSV. */
    fun readFile(
        bytes: ByteArray,
        fileName: String,
    ): List<SourceList> {
        val lists = ArrayList<SourceList>()
        when {
            bytes.size >= 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte() && bytes[2] == 3.toByte() && bytes[3] == 4.toByte() ->
                readZip(bytes, lists)
            // The phone's picker may not hand over a name, so a file that isn't JSON is taken as a CSV.
            fileName.lowercase().endsWith(".csv") || bytes.decodeToString().trimStart().firstOrNull() != '{' -> readCsv(bytes, fileName, lists)
            else -> readJson(bytes, lists)
        }
        return lists.filter { it.tracks.isNotEmpty() }.ifEmpty { throw SpotifyError("empty") }
    }
}

// --- JSON paths ----------------------------------------------------------------------------------

internal fun JsonElement?.at(vararg path: String): JsonElement? {
    var cur = this
    for (p in path) cur = (cur as? JsonObject)?.get(p) ?: return null
    return cur
}

internal fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() }

internal fun JsonElement?.long(): Long? = (this as? JsonPrimitive)?.longOrNull

internal fun JsonElement?.bool(): Boolean? = (this as? JsonPrimitive)?.booleanOrNull
