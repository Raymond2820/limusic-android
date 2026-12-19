package com.simohypers.limusic.data.mediaservice.engine

import okio.FileSystem
import okio.Path.Companion.toPath
import platform.Foundation.NSDate
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import platform.Foundation.dateWithTimeIntervalSinceNow
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChunkPlanTest {
    private val k = 1024L

    @Test
    fun headIsExactly256Kb() {
        assertEquals(256 * k - 1, ChunkPlan.end(0, 0, null, emptyList()))
    }

    @Test
    fun growsThenStaysAt4Mib() {
        val sizes = (1..6).map { step -> ChunkPlan.end(1_000_000, step, null, emptyList()) - 1_000_000 + 1 }
        assertEquals(listOf(512 * k, 1024 * k, 4096 * k, 4096 * k, 4096 * k, 4096 * k), sizes)
    }

    @Test
    fun endsMoveUpToTheNextFragmentEnd() {
        val ends = listOf(163_102L, 480_000L, 790_000L, 1_100_000L, 1_700_000L)
        // From 163 102, 512 KB reaches 687 390: the next fragment end is 790 000.
        assertEquals(790_000L - 1, ChunkPlan.end(163_102, 1, null, ends))
        // Exactly on an end: kept.
        assertEquals(687_390L - 1, ChunkPlan.end(163_102, 1, null, listOf(163_102L, 687_390L, 800_000L)))
        // Past the last announced end: the byte count.
        assertEquals(1_600_000L + 4096 * k - 1, ChunkPlan.end(1_600_000, 3, null, ends))
    }

    @Test
    fun neverPastTheTotal() {
        assertEquals(999L, ChunkPlan.end(900, 3, 1000, emptyList()))
        assertEquals(1_099_999L, ChunkPlan.end(1_000_000, 1, 1_100_000, listOf(2_000_000)))
    }
}

class AlignedPartTest {
    private val fs = FileSystem.SYSTEM
    private val dir = "${NSTemporaryDirectory()}engine-test-${NSUUID().UUIDString}".toPath()
    private val cache = EngineCache(dir)

    @AfterTest
    fun cleanUp() = fs.deleteRecursively(dir, mustExist = false)

    private fun feed(
        part: AlignedPart,
        bytes: ByteArray,
        from: Int,
        to: Int,
        piece: Int,
    ) {
        var at = from
        while (at < to) {
            val n = minOf(piece, to - at)
            part.write(bytes.copyOfRange(at, at + n), n)
            at += n
        }
    }

    @Test
    fun fileOnDiskOnlyEndsOnFragmentEnds() {
        val f = Mp4Fixture()
        val seen = mutableListOf<Long>()
        val part = AlignedPart(cache, "a") { seen += it.written }
        var at = 0
        while (at < f.bytes.size) {
            val n = minOf(65_536, f.bytes.size - at)
            part.write(f.bytes.copyOfRange(at, at + n), n)
            at += n
            val onDisk = cache.sizeOf(cache.part("a"))
            assertEquals(f.fragmentEnds.lastOrNull { it <= at } ?: 0L, onDisk, "at $at")
            assertEquals(at.toLong(), part.position)
        }
        assertEquals(f.fragmentEnds, seen, "one append per fragment end reached")
        assertEquals(true, part.fragmented)
        assertEquals(f.fragmentEnds, part.plannedEnds)
        assertContentEquals(f.bytes, fs.read(cache.part("a")) { readByteArray() })
    }

    @Test
    fun resumesFromAnAlignedPart() {
        val f = Mp4Fixture()
        val first = AlignedPart(cache, "b")
        feed(first, f.bytes, 0, f.fragmentEnds[2].toInt() + 5000, 10_000) // cut off mid-fragment: the tail is lost
        assertEquals(f.fragmentEnds[2], cache.sizeOf(cache.part("b")))

        val again = AlignedPart(cache, "b")
        assertEquals(f.fragmentEnds[2], again.position, "goes on from the aligned end")
        assertEquals(3, again.fragments)
        assertEquals(f.fragmentEnds, again.plannedEnds)
        feed(again, f.bytes, again.position.toInt(), f.bytes.size, 30_000)
        assertContentEquals(f.bytes, fs.read(cache.part("b")) { readByteArray() })
    }

    @Test
    fun aPartThatIsNotAlignedIsDropped() {
        fs.createDirectories(dir)
        fs.write(cache.part("c")) { write(Mp4Fixture().bytes.copyOfRange(0, 1000)) }
        val part = AlignedPart(cache, "c")
        assertEquals(0L, part.position)
        assertTrue(!fs.exists(cache.part("c")))
    }

