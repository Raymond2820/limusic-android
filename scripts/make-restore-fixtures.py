#!/usr/bin/env python3
"""Backups for the 8.6 restore checks, built from Room's own schema files (core/data/schemas).

  limusic-v30.backup     database version 30 (what Limusic shipped before the listening log), with rows that
                         the 30 -> 34 migrations touch, a made-up signed-in account ("account B") and settings
  limusic-newer.backup   a version-34 database that says it is version 35 (made by a newer Limusic)
  limusic-damaged.backup a valid zip whose version-34 database has a damaged page in the middle

Entries are in Android's order (settings first) and deflated like java.util.zip, so they also stand in for a backup
made off the iPhone. Every cookie value is made up. Run from anywhere; writes into core/data/src/iosTest/resources/backups.
"""
import json
import os
import sqlite3
import tempfile
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SCHEMAS = os.path.join(ROOT, "core/data/schemas/com.simohypers.limusic.data.db.MusicDatabase")
OUT = os.path.join(ROOT, "core/data/src/iosTest/resources/backups")

# Made-up account B (the backup's). The self-test plants a different made-up account A in the web view.
ACCOUNT_B = "LmMadeUpAccountB0000/backup"
COOKIE_B = f"SAPISID={ACCOUNT_B}; __Secure-3PAPISID={ACCOUNT_B}; SID=lm-made-up-sid-b"
TIME = (2025, 11, 2, 10, 30, 0)  # zip entry time: the restore's confirmation shows it
MILLIS = 1762079400000


def create(path, version, user_version=None):
    schema = json.load(open(os.path.join(SCHEMAS, f"{version}.json")))["database"]
    db = sqlite3.connect(path)
    db.execute("PRAGMA journal_mode = DELETE")
    for entity in schema["entities"]:
        table = entity["tableName"]
        db.execute(entity["createSql"].replace("${TABLE_NAME}", table))
        for index in entity.get("indices", []):
            db.execute(index["createSql"].replace("${TABLE_NAME}", table))
    for view in schema.get("views", []):
        db.execute(view["createSql"].replace("${VIEW_NAME}", view["viewName"]))
    for query in schema["setupQueries"]:
        db.execute(query)
    db.execute(f"PRAGMA user_version = {user_version or version}")
    return db


def song(db, video_id, title, liked):
    db.execute(
        "INSERT INTO song (videoId, albumId, albumName, artistId, artistName, duration, durationSeconds, isAvailable, "
        "isExplicit, likeStatus, thumbnails, title, videoType, category, resultType, liked, totalPlayTime, "
        "downloadState, favoriteAt, downloadedAt, inLibrary) VALUES (?, NULL, 'Old Album', NULL, ?, '3:21', 201, 1, "
        "0, ?, NULL, ?, 'MUSIC_VIDEO_TYPE_ATV', NULL, NULL, ?, 0, 0, ?, NULL, ?)",
        (video_id, '["Old Artist"]', "LIKE" if liked else "INDIFFERENT", title, int(liked), MILLIS if liked else None, MILLIS),
    )


def settings(entries):
    """DataStore's PreferenceMap: map<string, Value> preferences = 1; Value.string = 5."""

    def varint(n):
        out = b""
        while True:
            byte = n & 0x7F
            n >>= 7
            out += bytes([byte | (0x80 if n else 0)])
            if not n:
                return out

    def field(number, payload):
        return varint(number << 3 | 2) + varint(len(payload)) + payload

    body = b""
    for key, value in entries.items():
        body += field(1, field(1, key.encode()) + field(2, field(5, value.encode())))
    return body


def archive(name, db_path, settings_bytes):
    target = os.path.join(OUT, name)
    with zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr(zipfile.ZipInfo("settings.preferences_pb", TIME), settings_bytes, zipfile.ZIP_DEFLATED)
        info = zipfile.ZipInfo("Music Database", TIME)
        info.compress_type = zipfile.ZIP_DEFLATED
        with open(db_path, "rb") as f:
            z.writestr(info, f.read())
    print(target, os.path.getsize(target), "bytes")


