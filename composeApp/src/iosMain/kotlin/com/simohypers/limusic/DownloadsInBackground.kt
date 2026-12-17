package com.simohypers.limusic

import com.simohypers.limusic.common.AppVisible
import com.simohypers.limusic.data.download.BackgroundDownloads
import com.simohypers.limusic.data.download.DownloadBatch
import com.simohypers.limusic.domain.data.model.download.DownloadQueue
import com.simohypers.limusic.domain.mediaservice.handler.DownloadHandler
import com.simohypers.limusic.logger.Logger
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import limusic.composeapp.generated.resources.Res
import limusic.composeapp.generated.resources.download_progress_short
import limusic.composeapp.generated.resources.downloading
import limusic.composeapp.generated.resources.downloads_failed_count
import limusic.composeapp.generated.resources.downloads_failed_more_count
import limusic.composeapp.generated.resources.downloads_finished_count
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString
import org.koin.mp.KoinPlatformTools
import platform.BackgroundTasks.BGContinuedProcessingTask
import platform.BackgroundTasks.BGContinuedProcessingTaskRequest
import platform.BackgroundTasks.BGContinuedProcessingTaskRequestSubmissionStrategy
import platform.BackgroundTasks.BGTaskScheduler
import platform.Foundation.NSBundle
import platform.Foundation.NSClassFromString
import platform.Foundation.NSError
import platform.Foundation.NSProcessInfo
import platform.UIKit.UIApplication
import platform.UIKit.UIBackgroundTaskIdentifier
import platform.UIKit.UIBackgroundTaskInvalid
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNUserNotificationCenter

private const val TAG = "BackgroundDownloads"
private const val TASK_SUFFIX = ".downloads"
private const val NOTIFICATION_ID = "downloads-finished"
private const val MAX_FAILED_TITLES = 5

// Self-tests: skip the continued processing task, so the UIKit fallback runs.
private const val FALLBACK_ENV = "LIMUSIC_BACKGROUND_FALLBACK"

/**
 * Keeps iOS downloads going with the app out of sight, the counterpart of Android's foreground
 * DownloadService, and posts the finish notification (Android's notifyFinished: songs downloaded,
 * songs that failed).
 *
 * While downloads run with the app in front, a continued processing task (iOS 26+,
 * BGContinuedProcessingTask) is asked for: iOS shows its progress outside the app and keeps the
 * app running in the background until the queue is done, the user stops it there, or the system
 * needs the resources. It needs the identifier `<bundle id>.downloads` in Info.plist's
 * BGTaskSchedulerPermittedIdentifiers; when that is missing (an older iOS, a re-signed bundle id)
 * or iOS declines, a UIKit background task stands in on leaving the app, worth about 30 s.
 * Either way, when the time is up the queue is held ([BackgroundDownloads.setSuspended]): what is
 * in flight stops, keeps its partial file and goes on once the app is in front again. With audio
 * playing the app keeps running anyway (background audio mode), and so do the downloads.
 *
 * All state is touched on the main thread.
 */
@OptIn(ExperimentalForeignApi::class, DelicateCoroutinesApi::class)
internal object DownloadsInBackground {
    private lateinit var downloads: BackgroundDownloads
    private var taskId: String? = null
    private var continued: BGContinuedProcessingTask? = null
    private var submitted = false
    private var uiTask: UIBackgroundTaskIdentifier = UIBackgroundTaskInvalid
    private var expired = false
    private var askedForNotifications = false

    fun start() {
        val handler = KoinPlatformTools.defaultContext().get().get<DownloadHandler>()
        downloads = handler as? BackgroundDownloads ?: return
        taskId = registerContinuedTask()
        GlobalScope.launch(Dispatchers.Main) {
            combine(handler.queue, AppVisible.state) { queue, visible -> queue to visible }.collect { (queue, visible) -> update(queue, visible) }
        }
        GlobalScope.launch(Dispatchers.Main) { downloads.batchEnded.collect(::notifyFinished) }
    }

    /** Whether any download can make progress now: not done, not paused, not waiting on a network or YouTube. */
    private fun working(queue: DownloadQueue) =
        queue.remaining > 0 && !queue.paused && !queue.offline && !queue.waitingForWifi && queue.blocked == null

    private suspend fun update(
        queue: DownloadQueue,
        visible: Boolean,
    ) {
        if (visible) {
            if (expired) {
                expired = false
                downloads.setSuspended(false)
            }
            endUiTask()
        }
        if (!working(queue)) {
            finishContinued(success = queue.remaining == 0)
            endUiTask()
            submitted = false
            return
        }
        if (visible) {
            askForNotifications()
            // Only from the front: iOS refuses a continued processing task asked for in the background.
            if (continued == null && !submitted) submitContinued(queue)
        } else if (continued == null && uiTask == UIBackgroundTaskInvalid && !expired) {
            beginUiTask()
        }
        continued?.let { task ->
            task.progress.totalUnitCount = 1000
            task.progress.completedUnitCount = (queue.progress * 1000).toLong()
            task.updateTitle(getString(Res.string.downloading), subtitle(queue))
        }
    }

    private suspend fun subtitle(queue: DownloadQueue): String {
        val settled = queue.done + queue.failed
        return getString(Res.string.download_progress_short, settled, settled + queue.remaining)
    }

