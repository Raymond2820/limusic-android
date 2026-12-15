package com.simohypers.limusic

import com.simohypers.limusic.domain.data.player.GenericMediaItem
import com.simohypers.limusic.domain.data.player.GenericMediaMetadata
import com.simohypers.limusic.domain.mediaservice.handler.MediaPlayerHandler
import com.simohypers.limusic.logger.Logger
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.mp.KoinPlatformTools
import platform.AVFAudio.AVAudioSession
import platform.Foundation.NSProcessInfo
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationState

private const val TAG = "BackgroundSelfTest"
private const val ENV = "LIMUSIC_SELFTEST_BACKGROUND"
private const val DEFAULT_VIDEO_ID = "dQw4w9WgXcQ"

/**
 * Plays a song, then logs the position every 5 s for 45 s. Send the app to the background while it runs
 * (e.g. `xcrun simctl launch booted com.apple.Preferences`); it passes when playback advanced at least 20 s
 * while the app was in the background. Logs `Background self-test: ...` to app.log.
 * `SIMCTL_CHILD_LIMUSIC_SELFTEST_BACKGROUND=1 xcrun simctl launch booted com.raymond.limusic` (or `=<videoId>`).
 */
@OptIn(DelicateCoroutinesApi::class)
internal fun maybeSelfTestBackground() {
    val value = NSProcessInfo.processInfo.environment[ENV] as? String ?: return
    val videoId = value.takeIf { it.length == 11 } ?: DEFAULT_VIDEO_ID
    GlobalScope.launch(Dispatchers.Main) {
        delay(3_000) // the PoToken WebView needs the first window
        val player = KoinPlatformTools.defaultContext().get().get<MediaPlayerHandler>().player
        player.setMediaItem(GenericMediaItem(videoId, videoId, GenericMediaMetadata(title = "self-test")))
        player.play()
        val started =
            withTimeoutOrNull(60_000) {
                while (!player.isPlaying) delay(100)
                true
            } ?: false
        if (!started) {
            Logger.i(TAG, "Background self-test: FAIL (never started playing)")
            return@launch
        }
        val session = AVAudioSession.sharedInstance()
        Logger.i(TAG, "Background self-test: playing; session category ${session.category}, mode ${session.mode}")
        var backgroundMs = 0L
        var lastPos = player.currentPosition
        repeat(9) {
            delay(5_000)
            val pos = player.currentPosition
            val background = UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateBackground
            if (background && player.isPlaying) backgroundMs += pos - lastPos
            lastPos = pos
            Logger.i(TAG, "Background self-test: pos $pos ms, playing ${player.isPlaying}, background $background")
        }
        Logger.i(TAG, "Background self-test: ${if (backgroundMs >= 20_000) "PASS" else "FAIL"} ($backgroundMs ms played in the background)")
    }
}