def v30(work):
    path = os.path.join(work, "v30.db")
    db = create(path, 30)
    song(db, "LmOld30Sg1", "Old backup song 1", True)
    song(db, "LmOld30Sg2", "Old backup song 2", True)
    song(db, "LmOld30Sg3", "Old backup song 3", False)
    for pid, title in ((1, "Old backup v30 A"), (2, "Old backup v30 B")):
        db.execute(
            "INSERT INTO local_playlist (id, title, thumbnail, inLibrary, downloadedAt, downloadState, youtubePlaylistId, "
            "youtube_sync_state, tracks) VALUES (?, ?, NULL, ?, NULL, 0, NULL, 0, NULL)",
            (pid, title, MILLIS),
        )
    for pid, sid, pos in ((1, "LmOld30Sg1", 0), (1, "LmOld30Sg2", 1), (1, "LmOld30Sg3", 2), (2, "LmOld30Sg2", 0)):
        db.execute("INSERT INTO pair_song_local_playlist (playlistId, songId, position, inPlaylist) VALUES (?, ?, ?, ?)", (pid, sid, pos, MILLIS))
    # 31 -> 32 gives these an `at` from their rowid: the order must survive.
    for query in ("old search first", "old search second", "old search third"):
        db.execute("INSERT INTO search_history (query) VALUES (?)", (query,))
    db.execute(
        "INSERT INTO lyrics (videoId, error, lines, syncType, provider, fetchedAt, offsetMs, pinned, limusicId) "
        "VALUES ('LmOld30Sg1', 0, NULL, 'UNSYNCED', 'limusic', ?, 0, 0, 'lm-old-30')",
        (MILLIS,),
    )
    # SimpMusic's play table: 30 -> 31 drops it.
    for i in range(2):
        db.execute(
            "INSERT INTO playback_event (timestamp, videoId, albumBrowseId, durationSecond, listenedSecond) VALUES (?, 'LmOld30Sg1', NULL, 201, 150)",
            (MILLIS + i,),
        )
    db.execute(
        "INSERT INTO GoogleAccountEntity (email, name, thumbnailUrl, pageId, authUser, cache, isUsed, netscapeCookie) "
        "VALUES ('@lm-made-up-account-b', 'Made-up account B', '', NULL, 0, ?, 1, NULL)",
        (COOKIE_B,),
    )
    db.commit()
    db.close()
    archive("limusic-v30.backup", path, settings({"cookie": COOKIE_B, "restore_selftest_marker": "v30"}))


def newer(work):
    path = os.path.join(work, "newer.db")
    db = create(path, 34, user_version=35)
    song(db, "LmNewer35S", "Newer backup song", True)
    db.commit()
    db.close()
    archive("limusic-newer.backup", path, settings({"restore_selftest_marker": "newer"}))


def damaged(work):
    path = os.path.join(work, "damaged.db")
    db = create(path, 34)
    for i in range(600):
        song(db, f"LmDamage{i:03d}", f"Damaged backup song {i} " + "x" * 80, False)
    db.commit()
    page_size = db.execute("PRAGMA page_size").fetchone()[0]
    pages = db.execute("PRAGMA page_count").fetchone()[0]
    db.close()
    with open(path, "r+b") as f:
        # The songs went in last, so the pages near the end are their table's leaves: integrity_check reports
        # them, while the schema pages still open.
        f.seek(page_size * (pages - 4))
        f.write(b"\xa5" * page_size)
    check = sqlite3.connect(path)
    result = check.execute("PRAGMA integrity_check").fetchone()[0]
    check.close()
    assert result != "ok", "the damaged page went unnoticed"
    archive("limusic-damaged.backup", path, settings({"restore_selftest_marker": "damaged"}))


if __name__ == "__main__":
    os.makedirs(OUT, exist_ok=True)
    with tempfile.TemporaryDirectory() as work:
        v30(work)
        newer(work)
        damaged(work)
