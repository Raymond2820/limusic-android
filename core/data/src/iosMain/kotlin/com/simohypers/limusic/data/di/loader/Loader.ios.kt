package com.simohypers.limusic.data.di.loader

import com.simohypers.limusic.common.Config
import com.simohypers.limusic.common.Config.SERVICE_SCOPE
import com.simohypers.limusic.common.DownloadTwins
import com.simohypers.limusic.data.download.DownloadFiles
import com.simohypers.limusic.data.download.IosDownloadTwins
import com.simohypers.limusic.data.download.IosDownloadHandler
import com.simohypers.limusic.data.mediaservice.AvPlayerAdapter
import com.simohypers.limusic.data.mediaservice.NowPlayingCenter
import com.simohypers.limusic.data.mediaservice.engine.AudioEngineChoice
import com.simohypers.limusic.data.mediaservice.engine.EnginePlayerAdapter
import com.simohypers.limusic.data.mediaservice.streamRepositoryResolver
import com.simohypers.limusic.domain.mediaservice.handler.DownloadHandler
import com.simohypers.limusic.domain.mediaservice.handler.MediaPlayerHandler
import com.simohypers.limusic.domain.mediaservice.player.MediaPlayerInterface
import com.simohypers.limusic.domain.repository.CacheRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import org.koin.core.context.loadKoinModules
import org.koin.core.qualifier.named
import org.koin.dsl.module

/**
 * The parts of Android's Media3ServiceModule that shared code injects: the service scope, the player
 * (AVPlayer, or the audio engine), the lock screen controls (the session's part), the download handler and the cache repository.
 */
actual fun loadMediaService() {
    loadKoinModules(
        module {
            single<CoroutineScope>(qualifier = named(SERVICE_SCOPE), createdAtStart = true) {
                CoroutineScope(Dispatchers.Main + SupervisorJob())
            }
            // MediaServiceHandlerImpl asks Koin for it while Koin starts, on the main thread. Advanced: the audio
            // engine (phase 7, docs/audio-engine.md); picked at launch only.
            single<MediaPlayerInterface> {
                val resolver = streamRepositoryResolver(get(), get())
                if (AudioEngineChoice.advanced()) EnginePlayerAdapter(resolver, get(), get()) else AvPlayerAdapter(resolver)
            }
            // Lock screen / Control Center; startLimusic() starts it once Koin is up.
            single { NowPlayingCenter(get<MediaPlayerHandler>()) }
            single<DownloadHandler> { IosDownloadHandler(get(), get(), get(), get()) }
            single<CacheRepository> { IosCacheRepository() }
        },
    )
}

/**
 * The download folder's size and its finished songs. No player cache on iOS: AVPlayer streams
 * without one. No canvas cache either.
 */
private class IosCacheRepository : CacheRepository {
    override suspend fun getCacheSize(cacheName: String): Long =
        if (cacheName == Config.DOWNLOAD_CACHE) withContext(Dispatchers.IO) { DownloadFiles.totalSize() } else 0L

    // The handler empties the folder (removeAllDownloads) before Settings calls this.
    override fun clearCache(cacheName: String) {}

    override suspend fun getAllCacheKeys(cacheName: String): List<String> =
        if (cacheName == Config.DOWNLOAD_CACHE) {
            withContext(Dispatchers.IO) {
                val keys = DownloadFiles.finished()
                IosDownloadTwins.load()
                // A twin counts while the copy it plays is there.
                (keys + DownloadTwins.map.value.filterValues { it in keys }.keys).toList()
            }
        } else {
            emptyList()
        }
}
