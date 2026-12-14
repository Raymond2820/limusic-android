package com.simohypers.limusic.data.io

import com.simohypers.limusic.logger.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path.Companion.toPath
import platform.Foundation.NSURL

private fun localPath(uri: String): String? = if (uri.startsWith("file:")) NSURL.URLWithString(uri)?.path else uri

actual suspend fun readLocalImageBytes(uri: String): ByteArray? =
    withContext(Dispatchers.IO) {
        runCatching {
            val path = localPath(uri) ?: return@runCatching null
            FileSystem.SYSTEM.read(path.toPath()) { readByteArray() }
        }.onFailure {
            Logger.w("LocalImage", "Could not read $uri: ${it.message}")
        }.getOrNull()
    }

actual fun localImageExists(uri: String): Boolean =
    !uri.startsWith("file:") ||
        runCatching {
            val path = localPath(uri) ?: return@runCatching false
            FileSystem.SYSTEM.metadataOrNull(path.toPath())?.isRegularFile == true
        }.getOrDefault(false)
