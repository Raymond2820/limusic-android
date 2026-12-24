package com.simohypers.limusic.data.dataStore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.simohypers.limusic.common.SELECTED_LANGUAGE
import com.simohypers.limusic.common.SUPPORTED_LANGUAGE
import com.simohypers.limusic.domain.data.model.network.ProxyConfiguration
import com.simohypers.limusic.domain.manager.DataStoreManager
import com.simohypers.limusic.domain.manager.DataStoreManager.Values.FALSE
import com.simohypers.limusic.domain.manager.DataStoreManager.Values.PROXY_TYPE_HTTP
import com.simohypers.limusic.domain.manager.DataStoreManager.Values.PROXY_TYPE_SOCKS
import com.simohypers.limusic.domain.manager.DataStoreManager.Values.REPEAT_ALL
import com.simohypers.limusic.domain.manager.DataStoreManager.Values.REPEAT_MODE_OFF
import com.simohypers.limusic.domain.manager.DataStoreManager.Values.REPEAT_ONE
import com.simohypers.limusic.domain.manager.DataStoreManager.Values.TRUE
import com.simohypers.limusic.logger.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import com.simohypers.limusic.common.QUALITY as COMMON_QUALITY
import com.simohypers.limusic.common.STREAM_QUALITY

internal class DataStoreManagerImpl(
    private val settingsDataStore: DataStore<Preferences>,
) : DataStoreManager {
    override val appVersion: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[APP_VERSION] ?: ""
        }

    override suspend fun setAppVersion(version: String) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[APP_VERSION] = version
            }
        }
    }

    override val location: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[LOCATION] ?: "US"
        }

    override suspend fun setLocation(location: String) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[LOCATION] = location
            }
        }
    }

    override val moodAndGenresCache: Flow<String?> =
        settingsDataStore.data.map { preferences ->
            preferences[MOOD_AND_GENRES_CACHE]
        }

    override suspend fun setMoodAndGenresCache(json: String) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[MOOD_AND_GENRES_CACHE] = json
            }
        }
    }

    override val moodArtworkCache: Flow<String?> =
        settingsDataStore.data.map { preferences ->
            preferences[MOOD_ARTWORK_CACHE]
        }

    override suspend fun setMoodArtworkCache(json: String) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[MOOD_ARTWORK_CACHE] = json
            }
        }
    }

    override val quality: Flow<String> =
        settingsDataStore.data.map { preferences ->
            // High by default: the best rendition YouTube gives this account (see StreamRepositoryImpl).
            preferences[QUALITY] ?: STREAM_QUALITY.HIGH
        }

    override suspend fun setQuality(quality: String) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[QUALITY] = quality
            }
        }
    }

    override val downloadQuality: Flow<String> =
        settingsDataStore.data.map { preferences ->
            // High by default: the best rendition YouTube gives this account (see StreamRepositoryImpl).
            preferences[DOWNLOAD_QUALITY] ?: COMMON_QUALITY.items[2].toString()
        }

    override suspend fun setDownloadQuality(quality: String) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[DOWNLOAD_QUALITY] = quality
            }
        }
    }

    override val videoDownloadQuality: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[VIDEO_DOWNLOAD_QUALITY] ?: "720p"
        }

    override suspend fun setVideoDownloadQuality(quality: String) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[VIDEO_DOWNLOAD_QUALITY] = quality
            }
        }
    }

    override val language: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[stringPreferencesKey(SELECTED_LANGUAGE)] ?: SUPPORTED_LANGUAGE.codes.first()
        }

    override fun getString(key: String): Flow<String?> =
        settingsDataStore.data.map { preferences ->
            preferences[stringPreferencesKey(key)]
        }

    override suspend fun putString(
        key: String,
        value: String,
    ) {
        // Off the caller's thread, like every other write here. DataStore runs an edit's transform in
        // the caller's context, so a write asked for from the main thread needs the main thread to
        // finish. When the player's runBlocking holds the main thread waiting on a later write, the two
        // wait on each other for good: an ANR at launch on 2026-10-10, when the remote config's
        // promos block was saved from the main-thread service scope as playback started.
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[stringPreferencesKey(key)] = value
            }
        }
    }

    override val loggedIn: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[LOGGED_IN] ?: FALSE
        }

    override val cookie: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[COOKIE] ?: ""
        }

    override val pageId: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[PAGE_ID] ?: ""
        }

    override val authUser: Flow<Int> =
        settingsDataStore.data.map { preferences ->
            preferences[AUTH_USER] ?: 0
        }

    override suspend fun setCookie(
        cookie: String,
        pageId: String?,
        authUser: Int,
    ) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[COOKIE] = cookie
                settings[PAGE_ID] = pageId ?: ""
                settings[AUTH_USER] = authUser
            }
        }
    }

    override suspend fun setLoggedIn(logged: Boolean) {
        withContext(Dispatchers.IO) {
            if (logged) {
                settingsDataStore.edit { settings ->
                    settings[LOGGED_IN] = TRUE
                }
            } else {
                settingsDataStore.edit { settings ->
                    settings[LOGGED_IN] = FALSE
                }
            }
        }
    }

    override val normalizeVolume: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[NORMALIZE_VOLUME] ?: FALSE
        }

    override suspend fun setNormalizeVolume(normalize: Boolean) {
        withContext(Dispatchers.IO) {
            if (normalize) {
                settingsDataStore.edit { settings ->
                    settings[NORMALIZE_VOLUME] = TRUE
                }
            } else {
                settingsDataStore.edit { settings ->
                    settings[NORMALIZE_VOLUME] = FALSE
                }
            }
        }
    }

    override val skipSilent: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[SKIP_SILENT] ?: FALSE
        }

    override suspend fun setSkipSilent(skip: Boolean) {
        withContext(Dispatchers.IO) {
            if (skip) {
                settingsDataStore.edit { settings ->
                    settings[SKIP_SILENT] = TRUE
                }
            } else {
                settingsDataStore.edit { settings ->
                    settings[SKIP_SILENT] = FALSE
                }
            }
        }
    }

    override val saveStateOfPlayback: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[SAVE_STATE_OF_PLAYBACK] ?: FALSE
        }

    override suspend fun setSaveStateOfPlayback(save: Boolean) {
        withContext(Dispatchers.IO) {
            if (save) {
                settingsDataStore.edit { settings ->
                    settings[SAVE_STATE_OF_PLAYBACK] = TRUE
                }
            } else {
                settingsDataStore.edit { settings ->
                    settings[SAVE_STATE_OF_PLAYBACK] = FALSE
                }
            }
        }
    }

    override val shuffleKey: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[SHUFFLE_KEY] ?: FALSE
        }
    override val repeatKey: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[REPEAT_KEY] ?: REPEAT_MODE_OFF
        }

    override suspend fun recoverShuffleAndRepeatKey(
        shuffle: Boolean,
        repeat: Int,
    ) {
        withContext(Dispatchers.IO) {
            if (shuffle) {
                settingsDataStore.edit { settings ->
                    settings[SHUFFLE_KEY] = TRUE
                }
            } else {
                settingsDataStore.edit { settings ->
                    settings[SHUFFLE_KEY] = FALSE
                }
            }
            settingsDataStore.edit { settings ->
                settings[REPEAT_KEY] =
                    when (repeat) {
                        1 -> REPEAT_ONE
                        2 -> REPEAT_ALL
                        0 -> REPEAT_MODE_OFF
                        else -> REPEAT_MODE_OFF
                    }
            }
        }
    }

    override val saveRecentSongAndQueue: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[SAVE_RECENT_SONG] ?: FALSE
        }

    override suspend fun setSaveRecentSongAndQueue(save: Boolean) {
        withContext(Dispatchers.IO) {
            if (save) {
                settingsDataStore.edit { settings ->
                    settings[SAVE_RECENT_SONG] = TRUE
                }
            } else {
                settingsDataStore.edit { settings ->
                    settings[SAVE_RECENT_SONG] = FALSE
                }
            }
        }
    }

    override val recentMediaId =
        settingsDataStore.data.map { preferences ->
            preferences[RECENT_SONG_MEDIA_ID_KEY] ?: ""
        }
    override val recentPosition =
        settingsDataStore.data.map { preferences ->
            preferences[RECENT_SONG_POSITION_KEY] ?: "0"
        }

    override suspend fun saveRecentSong(
        mediaId: String,
        position: Long,
    ) {
        Logger.d("saveRecentSong", "$mediaId $position")
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[RECENT_SONG_MEDIA_ID_KEY] = mediaId
                settings[RECENT_SONG_POSITION_KEY] = position.toString()
            }
        }
    }

    override val playlistFromSaved =
        settingsDataStore.data.map { preferences ->
            preferences[FROM_SAVED_PLAYLIST] ?: ""
        }

    override suspend fun setPlaylistFromSaved(playlist: String) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[FROM_SAVED_PLAYLIST] = playlist
            }
        }
    }

    override val sendBackToGoogle =
        settingsDataStore.data.map { preferences ->
            preferences[SEND_BACK_TO_GOOGLE] ?: FALSE
        }

    override suspend fun setSendBackToGoogle(send: Boolean) {
        withContext(Dispatchers.IO) {
            if (send) {
                settingsDataStore.edit { settings ->
                    settings[SEND_BACK_TO_GOOGLE] = TRUE
                }
            } else {
                settingsDataStore.edit { settings ->
                    settings[SEND_BACK_TO_GOOGLE] = FALSE
                }
            }
        }
    }

    override val lyricsProviders =
        settingsDataStore.data.map { preferences ->
            preferences[LYRICS_PROVIDERS].orEmpty()
        }

    override suspend fun setLyricsProviders(order: String) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[LYRICS_PROVIDERS] = order
            }
        }
    }

    override val maxSongCacheSize =
        settingsDataStore.data.map { preferences ->
            preferences[MAX_SONG_CACHE_SIZE] ?: -1
        }

    override suspend fun setMaxSongCacheSize(size: Int) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[MAX_SONG_CACHE_SIZE] = size
            }
        }
    }

    override val watchVideoInsteadOfPlayingAudio =
        settingsDataStore.data.map { preferences ->
            preferences[WATCH_VIDEO_INSTEAD_OF_PLAYING_AUDIO] ?: FALSE
        }

    override suspend fun setWatchVideoInsteadOfPlayingAudio(watch: Boolean) {
        withContext(Dispatchers.IO) {
            if (watch) {
                settingsDataStore.edit { settings ->
                    settings[WATCH_VIDEO_INSTEAD_OF_PLAYING_AUDIO] = TRUE
                }
            } else {
                settingsDataStore.edit { settings ->
                    settings[WATCH_VIDEO_INSTEAD_OF_PLAYING_AUDIO] = FALSE
                }
            }
        }
    }

    override val radioAudioOnly =
        settingsDataStore.data.map { preferences ->
            preferences[RADIO_AUDIO_ONLY] ?: FALSE
        }

    override suspend fun setRadioAudioOnly(audioOnly: Boolean) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[RADIO_AUDIO_ONLY] = if (audioOnly) TRUE else FALSE
            }
        }
    }

    override val playerVolume: Flow<Float> =
        settingsDataStore.data.map { preferences ->
            preferences[PLAYER_VOLUME] ?: 1.0f
        }

    override suspend fun setPlayerVolume(volume: Float) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[PLAYER_VOLUME] = volume.coerceIn(0f, 1f)
            }
        }
    }

    override val videoQuality =
        settingsDataStore.data.map { preferences ->
            preferences[VIDEO_QUALITY] ?: "720p"
        }

    override suspend fun setVideoQuality(quality: String) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[VIDEO_QUALITY] = quality
            }
        }
    }

    override val equalizerEnabled: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[EQUALIZER_ENABLED] ?: FALSE
        }

    override suspend fun setEqualizerEnabled(enabled: Boolean) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[EQUALIZER_ENABLED] = if (enabled) TRUE else FALSE
            }
        }
    }

    override val equalizerBands: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[EQUALIZER_BANDS] ?: ""
        }

    override suspend fun setEqualizerBands(bandsDb: List<Float>) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                // Blank when flat, so "no equalizer" and "an equalizer set to zero" are the same
                // stored state and neither installs a filter chain.
                settings[EQUALIZER_BANDS] =
                    if (bandsDb.all { it == 0f }) "" else bandsDb.joinToString(",")
            }
        }
    }

    override val equalizerPreamp: Flow<Float> =
        settingsDataStore.data.map { preferences ->
            preferences[EQUALIZER_PREAMP]?.toFloatOrNull() ?: 0f
        }

    override suspend fun setEqualizerPreamp(preampDb: Float) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[EQUALIZER_PREAMP] = preampDb.toString()
            }
        }
    }

    override val equalizerType =
        settingsDataStore.data.map { preferences ->
            preferences[EQUALIZER_TYPE] ?: DataStoreManager.EQUALIZER_TYPE_BUILT_IN
        }

    override suspend fun setEqualizerType(type: String) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[EQUALIZER_TYPE] = type
            }
        }
    }

    override val equalizerAutoEqProfile: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[EQUALIZER_AUTOEQ_PROFILE] ?: ""
        }

    override suspend fun setEqualizerAutoEqProfile(
        label: String,
        bandsDb: List<Float>,
    ) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[EQUALIZER_AUTOEQ_PROFILE] =
                    if (label.isBlank()) "" else label + "\n" + bandsDb.joinToString(",")
            }
        }
    }

    override val amAnimatedArtwork: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[AM_ANIMATED_ARTWORK] ?: FALSE
        }

    override suspend fun setAMAnimatedArtwork(enabled: Boolean) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[AM_ANIMATED_ARTWORK] = if (enabled) TRUE else FALSE
            }
        }
    }

    override val homeLimit: Flow<Int> =
        settingsDataStore.data.map { preferences ->
            preferences[HOME_LIMIT] ?: 5
        }

    override suspend fun setHomeLimit(limit: Int) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[HOME_LIMIT] = limit
            }
        }
    }

    override val chartKey =
        settingsDataStore.data.map { preferences ->
            preferences[CHART_KEY] ?: "ZZ"
        }

    override suspend fun setChartKey(key: String) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[CHART_KEY] = key
            }
        }
    }

    override val themeMode =
        settingsDataStore.data.map { preferences ->
            preferences[THEME_MODE] ?: DataStoreManager.THEME_MODE_DARK
        }

    override suspend fun setThemeMode(mode: String) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[THEME_MODE] = mode
            }
        }
    }

    override val themeColorSource =
        settingsDataStore.data.map { preferences ->
            preferences[THEME_COLOR_SOURCE] ?: DataStoreManager.THEME_COLOR_DEFAULT
        }

    override val artworkColors =
        settingsDataStore.data.map { preferences ->
            preferences[ARTWORK_COLORS] ?: TRUE
        }

    override suspend fun setArtworkColors(enable: Boolean) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[ARTWORK_COLORS] = if (enable) TRUE else FALSE
            }
        }
    }

    override val customThemeColor =
        settingsDataStore.data.map { preferences ->
            preferences[CUSTOM_THEME_COLOR] ?: DataStoreManager.DEFAULT_THEME_COLOR_HEX
        }

    override val nowPlayingStyle =
        settingsDataStore.data.map { preferences ->
            preferences[NOW_PLAYING_STYLE] ?: DataStoreManager.NOW_PLAYING_STYLE_SPOTIFY
        }

    override suspend fun setNowPlayingStyle(style: String) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[NOW_PLAYING_STYLE] = style
            }
        }
    }


    override val romanizationLanguages =
        settingsDataStore.data.map { preferences ->
            preferences[ROMANIZATION_LANGUAGES] ?: ""
        }

    override suspend fun setRomanizationLanguages(languages: String) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[ROMANIZATION_LANGUAGES] = languages
            }
        }
    }

    override val lyricsOffsetMs =
        settingsDataStore.data.map { preferences ->
            preferences[LYRICS_OFFSET_MS] ?: 0
        }

    override suspend fun setLyricsOffsetMs(offsetMs: Int) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[LYRICS_OFFSET_MS] = offsetMs
            }
        }
    }

    override val lyricsTextSize =
        settingsDataStore.data.map { preferences ->
            preferences[LYRICS_TEXT_SIZE] ?: 1f
        }

    override suspend fun setLyricsTextSize(scale: Float) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[LYRICS_TEXT_SIZE] = scale
            }
        }
    }

    override val lyricsRomanized =
        settingsDataStore.data.map { preferences ->
            preferences[LYRICS_ROMANIZED] != FALSE
        }

    override suspend fun setLyricsRomanized(on: Boolean) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[LYRICS_ROMANIZED] = if (on) TRUE else FALSE
            }
        }
    }

    override val coverLyricRomanized =
        settingsDataStore.data.map { preferences ->
            preferences[COVER_LYRIC_ROMANIZED] == TRUE
        }

    override suspend fun setCoverLyricRomanized(on: Boolean) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[COVER_LYRIC_ROMANIZED] = if (on) TRUE else FALSE
            }
        }
    }

    override val openPlayerOnPlay =
        settingsDataStore.data.map { preferences ->
            preferences[OPEN_PLAYER_ON_PLAY] == TRUE
        }

    override suspend fun setOpenPlayerOnPlay(on: Boolean) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[OPEN_PLAYER_ON_PLAY] = if (on) TRUE else FALSE
            }
        }
    }

    // Defaults to on: unset reads as on.
    override val pauseAtZeroVolume =
        settingsDataStore.data.map { preferences ->
            preferences[PAUSE_AT_ZERO_VOLUME] != FALSE
        }

    override suspend fun setPauseAtZeroVolume(on: Boolean) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[PAUSE_AT_ZERO_VOLUME] = if (on) TRUE else FALSE
            }
        }
    }

    override val usingProxy =
        settingsDataStore.data.map { preferences ->
            preferences[USING_PROXY] ?: FALSE
        }

    override suspend fun setUsingProxy(usingProxy: Boolean) {
        withContext(Dispatchers.IO) {
            if (usingProxy) {
                settingsDataStore.edit { settings ->
                    settings[USING_PROXY] = TRUE
                }
            } else {
                settingsDataStore.edit { settings ->
                    settings[USING_PROXY] = FALSE
                }
            }
        }
    }

    override val proxyType =
        settingsDataStore.data
            .map { preferences ->
                preferences[PROXY_TYPE]
            }.map {
                when (it) {
                    PROXY_TYPE_HTTP -> DataStoreManager.ProxyType.PROXY_TYPE_HTTP
                    PROXY_TYPE_SOCKS -> DataStoreManager.ProxyType.PROXY_TYPE_SOCKS
                    else -> DataStoreManager.ProxyType.PROXY_TYPE_HTTP
                }
            }

    override suspend fun setProxyType(proxyType: DataStoreManager.ProxyType) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[PROXY_TYPE] =
                    when (proxyType) {
                        DataStoreManager.ProxyType.PROXY_TYPE_HTTP -> PROXY_TYPE_HTTP
                        DataStoreManager.ProxyType.PROXY_TYPE_SOCKS -> PROXY_TYPE_SOCKS
                    }
            }
        }
    }

    override val proxyHost =
        settingsDataStore.data.map { preferences ->
            preferences[PROXY_HOST] ?: ""
        }

    override suspend fun setProxyHost(proxyHost: String) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[PROXY_HOST] = proxyHost
            }
        }
    }

    override val proxyPort =
        settingsDataStore.data.map { preferences ->
            preferences[PROXY_PORT] ?: 8000
        }

    override suspend fun setProxyPort(proxyPort: Int) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[PROXY_PORT] = proxyPort
            }
        }
    }

    override val proxyUsername =
        settingsDataStore.data.map { preferences ->
            preferences[PROXY_USERNAME] ?: ""
        }

    override suspend fun setProxyUsername(proxyUsername: String) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[PROXY_USERNAME] = proxyUsername
            }
        }
    }

    override val proxyPassword =
        settingsDataStore.data.map { preferences ->
            preferences[PROXY_PASSWORD] ?: ""
        }

    override suspend fun setProxyPassword(proxyPassword: String) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[PROXY_PASSWORD] = proxyPassword
            }
        }
    }

    override fun getJVMProxy(): ProxyConfiguration? =
        runBlocking {
            try {
                // A switch turned on with no host is no proxy: "" resolves to localhost, and the
                // player then sent every stream to [::1]:8000.
                val proxyHost = proxyHost.first()
                if (usingProxy.first() == TRUE && proxyHost.isNotBlank()) {
                    val proxyType = proxyType.first()
                    val proxyPort = proxyPort.first()
                    val proxyUsername = proxyUsername.first()
                    val proxyPassword = proxyPassword.first()
                    return@runBlocking ProxyConfiguration(
                        proxyHost,
                        proxyPort,
                        proxyType,
                        proxyUsername.ifEmpty { null },
                        proxyPassword.ifEmpty { null },
                    )
                } else {
                    return@runBlocking null
                }
            } catch (e: Exception) {
                Logger.w("DataStoreManagerImpl", "getJVMProxy: $e")
                return@runBlocking null
            }
        }

    override val endlessQueue =
        settingsDataStore.data.map { preferences ->
            preferences[ENDLESS_QUEUE] ?: TRUE
        }

    override suspend fun setEndlessQueue(endlessQueue: Boolean) {
        withContext(Dispatchers.IO) {
            if (endlessQueue) {
                settingsDataStore.edit { settings ->
                    settings[ENDLESS_QUEUE] = TRUE
                }
            } else {
                settingsDataStore.edit { settings ->
                    settings[ENDLESS_QUEUE] = FALSE
                }
            }
        }
    }

    override val keepYouTubePlaylistOffline: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[KEEP_YOUTUBE_PLAYLIST_OFFLINE] ?: FALSE
        }

    override suspend fun setKeepYouTubePlaylistOffline(keep: Boolean) {
        withContext(Dispatchers.IO) {
            if (keep) {
                settingsDataStore.edit { settings ->
                    settings[KEEP_YOUTUBE_PLAYLIST_OFFLINE] = TRUE
                }
            } else {
                settingsDataStore.edit { settings ->
                    settings[KEEP_YOUTUBE_PLAYLIST_OFFLINE] = FALSE
                }
            }
        }
    }

    override val combineLocalAndYouTubeLiked: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[COMBINE_LOCAL_AND_YOUTUBE_LIKED] ?: FALSE
        }

    override suspend fun setCombineLocalAndYouTubeLiked(combine: Boolean) {
        withContext(Dispatchers.IO) {
            if (combine) {
                settingsDataStore.edit { settings ->
                    settings[COMBINE_LOCAL_AND_YOUTUBE_LIKED] = TRUE
                }
            } else {
                settingsDataStore.edit { settings ->
                    settings[COMBINE_LOCAL_AND_YOUTUBE_LIKED] = FALSE
                }
            }
        }
    }

    override val playbackSpeed =
        settingsDataStore.data.map { preferences ->
            preferences[PLAYBACK_SPEED] ?: 1.0f
        }

    override fun setPlaybackSpeed(speed: Float) {
        runBlocking {
            settingsDataStore.edit { settings ->
                settings[PLAYBACK_SPEED] = speed
            }
        }
    }

    override val pitch =
        settingsDataStore.data.map { preferences ->
            preferences[PITCH] ?: 0
        }

    override fun setPitch(pitch: Int) {
        runBlocking {
            settingsDataStore.edit { settings ->
                settings[PITCH] = pitch
            }
        }
    }

    override val dataSyncId =
        settingsDataStore.data.map { preferences ->
            preferences[DATA_SYNC_ID] ?: ""
        }

    override suspend fun setDataSyncId(dataSyncId: String) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[DATA_SYNC_ID] = dataSyncId
            }
        }
    }

    override val visitorData =
        settingsDataStore.data.map { preferences ->
            preferences[VISITOR_DATA] ?: ""
        }

    override suspend fun setVisitorData(visitorData: String) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[VISITOR_DATA] = visitorData
            }
        }
    }

    override val killServiceOnExit: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[KILL_SERVICE_ON_EXIT] ?: FALSE
        }

    override suspend fun setKillServiceOnExit(kill: Boolean) {
        withContext(Dispatchers.IO) {
            if (kill) {
                settingsDataStore.edit { settings ->
                    settings[KILL_SERVICE_ON_EXIT] = TRUE
                }
            } else {
                settingsDataStore.edit { settings ->
                    settings[KILL_SERVICE_ON_EXIT] = FALSE
                }
            }
        }
    }

    override val crossfadeEnabled: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[CROSSFADE_ENABLED] ?: FALSE
        }

    override suspend fun setCrossfadeEnabled(enabled: Boolean) {
        withContext(Dispatchers.IO) {
            if (enabled) {
                settingsDataStore.edit { settings ->
                    settings[CROSSFADE_ENABLED] = TRUE
                }
            } else {
                settingsDataStore.edit { settings ->
                    settings[CROSSFADE_ENABLED] = FALSE
                }
            }
        }
    }

    override val crossfadeDuration: Flow<Int> =
        settingsDataStore.data.map { preferences ->
            // 1-10 s, as on desktop. Older builds stored 0 for Auto and offered up to 30 s.
            preferences[CROSSFADE_DURATION]?.takeIf { it > 0 }?.coerceIn(1_000, 10_000) ?: 5_000
        }

    override suspend fun setCrossfadeDuration(duration: Int) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[CROSSFADE_DURATION] = duration
            }
        }
    }

    // Defaults to FALSE: anyone already running crossfade would otherwise find it silently absent
    // on albums after updating.
    override val crossfadeSkipAlbum: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[CROSSFADE_SKIP_ALBUM] ?: FALSE
        }

    override suspend fun setCrossfadeSkipAlbum(enabled: Boolean) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[CROSSFADE_SKIP_ALBUM] = if (enabled) TRUE else FALSE
            }
        }
    }

    // Defaults to FALSE: it spends storage and mobile data on the user's behalf.
    override val keepLibraryDownloaded: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[KEEP_LIBRARY_DOWNLOADED] ?: FALSE
        }

    override suspend fun setKeepLibraryDownloaded(enabled: Boolean) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[KEEP_LIBRARY_DOWNLOADED] = if (enabled) TRUE else FALSE
            }
        }
    }

    override val downloadWifiOnly: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[DOWNLOAD_WIFI_ONLY] ?: FALSE
        }

    override suspend fun setDownloadWifiOnly(enabled: Boolean) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[DOWNLOAD_WIFI_ONLY] = if (enabled) TRUE else FALSE
            }
        }
    }

    override val downloadLiked: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[DOWNLOAD_LIKED] ?: FALSE
        }

    override suspend fun setDownloadLiked(enabled: Boolean) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[DOWNLOAD_LIKED] = if (enabled) TRUE else FALSE
            }
        }
    }

    override val hapticFeedback: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[HAPTIC_FEEDBACK] ?: TRUE
        }

    override suspend fun setHapticFeedback(enabled: Boolean) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[HAPTIC_FEEDBACK] = if (enabled) TRUE else FALSE
            }
        }
    }

    override val updateBanner: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[UPDATE_BANNER] ?: TRUE
        }

    override suspend fun setUpdateBanner(enabled: Boolean) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[UPDATE_BANNER] = if (enabled) TRUE else FALSE
            }
        }
    }

    override val updateNotification: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[UPDATE_NOTIFICATION] ?: TRUE
        }

    override suspend fun setUpdateNotification(enabled: Boolean) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[UPDATE_NOTIFICATION] = if (enabled) TRUE else FALSE
            }
        }
    }

    override val notifiedUpdate: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[NOTIFIED_UPDATE] ?: ""
        }

    override suspend fun setNotifiedUpdate(version: String) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[NOTIFIED_UPDATE] = version
            }
        }
    }

    override val betaUpdates: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[BETA_UPDATES] ?: ""
        }

    override suspend fun setBetaUpdates(enabled: Boolean) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[BETA_UPDATES] = if (enabled) TRUE else FALSE
            }
        }
    }

    override val preferredAudioLanguage =
        settingsDataStore.data.map { preferences ->
            preferences[PREFERRED_AUDIO_LANGUAGE] ?: ""
        }

    override suspend fun setPreferredAudioLanguage(language: String) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[PREFERRED_AUDIO_LANGUAGE] = language.trim()
            }
        }
    }

    override val backupDownloaded: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[BACKUP_DOWNLOADED] ?: FALSE
        }

    override suspend fun setBackupDownloaded(backupDownloaded: Boolean) {
        withContext(Dispatchers.IO) {
            if (backupDownloaded) {
                settingsDataStore.edit { settings ->
                    settings[BACKUP_DOWNLOADED] = TRUE
                }
            } else {
                settingsDataStore.edit { settings ->
                    settings[BACKUP_DOWNLOADED] = FALSE
                }
            }
        }
    }

    override val explicitContentEnabled: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[EXPLICIT_CONTENT_ENABLED] ?: TRUE
        }

    override suspend fun setExplicitContentEnabled(enabled: Boolean) {
        withContext(Dispatchers.IO) {
            if (enabled) {
                settingsDataStore.edit { settings ->
                    settings[EXPLICIT_CONTENT_ENABLED] = TRUE
                }
            } else {
                settingsDataStore.edit { settings ->
                    settings[EXPLICIT_CONTENT_ENABLED] = FALSE
                }
            }
        }
    }

    override val discordToken: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[DISCORD_TOKEN] ?: ""
        }

    override val discordRefreshToken: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[DISCORD_REFRESH_TOKEN] ?: ""
        }

    override val discordTokenExpiresAt: Flow<Long> =
        settingsDataStore.data.map { preferences ->
            preferences[DISCORD_TOKEN_EXPIRES_AT] ?: 0L
        }

    override suspend fun setDiscordTokens(
        access: String,
        refresh: String,
        expiresAt: Long,
    ) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[DISCORD_TOKEN] = access
                settings[DISCORD_REFRESH_TOKEN] = refresh
                settings[DISCORD_TOKEN_EXPIRES_AT] = expiresAt
            }
        }
        Logger.i("Auth", if (access.isEmpty()) "Discord: token cleared" else "Discord: token saved")
    }

    override val richPresenceEnabled: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[RICH_PRESENCE] ?: FALSE
        }

    override suspend fun setRichPresenceEnabled(enabled: Boolean) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[RICH_PRESENCE] = if (enabled) TRUE else FALSE
            }
        }
    }

    override val limusicLyricsToken: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[LIMUSIC_LYRICS_TOKEN].orEmpty()
        }

    override suspend fun setLimusicLyricsToken(token: String) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[LIMUSIC_LYRICS_TOKEN] = token
            }
        }
    }

    override val lastfmSessionKey: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[LASTFM_SESSION_KEY] ?: ""
        }

    override val lastfmUsername: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[LASTFM_USERNAME] ?: ""
        }

    /**
     * Key and username are written together, and an empty key clears both.
     *
     * They only mean anything as a pair: a username with no key cannot scrobble, and a key with no
     * username leaves settings unable to say whose account is connected. One edit also means
     * logging out cannot leave half the pair behind if the process dies mid-way.
     */
    override suspend fun setLastfmSession(
        sessionKey: String,
        username: String,
    ) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[LASTFM_SESSION_KEY] = sessionKey
                settings[LASTFM_USERNAME] = if (sessionKey.isEmpty()) "" else username
            }
        }
        Logger.i("Auth", if (sessionKey.isEmpty()) "Last.fm: session cleared" else "Last.fm: session saved")
    }

    // Auto Backup
    override val autoBackupEnabled: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[AUTO_BACKUP_ENABLED] ?: FALSE
        }

    override suspend fun setAutoBackupEnabled(enabled: Boolean) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[AUTO_BACKUP_ENABLED] = if (enabled) TRUE else FALSE
            }
        }
    }

    override val autoBackupFrequency: Flow<String> =
        settingsDataStore.data.map { preferences ->
            preferences[AUTO_BACKUP_FREQUENCY] ?: DataStoreManager.AUTO_BACKUP_FREQUENCY_DAILY
        }

    override suspend fun setAutoBackupFrequency(frequency: String) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[AUTO_BACKUP_FREQUENCY] = frequency
            }
        }
    }

    override val autoBackupMaxFiles: Flow<Int> =
        settingsDataStore.data.map { preferences ->
            preferences[AUTO_BACKUP_MAX_FILES] ?: 1
        }

    override suspend fun setAutoBackupMaxFiles(max: Int) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[AUTO_BACKUP_MAX_FILES] = max
            }
        }
    }

    override val autoBackupLastTime: Flow<Long> =
        settingsDataStore.data.map { preferences ->
            preferences[AUTO_BACKUP_LAST_TIME] ?: 0L
        }

    override suspend fun setAutoBackupLastTime(time: Long) {
        withContext(Dispatchers.IO) {
            settingsDataStore.edit { settings ->
                settings[AUTO_BACKUP_LAST_TIME] = time
            }
        }
    }

    companion object Settings {
        val APP_VERSION = stringPreferencesKey("app_version")
        val COOKIE = stringPreferencesKey("cookie")

        val PAGE_ID = stringPreferencesKey("page_id")
        val AUTH_USER = intPreferencesKey("auth_user")
        val LOGGED_IN = stringPreferencesKey("logged_in")
        val LOCATION = stringPreferencesKey("location")
        val MOOD_AND_GENRES_CACHE = stringPreferencesKey("mood_and_genres_cache")
        val MOOD_ARTWORK_CACHE = stringPreferencesKey("mood_artwork_cache")
        val QUALITY = stringPreferencesKey("quality")
        val DOWNLOAD_QUALITY = stringPreferencesKey("download_quality")
        val VIDEO_DOWNLOAD_QUALITY = stringPreferencesKey("video_download_quality")
        val NORMALIZE_VOLUME = stringPreferencesKey("normalize_volume")
        val SKIP_SILENT = stringPreferencesKey("skip_silent")
        val SAVE_STATE_OF_PLAYBACK = stringPreferencesKey("save_state_of_playback")
        val SAVE_RECENT_SONG = stringPreferencesKey("save_recent_song")
        val RECENT_SONG_MEDIA_ID_KEY = stringPreferencesKey("recent_song_media_id")
        val RECENT_SONG_POSITION_KEY = stringPreferencesKey("recent_song_position")
        val SHUFFLE_KEY = stringPreferencesKey("shuffle_key")
        val REPEAT_KEY = stringPreferencesKey("repeat_key")
        val SEND_BACK_TO_GOOGLE = stringPreferencesKey("send_back_to_google")
        val FROM_SAVED_PLAYLIST = stringPreferencesKey("from_saved_playlist")

        val KILL_SERVICE_ON_EXIT = stringPreferencesKey("kill_service_on_exit")
        val CROSSFADE_ENABLED = stringPreferencesKey("crossfade_enabled")
        val CROSSFADE_DURATION = intPreferencesKey("crossfade_duration")
        val CROSSFADE_SKIP_ALBUM = stringPreferencesKey("crossfade_skip_album")
        val KEEP_LIBRARY_DOWNLOADED = stringPreferencesKey("keep_library_downloaded")
        val DOWNLOAD_WIFI_ONLY = stringPreferencesKey("download_wifi_only")
        val DOWNLOAD_LIKED = stringPreferencesKey("download_liked")
        val UPDATE_BANNER = stringPreferencesKey("update_banner")
        val HAPTIC_FEEDBACK = stringPreferencesKey("haptic_feedback")
        val BETA_UPDATES = stringPreferencesKey("beta_updates")
        val UPDATE_NOTIFICATION = stringPreferencesKey("update_notification")
        val NOTIFIED_UPDATE = stringPreferencesKey("notified_update")
        val LYRICS_PROVIDERS = stringPreferencesKey("lyrics_providers")

        val MAX_SONG_CACHE_SIZE = intPreferencesKey("maxSongCacheSize")
        val WATCH_VIDEO_INSTEAD_OF_PLAYING_AUDIO =
            stringPreferencesKey("watch_video_instead_of_playing_audio")
        val RADIO_AUDIO_ONLY = stringPreferencesKey("radio_audio_only")
        val VIDEO_QUALITY = stringPreferencesKey("video_quality")
        val PLAYER_VOLUME = floatPreferencesKey("player_volume")
        val EQUALIZER_AUTOEQ_PROFILE = stringPreferencesKey("equalizer_autoeq_profile")
        val EQUALIZER_BANDS = stringPreferencesKey("equalizer_bands")
        val EQUALIZER_ENABLED = stringPreferencesKey("equalizer_enabled")
        val EQUALIZER_TYPE = stringPreferencesKey("equalizer_type")
        val EQUALIZER_PREAMP = stringPreferencesKey("equalizer_preamp")
        val AM_ANIMATED_ARTWORK = stringPreferencesKey("am_animated_artwork")
        val HOME_LIMIT = intPreferencesKey("home_limit")
        val CHART_KEY = stringPreferencesKey("chart_key")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val THEME_COLOR_SOURCE = stringPreferencesKey("theme_color_source")
        val CUSTOM_THEME_COLOR = stringPreferencesKey("custom_theme_color")
        val ARTWORK_COLORS = stringPreferencesKey("artwork_colors")
        val NOW_PLAYING_STYLE = stringPreferencesKey("now_playing_style")
        val ROMANIZATION_LANGUAGES = stringPreferencesKey("romanization_languages")
        val LYRICS_OFFSET_MS = intPreferencesKey("lyrics_offset_ms")
        val LYRICS_TEXT_SIZE = floatPreferencesKey("lyrics_size")
        val LYRICS_ROMANIZED = stringPreferencesKey("lyrics_romanized")
        val OPEN_PLAYER_ON_PLAY = stringPreferencesKey("open_player_on_play")
        val PAUSE_AT_ZERO_VOLUME = stringPreferencesKey("pause_at_zero_volume")
        val COVER_LYRIC_ROMANIZED = stringPreferencesKey("cover_lyric_romanized")
        val USING_PROXY = stringPreferencesKey("using_proxy")
        val PROXY_TYPE = stringPreferencesKey("proxy_type")
        val PROXY_HOST = stringPreferencesKey("proxy_host")
        val PROXY_PORT = intPreferencesKey("proxy_port")
        val PROXY_USERNAME = stringPreferencesKey("proxy_username")
        val PROXY_PASSWORD = stringPreferencesKey("proxy_password")
        val ENDLESS_QUEUE = stringPreferencesKey("endless_queue")
        val KEEP_YOUTUBE_PLAYLIST_OFFLINE = stringPreferencesKey("keep_youtube_playlist_offline")
        val COMBINE_LOCAL_AND_YOUTUBE_LIKED = stringPreferencesKey("combine_local_and_youtube_liked")
        val PLAYBACK_SPEED = floatPreferencesKey("playback_speed")
        val PITCH = intPreferencesKey("pitch")
        val DATA_SYNC_ID = stringPreferencesKey("data_sync_id")
        val VISITOR_DATA = stringPreferencesKey("visitor_data")

        val PREFERRED_AUDIO_LANGUAGE = stringPreferencesKey("preferred_audio_language")

        val BACKUP_DOWNLOADED = stringPreferencesKey("backup_downloaded")


        val EXPLICIT_CONTENT_ENABLED = stringPreferencesKey("explicit_content_enabled")

        val DISCORD_TOKEN = stringPreferencesKey("discord_token")
        val DISCORD_REFRESH_TOKEN = stringPreferencesKey("discord_refresh_token")
        val DISCORD_TOKEN_EXPIRES_AT = longPreferencesKey("discord_token_expires_at")
        val RICH_PRESENCE = stringPreferencesKey("rich_presence")

        val LASTFM_SESSION_KEY = stringPreferencesKey("lastfm_session_key")
        val LIMUSIC_LYRICS_TOKEN = stringPreferencesKey("limusic_lyrics_token")
        val LASTFM_USERNAME = stringPreferencesKey("lastfm_username")



        // Auto Backup
        val AUTO_BACKUP_ENABLED = stringPreferencesKey("auto_backup_enabled")
        val AUTO_BACKUP_FREQUENCY = stringPreferencesKey("auto_backup_frequency")
        val AUTO_BACKUP_MAX_FILES = intPreferencesKey("auto_backup_max_files")
        val AUTO_BACKUP_LAST_TIME = longPreferencesKey("auto_backup_last_time")
    }
}

expect fun createDataStoreInstance(): DataStore<Preferences>