package com.simohypers.limusic.data.backup

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import platform.Foundation.NSProcessInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Keeps [ROOM_IDENTITY_HASHES] in step with `core/data/schemas/…/MusicDatabase/<v>.json`. */
class RoomIdentityHashesTest {
    private val fs = FileSystem.SYSTEM

    /** The schema folder, found by walking up from the test binary (`core/data/build/bin/…/test.kexe`). */
    private fun schemaDir(): Path {
        val executable = (NSProcessInfo.processInfo.arguments.first() as String).toPath()
        var dir: Path? = executable.parent
        while (dir != null) {
            val candidate = dir / "schemas" / "com.simohypers.limusic.data.db.MusicDatabase"
            if (fs.exists(candidate)) return candidate
            dir = dir.parent
        }
        error("schema folder not found above $executable")
    }

    @Test
    fun tableMatchesTheSchemaFiles() {
        val fromFiles =
            fs.list(schemaDir()).filter { it.name.endsWith(".json") }.associate { file ->
                val database = Json.parseToJsonElement(fs.read(file) { readUtf8() }).jsonObject.getValue("database").jsonObject
                database.getValue("version").jsonPrimitive.int to database.getValue("identityHash").jsonPrimitive.content
            }
        assertTrue(fromFiles.size >= 34, "${fromFiles.size} schema files")
        assertEquals(fromFiles.toList().sortedBy { it.first }, ROOM_IDENTITY_HASHES.toList().sortedBy { it.first })
        assertEquals(fromFiles.keys.max(), IosRestore.currentVersion)
    }
}
