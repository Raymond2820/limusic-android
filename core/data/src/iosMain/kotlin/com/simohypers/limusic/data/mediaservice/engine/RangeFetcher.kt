package com.simohypers.limusic.data.mediaservice.engine

import com.simohypers.limusic.common.Connectivity
import com.simohypers.limusic.domain.data.player.PlaybackRefusals
import com.simohypers.limusic.logger.Logger
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * Where [RangeFetcher] puts the bytes of one file. Called from one coroutine at a time.
 */
internal interface RangeTarget {
    /** Bytes held so far: the next request starts here. */
    val position: Long

    /** Drops everything held (the server ignored the range, or the held bytes are no use): the next byte is the file's first. */
    fun restart()

    /** Bytes that follow what is held. */
    fun write(
        bytes: ByteArray,
        count: Int,
    )

    /** One answer is over, whole or cut off: keep what arrived. [total] is the file's length when known. */
    fun settle(total: Long?)
}

/**
 * The Range loop shared by downloads and the audio engine: asks for the file in chunks (their size from
 * [RangeFetcher.fetch]'s `chunkEnd`), retries a dropped connection from where it stopped, renews the URL once
 * on 403/410, starts over once on 416, and stops on 429 (`PlaybackRefusals`). Pulled out of
 * `IosDownloadHandler.fetch` (7.3) with the same behaviour.
 */
internal class RangeFetcher(
    private val http: HttpClient,
    private val tag: String,
) {
    /**
     * Fetches [id] from [url] into [target] until the file's end, and returns the URL that finished it.
     * [renew] gives a fresh URL after a 403/410 (once). [chunkEnd] gives the last byte of the next request
     * from (position, number of chunks answered so far, total if known); it may pass the file's end.
     * [until] stops once that many bytes are held (a prefetched head), the file unfinished; asked again after each
     * answer, so it can move as the file's layout becomes known.
     */
    suspend fun fetch(
        id: String,
        url: String,
        target: RangeTarget,
        renew: suspend () -> String,
        chunkEnd: (position: Long, step: Int, total: Long?) -> Long,
        onProgress: (position: Long, total: Long) -> Unit = { _, _ -> },
        until: (() -> Long)? = null,
    ): String {
        var url = url
        var renewed = false
        var total: Long? = null
        var position = target.position
        var attempt = 0
        var step = 0
        while ((total == null || position < total) && (until == null || position < until())) {
            val last = chunkEnd(position, step, total)
            val end = total?.let { minOf(last, it - 1) } ?: last
            val start = position
            val asked = end - start + 1
            val status =
                try {
                    http.prepareGet(url) { header(HttpHeaders.Range, "bytes=$position-$end") }.execute { response ->
                        val code = response.status
                        when {
                            code == HttpStatusCode.PartialContent -> {
                                total = totalFromContentRange(response.headers[HttpHeaders.ContentRange]) ?: total
                            }
                            code == HttpStatusCode.OK -> {
                                // The range was ignored: this is the whole file, so start it over.
                                target.restart()
                                position = 0
                                total = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                            }
                            else -> return@execute code
                        }
                        val channel = response.bodyAsChannel()
                        val buffer = ByteArray(64 * 1024)
                        try {
                            while (true) {
                                val read = channel.readAvailable(buffer)
                                if (read < 0) break
                                target.write(buffer, read)
                                position += read
                                total?.let { onProgress(position, it) }
                            }
                        } finally {
                            target.settle(total)
                        }
                        // No total given: a chunk short of what was asked for is the file's end.
                        if (total == null && (code == HttpStatusCode.OK || position - start < asked)) total = position
                        // An empty answer is a failure like a dropped connection, or this would loop.
                        if (position == start && position < (total ?: Long.MAX_VALUE)) throw EmptyResponseException(position)
                        code
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A dropped connection: what arrived is kept, and the next try goes on from there.
                    if (++attempt > MAX_RETRIES) throw e
                    Logger.i(tag, "$id: network error at $position, retry $attempt")
                    delay(RETRY_DELAY_MS * attempt)
                    position = target.position
                    continue
                }
            when (status) {
                HttpStatusCode.PartialContent, HttpStatusCode.OK -> {
                    attempt = 0
                    step++
                }
                HttpStatusCode.Forbidden, HttpStatusCode.Gone -> {
                    // The URL expired or was refused: one fresh lookup, then give up.
                    if (renewed) throw RangeException("HTTP ${status.value}")
                    renewed = true
                    url = renew()
                }
                HttpStatusCode.TooManyRequests -> {
                    PlaybackRefusals.block(PlaybackRefusals.RATE_LIMITED)
                    throw RangeException("HTTP 429")
                }
                HttpStatusCode.RequestedRangeNotSatisfiable -> {
                    // The held bytes are no use (a different file, or already whole): start over once.
                    if (position == 0L || renewed) throw RangeException("HTTP 416")
                    renewed = true
                    target.restart()
                    position = 0
                    total = null
                    step = 0
                }
                else -> throw RangeException("HTTP ${status.value}")
            }
        }
        return url
    }

    companion object {
        const val MAX_RETRIES = 3
        const val RETRY_DELAY_MS = 2_000L
    }
}

/** An answer with no bytes where some were due: counts as a network failure. */
internal class EmptyResponseException(
    position: Long,
) : Exception("Empty response at $position")

/** The server said no (its status in the message; never the URL, which has the listener's IP in it). */
internal class RangeException(
    message: String,
) : Exception(message)

/**
 * A failure the network caused, so worth trying again once one is back: no working network when
 * it failed, or a connection error, timeout or cut-off answer on the way (Ktor's and Darwin's are
 * kotlinx.io IOExceptions; a full disk is okio's and is not one).
 */
internal fun isNetworkFailure(error: Throwable): Boolean =
    !Connectivity.state.value.validated ||
        generateSequence(error) { it.cause }.take(8).any { it is kotlinx.io.IOException || it is EmptyResponseException }

private val RANGE_PARAM = Regex("([?&])range=\\d+-\\d*(&?)")

/** The URL without its `range=a-b` query parameter, so the Range header is the only one (as Android's ChunkedDataSource). */
internal fun withoutRangeParam(url: String): String = RANGE_PARAM.replace(url) { m -> if (m.groupValues[2].isNotEmpty()) m.groupValues[1] else "" }

/** The total in `bytes 0-4194303/7654321`, or null when absent or `*`. */
internal fun totalFromContentRange(value: String?): Long? = value?.substringAfterLast('/', "")?.toLongOrNull()
