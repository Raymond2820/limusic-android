package com.simohypers.limusic.domain.data.entities

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One play in the listening log, after desktop's `listens` table (#396): kept for good, the user's
 * own data rather than a cache. The song itself is the `song` row with the same [videoId].
 */
@Entity(
    tableName = "listens",
    indices = [
        Index(value = ["origin", "videoId", "playedAt"], unique = true),
        Index(value = ["playedAt"]),
    ],
)
data class ListenEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val videoId: String,
    /** Unix seconds, when it counted as a play. */
    val playedAt: Long,
    /** Seconds actually heard. Grows while the song plays on. */
    val secs: Long,
    /** The linked device id that first sent the play; empty for this phone. A received play is one
     * row per videoId and playedAt whatever id resends it (`DatabaseDao.saveListens`). */
    @ColumnInfo(defaultValue = "''") val origin: String = "",
)

/** A play with what its song row knows, for sending to a linked device. Song fields are null when
 * the row is gone. */
data class ListenRow(
    val videoId: String,
    val playedAt: Long,
    val secs: Long,
    val title: String?,
    val artistName: List<String>?,
    val artistId: List<String>?,
    val albumName: String?,
    val albumId: String?,
    val durationSeconds: Int?,
    val thumbnails: String?,
    val videoType: String?,
)

/** A play's time and length, all the stats page needs for its calendar. */
data class ListenTime(
    val playedAt: Long,
    val secs: Long,
)

/** One song's plays in the stats window, its first play ever, and what its song row knows. */
data class SongPlays(
    val videoId: String,
    val plays: Long,
    val secs: Long,
    val firstAt: Long,
    val title: String?,
    val artistName: List<String>?,
    val artistId: List<String>?,
    val albumName: String?,
    val albumId: String?,
    val durationSeconds: Int?,
    val thumbnails: String?,
    val videoType: String?,
)
