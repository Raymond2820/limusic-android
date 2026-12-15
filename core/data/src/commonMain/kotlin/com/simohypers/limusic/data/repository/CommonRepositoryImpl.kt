package com.simohypers.limusic.data.repository

import com.simohypers.limusic.common.DownloadTwins
import com.simohypers.limusic.data.db.MusicDatabase
import com.simohypers.limusic.data.db.datasource.LocalDataSource
import com.simohypers.limusic.data.io.fileSystem
import com.simohypers.limusic.domain.data.entities.NotificationEntity
import com.simohypers.limusic.domain.data.model.cookie.CookieItem
import com.simohypers.limusic.domain.data.model.library.LibraryCollectionPreview
import com.simohypers.limusic.domain.data.model.library.LibraryOverview
import com.simohypers.limusic.domain.data.type.RecentlyType
import com.simohypers.limusic.domain.manager.DataStoreManager
import com.simohypers.limusic.domain.repository.CommonRepository
import com.simohypers.limusic.kotlinytmusicscraper.YouTube
import com.simohypers.limusic.kotlinytmusicscraper.models.YouTubeLocale
import com.simohypers.limusic.logger.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.IOException
import okio.Path.Companion.toPath
import okio.buffer
import okio.use
import kotlin.time.ExperimentalTime

