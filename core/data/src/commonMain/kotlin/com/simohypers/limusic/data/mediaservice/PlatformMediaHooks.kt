package com.simohypers.limusic.data.mediaservice

/** Milliseconds on a monotonic clock that keeps counting in deep sleep (WatchTime intervals). */
internal expect fun elapsedRealtimeMs(): Long

/** True while the app's UI is in the foreground, so playback toasts are worth showing. */
internal expect fun isAppInForeground(): Boolean

/** Tells a system equalizer that [audioSessionId] opened or closed. No-op where there is none. */
internal expect fun sendEqualizerSessionBroadcast(
    open: Boolean,
    audioSessionId: Int,
)
