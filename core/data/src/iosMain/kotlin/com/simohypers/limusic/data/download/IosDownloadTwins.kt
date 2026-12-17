package com.simohypers.limusic.data.download

import com.simohypers.limusic.common.DownloadTwins
import com.simohypers.limusic.data.appSupportDir
import com.simohypers.limusic.logger.Logger
import kotlinx.coroutines.flow.update
import okio.FileSystem
import okio.Path.Companion.toPath

/**
 * [DownloadTwins] on iOS, kept in Application Support/download_twins.tsv (`<twin>\t<copy>` a line),
 * beside the downloads folder rather than in it, so a file listing there never takes it for a song.
 * The iOS counterpart of Android's DownloadFolder.twin/untwin. Loaded on first use: the player's
 * resolver and the download handler both go through [saved] or [load] before reading the map.
 * Written whole on every change (a library has a few hundred twins at most), through a temporary
 * file so a crash leaves the old list. Changed on the main thread only, like the handler's state.
 */
internal object IosDownloadTwins {
    private val fs = FileSystem.SYSTEM
    private val file by lazy { "${appSupportDir()}/download_twins.tsv".toPath() }

    init {
        DownloadTwins.map.value =
            runCatching {
                fs.read(file) { readUtf8() }
                    .lineSequence()
                    .mapNotNull { line -> line.split('\t').takeIf { it.size == 2 && it.none(String::isBlank) }?.let { it[0] to it[1] } }
                    .toMap()
            }.getOrDefault(emptyMap())
    }

    /** Fills [DownloadTwins.map] from disk, once. */
    fun load() = Unit

    /** The id whose download plays for [id]: its copy's for a twin, else its own. */
    fun saved(id: String): String = DownloadTwins.saved(id)

    /** Each twin (key) now plays its copy's download (value). */
    fun twin(pairs: Map<String, String>) {
        if (pairs.isEmpty()) return
        DownloadTwins.map.update { it + pairs }
        save()
    }

    fun untwin(ids: Collection<String>) {
        if (ids.isEmpty() || ids.none { it in DownloadTwins.map.value }) return
        DownloadTwins.map.update { it - ids.toSet() }
        save()
    }

    private fun save() {
        val text = DownloadTwins.map.value.entries.joinToString("") { (id, copy) -> "$id\t$copy\n" }
        val temp = "$file.tmp".toPath()
        runCatching {
            fs.write(temp) { writeUtf8(text) }
            fs.atomicMove(temp, file)
        }.onFailure { Logger.w("Download", "Twins not saved: ${it::class.simpleName}") }
    }
}
