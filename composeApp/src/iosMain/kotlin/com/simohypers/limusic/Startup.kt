package com.simohypers.limusic

import com.simohypers.limusic.common.AppIdentity
import com.simohypers.limusic.common.watchConnectivity
import com.simohypers.limusic.data.di.loader.loadAllModules
import com.simohypers.limusic.data.mediaservice.NowPlayingCenter
import com.simohypers.limusic.di.viewModelModule
import com.simohypers.limusic.domain.manager.DataStoreManager
import com.simohypers.limusic.expect.PlayerHaptics
import com.simohypers.limusic.data.backup.IosBackup
import com.simohypers.limusic.data.backup.IosRestore
import com.simohypers.limusic.expect.ui.PickedFiles
import com.simohypers.limusic.lastfm.configLastfm
import com.simohypers.limusic.logger.Logger
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.core.context.loadKoinModules
import org.koin.core.context.startKoin
import org.koin.mp.KoinPlatformTools
import platform.Foundation.NSBundle
import platform.UIKit.UIDevice
import kotlin.experimental.ExperimentalNativeApi

/**
 * The iOS counterpart of LimusicApplication.onCreate: file logging, Last.fm keys and Koin.
 * Called once from iOSApp.swift's `init`, before the first ComposeUIViewController.
 */
@OptIn(ExperimentalNativeApi::class)
fun startLimusic() {
    if (KoinPlatformTools.defaultContext().getOrNull() != null) return
    val bundle = NSBundle.mainBundle
    val bundleId = bundle.bundleIdentifier ?: "com.raymond.limusic"
    val versionName = bundle.objectForInfoDictionaryKey("CFBundleShortVersionString") as? String ?: BuildKonfig.versionName
    val isDebug = kotlin.native.Platform.isDebugBinary

    Logger.enableFileLogging("${appSupportDir()}/logs")
    Logger.i("App", "started $versionName${if (isDebug) " (debug build)" else ""} on iOS")
    // Offline, back online, Wi-Fi or cellular: retries, cover reloads and Wi-Fi only downloads read it.
    watchConnectivity()
    configLastfm(BuildKonfig.lastfmApiKey, BuildKonfig.lastfmSecret)
    // A restore staged by the last run is swapped in (or one it didn't finish rolled back) before anything opens.
    RestoreLaunch.beforeKoin()
    startKoin {
        loadAllModules(
            AppIdentity(
                applicationId = bundleId,
                versionName = versionName,
                platform = "iOS ${UIDevice.currentDevice.systemVersion}",
                isDevBuild = isDebug,
                lyricsServer = if (isDebug) BuildKonfig.lyricsServer else "",
            ),
        )
        loadKoinModules(viewModelModule)
    }
    // The restored database and settings must open, or the next launch rolls back.
    RestoreLaunch.afterKoin()
    // The "Haptic feedback" switch, read once here and then kept by Settings: taps read a field, so nothing
    // follows DataStore for it while music plays.
    readHapticsSetting()
    // MainActivity's onStart/onStop: the 50 ms position tick that lyrics follow needs it.
    trackAppVisibility()
    // Picked files left by an earlier run (a read that never came, a crash).
    PickedFiles.cleanStale()
    // A backup cut short by the app being killed leaves its work folder in Caches/backup.
    IosBackup.cleanStale()
    // A restore staged by a run killed before pending.json was written.
    IosRestore.cleanStale()
    maybePlacePickerFixture()
    // Android's foreground DownloadService: downloads go on out of sight, then the finish notification.
    DownloadsInBackground.start()
    // Android's MediaSession: lock screen, Control Center and headphone controls.
    KoinPlatformTools.defaultContext().get().get<NowPlayingCenter>().start()
    maybeSelfTestStream()
    ScenePerf.start()
    maybeSelfTestPlayer()
    maybeSelfTestQueue()
    maybeSelfTestBackground()
    maybeSelfTestNowPlaying()
    maybeSelfTestDownload()
    maybeSelfTestDownloadBackground()
    maybeSelfTestDownloadTwins()
    maybeSelfTestEngineProof()
    maybeSelfTestBaseline()
    maybeSelfTestStreamDeck()
    maybeSelfTestEngineSession()
    maybeSelfTestEnginePrefetch()
    maybeSelfTestEngineGapless()
    maybeSelfTestEngineCrossfade()
    maybeSelfTestEngineFx()
    maybeSelfTestFxLatency()
    maybeSelfTestSkipBytes()
    maybeSelfTestPicker()
    maybeSelfTestBackup()
    maybeSelfTestRestore()
    maybeSelfTestOldBackup()
    maybeSelfTestRoundTrip()
}

@OptIn(DelicateCoroutinesApi::class)
private fun readHapticsSetting() {
    val settings = KoinPlatformTools.defaultContext().get().get<DataStoreManager>()
    GlobalScope.launch(Dispatchers.Main) {
        PlayerHaptics.enabled = settings.hapticFeedback.first() != DataStoreManager.FALSE
    }
}
