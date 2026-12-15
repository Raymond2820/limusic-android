package com.simohypers.limusic.data.di.loader

import com.simohypers.limusic.common.Config.SERVICE_SCOPE
import com.simohypers.limusic.data.mediaservice.AvPlayerAdapter
import com.simohypers.limusic.data.mediaservice.NowPlayingCenter
import com.simohypers.limusic.data.mediaservice.streamRepositoryResolver
import com.simohypers.limusic.domain.data.entities.SongEntity
import com.simohypers.limusic.domain.data.model.download.DownloadQueue
import com.simohypers.limusic.domain.mediaservice.handler.DownloadHandler
import com.simohypers.limusic.domain.mediaservice.handler.MediaPlayerHandler
import com.simohypers.limusic.domain.mediaservice.player.MediaPlayerInterface
import com.simohypers.limusic.domain.repository.CacheRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.koin.core.context.loadKoinModules
import org.koin.core.qualifier.named
import org.koin.dsl.module

/**
 * The parts of Android's Media3ServiceModule that shared code injects: the service scope, the player
 * (AVPlayer), the lock screen controls (the session's part), the download handler and the cache repository. No downloads yet (5.4), so the last two
 * are idle.
 */
actual fun loadMediaService() {
    loadKoinModules(
        module {
            single<CoroutineScope>(qualifier = named(SERVICE_SCOPE), createdAtStart = true) {
                CoroutineScope(Dispatchers.Main + SupervisorJob())
            }
            // MediaServiceHandlerImpl asks Koin for it while Koin starts, on the main thread.
            single<MediaPlayerInterface> { AvPlayerAdapter(streamRepositoryResolver(get(), get())) }
            // Lock screen / Control Center; startLimusic() starts it once Koin is up.
            single { NowPlayingCenter(get<MediaPlayerHandler>()) }
            single<DownloadHandler> { IdleDownloadHandler() }
            single<CacheRepository> { EmptyCacheRepository() }
        },
    )
}

/** Downloads are task 5.4: nothing is queued and every request is turned away. */
private class IdleDownloadHandler : DownloadHandler {
    override val queue: StateFlow<DownloadQueue> = MutableStateFlow(DownloadQueue())

    override suspend fun downloadTracks(songs: List<SongEntity>): List<String> = songs.map { it.videoId }

    override fun removeDownload(videoId: String) {}

    override suspend fun releaseDownloads(videoIds: List<String>) {}

    override fun removeAllDownloads() {}

    override fun setPaused(paused: Boolean) {}

    override fun resumeLeftovers() {}
}

/** No player or download cache on iOS yet. */
private class EmptyCacheRepository : CacheRepository {
    override suspend fun getCacheSize(cacheName: String): Long = 0L

    override fun clearCache(cacheName: String) {}

    override suspend fun getAllCacheKeys(cacheName: String): List<String> = emptyList()
}
