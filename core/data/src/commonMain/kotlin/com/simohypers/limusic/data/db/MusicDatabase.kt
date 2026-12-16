package com.simohypers.limusic.data.db

import DatabaseDao
import androidx.room.AutoMigration
import androidx.room.ConstructedBy
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor
import androidx.room.TypeConverters
import androidx.room.execSQL
import androidx.room.useWriterConnection
import com.simohypers.limusic.domain.data.entities.AlbumEntity
import com.simohypers.limusic.domain.data.entities.ArtistEntity
import com.simohypers.limusic.domain.data.entities.ArtistMotionEntity
import com.simohypers.limusic.domain.data.entities.ImportMatchEntity
import com.simohypers.limusic.domain.data.entities.AutoEqCurveEntity
import com.simohypers.limusic.domain.data.entities.AutoEqEntryEntity
import com.simohypers.limusic.domain.data.entities.AutoEqIndexMetaEntity
import com.simohypers.limusic.domain.data.entities.EpisodeEntity
import com.simohypers.limusic.domain.data.entities.FollowedArtistSingleAndAlbum
import com.simohypers.limusic.domain.data.entities.GoogleAccountEntity
import com.simohypers.limusic.domain.data.entities.ListenEntity
import com.simohypers.limusic.domain.data.entities.LocalPlaylistEntity
import com.simohypers.limusic.domain.data.entities.LyricsEntity
import com.simohypers.limusic.domain.data.entities.NewFormatEntity
import com.simohypers.limusic.domain.data.entities.NotificationEntity
import com.simohypers.limusic.domain.data.entities.PairSongLocalPlaylist
import com.simohypers.limusic.domain.data.entities.PlaylistEntity
import com.simohypers.limusic.domain.data.entities.PodcastsEntity
import com.simohypers.limusic.domain.data.entities.QueueEntity
import com.simohypers.limusic.domain.data.entities.SearchHistory
import com.simohypers.limusic.domain.data.entities.SetVideoIdEntity
import com.simohypers.limusic.domain.data.entities.SongEntity
import com.simohypers.limusic.domain.data.entities.SongInfoEntity
import com.simohypers.limusic.domain.data.entities.TranslatedLyricsEntity
import com.simohypers.limusic.domain.data.entities.YourYouTubePlaylistList

