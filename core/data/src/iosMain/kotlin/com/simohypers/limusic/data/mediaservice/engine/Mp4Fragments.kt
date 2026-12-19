package com.simohypers.limusic.data.mediaservice.engine

import okio.FileSystem
import okio.Path
import okio.use

/**
 * Walks the top-level boxes of a fragmented MP4 as it grows (YouTube's itag 140: `ftyp`, `moov`, `sidx`, then
 * `moof`+`mdat` pairs of ≈10 s). Fed more of the file at each call, it goes on from where it stopped, so the
 * cost is per box, not per byte. What it finds: where the header ends, the end of every complete fragment (a
 * prefix cut there is what `AVAudioFile` can open, docs/audio-engine.md), and the fragment ends `sidx` announces
 * (for the chunk plan; the walk itself needs no `sidx`).
 */
internal class Mp4Fragments {
    /** Offset of the first box not yet complete. */
    var next = 0L
        private set

    /** Where the first `moof` starts (the header is everything before it), or null before one is seen. */
    var headerEnd: Long? = null
        private set

    private val ends = mutableListOf<Long>()

    /** The end offset of every complete `moof`+`mdat` pair, in order. */
    val fragmentEnds: List<Long> get() = ends

    /** The fragment ends `sidx` announces (empty when there is none, or it points at other `sidx` boxes). */
    var plannedEnds: List<Long> = emptyList()
        private set

    /** True once a `moof` is seen, false when an `mdat` comes with none before it (a plain MP4), null until then. */
    var fragmented: Boolean? = null
        private set

    /** The walk hit a box it can't size (bad length or "to the end of the file"): it stops there. */
    var stuck = false
        private set

    private var moofOpen = false

    /** The end of the last complete fragment: everything before it is whole (0 before the first). */
    val alignedEnd: Long get() = ends.lastOrNull() ?: 0L

    /**
     * Goes on walking over the file's first [available] bytes. [read] returns [count] bytes from [offset]; it is
     * only asked for box headers (≤ 16 bytes) and the `sidx` box (a few hundred).
     */
    fun walk(
        available: Long,
        read: (offset: Long, count: Int) -> ByteArray,
    ) {
        while (!stuck && next + 8 <= available) {
            val head = read(next, 8)
            var size = u32(head, 0)
            val type = head.copyOfRange(4, 8).decodeToString()
            if (size == 1L) {
                if (next + 16 > available) return
                size = u64(read(next + 8, 8), 0)
            }
            if (size < 8) {
                // 0 means "to the end of the file", which a growing file can't tell; less is broken.
                stuck = true
                return
            }
            // A plain MP4's mdat (no moof before it) is known from its header: no need to wait for all of it.
            if (type == "mdat" && !moofOpen && fragmented == null) fragmented = false
            val end = next + size
            if (end > available) return
            when (type) {
                "sidx" -> if (plannedEnds.isEmpty() && size <= MAX_SIDX) plannedEnds = sidxEnds(read(next, size.toInt()), end)
                "moof" -> {
                    if (headerEnd == null) headerEnd = next
                    fragmented = true
                    moofOpen = true
                }
                "mdat" ->
                    if (moofOpen) {
                        ends += end
                        moofOpen = false
                    }
            }
            next = end
        }
    }

    /** Goes on walking over [length] bytes of [bytes], which hold the file from offset [base] on. */
    fun walk(
        bytes: ByteArray,
        base: Long,
        length: Int = bytes.size,
    ) {
        require(base <= next) { "bytes from $base start past the walk at $next" }
        walk(base + length) { offset, count ->
            val from = (offset - base).toInt()
            bytes.copyOfRange(from, from + count)
        }
    }

    companion object {
        private const val MAX_SIDX = 1L shl 20

        /** Walks the whole of the file at [path] (box headers only). */
        fun of(
            path: Path,
            fs: FileSystem = FileSystem.SYSTEM,
        ): Mp4Fragments {
            val walker = Mp4Fragments()
            val size = fs.metadataOrNull(path)?.size ?: return walker
            fs.openReadOnly(path).use { handle ->
                walker.walk(size) { offset, count ->
                    val out = ByteArray(count)
                    var got = 0
                    while (got < count) {
                        val n = handle.read(offset + got, out, got, count - got)
                        if (n <= 0) break
                        got += n
                    }
                    out
                }
            }
            return walker
        }

        /**
         * The fragment ends a `sidx` box ([box], whole, ending at file offset [boxEnd]) announces. Empty when it
         * refers to other `sidx` boxes (not seen on YouTube) or is cut short.
         */
        fun sidxEnds(
            box: ByteArray,
            boxEnd: Long,
        ): List<Long> {
            var p = 8
            if (p + 12 > box.size) return emptyList()
            val version = box[p].toInt()
            p += 4 + 4 + 4 // version/flags, reference_ID, timescale
            val firstOffset: Long
            if (version == 0) {
                if (p + 8 > box.size) return emptyList()
                firstOffset = u32(box, p + 4)
                p += 8
            } else {
                if (p + 16 > box.size) return emptyList()
                firstOffset = u64(box, p + 8)
                p += 16
            }
            p += 2 // reserved
            if (p + 2 > box.size) return emptyList()
            val count = ((box[p].toInt() and 0xff) shl 8) or (box[p + 1].toInt() and 0xff)
            p += 2
            val ends = ArrayList<Long>(count)
            var at = boxEnd + firstOffset
            repeat(count) {
                if (p + 12 > box.size) return emptyList()
                val ref = u32(box, p)
                if (ref and 0x80000000L != 0L) return emptyList()
                at += ref and 0x7fffffffL
                ends += at
                p += 12
            }
            return ends
        }

        private fun u32(
            b: ByteArray,
            p: Int,
        ): Long =
            ((b[p].toLong() and 0xff) shl 24) or ((b[p + 1].toLong() and 0xff) shl 16) or
                ((b[p + 2].toLong() and 0xff) shl 8) or (b[p + 3].toLong() and 0xff)

        private fun u64(
            b: ByteArray,
            p: Int,
        ): Long = (u32(b, p) shl 32) or u32(b, p + 4)
    }
}
