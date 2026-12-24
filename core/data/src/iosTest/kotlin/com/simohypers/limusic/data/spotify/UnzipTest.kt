package com.simohypers.limusic.data.spotify

import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class UnzipTest {
    /**
     * The export from `SpotifyImportTest.exportZip`, written by java.util.zip's ZipOutputStream (data descriptors,
     * entries in the order YourLibrary, Playlist1, Playlist10, Playlist2, Userdata).
     */
    private val export =
        Base64.decode(
            "UEsDBBQACAgIAACYllsAAAAAAAAAAAAAAAAlAAAAU3BvdGlmeSBBY2NvdW50IERhdGEvWW91ckxpYnJhcnkuanNvbmVOvQrCMBDefYpwc5dCkZqxUKhYNxFU" +
            "HE4bMTQmJT9aW/ruprGD2Jvuvvv+erAar7UBeuoBteXGAoUtVkpKhAhQXNzDIzvtGMmEYx4LCo+VSNZGIMmU5HYkO809bBpl+e1NA40udVrHz04WuhP55tCW" +
            "SXXMGQznaEHm8837a7NHSQoUTP70iVdpMksMT9qO5pN6dPKHuavXtLKGG1WxcA0fUEsHCCNQgFChAAAA/gAAAFBLAwQUAAgICAAAmJZbAAAAAAAAAAAAAAAA" +
            "IwAAAFNwb3RpZnkgQWNjb3VudCBEYXRhL1BsYXlsaXN0MS5qc29upZHLTsMwEEX3fEU022RRHpXAO0SrskmJSmGDspgmbmvVL2ynUmT533EerUBFbJjV6FzN" +
            "nTsaD5pjy5l1FsiHB4mCAoGVwjpxhmnIgDkqOvEq+aU8OIPVAcjYLIf5AqMRxmE0LnqP9B1l8oycyk7gm0aM/Prh/i6i3uDNsEisVo5tW9IjMpmudo/5otXz" +
            "4+d+aaf74mmTv0LIgGpmVR09ZMN5BlxVyNdDoI6E7O/Qw9TZxJ/a0xWq7pb80/Uymofmx5W9Rma4dWnRyAOZMVupIzUteZE0zZWh6ZoJSm5vJhDCxfIyZOfH" +
            "zYV27benlaEMX1BLBwhN+zYp8QAAAOQBAABQSwMEFAAICAgAAJiWWwAAAAAAAAAAAAAAACQAAABTcG90aWZ5IEFjY291bnQgRGF0YS9QbGF5bGlzdDEwLmpz" +
            "b26rVirISazMySwuKVayiq5WykvMTVWyUgpJzSvJUNJRyixJzYVIlBQlJmcrWUEZfhBlXqW5BUBViUUlQAOgYmGJeQoeiTmpeSCJnKTSXKi4oaWFCVAIrD20" +
            "KBMoUlyQX5KZVmkFFrIy9zMOcEwqTAvJCnYNNUxNSTIqibTIUqqtjQVCAFBLBwgJrRcbgwAAAKcAAABQSwMEFAAICAgAAJiWWwAAAAAAAAAAAAAAACMAAABT" +
            "cG90aWZ5IEFjY291bnQgRGF0YS9QbGF5bGlzdDIuanNvbqtWKshJrMzJLC4pVrKKrlbKS8xNVbJSCk5Nzs9LUdJRyixJzYXIlBQlJmcrWUEZfhB1XqW5BUBV" +
            "iUUlQBOgYmGJeQoeiTmpeSCJnKTSXKi4oaWFCVAIrD20KBMoUlyQX5KZVmkFFrIy9zMOcEwqTAvJCnYNNUxNSTIqibTIUqqtjQVCAFBLBwidUTQLhAAAAKgA" +
            "AABQSwMEFAAICAgAAJiWWwAAAAAAAAAAAAAAACIAAABTcG90aWZ5IEFjY291bnQgRGF0YS9Vc2VyZGF0YS5qc29uq64FAFBLBwhDv6ajBAAAAAIAAABQSwEC" +
            "FAAUAAgICAAAmJZbI1CAUKEAAAD+AAAAJQAAAAAAAAAAAAAAAAAAAAAAU3BvdGlmeSBBY2NvdW50IERhdGEvWW91ckxpYnJhcnkuanNvblBLAQIUABQACAgI" +
            "AACYlltN+zYp8QAAAOQBAAAjAAAAAAAAAAAAAAAAAPQAAABTcG90aWZ5IEFjY291bnQgRGF0YS9QbGF5bGlzdDEuanNvblBLAQIUABQACAgIAACYllsJrRcb" +
            "gwAAAKcAAAAkAAAAAAAAAAAAAAAAADYCAABTcG90aWZ5IEFjY291bnQgRGF0YS9QbGF5bGlzdDEwLmpzb25QSwECFAAUAAgICAAAmJZbnVE0C4QAAACoAAAA" +
            "IwAAAAAAAAAAAAAAAAALAwAAU3BvdGlmeSBBY2NvdW50IERhdGEvUGxheWxpc3QyLmpzb25QSwECFAAUAAgICAAAmJZbQ7+mowQAAAACAAAAIgAAAAAAAAAA" +
            "AAAAAADgAwAAU3BvdGlmeSBBY2NvdW50IERhdGEvVXNlcmRhdGEuanNvblBLBQYAAAAABQAFAJcBAAA0BAAAAAA=",
        )

    @Test
    fun readsJavaZipInZipOrder() {
        val files = unzipEntries(export) { it.endsWith(".json") }
        assertEquals(
            listOf("YourLibrary", "Playlist1", "Playlist10", "Playlist2", "Userdata").map { "Spotify Account Data/$it.json" },
            files.keys.toList(),
        )
        assertEquals("{}", files.getValue("Spotify Account Data/Userdata.json").decodeToString())
        assertTrue(files.getValue("Spotify Account Data/Playlist1.json").decodeToString().contains("Road trip"))
    }

    @Test
    fun onlyWanted() {
        assertEquals(listOf("Spotify Account Data/Playlist2.json"), unzipEntries(export) { it.endsWith("Playlist2.json") }.keys.toList())
        assertEquals(emptyMap(), unzipEntries(export) { false })
    }

    @Test
    fun dataExport() {
        val lists = SpotifyReader.readFile(export, "my_spotify_data.zip")
        assertEquals(listOf("Liked Songs", "Road trip", "Second", "Tenth"), lists.map { it.name })
        assertEquals(ListKind.LIKED, lists[0].kind)
        assertEquals("6r8k1vznHrzlEKYxL4dZEe", lists[0].tracks[0].id)
        assertEquals(2, lists[1].tracks.size)
        assertEquals(1, lists[1].skipped)
        assertEquals("One More Time", lists[1].tracks[1].title)
    }

    @Test
    fun badZipIsUnreadable() {
        for (bytes in listOf(export.copyOf(export.size / 2), export.copyOf(export.size - 10), "PK\u0003\u0004 not a zip".encodeToByteArray())) {
            val e = assertFailsWith<SpotifyError> { SpotifyReader.readFile(bytes, "my_spotify_data.zip") }
            assertEquals("unreadable", e.code)
        }
    }
}
