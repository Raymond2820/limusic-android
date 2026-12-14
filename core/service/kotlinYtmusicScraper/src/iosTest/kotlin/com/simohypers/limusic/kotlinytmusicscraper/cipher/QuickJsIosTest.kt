package com.simohypers.limusic.kotlinytmusicscraper.cipher

import com.simohypers.limusic.kotlinytmusicscraper.extractor.LargeStackThreadDispatcher
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class QuickJsIosTest {
    /**
     * Recursion deeper than an iOS secondary thread's default 512 KB stack holds (there it dies
     * with SIGBUS, not a JS error): passes only because the engine runs on
     * [LargeStackThreadDispatcher]'s 32 MB thread. QuickJS's own 8 MB guard stops at ~770 frames.
     */
    @Test
    fun deepRecursionRunsOnTheBigStackThread() =
        runBlocking {
            val engine = QuickJsEngine(LargeStackThreadDispatcher("QuickJsTest", 33_554_432UL))
            engine.initialize()
            try {
                engine.execute("function depth(n) { return n === 0 ? 0 : 1 + depth(n - 1); }")
                assertEquals("500", engine.evaluate("depth(500)", 64))
            } finally {
                engine.dispose()
            }
        }
}
