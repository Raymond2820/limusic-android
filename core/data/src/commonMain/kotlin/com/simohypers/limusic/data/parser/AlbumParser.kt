package com.simohypers.limusic.data.parser

import com.simohypers.limusic.data.mapping.toTrack
import com.simohypers.limusic.domain.data.model.browse.album.AlbumBrowse
import com.simohypers.limusic.domain.data.model.browse.album.Track
import com.simohypers.limusic.domain.data.model.browse.artist.ResultAlbum
import com.simohypers.limusic.domain.data.model.searchResult.songs.Album
import com.simohypers.limusic.domain.data.model.searchResult.songs.Artist
import com.simohypers.limusic.domain.data.model.searchResult.songs.Thumbnail
import com.simohypers.limusic.kotlinytmusicscraper.pages.AlbumPage
import com.simohypers.limusic.logger.Logger

internal fun parseAlbumData(data: AlbumPage): AlbumBrowse {
    val artist: ArrayList<Artist> = arrayListOf()
    Logger.d("AlbumParser", "Parsing album ${data.album.title}: ${data.songs.size} songs")
    data.album.artists?.forEach {
        artist.add(Artist(it.id, it.name))
    }
    val songs: ArrayList<Track> = arrayListOf()
    data.songs.forEach { songItem ->
        songs.add(
            Track(
                album =
                    Album(
                        id = data.album.id,
                        name = data.album.title,
                    ),
                artists =
                    songItem.artists.map { artistItem ->
                        Artist(
                            id = artistItem.id,
                            name = artistItem.name,
                        )
                    },
                duration =
                    if (songItem.duration != null) {
                        formatMinSec(songItem.duration ?: 0)
                    } else {
                        ""
                    },
                durationSeconds = songItem.duration ?: 0,
                isAvailable = false,
                isExplicit = songItem.explicit,
                likeStatus = songItem.likeStatus?.name,
                thumbnails = songItem.thumbnails?.thumbnails?.toListThumbnail() ?: listOf(),
                title = songItem.title,
                videoId = songItem.id,
                videoType = songItem.musicVideoType,
                // The music video a row was swapped away from (YouTube.album), for the Song/Video switch.
                counterpart = songItem.counterpart?.toTrack(),
                category = null,
                feedbackTokens = null,
                resultType = null,
                year = data.album.year.toString(),
            ),
        )
    }

    return AlbumBrowse(
        artists = artist,
        audioPlaylistId = data.album.playlistId,
        description = data.description ?: "",
        duration = data.duration ?: "",
        durationSeconds = 0,
        thumbnails = data.thumbnails?.thumbnails?.toListThumbnail() ?: listOf(),
        title = data.album.title,
        trackCount = songs.size,
        tracks = songs,
        type = data.kind ?: "Album",
        year = data.album.year.toString(),
        shelves =
            data.shelves.map { (title, albums) ->
                title to
                    albums.map {
                        ResultAlbum(
                            browseId = it.browseId,
                            isExplicit = it.explicit,
                            thumbnails = listOf(Thumbnail(800, it.thumbnail, 800)),
                            title = it.title,
                            year = it.year?.toString() ?: "",
                        )
                    }
            },
        inLibrary = data.inLibrary,
        artistThumbnail = data.artistThumbnail,
    )
}