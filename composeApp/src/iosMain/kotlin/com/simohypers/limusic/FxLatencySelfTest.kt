package com.simohypers.limusic

import com.simohypers.limusic.logger.Logger
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.set
import kotlinx.cinterop.value
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import platform.AVFAudio.AVAudioEngine
import platform.AVFAudio.AVAudioFormat
import platform.AVFAudio.AVAudioNode
import platform.AVFAudio.AVAudioPCMBuffer
import platform.AVFAudio.AVAudioPlayerNode
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioTime
import platform.AVFAudio.AVAudioUnitTimePitch
import platform.AVFAudio.outputLatency
import platform.Foundation.NSError
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSThread
import kotlin.concurrent.AtomicReference
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.math.sin

private const val TAG = "FxLatencySelfTest"
private const val ENV = "LIMUSIC_SELFTEST_FX_LATENCY"

/**
 * 7.10b: how far an `AVAudioPlayerNode` really renders ahead of what leaves an `AVAudioUnitTimePitch`, in real time,
 * against what the unit (`AUAudioUnit.latency`) and the node (`outputPresentationLatency`) report. Offline rendering
 * can't tell (the unit reports 0 and adds nothing there) and the iosTest binary has no output device, hence a
 * self-test. Its own engine, muted: player → [unit] → main mixer, silence then a tone from 0.5 s of source; a tap on
 * the unit's output (or the player's, with no unit) finds when the onset comes out; the player's time then, minus
 * the onset, is the lead (at 1× only; at 1.5× and 0.75× only what the unit and node report). One `Fx latency:` line per case, then `done`.
 * `SIMCTL_CHILD_LIMUSIC_SELFTEST_FX_LATENCY=1 xcrun simctl launch booted com.raymond.limusic`, or on the iPhone with
 * devicectl `--environment-variables '{"LIMUSIC_SELFTEST_FX_LATENCY":"1"}'`, ~15 s; leave the app's own player paused.
 */
@OptIn(DelicateCoroutinesApi::class)
internal fun maybeSelfTestFxLatency() {
    NSProcessInfo.processInfo.environment[ENV] as? String ?: return
    GlobalScope.launch(Dispatchers.Default) {
        delay(3_000)
        val cases =
            listOf(
                FxCase("no unit", unit = false),
                FxCase("1× bypassed", bypass = true),
                FxCase("1× 0 cents on"),
                FxCase("1× +300 cents", cents = 300f),
                FxCase("1× +1200 cents", cents = 1200f),
                FxCase("1.5×", rate = 1.5f),
                FxCase("0.75×", rate = 0.75f),
            )
        for (case in cases) {
            val line =
                try {
                    measure(case)
                } catch (e: Throwable) {
                    "FAIL ${e.message}"
                }
            Logger.i(TAG, "Fx latency: ${case.name}: $line")
        }
        Logger.i(TAG, "Fx latency: done")
    }
}

private class FxCase(
    val name: String,
    val unit: Boolean = true,
    val bypass: Boolean = false,
    val rate: Float = 1f,
    val cents: Float = 0f,
)

@OptIn(ExperimentalForeignApi::class)
private fun measure(case: FxCase): String {
    val engine = AVAudioEngine()
    val rate = engine.outputNode.outputFormatForBus(0u).sampleRate
    if (rate <= 0.0) return "FAIL no output (0 Hz)"
    val format = AVAudioFormat(standardFormatWithSampleRate = rate, channels = 1u)
    val player = AVAudioPlayerNode()
    val unit = AVAudioUnitTimePitch()
    unit.rate = case.rate
    unit.pitch = case.cents
    unit.bypass = case.bypass
    engine.attachNode(player)
    val tapped: AVAudioNode
    if (case.unit) {
        engine.attachNode(unit)
        engine.connect(player, to = unit, format = format)
        engine.connect(unit, to = engine.mainMixerNode, format = format)
        tapped = unit
    } else {
        engine.connect(player, to = engine.mainMixerNode, format = format)
        tapped = player
    }
    engine.mainMixerNode.outputVolume = 0f

    val onset = (rate * 0.5).toInt()
    val inputFrames = (rate * 3).toInt()
    val input = AVAudioPCMBuffer(pCMFormat = format, frameCapacity = inputFrames.toUInt())!!
    input.frameLength = inputFrames.toUInt()
    val src = input.floatChannelData!![0]!!
    for (n in 0 until inputFrames) src[n] = if (n < onset) 0f else (AMPLITUDE * sin(2 * PI * TONE_HZ * n / rate)).toFloat()

    // Render-timeline sample time at which the onset left the tapped node.
    val heardAt = AtomicReference<Long?>(null)
    val halfPeriod = (rate / TONE_HZ / 2).toLong()
    tapped.installTapOnBus(0u, bufferSize = 1024u, format = null) { buffer: AVAudioPCMBuffer?, time: AVAudioTime? ->
        if (buffer != null && time != null && heardAt.value == null) {
            val data = buffer.floatChannelData!![0]!!
            for (n in 0 until buffer.frameLength.toInt()) {
                if (abs(data[n]) >= AMPLITUDE / 2) {
                    heardAt.value = time.sampleTime + n - halfPeriod
                    break
                }
            }
        }
    }
    val started =
        memScoped {
            val err = alloc<ObjCObjectVar<NSError?>>()
            engine.startAndReturnError(err.ptr).also { if (!it) Logger.w(TAG, "start: ${err.value?.localizedDescription}") }
        }
    if (!started) return "FAIL engine start"
    player.scheduleBuffer(input, completionHandler = null)
    player.play()
    var waited = 0
    while (heardAt.value == null && waited < 3_000) {
        NSThread.sleepForTimeInterval(0.01)
        waited += 10
    }
    val at = heardAt.value
    val playerTime = at?.let { player.playerTimeForNodeTime(AVAudioTime(sampleTime = it, atRate = rate)) }
    val nodeLatency = player.outputPresentationLatency
    val outputLatency = engine.outputNode.presentationLatency
    val unitLatency = if (case.unit) unit.AUAudioUnit.latency else 0.0
    tapped.removeTapOnBus(0u)
    engine.stop()
    if (playerTime == null) return "FAIL the tone never came out"
    // Off 1× the tap's (output) and the player's (source) timelines run at different rates: no lead, the reports only.
    val lead = if (case.rate == 1f) "${ms((playerTime.sampleTime - onset) / rate)} ms" else "n/a off 1×"
    return "lead $lead, unit reports ${ms(unitLatency)} ms, node ${ms(nodeLatency)} ms, " +
        "output node ${ms(outputLatency)} ms, session output ${ms(AVAudioSession.sharedInstance().outputLatency)} ms, $rate Hz"
}

private fun ms(s: Double) = (s * 1000).roundToLong()

private const val TONE_HZ = 440.0
private const val AMPLITUDE = 0.25f
