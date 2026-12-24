#!/usr/bin/env python3
"""8.7: a made-up library and settings for the Android debug app on the emulator, before it makes a backup.

Usage, with the app stopped (`adb shell am force-stop com.limusic.android`), on copies pulled with
`adb exec-out run-as com.limusic.android cat ...`:

  seed-android-library.py <folder>

<folder> holds `Music Database` (with its -wal and -shm, if any) and `settings.preferences_pb`. The database is
checkpointed and gets the rows below; the settings get the entries below (appended: DataStore reads a PreferenceMap,
and none of these keys is there on a fresh install). Push both back, delete the app's -wal and -shm, and start it.
Signed out: no cookie, no account row. Every id and title is made up.
"""
import os
import sqlite3
import struct
import sys

MILLIS = 1766570400000  # 2025-12-24 10:00 UTC

SONGS = [  # videoId, title, artist, liked
    ("LmAndTrip01", "Android trip song 1", "Made-up Artist A", True),
    ("LmAndTrip02", "Android trip song 2", "Made-up Artist A", True),
    ("LmAndTrip03", "Android trip song 3", "Made-up Artist B", False),
    ("LmAndTrip04", "Android trip song 4", "Made-up Artist B", True),
    ("LmAndTrip05", "Android trip song 5", "Made-up Artist C", False),
]
PLAYLISTS = {"Android trip A": ["LmAndTrip01", "LmAndTrip03", "LmAndTrip05"], "Android trip B": ["LmAndTrip02", "LmAndTrip04"]}

# Value: boolean = 1, float = 2, integer = 3, long = 4, string = 5.
SETTINGS = [
    ("roundtrip_marker", 5, "android"),
    ("theme_mode", 5, "LIGHT"),
    ("normalize_volume", 5, "TRUE"),
    ("crossfade_duration", 3, 7000),
    ("home_limit", 3, 8),
    ("playback_speed", 2, 1.25),
]


def varint(n):
    out = b""
    while True:
        byte = n & 0x7F
        n >>= 7
        out += bytes([byte | (0x80 if n else 0)])
        if not n:
            return out


def field(number, wire, payload):
    if wire == 2:
        return varint(number << 3 | 2) + varint(len(payload)) + payload
    if wire == 5:
        return varint(number << 3 | 5) + payload
    return varint(number << 3) + varint(payload)


def value(kind, v):
    if kind == 5:
        return field(5, 2, v.encode())
    if kind == 2:
        return field(2, 5, struct.pack("<f", v))
    return field(kind, 0, int(v))


def seed_database(path):
    db = sqlite3.connect(path)
    db.execute("PRAGMA wal_checkpoint(TRUNCATE)")
    for video_id, title, artist, liked in SONGS:
        db.execute(
            "INSERT INTO song (videoId, albumId, albumName, artistId, artistName, duration, durationSeconds, isAvailable, "
            "isExplicit, likeStatus, thumbnails, title, videoType, category, resultType, liked, totalPlayTime, "
            "downloadState, favoriteAt, downloadedAt, inLibrary) VALUES (?, NULL, 'Made-up Album', NULL, ?, '3:30', 210, 1, "
            "0, ?, NULL, ?, 'MUSIC_VIDEO_TYPE_ATV', NULL, NULL, ?, 0, 0, ?, NULL, ?)",
            (video_id, f'["{artist}"]', "LIKE" if liked else "INDIFFERENT", title, int(liked), MILLIS if liked else None, MILLIS),
        )
    for title, songs in PLAYLISTS.items():
        cur = db.execute(
            "INSERT INTO local_playlist (title, thumbnail, inLibrary, downloadedAt, downloadState, youtubePlaylistId, "
            "youtube_sync_state, tracks) VALUES (?, NULL, ?, NULL, 0, NULL, 0, ?)",
            (title, MILLIS, "[" + ",".join(f'"{s}"' for s in songs) + "]"),
        )
        for position, song in enumerate(songs):
            db.execute(
                "INSERT INTO pair_song_local_playlist (playlistId, songId, position, inPlaylist) VALUES (?, ?, ?, ?)",
                (cur.lastrowid, song, position, MILLIS + position),
            )
    db.execute(
        "INSERT INTO artist (channelId, name, thumbnails, followed, followedAt, inLibrary) VALUES ('LmAndArtistA', 'Made-up Artist A', NULL, 1, ?, ?)",
        (MILLIS, MILLIS),
    )
    db.commit()
    db.execute("PRAGMA wal_checkpoint(TRUNCATE)")
    db.close()


def seed_settings(path):
    entries = b""
    for key, kind, v in SETTINGS:
        entries += field(1, 2, field(1, 2, key.encode()) + field(2, 2, value(kind, v)))
    with open(path, "ab") as f:
        f.write(entries)


if __name__ == "__main__":
    folder = sys.argv[1]
    seed_database(os.path.join(folder, "Music Database"))
    seed_settings(os.path.join(folder, "settings.preferences_pb"))
    print("seeded", folder)
