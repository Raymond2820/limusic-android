package com.simohypers.limusic.data.mediaservice

import com.simohypers.limusic.logger.Logger
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFAudio.AVAudioSessionInterruptionNotification
import platform.AVFAudio.AVAudioSessionInterruptionOptionKey
import platform.AVFAudio.AVAudioSessionInterruptionOptionShouldResume
import platform.AVFAudio.AVAudioSessionInterruptionTypeBegan
import platform.AVFAudio.AVAudioSessionInterruptionTypeEnded
import platform.AVFAudio.AVAudioSessionInterruptionTypeKey
import platform.AVFAudio.AVAudioSessionMediaServicesWereResetNotification
import platform.AVFAudio.AVAudioSessionModeDefault
import platform.AVFAudio.AVAudioSessionRouteChangeNotification
import platform.AVFAudio.AVAudioSessionRouteChangeReasonKey
import platform.AVFAudio.AVAudioSessionRouteChangeReasonOldDeviceUnavailable
import platform.AVFAudio.AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation
import platform.AVFAudio.setActive
import platform.Foundation.NSError
import platform.Foundation.NSNotification
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSOperationQueue
import platform.darwin.NSObjectProtocol

/**
 * The app's AVAudioSession, iOS's counterpart of Media3's audio focus and becoming-noisy handling.
 *
 * Category playback keeps audio going with the screen locked or the app in the background (with the
 * `audio` background mode in Info.plist) and ignores the silent switch. Callbacks arrive on the main queue.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal class PlaybackAudioSession(
    /** Another app or a call took the audio (it is already silenced). */
    private val onInterruptionBegan: () -> Unit,
    /** The interruption is over; [shouldResume] is iOS's hint that playback may resume on its own. */
    private val onInterruptionEnded: (shouldResume: Boolean) -> Unit,
    /** Headphones were unplugged or a Bluetooth device went away: pause, like Android's becoming noisy. */
    private val onOutputLost: () -> Unit,
    /** mediaserverd restarted; called after the session is set up again. Players built on it must be made anew. */
    private val onMediaServicesReset: () -> Unit = {},
) {
    private val session = AVAudioSession.sharedInstance()
    private var active = false
    private val observers: List<NSObjectProtocol>

    init {
        configure()
        val center = NSNotificationCenter.defaultCenter
        val main = NSOperationQueue.mainQueue
        observers =
            listOf(
                center.addObserverForName(AVAudioSessionInterruptionNotification, session, main) { note -> onInterruption(note) },
                center.addObserverForName(AVAudioSessionRouteChangeNotification, session, main) { note -> onRouteChange(note) },
                // mediaserverd restarted: every session setting is gone and has to be made again.
                center.addObserverForName(AVAudioSessionMediaServicesWereResetNotification, session, main) { _ ->
                    Logger.w(TAG, "media services were reset")
                    active = false
                    configure()
                    onMediaServicesReset()
                },
            )
    }

    /** Called before playback starts. Cheap when already active. */
    fun activate() {
        if (active) return
        active = call("setActive(true)") { session.setActive(true, it) }
    }

    /** Called when playback stops for good, so other apps' audio can resume. */
    fun deactivate() {
        if (!active) return
        active = false
        call("setActive(false)") { session.setActive(false, AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation, it) }
    }

    fun release() {
        observers.forEach { NSNotificationCenter.defaultCenter.removeObserver(it) }
        deactivate()
    }

    private fun configure() {
        call("setCategory(playback)") { session.setCategory(AVAudioSessionCategoryPlayback, AVAudioSessionModeDefault, 0u, it) }
    }

    private fun onInterruption(note: NSNotification?) {
        val info = note?.userInfo ?: return
        when (info[AVAudioSessionInterruptionTypeKey].asULong()) {
            AVAudioSessionInterruptionTypeBegan -> {
                Logger.i(TAG, "interruption began")
                // iOS deactivated the session for us.
                active = false
                onInterruptionBegan()
            }
            AVAudioSessionInterruptionTypeEnded -> {
                val options = info[AVAudioSessionInterruptionOptionKey].asULong() ?: 0u
                val shouldResume = options and AVAudioSessionInterruptionOptionShouldResume != 0uL
                Logger.i(TAG, "interruption ended, shouldResume $shouldResume")
                onInterruptionEnded(shouldResume)
            }
        }
    }

    private fun onRouteChange(note: NSNotification?) {
        val reason = note?.userInfo?.get(AVAudioSessionRouteChangeReasonKey).asULong()
        if (reason == AVAudioSessionRouteChangeReasonOldDeviceUnavailable) {
            Logger.i(TAG, "output device went away")
            onOutputLost()
        }
    }

    private fun call(
        what: String,
        block: (kotlinx.cinterop.CPointer<ObjCObjectVar<NSError?>>) -> Boolean,
    ): Boolean =
        memScoped {
            val error = alloc<ObjCObjectVar<NSError?>>()
            val ok = block(error.ptr)
            if (!ok) Logger.e(TAG, "$what failed: ${error.value?.localizedDescription}")
            ok
        }

    private companion object {
        const val TAG = "AudioSession"

        // userInfo numbers may arrive as NSNumber or already bridged to a Kotlin number.
        fun Any?.asULong(): ULong? =
            when (this) {
                is NSNumber -> unsignedLongValue
                is Number -> toLong().toULong()
                else -> null
            }
    }
}
