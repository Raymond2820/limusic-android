package com.simohypers.limusic

import com.simohypers.limusic.data.mediaservice.NowPlayingCenter
import com.simohypers.limusic.data.mediaservice.NowPlayingCenter.Command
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
import platform.MediaPlayer.MPMediaItemPropertyArtist
import platform.MediaPlayer.MPMediaItemPropertyArtwork
import platform.MediaPlayer.MPMediaItemPropertyPlaybackDuration
import platform.MediaPlayer.MPMediaItemPropertyTitle
import platform.MediaPlayer.MPNowPlayingInfoPropertyElapsedPlaybackTime
import platform.MediaPlayer.MPNowPlayingInfoPropertyPlaybackRate
import platform.Foundation.NSProcessInfo

private const val TAG = "NowPlayingSelfTest"
private const val ENV = "LIMUSIC_SELFTEST_NOWPLAYING"

/**
 * Lock screen self-test (4.4): queues two songs through the handler, then checks what
 * MPNowPlayingInfoCenter shows and drives the same code the remote commands run: pause, play,
 * seek to 60 s, next, previous. Logs `Now playing self-test: PASS/FAIL` to app.log.
 * `SIMCTL_CHILD_LIMUSIC_SELFTEST_NOWPLAYING=1 xcrun simctl launch booted com.raymond.limusic`.
 * The app stays playing afterwards, so Control Center can be checked by hand.
 */
@OptIn(DelicateCoroutinesApi::class)
internal fun maybeSelfTestNowPlaying() {
    NSProcessInfo.processInfo.environment[ENV] as? String ?: return
    GlobalScope.launch(Dispatchers.Main) {
        delay(3_000) // the PoToken WebView needs the first window
        val koin = KoinPlatformTools.defaultContext().get()
        val handler = koin.get<MediaPlayerHandler>()
        val center = koin.get<NowPlayingCenter>()
        val player = handler.player
        val failures = mutableListOf<String>()

        suspend fun waitFor(
            what: String,
            ms: Long = 60_000,
            check: () -> Boolean,
        ) {
            val ok = withTimeoutOrNull(ms) { while (!check()) delay(100); true } ?: false
            if (!ok) failures += what
        }

        fun info(): Map<Any?, *> = center.currentInfo() ?: emptyMap<Any?, Any?>()

        fun log(step: String) {
            val i = info()
            Logger.i(
                TAG,
                "Now playing self-test: $step: title ${i[MPMediaItemPropertyTitle]}, artist ${i[MPMediaItemPropertyArtist]}, " +
                    "duration ${i[MPMediaItemPropertyPlaybackDuration]}, elapsed ${i[MPNowPlayingInfoPropertyElapsedPlaybackTime]}, " +
                    "rate ${i[MPNowPlayingInfoPropertyPlaybackRate]}, artwork ${i[MPMediaItemPropertyArtwork] != null}",
            )
        }

        fun rate() = (info()[MPNowPlayingInfoPropertyPlaybackRate] as? Number)?.toDouble()

        fun elapsed() = (info()[MPNowPlayingInfoPropertyElapsedPlaybackTime] as? Number)?.toDouble() ?: -1.0

        val songs =
            listOf(
                GenericMediaItem("dQw4w9WgXcQ", "dQw4w9WgXcQ", GenericMediaMetadata("Never Gonna Give You Up", "Rick Astley", artworkUri = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg")),
                GenericMediaItem("kJQP7kiw5Fk", "kJQP7kiw5Fk", GenericMediaMetadata("Despacito", "Luis Fonsi", artworkUri = "https://i.ytimg.com/vi/kJQP7kiw5Fk/hqdefault.jpg")),
            )
        player.setQueue(songs, currentIndex = 0, playWhenReady = true)
        waitFor("playing") { player.isPlaying }
        waitFor("rate 1 shown") { rate() == 1.0 }
        waitFor("title shown") { info()[MPMediaItemPropertyTitle] == "Never Gonna Give You Up" }
        waitFor("duration shown") { ((info()[MPMediaItemPropertyPlaybackDuration] as? Number)?.toDouble() ?: 0.0) > 0 }
        waitFor("artwork shown", 30_000) { info()[MPMediaItemPropertyArtwork] != null }
        log("playing")

        center.run(Command.Pause)
        waitFor("paused") { !player.isPlaying && rate() == 0.0 }
        log("paused")
        center.run(Command.Toggle)
        waitFor("resumed") { player.isPlaying && rate() == 1.0 }
        center.seekTo(60_000)
        waitFor("seek shown") { elapsed() in 59.5..62.0 }
        log("seeked")

        center.run(Command.Next)
        waitFor("next song shown") { info()[MPMediaItemPropertyTitle] == "Despacito" }
        waitFor("next playing") { player.isPlaying && player.currentMediaItem?.mediaId == "kJQP7kiw5Fk" }
        log("next")
        // Early in the song, previous goes back a track rather than restarting it.
        center.run(Command.Previous)
        waitFor("previous song shown") { info()[MPMediaItemPropertyTitle] == "Never Gonna Give You Up" }
        waitFor("previous playing") { player.isPlaying }
        // The player reports playing and ready on its 250 ms poll, so the lock screen catches up a moment later.
        waitFor("previous rate and duration shown", 10_000) {
            rate() == 1.0 && ((info()[MPMediaItemPropertyPlaybackDuration] as? Number)?.toDouble() ?: 0.0) > 0
        }
        log("previous")

        Logger.i(TAG, "Now playing self-test: ${if (failures.isEmpty()) "PASS" else "FAIL ($failures)"}")
    }
}
