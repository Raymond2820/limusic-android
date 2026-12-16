package com.simohypers.limusic

import com.simohypers.limusic.domain.manager.DataStoreManager
import com.simohypers.limusic.domain.repository.StreamRepository
import com.simohypers.limusic.logger.Logger
import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.contentType
import io.ktor.utils.io.readRemaining
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.readByteArray
import org.koin.mp.KoinPlatformTools
import platform.AVFoundation.AVKeyValueStatusLoaded
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.duration
import platform.AVFoundation.playable
import platform.CoreMedia.CMTimeGetSeconds
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSURL
import kotlin.coroutines.resume
import kotlin.experimental.ExperimentalNativeApi

private const val TAG = "StreamSelfTest"
private const val ENV = "LIMUSIC_SELFTEST_STREAM"
private const val DEFAULT_VIDEO_ID = "dQw4w9WgXcQ"

/**
 * Resolves one song's audio the way the player will (StreamRepository.getStream: the client chain,
 * cipher, PoToken, AAC-only on iOS), then checks the URL really plays: googlevideo answers with an
 * MP4 file, and AVFoundation calls it playable. Before playback exists this is the only way to see it:
 * `SIMCTL_CHILD_LIMUSIC_SELFTEST_STREAM=1 xcrun simctl launch booted com.raymond.limusic`
 * (or `=<videoId>` for another song). Results go to app.log as `Stream self-test: ...`.
 */
@OptIn(DelicateCoroutinesApi::class, ExperimentalNativeApi::class)
internal fun maybeSelfTestStream() {
    val value = NSProcessInfo.processInfo.environment[ENV] as? String ?: return
    val videoId = value.takeIf { it.length == 11 } ?: DEFAULT_VIDEO_ID
    GlobalScope.launch {
        delay(3_000) // let the first window come up: the PoToken WebView needs it
        val koin = KoinPlatformTools.defaultContext().get()
        val streams = koin.get<StreamRepository>()
        val url =
            withTimeoutOrNull(60_000) {
                streams.getStream(koin.get<DataStoreManager>(), videoId, isDownloading = false, isVideo = false).first()
            }
        if (url == null) {
            Logger.e(TAG, "Stream self-test: $videoId resolved no URL")
            return@launch
        }
        val source = streams.getExtractSource(videoId, url)
        val query = url.substringAfter('?').split('&').associate { it.substringBefore('=') to it.substringAfter('=', "") }
        Logger.i(
            TAG,
            "Stream self-test: $videoId via $source, itag ${query["itag"]} ${query["mime"]}, pot ${if (query.containsKey("pot")) "yes" else "no"}" +
                ", n ${query["n"]?.length ?: 0} chars, host ${url.substringAfter("://").substringBefore('/')}",
        )
        // Signed and IP-bound, so only a debug build writes it out (as Android's debug logcat does).
        if (kotlin.native.Platform.isDebugBinary) Logger.i(TAG, "Stream self-test URL: $url")
        val head = probe(url)
        val asset = avPlayable(url)
        val ok = head.startsWith("HTTP 2") && head.contains("ftyp") && asset.startsWith("playable")
        Logger.i(TAG, "Stream self-test: ${if (ok) "PLAYABLE" else "NOT PLAYABLE"} ($head; AVURLAsset $asset)")
    }
}

/** The first 4 KB as the player would fetch them: status, type, and whether it starts as an MP4. */
private suspend fun probe(url: String): String =
    runCatching {
        HttpClient(Darwin).use { client ->
            client.prepareGet(url).execute { response ->
                val bytes = response.bodyAsChannel().readRemaining(4_096).readByteArray()
                val box = bytes.copyOfRange(4, minOf(8, bytes.size)).decodeToString()
                "HTTP ${response.status.value} ${response.contentType()} length ${response.headers["Content-Length"]}, box '$box'" +
                    if (box == "ftyp") " ftyp" else ""
            }
        }
    }.getOrElse { "request failed: $it" }

/** What AVFoundation makes of the URL: "playable, 212 s" or why not. */
@OptIn(ExperimentalForeignApi::class)
internal suspend fun avPlayable(url: String): String {
    val nsUrl = NSURL.URLWithString(url) ?: return "bad URL"
    val asset = AVURLAsset(uRL = nsUrl, options = null)
    return withTimeoutOrNull(30_000) {
        suspendCancellableCoroutine { cont ->
            asset.loadValuesAsynchronouslyForKeys(listOf("playable", "duration")) {
                val status = asset.statusOfValueForKey("playable", error = null)
                cont.resume(
                    when {
                        status != AVKeyValueStatusLoaded -> "did not load (status $status)"
                        asset.playable -> "playable, ${CMTimeGetSeconds(asset.duration).toInt()} s"
                        else -> "not playable"
                    },
                )
            }
        }
    } ?: "timed out"
}