@ConstructedBy(MusicDatabaseConstructor::class)
@Database(
    entities = [
        NewFormatEntity::class, SongInfoEntity::class, SearchHistory::class, SongEntity::class, ArtistEntity::class,
        AlbumEntity::class, PlaylistEntity::class, LocalPlaylistEntity::class, LyricsEntity::class, QueueEntity::class,
        SetVideoIdEntity::class, PairSongLocalPlaylist::class, GoogleAccountEntity::class, FollowedArtistSingleAndAlbum::class,
        NotificationEntity::class, TranslatedLyricsEntity::class, PodcastsEntity::class, EpisodeEntity::class,
        YourYouTubePlaylistList::class, ListenEntity::class,
        AutoEqEntryEntity::class, AutoEqIndexMetaEntity::class, AutoEqCurveEntity::class,
        ArtistMotionEntity::class, ImportMatchEntity::class,
    ],
    version = 34,
    exportSchema = true,
    autoMigrations = [
        AutoMigration(from = 2, to = 3), AutoMigration(
            from = 1,
            to = 3,
        ), AutoMigration(from = 3, to = 4), AutoMigration(from = 2, to = 4), AutoMigration(
            from = 3,
            to = 5,
        ), AutoMigration(4, 5), AutoMigration(6, 7), AutoMigration(
            7,
            8,
            spec = AutoMigration7_8::class,
        ), AutoMigration(8, 9),
        AutoMigration(9, 10),
        AutoMigration(from = 11, to = 12, spec = AutoMigration11_12::class),
        AutoMigration(13, 14),
        AutoMigration(14, 15),
        AutoMigration(15, 16),
        AutoMigration(16, 17),
        AutoMigration(17, 18),
        AutoMigration(16, 18),
        AutoMigration(15, 18),
        AutoMigration(18, 19),
        AutoMigration(17, 19),
        AutoMigration(16, 19),
        AutoMigration(19, 20),
        AutoMigration(18, 20),
        AutoMigration(17, 20),
        AutoMigration(20, 21),
        AutoMigration(19, 21),
        AutoMigration(18, 21),
        AutoMigration(21, 22),
        AutoMigration(20, 22),
        AutoMigration(19, 22),
        AutoMigration(22, 23),
        AutoMigration(21, 23),
        AutoMigration(20, 23),
        AutoMigration(23, 24),
        AutoMigration(22, 24),
        AutoMigration(21, 24),
        // 25 adds the AutoEq cache. Three new tables and nothing else, so Room generates
        // the migration itself — no spec, and no path by which existing rows can be touched.
        AutoMigration(24, 25),
        AutoMigration(23, 25),
        AutoMigration(22, 25),
        // 26 adds GoogleAccountEntity.authUser (NOT NULL, SQL default 0), nothing else.
        AutoMigration(25, 26),
        AutoMigration(24, 26),
        AutoMigration(23, 26),
        // 27 adds artist_motion. One new table and nothing else, so Room generates the migration
        // itself — no spec, and no path by which an existing row can be touched.
        AutoMigration(26, 27),
        AutoMigration(25, 27),
        AutoMigration(24, 27),
        // 28 adds the lyrics cache columns (provider, fetchedAt, offsetMs, pinned), all with defaults.
        // 29 adds three nullable lyrics columns for Limusic Lyrics (revision, origin, authors).
        // 30 adds one more, limusicId, nullable.
        AutoMigration(27, 28),
        AutoMigration(28, 29),
        AutoMigration(29, 30),
        // 31 adds the listening log and drops SimpMusic's play tables, which nothing has written
        // since before the first release.
        AutoMigration(30, 31, spec = AutoMigration30_31::class),
        // 32 adds search_history.at, filled from the old order.
        AutoMigration(31, 32, spec = AutoMigration31_32::class),
        // 33 adds import_matches (the Spotify import's match cache). One new table and nothing else.
        AutoMigration(32, 33),
        // 34 folds synced plays stored once per device link into one row: LISTENS_RECEIVED_ONCE,
        // a hand-written migration in getDatabaseBuilder. No schema change.
    ],
)
@TypeConverters(Converters::class)
abstract class MusicDatabase : RoomDatabase() {
    abstract fun getDatabaseDao(): DatabaseDao

    /**
     * Rewrite the database file so the pages a bulk delete freed go back to the filesystem.
     *
     * It lives here rather than on the DAO because the DAO has no way to ask for a **writer**
     * connection. `DatabaseDao.raw()` is the only door out to arbitrary SQL, and Room cannot parse
     * what a `@RawQuery` will do, so it generates `performSuspending(__db, isReadOnly = true, ...)`
     * for it — while a parsed `@Query` that deletes gets `isReadOnly = false`. Reader connections
     * are opened with `PRAGMA query_only = 1`, under which VACUUM fails outright with "attempt to
     * write a readonly database". `PRAGMA wal_checkpoint` is accepted on that very same connection,
     * which is why the sibling `DatabaseDao.checkpoint()` works and hid this for so long.
     *
     * [execSQL] prepares and steps the statement without opening a transaction, which is required:
     * SQLite refuses VACUUM inside one. Do not wrap this call in [androidx.room.Transactor.withTransaction].
     */
    suspend fun vacuum() {
        useWriterConnection { it.execSQL("VACUUM") }
    }
}

// Room generates the actual objects (KSP, one per target).
@Suppress("KotlinNoActualForExpect")
expect object MusicDatabaseConstructor : RoomDatabaseConstructor<MusicDatabase> {
    override fun initialize(): MusicDatabase
}

expect fun getDatabaseBuilder(converters: Converters): RoomDatabase.Builder<MusicDatabase>

expect fun getDatabasePath(): String

/** Migration 33 to 34: one received play per videoId and playedAt, the longest kept, whatever
 * device id brought it. Desktop runs the same fold on open (`listen_received_once`). */
internal const val LISTENS_RECEIVED_ONCE =
    "DELETE FROM listens WHERE origin != '' AND id NOT IN (" +
        "SELECT id FROM (SELECT id, row_number() OVER (" +
        "PARTITION BY videoId, playedAt ORDER BY secs DESC, id DESC) AS n " +
        "FROM listens WHERE origin != '') WHERE n = 1)"
