package com.simohypers.limusic

import com.simohypers.limusic.data.mediaservice.engine.EngineProof
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.mp.KoinPlatformTools
import platform.Foundation.NSProcessInfo

private const val ENV = "LIMUSIC_SELFTEST_ENGINE_PROOF"
private const val STREAM_ID = "dQw4w9WgXcQ"
private const val DOWNLOAD_ID = "kJQP7kiw5Fk"

/**
 * Phase 7.1: the AVAudioEngine proof ([EngineProof]), outside the app's player. It streams
 * dQw4w9WgXcQ (or `=<videoId>`) and plays kJQP7kiw5Fk's download (else the first finished one);
 * app.log gets `Engine proof: ...` and PASS or FAIL.
 * `SIMCTL_CHILD_LIMUSIC_SELFTEST_ENGINE_PROOF=1 xcrun simctl launch booted com.raymond.limusic`.
 */
@OptIn(DelicateCoroutinesApi::class)
internal fun maybeSelfTestEngineProof() {
    val value = NSProcessInfo.processInfo.environment[ENV] as? String ?: return
    val streamId = value.takeIf { it.length == 11 } ?: STREAM_ID
    GlobalScope.launch(Dispatchers.Main) {
        delay(3_000) // the PoToken WebView needs the first window
        val koin = KoinPlatformTools.defaultContext().get()
        EngineProof(koin.get(), koin.get()).run(streamId, DOWNLOAD_ID)
    }
}