internal class CommonRepositoryImpl(
    private val coroutineScope: CoroutineScope,
    private val database: MusicDatabase,
    private val localDataSource: LocalDataSource,
    private val youTube: YouTube,
    private val librarySync: LibrarySync,
) : CommonRepository {
    @OptIn(ExperimentalTime::class)
    override fun init(
        cookiePath: String,
        dataStoreManager: DataStoreManager,
        isDevBuild: Boolean,
    ) {
        youTube.cookiePath = cookiePath.toPath()
        coroutineScope.launch {
            val localeJob =
                launch {
                    combine(dataStoreManager.location, dataStoreManager.language) { location, language ->
                        Pair(location, language)
                    }.collectLatest { (location, language) ->
                        youTube.locale =
                            YouTubeLocale(
                                location,
                                try {
                                    language.substring(0..1)
                                } catch (e: Exception) {
                                    "en"
                                },
                            )
                    }
                }
            val ytCookieJob =
                launch {
                    dataStoreManager.cookie.distinctUntilChanged().collectLatest { cookie ->
                        if (cookie.isNotEmpty()) {
                            youTube.cookie = cookie
                        } else {
                            youTube.cookie = null
                        }
                        Logger.d("YouTube", "New cookie")
                        localDataSource.getUsedGoogleAccount()?.netscapeCookie?.let {
                            writeTextToFile(it, cookiePath)
                            Logger.d("YouTube", "Wrote cookie to file")
                        }
                    }
                }
            val pageIdJob =
                launch {
                    dataStoreManager.pageId.distinctUntilChanged().collectLatest { pageId ->
                        youTube.pageId = pageId.ifEmpty { null }
                        Logger.d("YouTube", "New pageId")
                        localDataSource.getUsedGoogleAccount()?.netscapeCookie?.let {
                            writeTextToFile(it, cookiePath)
                            Logger.d("YouTube", "Wrote cookie to file")
                        }
                    }
                }
            val authUserJob =
                launch {
                    dataStoreManager.authUser.distinctUntilChanged().collectLatest { authUser ->
                        youTube.authUser = authUser
                        Logger.d("YouTube", "New authUser")
                    }
                }
            val usingProxy =
                launch {
                    combine(
                        combine(
                            dataStoreManager.usingProxy,
                            dataStoreManager.proxyType,
                            dataStoreManager.proxyHost,
                            dataStoreManager.proxyPort,
                        ) { usingProxy, proxyType, proxyHost, proxyPort ->
                            (usingProxy == DataStoreManager.TRUE) to ProxyData(proxyType, proxyHost, proxyPort, "", "")
                        },
                        dataStoreManager.proxyUsername,
                        dataStoreManager.proxyPassword,
                    ) { (enabled, baseData), username, password ->
                        enabled to baseData.copy(username = username, password = password)
                    }.first().let { (usingProxy, data) ->
                        // Read once, at startup, like the player and downloads (getJVMProxy): a stream
                        // URL only plays from the IP that looked it up, so a live switch here sent
                        // lookups one way and streams the other until a restart. Settings says
                        // "restart to apply", as on desktop. No host is no proxy.
                        if (usingProxy && data.host.isNotBlank()) {
                            withContext(Dispatchers.IO) {
                                // Set SOCKS proxy authenticator if credentials are provided
                                if (data.type == DataStoreManager.ProxyType.PROXY_TYPE_SOCKS &&
                                    data.username.isNotEmpty() && data.password.isNotEmpty()
                                ) {
                                    setProxyAuthenticator(data.username, data.password)
                                } else {
                                    clearProxyAuthenticator()
                                }
                                youTube.setProxy(
                                    data.type == DataStoreManager.ProxyType.PROXY_TYPE_HTTP,
                                    data.host,
                                    data.port,
                                )
                            }
                        } else {
                            clearProxyAuthenticator()
                            youTube.removeProxy()
                        }
                    }
                }
            val dataSyncIdJob =
                launch {
                    dataStoreManager.dataSyncId.collectLatest { dataSyncId ->
                        youTube.dataSyncId = dataSyncId
                    }
                }
            // One visitor id for good, as desktop keeps it: fetched once (signed out too), saved, and
            // never replaced by a fresh one per launch. A new or empty id makes every request look
            // like a first visit and rebuilds the PoToken minter mid-session (#115). The DataStore
            // flow re-emits on every settings write, hence the dedupe. The one exception: an id
            // YouTube refuses outright is replaced by the scraper, and the replacement saved here.
            youTube.onVisitorDataRenewed = { dataStoreManager.setVisitorData(it) }
            val visitorDataJob =
                launch {
                    dataStoreManager.visitorData.distinctUntilChanged().collectLatest { visitorData ->
                        youTube.visitorData = visitorData
                        if (visitorData.isEmpty()) youTube.visitorData()?.let { dataStoreManager.setVisitorData(it) }
                    }
                }

            localeJob.join()
            ytCookieJob.join()
            pageIdJob.join()
            authUserJob.join()
            usingProxy.join()
            dataSyncIdJob.join()
            visitorDataJob.join()
        }
    }

    // Database
    override fun closeDatabase() {
        database.close()
    }

    override fun getDatabasePath() =
        com.simohypers.limusic.data.db
            .getDatabasePath()

    override suspend fun databaseDaoCheckpoint() = localDataSource.checkpoint()

    // Recently data
    override fun getAllRecentData(): Flow<List<RecentlyType>> =
        flow {
            emit(localDataSource.getAllRecentData())
        }.flowOn(Dispatchers.IO)

    override fun unsyncedLibrary(): Flow<Set<String>> = librarySync.keys()

    override suspend fun markSynced(key: String) = librarySync.mark(key, false)

    override fun getLibraryOverview(): Flow<LibraryOverview> =
        combine(
            collectionPreview(localDataSource.countLikedSongs(), localDataSource.getLikedSongThumbnails(LIBRARY_ARTWORK)),
            collectionPreview(localDataSource.countFollowedArtists(), localDataSource.getFollowedArtistThumbnails(LIBRARY_ARTWORK)),
            // Already capped at 50 by its own query, so the list size is the count the card shows.
            localDataSource.getMostPlayedSongs().map { songs ->
                LibraryCollectionPreview(songs.size, songs.mapNotNull { it.thumbnails }.take(LIBRARY_ARTWORK))
            },
            collectionPreview(
                // Twins are downloaded songs the Downloaded list leaves out.
                combine(localDataSource.countDownloadedSongs(), DownloadTwins.map) { n, twins -> (n - twins.size).coerceAtLeast(0) },
                localDataSource.getDownloadedSongThumbnails(LIBRARY_ARTWORK),
            ),
        ) { favorite, followed, mostPlayed, downloaded ->
            LibraryOverview(favorite, followed, mostPlayed, downloaded)
        }.distinctUntilChanged()
            .flowOn(Dispatchers.IO)

    private fun collectionPreview(
        count: Flow<Int>,
        thumbnails: Flow<List<String?>>,
    ): Flow<LibraryCollectionPreview> = combine(count, thumbnails) { n, urls -> LibraryCollectionPreview(n, urls.filterNotNull()) }

    // Notifications
    override suspend fun insertNotification(notificationEntity: NotificationEntity) =
        withContext(Dispatchers.IO) {
            localDataSource.insertNotification(notificationEntity)
        }

    override suspend fun getAllNotifications(): Flow<List<NotificationEntity>?> =
        flow {
            emit(localDataSource.getAllNotification())
        }.flowOn(Dispatchers.IO)

    override suspend fun isNotificationExists(link: String): Boolean =
        withContext(Dispatchers.IO) {
            localDataSource.countNotificationByLink(link) > 0
        }

    override suspend fun deleteNotification(id: Long) =
        withContext(Dispatchers.IO) {
            localDataSource.deleteNotification(id)
        }

    override suspend fun clearNotifications() = withContext(Dispatchers.IO) { localDataSource.deleteAllNotifications() }

    override suspend fun writeTextToFile(
        text: String,
        filePath: String,
    ): Boolean {
        try {
            fileSystem().sink(filePath.toPath()).buffer().use { sink ->
                sink.writeUtf8(text)
                sink.close()
                return true
            }
        } catch (e: IOException) {
            Logger.w("CommonRepositoryImpl", "writeTextToFile: $e")
            return false
        }
    }

    /**
     * Original from YTDLnis app
     */
    override suspend fun getCookiesFromInternalDatabase(
        url: String,
        packageName: String,
    ): CookieItem =
        withContext(Dispatchers.IO) {
            return@withContext getCookies(
                url,
                packageName,
            )
        }
}

private data class ProxyData(
    val type: DataStoreManager.ProxyType,
    val host: String,
    val port: Int,
    val username: String,
    val password: String,
)

expect fun setProxyAuthenticator(username: String, password: String)

expect fun clearProxyAuthenticator()

/** Newest artwork per Your library card; the card draws as many of these as its fan has slots. */
private const val LIBRARY_ARTWORK = 3

expect fun getCookies(
    url: String,
    packageName: String,
): CookieItem