    /** The identifier, once its launch handler is registered; null where iOS or the Info.plist won't have one. */
    private fun registerContinuedTask(): String? {
        if (NSProcessInfo.processInfo.environment[FALLBACK_ENV] != null) return null
        if (NSClassFromString("BGContinuedProcessingTaskRequest") == null) return null
        val id = (NSBundle.mainBundle.bundleIdentifier ?: return null) + TASK_SUFFIX
        // Registering an identifier the Info.plist doesn't permit raises an exception that would end the app.
        val permitted = NSBundle.mainBundle.objectForInfoDictionaryKey("BGTaskSchedulerPermittedIdentifiers") as? List<*>
        if (permitted?.contains(id) != true) {
            Logger.i(TAG, "No continued processing task: $id not in BGTaskSchedulerPermittedIdentifiers")
            return null
        }
        val registered =
            BGTaskScheduler.sharedScheduler.registerForTaskWithIdentifier(id, usingQueue = null) { task ->
                val processing = task as? BGContinuedProcessingTask ?: return@registerForTaskWithIdentifier
                processing.expirationHandler = {
                    // The user stopped it from the system's progress, or iOS needs the resources.
                    processing.setTaskCompletedWithSuccess(false)
                    GlobalScope.launch(Dispatchers.Main) {
                        if (continued !== processing) return@launch
                        continued = null
                        Logger.i(TAG, "Continued processing task expired")
                        if (!AppVisible.state.value) hold()
                    }
                }
                GlobalScope.launch(Dispatchers.Main) {
                    Logger.i(TAG, "Continued processing task running")
                    continued = processing
                    // The app went to the background before the task started: it takes over from the UIKit one.
                    endUiTask()
                    update(KoinPlatformTools.defaultContext().get().get<DownloadHandler>().queue.value, AppVisible.state.value)
                }
            }
        return id.takeIf { registered }
    }

    private suspend fun submitContinued(queue: DownloadQueue) {
        val id = taskId ?: return
        submitted = true
        val request = BGContinuedProcessingTaskRequest(identifier = id, title = getString(Res.string.downloading), subtitle = subtitle(queue))
        // Run now or not at all: a queued request could start after the downloads are done.
        request.strategy = BGContinuedProcessingTaskRequestSubmissionStrategy.BGContinuedProcessingTaskRequestSubmissionStrategyFail
        memScoped {
            val error = alloc<ObjCObjectVar<NSError?>>()
            if (BGTaskScheduler.sharedScheduler.submitTaskRequest(request, error.ptr)) {
                Logger.i(TAG, "Continued processing task asked for")
            } else {
                Logger.i(TAG, "Continued processing task refused (${error.value?.code}): the UIKit background task stands in")
            }
        }
    }

    private fun finishContinued(success: Boolean) {
        val task = continued ?: return
        continued = null
        task.progress.completedUnitCount = task.progress.totalUnitCount
        task.setTaskCompletedWithSuccess(success)
        Logger.i(TAG, "Continued processing task done (success $success)")
    }

    private fun beginUiTask() {
        val app = UIApplication.sharedApplication
        uiTask =
            app.beginBackgroundTaskWithName("downloads") {
                // Called on the main thread; the task must end here or iOS ends the app.
                Logger.i(TAG, "Background time up")
                endUiTask()
                hold()
            }
        Logger.i(TAG, "Background task begun (${app.backgroundTimeRemaining.toInt()} s left)")
    }

    private fun endUiTask() {
        if (uiTask == UIBackgroundTaskInvalid) return
        UIApplication.sharedApplication.endBackgroundTask(uiTask)
        uiTask = UIBackgroundTaskInvalid
    }

    private fun hold() {
        expired = true
        downloads.setSuspended(true)
    }

    /** Asked the first time downloads run with the app in front, so it comes with something the user did. */
    private fun askForNotifications() {
        if (askedForNotifications) return
        askedForNotifications = true
        UNUserNotificationCenter.currentNotificationCenter().requestAuthorizationWithOptions(UNAuthorizationOptionAlert) { granted, _ ->
            Logger.i(TAG, "Notifications ${if (granted) "allowed" else "not allowed"}")
        }
    }

    /** Only with the app out of sight: in front, the Downloads screen and the mini progress say it. */
    private suspend fun notifyFinished(batch: DownloadBatch) {
        if (AppVisible.state.value) return
        val title =
            listOfNotNull(
                batch.done.takeIf { it > 0 }?.let { getPluralString(Res.plurals.downloads_finished_count, it, it) },
                batch.failed.takeIf { it > 0 }?.let { getPluralString(Res.plurals.downloads_failed_count, it, it) },
            ).joinToString(" · ")
        val more = batch.failedTitles.size - MAX_FAILED_TITLES
        val body =
            (
                batch.failedTitles.take(MAX_FAILED_TITLES) +
                    listOfNotNull(more.takeIf { it > 0 }?.let { getPluralString(Res.plurals.downloads_failed_more_count, it, it) })
            ).joinToString(", ")
        val content =
            UNMutableNotificationContent().apply {
                setTitle(title)
                setBody(body)
            }
        // One identifier, so a newer batch's notification replaces the last one, as Android's fixed id does.
        val request = UNNotificationRequest.requestWithIdentifier(NOTIFICATION_ID, content, null)
        UNUserNotificationCenter.currentNotificationCenter().addNotificationRequest(request) { error ->
            Logger.i(TAG, if (error == null) "Finish notification posted (${batch.done} done, ${batch.failed} failed)" else "Finish notification failed (${error.code})")
        }
    }
}
