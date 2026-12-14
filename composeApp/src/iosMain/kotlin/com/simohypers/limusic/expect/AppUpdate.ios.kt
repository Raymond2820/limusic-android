package com.simohypers.limusic.expect

// The in-app updater is Android-only (APKs); out of scope on iOS.
actual val inAppUpdatesSupported: Boolean = false

actual fun preferredAbi(): String = ""

actual suspend fun downloadAndInstallApk(
    url: String,
    sha256: String,
    userAgent: String,
    onProgress: (Float) -> Unit,
): String? = null
