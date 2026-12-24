package com.simohypers.limusic.data.backup

import java.io.ByteArrayInputStream
import java.time.LocalDateTime
import java.util.Base64
import java.util.zip.ZipInputStream
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The archive the iOS `ZipWriter` writes (iosTest `ZipWriterTest.fixture` checks it is byte for byte the same),
 * read as the Android restore reads a backup.
 */
class ZipFixtureTest {
    @Test
    fun iosZipReadsThroughZipInputStream() {
        val read = LinkedHashMap<String, String>()
        // ZipInputStream checks each entry's CRC and sizes against the local header as it reads, and throws on a mismatch.
        ZipInputStream(ByteArrayInputStream(Base64.getDecoder().decode(IOS_ZIP))).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                read[entry.name] = zip.readBytes().decodeToString()
                assertEquals(LocalDateTime.of(2026, 12, 23, 18, 30, 4), entry.timeLocal, entry.name)
            }
        }
        val expected =
            linkedMapOf(
                "Music Database" to (0 until 300).joinToString("\n") { "song $it|Artist ${it % 7}|${it * 1000}" },
                "settings.preferences_pb" to "",
                "dossier/\u00c9t\u00e9 \u97f3\u697d.txt" to "UTF-8 name",
            )
        assertEquals(expected, read)
    }

    private companion object {
        const val IOS_ZIP =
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
