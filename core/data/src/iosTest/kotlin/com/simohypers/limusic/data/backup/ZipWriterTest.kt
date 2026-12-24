package com.simohypers.limusic.data.backup

import com.simohypers.limusic.data.spotify.entryNames
import com.simohypers.limusic.data.spotify.unzipEntries
import kotlinx.datetime.LocalDateTime
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.openZip
import platform.Foundation.NSUUID
import kotlin.io.encoding.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ZipWriterTest {
    private val fs = FileSystem.SYSTEM
    private val dir: Path = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "zipwriter-${NSUUID().UUIDString}"

    @AfterTest
    fun cleanUp() = fs.deleteRecursively(dir, mustExist = false)

    /** Pseudo-random bytes, so deflate can't shrink them and several 64 KB chunks go through. */
    private fun noise(size: Int): ByteArray {
        var x = 0x2545F491L
        return ByteArray(size) {
            x = (x * 6364136223846793005L + 1442695040888963407L)
            (x ushr 33).toByte()
        }
    }

    @Test
    fun roundTrip() {
        val entries =
            linkedMapOf(
                "Music Database" to noise(300_000),
                "settings.preferences_pb" to (0 until 20_000).joinToString("\n") { "row $it" }.encodeToByteArray(),
                "empty" to ByteArray(0),
                "dossier/Été 音楽.txt" to "UTF-8 name".encodeToByteArray(),
            )
        val zip = dir / "a.backup"
        fs.createDirectories(dir)
        fs.write(dir / "db") { write(entries.getValue("Music Database")) }
        ZipWriter.write(zip, dir / "tmp") {
            for ((name, bytes) in entries) if (name == "Music Database") addFile(name, dir / "db") else addBytes(name, bytes)
        }
        assertEquals(emptyList(), fs.list(dir / "tmp"), "temp files are deleted")

        val zipFs = fs.openZip(zip)
        for ((name, bytes) in entries) {
            val back = zipFs.read(Path.run { "/$name".toPath() }) { readByteArray() }
            assertTrue(bytes.contentEquals(back), "$name: ${bytes.size} bytes in, ${back.size} out")
        }
        val raw = fs.read(zip) { readByteArray() }
        assertEquals(entries.keys.toList(), entryNames(raw))
        assertEquals(entries.keys.toList(), unzipEntries(raw) { true }.keys.toList())
    }

    @Test
    fun failureDeletesTheArchive() {
        val zip = dir / "b.backup"
        assertFailsWith<IOException> {
            ZipWriter.write(zip, dir / "tmp") {
                addBytes("one", byteArrayOf(1, 2, 3))
                throw IOException("disk full")
            }
        }
        assertFalse(fs.exists(zip))
    }

    /**
     * The archive `ZipFixture.kt` in androidHostTest holds, so the host test reads what this writer really writes
     * through java.util.zip. If deflate's output ever changes, copy the new base64 from the failure into both.
     */
    @Test
    fun fixture() {
        val zip = dir / "fixture.backup"
        ZipWriter.write(zip, dir / "tmp", modified = LocalDateTime(2026, 12, 23, 18, 30, 4)) {
            for ((name, text) in FIXTURE_ENTRIES) addBytes(name, text.encodeToByteArray())
        }
        assertEquals(FIXTURE, Base64.encode(fs.read(zip) { readByteArray() }))
    }

    companion object {
        val FIXTURE_ENTRIES =
            listOf(
                "Music Database" to (0 until 300).joinToString("\n") { "song $it|Artist ${it % 7}|${it * 1000}" },
                "settings.preferences_pb" to "",
                "dossier/Été 音楽.txt" to "UTF-8 name",
            )
        const val FIXTURE =
            "UEsDBBQAAAgIAMKTl125fTiZpAUAAGwcAAAOAAAATXVzaWMgRGF0YWJhc2VVmTtyXEcQBH2dQkd4VfPpblOnUciRIgSae3iBDGEr4XFnnUqCZOYMP/75+8/f" +
            "n9cf//746+PH5y+e3z5+nujrRC89z/+H/jr0y+/D9XW4Xut9uL8O92u/D8/X4Xmd9+H9Oryv+z6s7Kn3YWdSvw8nk+Z9qCebfq7/OlZWKVRydilcWlmmkGln" +
            "m8Kmg9+w0Olmn8KnwsAQqjEwjBoMDKWfDHQorQw0fnbOQIfSCz/TUHpnoEPpk4EOpW8GOpQuDAylGwND6cHAUK4nA1col/DHLpTLGbjwZ3Rl4Arl2hm4QrlO" +
            "Bq5QrpuBK5SrMDCUqzEwlGswMJT7ycAdyq0M3KHczsAdyr0ycOPv4s7AHcp9MnCHct8M3KHchYGh3I2BodyDgaE8TwaeUB5l4AnlcQaeUJ6VgSeUZ2fgwb85" +
            "JwNPKM/NwBPKUxgYytMYGMozGBjK+2TgDeVVBt5QXmfgDeVdGXhDeXcG3lDek4EX/7beDLyhvIWBobyNgaG8g4GhLDijQlkQR4WyoI4KZUEeFcqCPiqUBYFU" +
            "KAsKKTiEEgllQSMVyoJIKpQNk3QoGybpUDZM0qFsmKRD2TBJh7Jhkg5lwyQdyoZJGq6ESTqUDZN0KAcmmVAOTDKhHJhkQjkwyYRyYJIJ5cAkE8qBSSaUA5NM" +
            "KAcmGTQBTDKsAqjkVxa8v4BMPj/gC+jk8wO+gFA+P+ALKOXzA76AVD4/4Ato5fMDvijORSU8zbnohGc4F+SCXvStiCAYsYkExYhVJEhG7CJBM2IZCaIR20hQ" +
            "jVhHKs4FuZpzQa7hXJAbyhEqSYZ0ZNYgtCOUkgzxCK0kQz1CLcmQj9BLMvQjFJNcnAtyN+eC3MO5IF/QkFBOWhCR0E5aUJEWSxgyEvpJCzoSCkoLQhIaSgtK" +
            "EipKqzgX5Ks5F+RrOBfkG2oSakqbtxr0lDb0JBSVNgSlzVsAFCVUlTYkJXSVNjQllJV2cS7Id3MuyPdwLsgPLz4oLB1efdBYOrz8oLJ0eP1BZ+nwAnR4A/p2" +
            "BQL54SUItaXDaxB6S4cXIRSXDq9CaC5dKEyoLl1ITOguXWhMKC9diExoL12oTKgvXchMl7c/6EwoMN3iXJDf5lyQ3+FckBethhJT0WpoMRWthhpT0WroMRWt" +
            "hiJT0WpoMhWtVrz50mroMhWthjJT0WpoMzWthjpT02roMzWthkJT02poNDWthkpT02roNDWthlJT02rNWz+thlpT02roNQ2thmLT0GpoNg2thmrT0GroNg2t" +
            "hnLT0GpoNw2thnrT0GroNw2tNnzxoNWGbx6wmtFwfmA1o+H8wGpGw/mB1YyG8wOrGQ3nB1YzGs4PrGY0nJ/iXLyBPM25eAV5hnNBLljNaDgLVjMazuJ7HRrO" +
            "gtWMhrNgNaPhLFjNaDgLVjMazirOBbmac0Gu4VyQG1YzX7oMq/nbWxesZr52GVYz37sMq5kvXobVzDcvw2rmq5eLc0Hu5lyQezgX5ItPfGg4Lz7yoeG8+My3" +
            "+M737aEP5ItPfWg4Lz72oeG8+NyHhvPigx8azotPfmg4Lz76oeG8YTWj4bxhNaPhvGE1o+G8YTVvvnHCakbDecNqRsN5w2pGw3kX54J8N+eCfA/ngvzAakbD" +
            "+cBqRsP5wGpGw/nAakbD+cBqPnzfhdWMhvOB1YyG8ynOBflpzgX5Gc4F+YXVjIbzhdWMhvOF1YyG84XVjIbzhdWMhvOF1Xz5tg2rGQ3nW5wL8tucC/I7nAvy" +
            "otXQcC5aDQ3notXQcC5aDQ3notXQcC5aDQ3notWK7/q0GhrORauh4Vy0GhrOTauh4dy0GhrOTauh4dy0GhrOTauh4dy0GhrOTauh4dy0WvP/NGg1NJybVkPD" +
            "eWg1NJyHVkPDeWg1NJyHVkPDeWg1NJyHVkPDeWg1NJyHVkPDeWi14f/n0Gq/Gu4/UEsDBBQAAAgIAMKTl10AAAAAAgAAAAAAAAAXAAAAc2V0dGluZ3MucHJl" +
            "ZmVyZW5jZXNfcGIDAFBLAwQUAAAICADCk5dd6K0ehAwAAAAKAAAAGAAAAGRvc3NpZXIvw4l0w6kg6Z+z5qW9LnR4dAsNcdO1UMhLzE0FAFBLAQIUAxQAAAgI" +
            "AMKTl125fTiZpAUAAGwcAAAOAAAAAAAAAAAAAACkgQAAAABNdXNpYyBEYXRhYmFzZVBLAQIUAxQAAAgIAMKTl10AAAAAAgAAAAAAAAAXAAAAAAAAAAAAAACk" +
            "gdAFAABzZXR0aW5ncy5wcmVmZXJlbmNlc19wYlBLAQIUAxQAAAgIAMKTl13orR6EDAAAAAoAAAAYAAAAAAAAAAAAAACkgQcGAABkb3NzaWVyL8OJdMOpIOmf" +
            "s+alvS50eHRQSwUGAAAAAAMAAwDHAAAASQYAAAAA"
    }
}
