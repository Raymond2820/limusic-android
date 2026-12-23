@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.simohypers.limusic

import androidx.compose.runtime.ExperimentalComposeRuntimeApi
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import com.simohypers.limusic.domain.mediaservice.handler.MediaPlayerHandler
import com.simohypers.limusic.domain.mediaservice.handler.SimpleMediaState
import com.simohypers.limusic.logger.Logger
import com.simohypers.limusic.viewModel.SharedViewModel
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.mp.KoinPlatformTools
import platform.Foundation.NSProcessInfo
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CFunction
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.invoke
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toLong
import platform.objc.class_getInstanceMethod
import platform.objc.method_getImplementation
import platform.objc.method_setImplementation
import platform.objc.objc_getClass
import platform.objc.sel_registerName
import kotlin.concurrent.AtomicInt
import kotlin.concurrent.AtomicReference
import kotlin.time.TimeSource

private const val TAG = "ScenePerf"
private const val ENV = "LIMUSIC_SCENE_PROBE"

/**
 * Debug probe for 7.14e2 (P5: the Classic player with word-synced lyrics drew more on Advanced). With
 * `LIMUSIC_SCENE_PROBE=<seconds per window>` (1 = 5 s) it counts, per window, Metal frames (`CMPMetalLayer.nextDrawable`
 * and `presentDrawable:onDisplay:`, Compose's own layer, hooked in the ObjC runtime; 7.14e2a hooked CAMetalLayer and
 * read 0; a draw lambda on the root node read 0 too, Compose keeps it in a cached layer), recompositions, snapshot applies, and what the player sends the UI: the handler's `simpleMediaState`
 * (Progress reports, steps between them, any going backwards), `controlState`, and SharedViewModel's
 * `timeline` (emissions, `loading` flips). One `Scene probe:` line per window in app.log. Off (and
 * nothing wrapped) without the variable. The scene comes from `iosAppUITests/PlayerSceneUITests.swift`.
 */
internal object ScenePerf {
    private val windowS: Int? =
        (NSProcessInfo.processInfo.environment[ENV] as? String)?.let { v -> v.toIntOrNull()?.takeIf { it > 1 } ?: 5 }
    val on = windowS != null


    @OptIn(DelicateCoroutinesApi::class, ExperimentalComposeRuntimeApi::class)
    fun start() {
        val window = windowS ?: return
        val engine = NSProcessInfo.processInfo.environment["LIMUSIC_ENGINE"] as? String ?: "default"
        GlobalScope.launch(Dispatchers.Main) {
            delay(3_000)
            val koin = KoinPlatformTools.defaultContext().get()
            val handler = koin.get<MediaPlayerHandler>()
            val shared = koin.get<SharedViewModel>()

            var applies = 0
            var applied = 0
            Snapshot.registerApplyObserver { changed, _ ->
                applies++
                applied += changed.size
            }

            var progress = 0
            var back = 0
            var lastPos = -1L
            var minStep = Long.MAX_VALUE
            var maxStep = 0L
            var loadingStates = 0
            var readyStates = 0
            var bufferingStates = 0
            launch {
                handler.simpleMediaState.collect { s ->
                    when (s) {
                        is SimpleMediaState.Progress -> {
                            progress++
                            if (lastPos >= 0) {
                                val step = s.progress - lastPos
                                if (step < 0) back++
                                if (step in 0..1_000) {
                                    minStep = minOf(minStep, step)
                                    maxStep = maxOf(maxStep, step)
                                }
                            }
                            lastPos = s.progress
                        }
                        is SimpleMediaState.Loading -> loadingStates++
                        is SimpleMediaState.Ready -> readyStates++
                        is SimpleMediaState.Buffering -> bufferingStates++
                        else -> {}
                    }
                }
            }
            var control = 0
            launch { handler.controlState.collect { control++ } }
            var timeline = 0
            var loadingFlips = 0
            var lastLoading: Boolean? = null
            launch {
                shared.timeline.collect {
                    timeline++
                    if (lastLoading != null && it.loading != lastLoading) loadingFlips++
                    lastLoading = it.loading
                }
            }
            var nowPlaying = 0
            launch { shared.nowPlayingState.collect { nowPlaying++ } }
            var screenData = 0
            launch { shared.nowPlayingScreenData.collect { screenData++ } }

            hookDrawables()
            fun changes() = Recomposer.runningRecomposers.value.sumOf { it.changeCount }
            val start = TimeSource.Monotonic.markNow()
            var lastChanges = changes()
            drawables.value = 0
            layers.value = emptySet()
            while (true) {
                delay(window * 1_000L)
                val c = changes()
                val w = window.toDouble()
                fun rate(n: Int) = (n / w * 10).toInt() / 10.0
                Logger.i(
                    TAG,
                    "Scene probe [$engine] t=${start.elapsedNow().inWholeSeconds}s: presents ${rate(presents.value)}/s, drawables ${rate(drawables.value)}/s (${layers.value.size} layers), " +
                        "recompositions ${((c - lastChanges) / w * 10).toInt() / 10.0}/s, applies ${rate(applies)}/s ($applied objects), " +
                        "progress ${rate(progress)}/s (back $back, step ${if (progress > 1) "$minStep..$maxStep" else "-"} ms), " +
                        "states loading $loadingStates ready $readyStates buffering $bufferingStates, control $control, " +
                        "timeline ${rate(timeline)}/s (loading flips $loadingFlips, loading ${shared.timeline.value.loading}), " +
                        "nowPlaying $nowPlaying, screenData $screenData, playing ${handler.player.isPlaying}, " +
                        "pos ${handler.player.currentPosition} ms",
                )
                lastChanges = c
                drawables.value = 0
                presents.value = 0
                layers.value = emptySet()
                applies = 0
                applied = 0
                progress = 0
                back = 0
                minStep = Long.MAX_VALUE
                maxStep = 0
                loadingStates = 0
                readyStates = 0
                bufferingStates = 0
                control = 0
                timeline = 0
                loadingFlips = 0
                nowPlaying = 0
                screenData = 0
            }
        }
    }

