package com.simohypers.limusic

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import com.simohypers.limusic.data.backup.IosBackup
import com.simohypers.limusic.data.backup.LaunchRestore
import com.simohypers.limusic.data.backup.RestoreAtLaunch
import com.simohypers.limusic.data.db.MusicDatabase
import com.simohypers.limusic.expect.showAlert
import com.simohypers.limusic.expect.showFinalAlert
import com.simohypers.limusic.expect.topViewController
import com.simohypers.limusic.logger.Logger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import limusic.composeapp.generated.resources.Res
import limusic.composeapp.generated.resources.ok
import limusic.composeapp.generated.resources.restore_check_failed_message
import limusic.composeapp.generated.resources.restore_close_app
import limusic.composeapp.generated.resources.restore_failed
import limusic.composeapp.generated.resources.restore_finished_message
import limusic.composeapp.generated.resources.restore_finished_title
import limusic.composeapp.generated.resources.restore_undone_message
import limusic.composeapp.generated.resources.restore_undone_title
import org.jetbrains.compose.resources.getString
import org.koin.mp.KoinPlatformTools
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSThread
import platform.posix.abort
import platform.posix.exit

/**
 * 8.5b, design §5 phase B: [beforeKoin] applies a staged restore (or rolls back one the last launch didn't finish)
 * before Koin opens the database and DataStore; [afterKoin] checks the restored data opens and tells the user.
 */
internal object RestoreLaunch {
    private const val TAG = "Restore"
    private const val CRASH_ENV = "LIMUSIC_RESTORE_CRASH_AFTER_SWAP"

    var result: LaunchRestore = LaunchRestore.NONE
        private set

    /** True or false once an applied restore was confirmed or not; null when there was nothing to confirm. */
    val confirmed = CompletableDeferred<Boolean?>()

    fun beforeKoin() {
        result =
            RestoreAtLaunch.run(
                afterSwap = {
                    if (NSProcessInfo.processInfo.environment[CRASH_ENV] != null) {
                        Logger.w(TAG, "restore: $CRASH_ENV set, aborting right after the swap")
                        NSThread.sleepForTimeInterval(0.5)
                        abort()
                    }
                },
            )
    }

    @OptIn(DelicateCoroutinesApi::class)
    fun afterKoin() {
        when (result) {
            LaunchRestore.NONE -> confirmed.complete(null)
            LaunchRestore.UNDONE -> {
                confirmed.complete(null)
                GlobalScope.launch(Dispatchers.Default) {
                    alertWhenShown(getString(Res.string.restore_undone_title), getString(Res.string.restore_undone_message))
                }
            }
            LaunchRestore.APPLIED ->
                GlobalScope.launch(Dispatchers.Default) {
                    val ok =
                        RestoreAtLaunch.confirm {
                            val koin = KoinPlatformTools.defaultContext().get()
                            val tables = IosBackup.tableCounts(koin.get<MusicDatabase>())
                            koin.get<DataStore<Preferences>>().data.first()
                            Logger.i(TAG, "restore: the restored data opens (${tables.size} tables, ${tables.values.sum()} rows)")
                        }
                    confirmed.complete(ok)
                    if (ok) {
                        alertWhenShown(getString(Res.string.restore_finished_title), getString(Res.string.restore_finished_message))
                    } else {
                        awaitWindow()
                        showFinalAlert(
                            getString(Res.string.restore_failed),
                            getString(Res.string.restore_check_failed_message),
                            getString(Res.string.restore_close_app),
                        ) {
                            Logger.i(TAG, "restore: closing Limusic to roll back at the next launch")
                            NSThread.sleepForTimeInterval(0.5)
                            exit(0)
                        }
                    }
                }
        }
    }

    private suspend fun alertWhenShown(
        title: String,
        message: String,
    ) {
        awaitWindow()
        showAlert(title, message, getString(Res.string.ok))
    }

    /** startLimusic runs before the first window: wait (up to 30 s) for a view controller to show an alert on. */
    private suspend fun awaitWindow() {
        repeat(120) {
            if (withContext(Dispatchers.Main) { topViewController() } != null) return
            delay(250)
        }
    }
}
