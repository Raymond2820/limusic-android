package com.simohypers.limusic

import com.simohypers.limusic.data.download.BackgroundDownloads
import com.simohypers.limusic.domain.data.entities.DownloadState
import com.simohypers.limusic.domain.mediaservice.handler.DownloadHandler
import com.simohypers.limusic.domain.repository.SongRepository
import com.simohypers.limusic.logger.Logger
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.mp.KoinPlatformTools
import platform.Foundation.NSFileManager
import platform.Foundation.NSProcessInfo
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationState
import platform.UserNotifications.UNAuthorizationStatusAuthorized
import platform.UserNotifications.UNNotification
import platform.UserNotifications.UNUserNotificationCenter
import kotlin.coroutines.resume

private const val TAG = "DownloadBackgroundSelfTest"
private const val ENV = "LIMUSIC_SELFTEST_DOWNLOAD_BACKGROUND"
private const val FIRST = "dQw4w9WgXcQ"
private const val SECOND = "fJ9rUzIMcZQ"

/**
 * Downloads with the app out of sight (5.4c2). First the hold the app puts on the queue when its
 * background time is up: a download held mid-way writes nothing more, then goes on to the end once
 * let go. Then two songs queued with the app in front and held until it is in the background, where
 * they must finish, followed by the finish notification (checked only if notifications are allowed).
 * Send the app to the background when app.log says so (`xcrun simctl launch booted com.apple.Preferences`),
 * or run iosAppUITests' DownloadBackgroundUITests, which also allows notifications when asked.
 * Add `LIMUSIC_BACKGROUND_FALLBACK=1` to try the UIKit background task in place of the continued
 * processing task (the simulator refuses that one anyway). Logs `Download background self-test: ...`,
 * ending in PASS or FAIL. `SIMCTL_CHILD_LIMUSIC_SELFTEST_DOWNLOAD_BACKGROUND=1 xcrun simctl launch booted com.raymond.limusic`.
 */
@OptIn(DelicateCoroutinesApi::class, ExperimentalForeignApi::class)
internal fun maybeSelfTestDownloadBackground() {
    NSProcessInfo.processInfo.environment[ENV] as? String ?: return
    GlobalScope.launch(Dispatchers.Main) {
        delay(3_000) // the PoToken WebView needs the first window
        val koin = KoinPlatformTools.defaultContext().get()
        val downloads = koin.get<DownloadHandler>()
        val background = downloads as BackgroundDownloads
        val songs = koin.get<SongRepository>()
        val failures = mutableListOf<String>()
        val dir = "${appSupportDir()}/downloads"

        fun expect(
            ok: Boolean,
            what: String,
        ) {
            if (!ok) failures += what
            Logger.i(TAG, "Download background self-test: ${if (ok) "ok" else "FAIL"} $what (queue ${downloads.queue.value})")
        }

        suspend fun state(id: String) = songs.getSongById(id).firstOrNull()?.downloadState ?: DownloadState.STATE_NOT_DOWNLOADED

        suspend fun waitFor(
            timeoutMs: Long,
            check: suspend () -> Boolean,
        ) = withTimeoutOrNull(timeoutMs) {
            while (!check()) delay(250)
            true
        } ?: false

        fun size(path: String): Long =
            (NSFileManager.defaultManager.attributesOfItemAtPath(path, error = null)?.get("NSFileSize") as? Number)?.toLong() ?: 0L

        fun inBackground() = UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateBackground

        listOf(FIRST, SECOND).forEach(downloads::removeDownload)
        expect(waitFor(10_000) { state(FIRST) == DownloadState.STATE_NOT_DOWNLOADED && state(SECOND) == DownloadState.STATE_NOT_DOWNLOADED }, "both start not downloaded")

        // The hold: nothing more written while it lasts, then the rest.
        downloads.downloadTracks(listOf(selfTestSong(FIRST)))
        val part = "$dir/$FIRST.part"
        expect(waitFor(60_000) { size(part) >= 64 * 1024 }, "$FIRST under way (${size(part) / 1024} KB)")
        background.setSuspended(true)
        delay(1_000)
        val heldAt = size(part)
        delay(5_000)
        expect(size(part) == heldAt && state(FIRST) != DownloadState.STATE_DOWNLOADED, "held: nothing written in 5 s ($heldAt bytes)")
        background.setSuspended(false)
        expect(waitFor(120_000) { state(FIRST) == DownloadState.STATE_DOWNLOADED }, "$FIRST downloaded once let go")

        // Out of sight: queued in front, held there (a fast network finishes both in a second), let go
        // once the app is in the background, where both must finish.
        downloads.removeDownload(FIRST)
        expect(waitFor(10_000) { state(FIRST) == DownloadState.STATE_NOT_DOWNLOADED }, "$FIRST removed again")
        background.setSuspended(true)
        downloads.downloadTracks(listOf(selfTestSong(FIRST), selfTestSong(SECOND)))
        Logger.i(TAG, "Download background self-test: queued 2 (held), send the app to the background now")
        expect(waitFor(60_000) { inBackground() }, "app in the background")
        expect(listOf(FIRST, SECOND).none { state(it) == DownloadState.STATE_DOWNLOADED }, "neither finished in front")
        delay(2_000)
        Logger.i(TAG, "Download background self-test: letting go, ${UIApplication.sharedApplication.backgroundTimeRemaining.toInt()} s of background time")
        background.setSuspended(false)
        listOf(FIRST, SECOND).forEach { id ->
            expect(waitFor(120_000) { state(id) == DownloadState.STATE_DOWNLOADED }, "$id downloaded")
            expect(inBackground(), "$id finished with the app in the background")
        }

        val center = UNUserNotificationCenter.currentNotificationCenter()
        val authorized =
            suspendCancellableCoroutine { cont ->
                center.getNotificationSettingsWithCompletionHandler { cont.resume(it?.authorizationStatus == UNAuthorizationStatusAuthorized) }
            }
        if (authorized) {
            val delivered =
                waitFor(10_000) {
                    suspendCancellableCoroutine { cont ->
                        center.getDeliveredNotificationsWithCompletionHandler { list ->
                            cont.resume(list.orEmpty().any { (it as? UNNotification)?.request?.identifier == "downloads-finished" })
                        }
                    }
                }
            expect(delivered, "finish notification delivered")
        } else {
            Logger.i(TAG, "Download background self-test: notifications not allowed, so the notification isn't checked")
        }
        Logger.i(TAG, "Download background self-test: ${if (failures.isEmpty()) "PASS" else "FAIL (${failures.joinToString("; ")})"}")
    }
}
