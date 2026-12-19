package com.simohypers.limusic.data.mediaservice.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Mp4FragmentsTest {
    @Test
    fun wholeFile() {
        val f = Mp4Fixture()
        val w = Mp4Fragments().apply { walk(f.bytes, 0) }
        assertEquals(true, w.fragmented)
        assertEquals(f.headerEnd, w.headerEnd)
        assertEquals(f.fragmentEnds, w.fragmentEnds)
        assertEquals(f.fragmentEnds, w.plannedEnds, "sidx announces the same ends")
        assertEquals(f.bytes.size.toLong(), w.alignedEnd)
        assertFalse(w.stuck)
    }

    @Test
    fun growingInOddPieces() {
        val f = Mp4Fixture()
        for (piece in listOf(1, 7, 1000, 65_536, 200_000)) {
            val w = Mp4Fragments()
            var have = 0
            while (have < f.bytes.size) {
                have = minOf(have + piece, f.bytes.size)
                w.walk(f.bytes, 0, have)
                // Only whole fragments count: the aligned end is the last fragment end within what is there.
                assertEquals(f.fragmentEnds.lastOrNull { it <= have } ?: 0L, w.alignedEnd, "piece $piece at $have")
            }
            assertEquals(f.fragmentEnds, w.fragmentEnds, "piece $piece")
        }
    }

    @Test
    fun walkGoesOnFromALaterBase() {
        // As AlignedPart feeds it: the bytes held start at the last fragment end, not at 0.
        val f = Mp4Fixture()
        val w = Mp4Fragments()
        w.walk(f.bytes, 0, f.fragmentEnds[1].toInt() + 10)
        assertEquals(f.fragmentEnds.take(2), w.fragmentEnds)
        val base = w.alignedEnd
        val rest = f.bytes.copyOfRange(base.toInt(), f.bytes.size)
        w.walk(rest, base)
        assertEquals(f.fragmentEnds, w.fragmentEnds)
    }

    @Test
    fun tornHeaderAndTail() {
        val f = Mp4Fixture()
        val w = Mp4Fragments()
        w.walk(f.bytes, 0, 20) // inside ftyp
        assertNull(w.fragmented)
        assertEquals(0L, w.alignedEnd)
        w.walk(f.bytes, 0, f.headerEnd.toInt() + 4) // header whole, moof's size only
        assertNull(w.headerEnd, "no moof yet")
        assertEquals(f.fragmentEnds, w.plannedEnds, "sidx is read as soon as it is whole")
        w.walk(f.bytes, 0, f.fragmentEnds[0].toInt() - 1) // one byte short of the first fragment
        assertEquals(0L, w.alignedEnd)
        assertEquals(f.headerEnd, w.headerEnd)
    }

    @Test
    fun noSidx() {
        val f = Mp4Fixture(withSidx = false)
        val w = Mp4Fragments().apply { walk(f.bytes, 0) }
        assertTrue(w.plannedEnds.isEmpty())
        assertEquals(f.fragmentEnds, w.fragmentEnds)
    }

    @Test
    fun largeSizeBoxes() {
        val f = Mp4Fixture(largeSizeMdat = true)
        val w = Mp4Fragments().apply { walk(f.bytes, 0) }
        assertEquals(f.fragmentEnds, w.fragmentEnds)
    }

    @Test
    fun plainMp4IsNotFragmented() {
        val bytes = Mp4Fixture.box("ftyp", ByteArray(16)) + Mp4Fixture.box("moov", ByteArray(400)) + Mp4Fixture.box("mdat", ByteArray(5000))
        val w = Mp4Fragments().apply { walk(bytes, 0) }
        assertEquals(false, w.fragmented)
        assertEquals(0L, w.alignedEnd)
    }

    @Test
    fun brokenBoxStopsTheWalk() {
        val bytes = Mp4Fixture.box("ftyp", ByteArray(16)) + Mp4Fixture.u32(3) + "junk".encodeToByteArray() + ByteArray(100)
        val w = Mp4Fragments().apply { walk(bytes, 0) }
        assertTrue(w.stuck)
        assertEquals(24L, w.next)
    }

    @Test
    fun sidxPointingAtSidxIsIgnored() {
        val sidx = Mp4Fixture.sidx(listOf(1000, 2000)).copyOf()
        // Set reference_type on the first reference (8 B box header, then 24 B of fields up to the count).
        sidx[8 + 24] = (sidx[8 + 24].toInt() or 0x80).toByte()
        assertTrue(Mp4Fragments.sidxEnds(sidx, sidx.size.toLong()).isEmpty())
    }
}
