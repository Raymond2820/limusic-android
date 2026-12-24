package com.simohypers.limusic.data.backup

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import okio.Buffer
import okio.BufferedSink
import okio.Deflater
import okio.DeflaterSink
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Source
import okio.buffer
import okio.use
import platform.zlib.crc32
import kotlin.time.Clock

/** An entry or the whole archive would need Zip64, which [ZipWriter] doesn't write. */
class ZipTooLargeException(
    message: String,
) : IOException(message)

/**
 * A minimal zip writer for backups, read by java.util.zip's `ZipInputStream` (the Android restore) and okio's `openZip`.
 *
 * Each entry is deflated (method 8) into a temp file first, so the local header can carry the CRC and both sizes
 * (no data descriptor). Names are UTF-8 (flag 0x0800). No Zip64: an entry or archive over 4 GB throws [ZipTooLargeException].
 * Use [write]; it deletes the half-written archive if anything fails.
 */
class ZipWriter private constructor(
    private val fs: FileSystem,
    private val out: BufferedSink,
    private val tempDir: Path,
    modified: LocalDateTime,
) {
    private class Entry(
        val name: ByteArray,
        val crc: Long,
        val compressed: Long,
        val size: Long,
        val offset: Long,
    )

    private val entries = ArrayList<Entry>()
    private var offset = 0L
    private val dosTime = (modified.hour shl 11) or (modified.minute shl 5) or (modified.second / 2)
    private val dosDate = ((modified.year - 1980).coerceIn(0, 127) shl 9) or (modified.month.ordinal + 1 shl 5) or modified.day

    /** Adds the file at [path] as the entry [name]. */
    fun addFile(
        name: String,
        path: Path,
    ) = fs.source(path).use { add(name, it) }

    /** Adds [bytes] as the entry [name]. */
    fun addBytes(
        name: String,
        bytes: ByteArray,
    ) = add(name, Buffer().write(bytes))

    /** Adds everything [source] holds as the entry [name]. The caller closes [source]. */
    @OptIn(ExperimentalForeignApi::class)
    fun add(
        name: String,
        source: Source,
    ) {
        val nameBytes = name.encodeToByteArray()
        require(nameBytes.size <= 0xFFFF) { "zip entry name too long" }
        if (entries.size == 0xFFFF) throw ZipTooLargeException("too many entries for a zip without Zip64")
        val temp = tempDir / "zip-${entries.size}.deflate"
        try {
            var crc = 0uL
            var size = 0L
            DeflaterSink(fs.sink(temp), Deflater(level = DEFAULT_LEVEL, nowrap = true)).buffer().use { deflated ->
                val chunk = ByteArray(CHUNK)
                val buffer = Buffer()
                while (source.read(buffer, CHUNK.toLong()) != -1L) {
                    // Buffer.read hands back at most one segment, so drain it before reading on.
                    while (!buffer.exhausted()) {
                        val read = buffer.read(chunk)
                        chunk.usePinned { crc = crc32(crc, it.addressOf(0).reinterpret(), read.toUInt()) }
                        deflated.write(chunk, 0, read)
                        size += read
                    }
                }
            }
            val compressed = fs.metadata(temp).size ?: throw IOException("zip: no size for $temp")
            if (size > MAX || compressed > MAX) throw ZipTooLargeException("$name is over 4 GB, which needs Zip64")
            if (offset > MAX) throw ZipTooLargeException("the archive is over 4 GB, which needs Zip64")
            val entry = Entry(nameBytes, crc.toLong(), compressed, size, offset)
            out.writeIntLe(LOCAL_HEADER)
            out.writeShortLe(VERSION_NEEDED)
            out.writeShortLe(FLAG_UTF8)
            out.writeShortLe(METHOD_DEFLATE)
            out.writeShortLe(dosTime)
            out.writeShortLe(dosDate)
            out.writeIntLe(entry.crc.toInt())
            out.writeIntLe(compressed.toInt())
            out.writeIntLe(size.toInt())
            out.writeShortLe(nameBytes.size)
            out.writeShortLe(0) // extra field length
            out.write(nameBytes)
            fs.source(temp).use { out.writeAll(it) }
            offset += 30 + nameBytes.size + compressed
            entries.add(entry)
        } finally {
            fs.delete(temp, mustExist = false)
        }
    }

    /** The central directory and the end record. */
    private fun finish() {
        val start = offset
        for (e in entries) {
            out.writeIntLe(CENTRAL_HEADER)
            out.writeShortLe(VERSION_MADE_BY)
            out.writeShortLe(VERSION_NEEDED)
            out.writeShortLe(FLAG_UTF8)
            out.writeShortLe(METHOD_DEFLATE)
            out.writeShortLe(dosTime)
            out.writeShortLe(dosDate)
            out.writeIntLe(e.crc.toInt())
            out.writeIntLe(e.compressed.toInt())
            out.writeIntLe(e.size.toInt())
            out.writeShortLe(e.name.size)
            out.writeShortLe(0) // extra field length
            out.writeShortLe(0) // comment length
            out.writeShortLe(0) // disk number
            out.writeShortLe(0) // internal attributes
            out.writeIntLe(UNIX_FILE_644) // external attributes
            out.writeIntLe(e.offset.toInt())
            out.write(e.name)
            offset += 46 + e.name.size
        }
        val size = offset - start
        if (offset > MAX) throw ZipTooLargeException("the archive is over 4 GB, which needs Zip64")
        out.writeIntLe(END_RECORD)
        out.writeShortLe(0) // this disk
        out.writeShortLe(0) // disk with the central directory
        out.writeShortLe(entries.size)
        out.writeShortLe(entries.size)
        out.writeIntLe(size.toInt())
        out.writeIntLe(start.toInt())
        out.writeShortLe(0) // comment length
    }

    companion object {
        private const val LOCAL_HEADER = 0x04034b50
        private const val CENTRAL_HEADER = 0x02014b50
        private const val END_RECORD = 0x06054b50
        private const val VERSION_NEEDED = 20
        private const val VERSION_MADE_BY = (3 shl 8) or 20 // Unix, so unzip keeps the permissions below
        private const val FLAG_UTF8 = 0x0800
        private const val METHOD_DEFLATE = 8
        private const val UNIX_FILE_644 = 0x81A4 shl 16
        private const val DEFAULT_LEVEL = 6
        private const val CHUNK = 64 * 1024
        private const val MAX = 0xFFFFFFFFL

        /**
         * Writes the zip [target] with the entries [block] adds, using [tempDir] for each entry while it is deflated.
         * If anything throws, the half-written [target] is deleted and the error goes on.
         */
        fun write(
            target: Path,
            tempDir: Path,
            fs: FileSystem = FileSystem.SYSTEM,
            modified: LocalDateTime = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()),
            block: ZipWriter.() -> Unit,
        ) {
            fs.createDirectories(tempDir)
            try {
                fs.sink(target).buffer().use { out ->
                    ZipWriter(fs, out, tempDir, modified).apply {
                        block()
                        finish()
                    }
                }
            } catch (e: Throwable) {
                fs.delete(target, mustExist = false)
                throw e
            }
        }
    }
}
