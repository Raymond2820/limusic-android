package com.simohypers.limusic.kotlinytmusicscraper

import java.util.*

actual fun getCountry(): String = Locale.getDefault().country
actual fun getLanguage(): String = Locale.getDefault().language

actual fun isConnectFailure(e: Throwable): Boolean = e is java.net.ConnectException || e is java.net.UnknownHostException
