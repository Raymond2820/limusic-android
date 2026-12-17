package com.simohypers.limusic.data.download

import kotlinx.coroutines.flow.SharedFlow

/**
 * What the iOS app shell needs from the download handler to keep downloads going in the
 * background: composeApp iosMain gets it by casting the [com.simohypers.limusic.domain.mediaservice.handler.DownloadHandler].
 */
interface BackgroundDownloads {
    /** Once per batch, when the queue runs dry (not when a pause or [setSuspended] idles it), like Android's notifyFinished. */
    val batchEnded: SharedFlow<DownloadBatch>

    /** True when the app's background time is up: in-flight downloads stop and keep their partial files; false goes on. */
    fun setSuspended(suspended: Boolean)
}

/** A finished batch: songs downloaded, songs that failed, and the titles of those that failed. */
data class DownloadBatch(
    val done: Int,
    val failed: Int,
    val failedTitles: List<String>,
)
