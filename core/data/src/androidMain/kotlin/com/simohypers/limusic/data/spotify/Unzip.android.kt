package com.simohypers.limusic.data.spotify

import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

internal actual fun unzipEntries(
    bytes: ByteArray,
    wanted: (String) -> Boolean,
): Map<String, ByteArray> {
    val files = LinkedHashMap<String, ByteArray>()
    ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            if (wanted(entry.name)) files[entry.name] = zip.readBytes()
        }
    }
    return files
}
