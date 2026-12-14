package com.simohypers.limusic.kotlinytmusicscraper.extractor

import com.simohypers.limusic.kotlinytmusicscraper.cipher.FaradayCipherEngine
import com.simohypers.limusic.kotlinytmusicscraper.cipher.InnerTubeLogLevel
import com.simohypers.limusic.kotlinytmusicscraper.cipher.InnerTubeLogger
import com.simohypers.limusic.ktorext.getEngine
import com.simohypers.limusic.logger.Logger
import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.Path.Companion.toPath
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSThread
import platform.Foundation.NSUserDomainMask
import kotlin.coroutines.CoroutineContext

private const val TAG = "Extractor"
private const val SELFTEST_VIDEO_ID = "dQw4w9WgXcQ"
private const val SELFTEST_VISITOR_DATA = "CgtzZWxmdGVzdHBvdA%3D%3D"
private const val JS_THREAD_STACK_BYTES: ULong = 33_554_432UL // 32 MB, as on Android

/**
 * iOS has neither PipePipe nor BravePipe, so this is only what YouTube.player's own stream chain
 * needs: the on-device cipher and PoTokens ([WebPoTokenMinter], in a hidden WKWebView). [logIn] has
 * nothing to set up, and live HLS comes from the `/player` response itself.
 */
actual class Extractor {
    private val poTokenMinter by lazy { WebPoTokenMinter() }

    actual fun init() {
        if (NSProcessInfo.processInfo.environment["LIMUSIC_SELFTEST_POT"] != null) selfTestPoToken()
    }

    actual fun logIn(cookie: String?) {}

    /** Same engine as Android's FaradayJsDecoder builds, on a big-stack thread of its own. */
    actual val cipher: FaradayCipherEngine by lazy {
        val saved = cacheDir()?.let { "$it/player_id.txt".toPath() }
        FaradayCipherEngine(
            HttpClient(getEngine()),
            LargeStackThreadDispatcher("QuickJs", JS_THREAD_STACK_BYTES),
            bridgedLogger,
            savedPlayerId = {
                saved?.let { path -> runCatching { FileSystem.SYSTEM.read(path) { readUtf8() }.trim() }.getOrNull() }
            },
            savePlayerId = { id -> saved?.let { path -> runCatching { FileSystem.SYSTEM.write(path) { writeUtf8(id) } } } },
        )
    }

    actual suspend fun webPoTokens(
        videoId: String,
        visitorData: String,
    ): WebPoTokens? = poTokenMinter.tokens(videoId, visitorData)

    actual fun webPoTokenRefused() = poTokenMinter.refused()

    /**
     * Mints a pair for a fixed song and logs it, so the minter can be checked before playback
     * exists: `SIMCTL_CHILD_LIMUSIC_SELFTEST_POT=1 xcrun simctl launch booted com.raymond.limusic`.
     */
    @OptIn(DelicateCoroutinesApi::class)
    private fun selfTestPoToken() {
        GlobalScope.launch {
            delay(3_000) // let the first window come up
            val tokens = webPoTokens(SELFTEST_VIDEO_ID, SELFTEST_VISITOR_DATA)
            Logger.i(TAG, "PoToken self-test: ${tokens?.let { "session ${it.session.length} chars, video ${it.video.length} chars" } ?: "no tokens"}")
        }
    }

    actual fun liveHlsUrl(videoId: String): String? = null
}

private fun cacheDir(): String? = NSSearchPathForDirectoriesInDomains(NSCachesDirectory, NSUserDomainMask, true).firstOrNull() as String?

/**
 * One NSThread with a [stackBytes] stack, running every task it is given in order.
 *
 * YouTube's n-transform recurses deep and QuickJS runs it on the native stack; an iOS secondary
 * thread gets 512 KB by default, and overrunning it crashes the app rather than raising a JS error.
 * Kotlin/Native's newSingleThreadContext cannot set a stack size, hence this.
 */
internal class LargeStackThreadDispatcher(
    name: String,
    stackBytes: ULong,
) : CoroutineDispatcher() {
    private val tasks = Channel<Runnable>(Channel.UNLIMITED)

    init {
        val thread = NSThread { runBlocking { for (task in tasks) task.run() } }
        thread.name = name
        thread.stackSize = stackBytes
        thread.start()
    }

    override fun dispatch(
        context: CoroutineContext,
        block: Runnable,
    ) {
        tasks.trySend(block)
    }
}

private val bridgedLogger =
    InnerTubeLogger { event ->
        val message = event.message + event.details.entries.joinToString(prefix = " [", postfix = "]") { "${it.key}=${it.value}" }
        when (event.level) {
            InnerTubeLogLevel.DEBUG -> Logger.d(TAG, message)
            InnerTubeLogLevel.INFO -> Logger.i(TAG, message)
            InnerTubeLogLevel.WARN -> Logger.w(TAG, message)
            InnerTubeLogLevel.ERROR -> Logger.e(TAG, message)
        }
    }