    @Test
    fun restartDropsEverything() {
        val f = Mp4Fixture()
        val part = AlignedPart(cache, "d")
        feed(part, f.bytes, 0, f.fragmentEnds[1].toInt() + 100, 50_000)
        part.restart()
        assertEquals(0L, part.position)
        assertEquals(0L, cache.sizeOf(cache.part("d")))
        feed(part, f.bytes, 0, f.bytes.size, 50_000)
        assertContentEquals(f.bytes, fs.read(cache.part("d")) { readByteArray() })
    }

    @Test
    fun plainMp4GoesStraightToDiskButIsNotPlayable() {
        val bytes = Mp4Fixture.box("ftyp", ByteArray(16)) + Mp4Fixture.box("moov", ByteArray(400)) + Mp4Fixture.box("mdat", ByteArray(50_000))
        val part = AlignedPart(cache, "e")
        feed(part, bytes, 0, 30_000, 4096)
        assertEquals(false, part.fragmented)
        assertEquals(30_000L, cache.sizeOf(cache.part("e")))
        assertEquals(0L, part.playable)
        feed(part, bytes, 30_000, bytes.size, 4096)
        part.finish()
        assertContentEquals(bytes, fs.read(cache.part("e")) { readByteArray() })
    }

    @Test
    fun finishWritesATrailingBox() {
        val f = Mp4Fixture()
        val bytes = f.bytes + Mp4Fixture.box("mfra", ByteArray(40))
        val part = AlignedPart(cache, "f")
        feed(part, bytes, 0, bytes.size, 65_536)
        assertEquals(f.bytes.size.toLong(), cache.sizeOf(cache.part("f")), "the trailing box waits")
        part.finish()
        assertContentEquals(bytes, fs.read(cache.part("f")) { readByteArray() })
    }
}

class EngineCacheTest {
    private val fs = FileSystem.SYSTEM
    private val dir = "${NSTemporaryDirectory()}engine-cache-${NSUUID().UUIDString}".toPath()

    @AfterTest
    fun cleanUp() = fs.deleteRecursively(dir, mustExist = false)

    private fun entry(
        id: String,
        mb: Long,
        used: Long,
    ) = EngineCache.Entry(id, mb * 1024 * 1024, used)

    @Test
    fun evictsOldestFirstUntilWithinTheLimit() {
        val entries = listOf(entry("new", 40, 300), entry("old", 40, 100), entry("mid", 40, 200))
        assertEquals(listOf("old"), EngineCache.evictions(entries, 100L * 1024 * 1024, emptySet()))
        assertEquals(listOf("old", "mid"), EngineCache.evictions(entries, 50L * 1024 * 1024, emptySet()))
        assertEquals(emptyList(), EngineCache.evictions(entries, 120L * 1024 * 1024, emptySet()))
    }

    @Test
    fun keptSongsAreNeverEvicted() {
        val entries = listOf(entry("current", 60, 100), entry("next", 60, 50), entry("other", 10, 300))
        // Over the limit even after "other" goes: the kept ones stay anyway.
        assertEquals(listOf("other"), EngineCache.evictions(entries, 100L * 1024 * 1024, setOf("current", "next")))
    }

    @Test
    fun trimOnDiskByLastUse() {
        val cache = EngineCache(dir, limitBytes = 2_500)
        listOf("a", "b", "c").forEach { id ->
            fs.write(cache.part(id)) { write(ByteArray(1000)) }
            cache.finish(id, 213_089)
        }
        cache.touch("a", NSDate.dateWithTimeIntervalSinceNow(-300.0))
        cache.touch("b", NSDate.dateWithTimeIntervalSinceNow(-200.0))
        cache.touch("c", NSDate.dateWithTimeIntervalSinceNow(-100.0))
        assertEquals(213_089L, cache.lengthMs("a"))
        // 3 × (1000 + 6 B of .dur): over 2 500, so the oldest goes.
        cache.trim()
        assertNull(cache.finishedFile("a"))
        assertEquals(0L, cache.lengthMs("a"))
        assertTrue(cache.finishedFile("b") != null && cache.finishedFile("c") != null)
        // b used again, but before d came: c is the oldest and kept, so b goes.
        cache.touch("b", NSDate.dateWithTimeIntervalSinceNow(-50.0))
        fs.write(cache.part("d")) { write(ByteArray(1000)) }
        cache.trim(keep = setOf("c"))
        assertNull(cache.finishedFile("b"))
        assertTrue(cache.finishedFile("c") != null && fs.exists(cache.part("d")))
    }
}
