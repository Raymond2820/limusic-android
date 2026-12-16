package com.simohypers.limusic.viewModel

import com.simohypers.limusic.common.Config
import com.simohypers.limusic.expect.ui.PageFinishedDelegate
import com.simohypers.limusic.expect.ui.WebCookieJar
import com.simohypers.limusic.expect.ui.signInWebViewConfiguration
import com.simohypers.limusic.logger.Logger
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.UIKit.UIApplication
import platform.WebKit.WKWebView
import kotlin.time.Duration.Companion.seconds

/**
 * androidMain's session refresh on iOS: a hidden WKWebView on the sign-in view's cookie store and
 * user agent loads music.youtube.com, and YouTube's own page load is what makes Google hand out
 * the rotated cookies. It sits invisibly in the key window, as the PoToken minter's does, so
 * WebKit doesn't suspend the page's scripts.
 */
@OptIn(ExperimentalForeignApi::class)
internal actual suspend fun freshYouTubeJar(current: String): String? =
    withContext(Dispatchers.Main) {
        val account = sapisid(current) ?: return@withContext null
        val loaded = CompletableDeferred<Unit>()
        val delegate =
            PageFinishedDelegate { url -> if (url.startsWith(Config.YOUTUBE_MUSIC_MAIN_URL)) loaded.complete(Unit) }
        val web = WKWebView(frame = CGRectMake(0.0, 0.0, 1.0, 1.0), configuration = signInWebViewConfiguration())
        web.navigationDelegate = delegate
        web.alpha = 0.0
        web.userInteractionEnabled = false
        @Suppress("DEPRECATION")
        val window = UIApplication.sharedApplication.keyWindow
        if (window == null) Logger.w("Auth", "YouTube: no window for the session refresh, loading detached")
        window?.addSubview(web)
        try {
            web.loadRequest(NSURLRequest(uRL = NSURL(string = Config.YOUTUBE_MUSIC_MAIN_URL)))
            if (withTimeoutOrNull(45.seconds) { loaded.await() } == null) return@withContext null
            // Landing on the page and having rotated are not the same instant.
            repeat(8) {
                val jar = WebCookieJar.header(WebCookieJar.fresh(), Config.YOUTUBE_MUSIC_MAIN_URL)
                if (sapisid(jar) == account && !sameJar(jar, current)) return@withContext jar
                delay(500)
            }
            null
        } finally {
            web.stopLoading()
            if (web.navigationDelegate === delegate) web.navigationDelegate = null
            web.removeFromSuperview()
        }
    }
