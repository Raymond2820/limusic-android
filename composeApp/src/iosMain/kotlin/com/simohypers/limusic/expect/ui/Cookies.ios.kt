package com.simohypers.limusic.expect.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitView
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSDate
import platform.Foundation.NSHTTPCookie
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.timeIntervalSinceNow
import platform.UIKit.UIDevice
import platform.WebKit.WKHTTPCookieStore
import platform.WebKit.WKHTTPCookieStoreObserverProtocol
import platform.WebKit.WKNavigation
import platform.WebKit.WKNavigationDelegateProtocol
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import platform.WebKit.WKWebsiteDataStore
import platform.WebKit.WKWebsiteDataTypeCookies
import platform.darwin.NSObject
import kotlin.coroutines.resume

/**
 * The sign-in web view's cookies: WKWebsiteDataStore's default (persistent) store, iOS's
 * counterpart of Android's CookieManager, so the Google session outlives the screen as it does
 * there. Cookie values are credentials: nothing here logs them.
 */
actual fun createWebViewCookieManager(): WebViewCookieManager =
    object : WebViewCookieManager {
        // The store only answers asynchronously (on the main thread), so this reads the last
        // snapshot and asks for a newer one; LogInScreen polls, so the next look is current.
        override fun getCookie(url: String): String = WebCookieJar.header(url).also { WebCookieJar.refresh {} }

        override fun removeAllCookies(done: () -> Unit) = WebCookieJar.clear(done)
    }

@OptIn(ExperimentalForeignApi::class)
@Composable
actual fun PlatformWebView(
    state: MutableState<WebViewState>,
    initUrl: String,
    aboveContent: @Composable (BoxScope.() -> Unit),
    onPageFinished: (String) -> Unit,
) {
    val finished by rememberUpdatedState(onPageFinished)
    // WKWebView holds its navigation delegate weakly: the composition keeps it alive.
    val delegate = remember { PageFinishedDelegate { url -> finished(url) } }
    Box {
        UIKitView(
            factory = {
                WebCookieJar.watch()
                WKWebView(frame = CGRectMake(0.0, 0.0, 0.0, 0.0), configuration = signInWebViewConfiguration()).apply {
                    navigationDelegate = delegate
                    loadRequest(NSURLRequest(uRL = NSURL(string = initUrl)))
                }
            },
            modifier = Modifier.fillMaxSize(),
            onRelease = { view ->
                view.stopLoading()
                view.navigationDelegate = null
            },
        )
        aboveContent()
    }
}

/**
 * The sign-in web view and the hidden session refresh share this, so Google only ever sees one
 * browser. Android's WebView sends its default user agent, which says Mobile Safari; WKWebView's
 * default leaves out the `Version/… Safari/…` part, and Google may then call the browser not
 * secure. Naming the application part as Safari does makes the whole string Safari's own.
 */
internal fun signInWebViewConfiguration(): WKWebViewConfiguration =
    WKWebViewConfiguration().apply {
        websiteDataStore = WKWebsiteDataStore.defaultDataStore()
        applicationNameForUserAgent = safariApplicationName()
    }

private fun safariApplicationName(): String {
    val parts = UIDevice.currentDevice.systemVersion.split('.')
    return "Version/${parts[0]}.${parts.getOrElse(1) { "0" }} Mobile/15E148 Safari/604.1"
}

/** Calls [onFinished] with the page's URL once a main-frame load ends and the cookie snapshot is current. */
internal class PageFinishedDelegate(
    private val onFinished: (String) -> Unit,
) : NSObject(),
    WKNavigationDelegateProtocol {
    @ObjCSignatureOverride
    override fun webView(
        webView: WKWebView,
        didFinishNavigation: WKNavigation?,
    ) {
        val url = webView.URL?.absoluteString ?: return
        WebCookieJar.refresh { onFinished(url) }
    }
}

/** Main thread only, like WKHTTPCookieStore's own callbacks. */
internal object WebCookieJar {
    private val store: WKHTTPCookieStore get() = WKWebsiteDataStore.defaultDataStore().httpCookieStore
    private var snapshot: List<NSHTTPCookie> = emptyList()
    private var watching = false

    // The store doesn't retain its observers.
    private val observer =
        object : NSObject(), WKHTTPCookieStoreObserverProtocol {
            override fun cookiesDidChangeInCookieStore(cookieStore: WKHTTPCookieStore) = refresh {}
        }

    fun watch() {
        if (watching) return
        watching = true
        store.addObserver(observer)
        refresh {}
    }

    fun refresh(done: () -> Unit) =
        store.getAllCookies { all ->
            snapshot = all.orEmpty().filterIsInstance<NSHTTPCookie>()
            done()
        }

    suspend fun fresh(): List<NSHTTPCookie> =
        suspendCancellableCoroutine { cont ->
            refresh { if (cont.isActive) cont.resume(snapshot) }
        }

    fun clear(done: () -> Unit) =
        WKWebsiteDataStore.defaultDataStore().removeDataOfTypes(
            setOf(WKWebsiteDataTypeCookies),
            modifiedSince = NSDate.dateWithTimeIntervalSince1970(0.0),
        ) {
            snapshot = emptyList()
            done()
        }

    fun header(url: String): String = header(snapshot, url)

    /** The `Cookie` header a request to [url] would carry, as Android's CookieManager.getCookie gives it. */
    fun header(
        cookies: List<NSHTTPCookie>,
        url: String,
    ): String {
        val target = NSURL(string = url)
        val host = target.host?.lowercase() ?: return ""
        val path = target.path?.ifEmpty { null } ?: "/"
        val https = target.scheme == "https"
        return cookies
            .filter { cookie ->
                val domain = cookie.domain.lowercase()
                val domainOk =
                    if (domain.startsWith(".")) host == domain.drop(1) || host.endsWith(domain) else host == domain
                val expiry = cookie.expiresDate
                domainOk &&
                    path.startsWith(cookie.path) &&
                    (https || !cookie.isSecure()) &&
                    (expiry == null || expiry.timeIntervalSinceNow > 0)
            }.sortedByDescending { it.path.length }
            .joinToString("; ") { "${it.name}=${it.value}" }
    }
}
