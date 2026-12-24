package com.simohypers.limusic.data.ai

import com.simohypers.limusic.data.io.fileDir
import com.simohypers.limusic.data.io.fileSystem
import com.simohypers.limusic.domain.manager.DataStoreManager
import com.simohypers.limusic.domain.utils.AI_CHECKED_KEY
import com.simohypers.limusic.domain.utils.AiFile
import com.simohypers.limusic.domain.utils.AiFilter
import com.simohypers.limusic.domain.utils.AiList
import com.simohypers.limusic.domain.utils.aiAllowed
import com.simohypers.limusic.domain.utils.aiFilterOn
import com.simohypers.limusic.domain.utils.aiEtag
import com.simohypers.limusic.domain.utils.aiMarked
import com.simohypers.limusic.ktorext.getEngine
import com.simohypers.limusic.logger.Logger
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okio.Path.Companion.toPath
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/**
 * The AI filter's two lists (desktop's `aifilter.rs`): downloaded from the Limusic lyrics server
 * while the switch is on, at most twice a day, kept in app storage (not the cache, which Clear
 * cache empties), and turned with the listener's corrections into [AiFilter.list]. Nothing is
 * fetched while the switch is off. The lists are never bundled: AiSList's licence is CC BY-NC.
 */
class AiLists(
    private val store: DataStoreManager,
    root: String,
) {
    private val root = root.trimEnd('/')
    private val dir = "${fileDir()}/ai-lists".toPath()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val written = MutableStateFlow(0)
    private val http =
        HttpClient(getEngine()) {
            expectSuccess = false
            install(HttpTimeout) { requestTimeoutMillis = 60_000 }
        }

    init {
        // Rebuilt on the switch, a correction or a new download.
        scope.launch {
            combine(store.aiFilterOn(), store.aiMarked(), store.aiAllowed(), written) { on, marked, allowed, _ ->
                if (on) AiList(read(AiFile.CHANNELS), read(AiFile.NAMES), marked, allowed) else AiList.EMPTY
            }.collect { AiFilter.list.value = it }
        }
        // On at launch or switched on: check now, then hourly (a no-op until 12 h passed).
        scope.launch {
            store.aiFilterOn().distinctUntilChanged().collectLatest { on ->
                while (on) {
                    refresh()
                    delay(HOUR_MS)
                }
            }
        }
    }

    private fun file(kind: Int) = dir / if (kind == AiFile.CHANNELS) "channels.bin" else "names.bin"

    private fun bytes(kind: Int): ByteArray? = runCatching { fileSystem().read(file(kind)) { readByteArray() } }.getOrNull()

    private fun read(kind: Int): AiFile = bytes(kind)?.let { AiFile.decode(kind, it) } ?: AiFile.EMPTY

    @OptIn(ExperimentalTime::class)
    private suspend fun refresh() {
        val now = Clock.System.now().epochSeconds
        val last = store.getString(AI_CHECKED_KEY).first()?.toLongOrNull() ?: 0
        val missing = KINDS.any { !fileSystem().exists(file(it)) }
        if (!missing && now - last in 0 until EVERY_S) return
        var changed = false
        var ok = true
        for (kind in KINDS) {
            // Turned off meanwhile: nothing more is asked for.
            if (!store.aiFilterOn().first()) return
            runCatching { fetch(kind) }
                .onSuccess { changed = changed || it }
                .onFailure {
                    ok = false
                    Logger.w(TAG, "AI list $kind not updated: ${it.message}")
                }
        }
        if (ok) store.putString(AI_CHECKED_KEY, now.toString())
        if (changed) written.value++
    }

    /** One list, unless the copy on disk is current. True when a new file was written. */
    private suspend fun fetch(kind: Int): Boolean {
        val have = bytes(kind)?.takeIf { AiFile.decode(kind, it) != null }
        val response =
            http.get("$root/v1/ai/${file(kind).name}") {
                header(HttpHeaders.UserAgent, USER_AGENT)
                have?.let { header(HttpHeaders.IfNoneMatch, aiEtag(it)) }
            }
        return when (response.status) {
            HttpStatusCode.NotModified -> false
            HttpStatusCode.OK -> {
                val body = response.bodyAsBytes()
                // Never replace a good copy with something that does not read.
                checkNotNull(AiFile.decode(kind, body)) { "the list did not decode" }
                val tmp = dir / "${file(kind).name}.tmp"
                fileSystem().createDirectories(dir)
                fileSystem().write(tmp) { write(body) }
                fileSystem().atomicMove(tmp, file(kind))
                true
            }
            else -> error("HTTP ${response.status.value}")
        }
    }

    companion object {
        private const val TAG = "AiLists"
        private val KINDS = listOf(AiFile.CHANNELS, AiFile.NAMES)

        /** Both lists grow by tens of entries a day; twice a day is fresh enough, and a 304 costs nothing. */
        private const val EVERY_S = 12 * 3600L
        private const val HOUR_MS = 3_600_000L
        private const val USER_AGENT = "Limusic Android (https://github.com/SimoHypers/limusic)"
    }
}
