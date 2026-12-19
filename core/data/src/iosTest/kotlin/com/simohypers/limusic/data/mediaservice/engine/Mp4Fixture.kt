package com.simohypers.limusic.data.mediaservice.engine

/**
 * A made-up file in YouTube's itag 140 layout (7.1: `ftyp` 24 B, `moov`, `sidx`, then `moof`+`mdat` pairs), with the
 * offsets the tests expect. Payloads are filler: only the box structure matters to the walker.
 */
internal class Mp4Fixture(
    mdatSizes: List<Int> = listOf(150_000, 160_000, 140_000, 155_000, 90_000),
    withSidx: Boolean = true,
    largeSizeMdat: Boolean = false,
) {
    val bytes: ByteArray
    val headerEnd: Long
    val fragmentEnds: List<Long>

    init {
        val ftyp = box("ftyp", ByteArray(16) { 'm'.code.toByte() })
        val moov = box("moov", ByteArray(691) { 1 })
        val fragments =
            mdatSizes.mapIndexed { i, size ->
                val moof = box("moof", ByteArray(500 + i) { 2 })
                val mdat = if (largeSizeMdat) largeBox("mdat", ByteArray(size) { 3 }) else box("mdat", ByteArray(size) { 3 })
                moof + mdat
            }
        val sidx = if (withSidx) sidx(fragments.map { it.size }) else ByteArray(0)
        val head = ftyp + moov + sidx
        headerEnd = head.size.toLong()
        var at = headerEnd
        fragmentEnds = fragments.map { at += it.size; at }
        bytes = fragments.fold(head) { acc, f -> acc + f }
    }

    companion object {
        fun box(
            type: String,
            payload: ByteArray,
        ): ByteArray = u32(8 + payload.size.toLong()) + type.encodeToByteArray() + payload

        fun largeBox(
            type: String,
            payload: ByteArray,
        ): ByteArray = u32(1) + type.encodeToByteArray() + u64(16 + payload.size.toLong()) + payload

        /** A version-0 `sidx` with one reference per fragment, first_offset 0 (fragments follow it at once). */
        fun sidx(fragmentSizes: List<Int>): ByteArray {
            var body = byteArrayOf(0, 0, 0, 0) + u32(1) + u32(44_100) + u32(0) + u32(0) + byteArrayOf(0, 0)
            body += byteArrayOf((fragmentSizes.size shr 8).toByte(), fragmentSizes.size.toByte())
            fragmentSizes.forEach { body += u32(it.toLong()) + u32(441_000) + u32(0x90000000L) }
            return box("sidx", body)
        }

        fun u32(v: Long): ByteArray = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())

        fun u64(v: Long): ByteArray = u32(v ushr 32) + u32(v and 0xffffffffL)
    }
}
