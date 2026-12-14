package com.simohypers.limusic.data.repository

import com.simohypers.limusic.domain.data.model.cookie.CookieItem
import com.simohypers.limusic.logger.Logger

// iOS: proxy auth would go through the Darwin engine's NSURLSession config; not supported yet, so no-op.
actual fun setProxyAuthenticator(username: String, password: String) {
    Logger.w("CommonRepositoryImpl", "setProxyAuthenticator: not supported on iOS yet")
}

actual fun clearProxyAuthenticator() {}

// iOS: WKWebView cookies come with sign-in (phase 5.1). Same result as Android's failure path.
actual fun getCookies(url: String, packageName: String): CookieItem = CookieItem(url, emptyList())