    // Metal frames: every rendered frame takes one drawable from its layer (any thread, hence atomics).
    private val drawables = AtomicInt(0)
    private val layers = AtomicReference(emptySet<Long>())
    private var original: CPointer<CFunction<(COpaquePointer?, COpaquePointer?) -> COpaquePointer?>>? = null

    private var presentOriginal: CPointer<CFunction<(COpaquePointer?, COpaquePointer?, COpaquePointer?, Long) -> Unit>>? = null
    val presents = AtomicInt(0)

    // Compose 1.12 renders through its own `CMPMetalLayer` (a CAMetalLayer subclass in libCMPUIKitUtils that overrides
    // `nextDrawable` and presents IOSurfaces itself with `presentDrawable:onDisplay:`), so hooks on CAMetalLayer and
    // CAMetalDrawable never fire (7.14e2a's zeros). Hook the subclass; CAMetalLayer only if it is missing.
    private fun hookDrawables() {
        val cmp = objc_getClass("CMPMetalLayer") as? kotlinx.cinterop.ObjCClass
        val layer = cmp ?: objc_getClass("CAMetalLayer") as? kotlinx.cinterop.ObjCClass
        class_getInstanceMethod(layer, sel_registerName("nextDrawable"))?.let { method ->
            original = method_getImplementation(method)?.reinterpret()
            method_setImplementation(
                method,
                staticCFunction { self: COpaquePointer?, cmd: COpaquePointer? ->
                    ScenePerf.countDrawable(self.toLong())
                    ScenePerf.callOriginal(self, cmd)
                }.reinterpret(),
            )
        }
        // -[CMPMetalLayer presentDrawable:(id)drawable onDisplay:(BOOL)]: the BOOL is forwarded as a whole register.
        class_getInstanceMethod(cmp, sel_registerName("presentDrawable:onDisplay:"))?.let { method ->
            presentOriginal = method_getImplementation(method)?.reinterpret()
            method_setImplementation(
                method,
                staticCFunction { self: COpaquePointer?, cmd: COpaquePointer?, drawable: COpaquePointer?, onDisplay: Long ->
                    ScenePerf.presents.incrementAndGet()
                    ScenePerf.presentOriginal!!.invoke(self, cmd, drawable, onDisplay)
                }.reinterpret(),
            )
        }
        Logger.i(
            TAG,
            "Scene probe: hooked ${if (cmp != null) "CMPMetalLayer" else "CAMetalLayer"}.nextDrawable ${original != null}, " +
                "CMPMetalLayer.presentDrawable:onDisplay: ${presentOriginal != null}",
        )
    }

    fun countDrawable(layer: Long) {
        drawables.incrementAndGet()
        while (true) {
            val seen = layers.value
            if (layer in seen || layers.compareAndSet(seen, seen + layer)) break
        }
    }

    fun callOriginal(
        self: COpaquePointer?,
        cmd: COpaquePointer?,
    ): COpaquePointer? = original!!.invoke(self, cmd)
}
