package com.simohypers.limusic.kotlinytmusicscraper

import platform.Foundation.NSLocale
import platform.Foundation.countryCode
import platform.Foundation.currentLocale
import platform.Foundation.languageCode

actual fun getCountry(): String = NSLocale.currentLocale.countryCode ?: ""

actual fun getLanguage(): String = NSLocale.currentLocale.languageCode

// Darwin surfaces failures as DarwinHttpRequestException, which has no connect-specific subtype.
actual fun isConnectFailure(e: Throwable): Boolean = false
