package com.simohypers.limusic.data.spotify

internal actual fun unzipEntries(
    bytes: ByteArray,
    wanted: (String) -> Boolean,
): Map<String, ByteArray> = TODO("iOS: unzip the Spotify data export (task 5.5)")
