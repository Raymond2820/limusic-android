package com.simohypers.limusic.data.spotify

/** The files in the zip [bytes] whose full entry name passes [wanted], in zip order, keyed by that name. */
internal expect fun unzipEntries(
    bytes: ByteArray,
    wanted: (String) -> Boolean,
): Map<String, ByteArray>
