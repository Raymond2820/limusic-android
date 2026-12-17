package com.simohypers.limusic.ui.screen.library

import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Box
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.simohypers.limusic.common.LibraryChipType
import com.simohypers.limusic.domain.data.entities.LocalPlaylistEntity
import com.simohypers.limusic.domain.data.entities.PlaylistEntity
import com.simohypers.limusic.domain.data.entities.SongEntity
import com.simohypers.limusic.domain.utils.toTrack
import com.simohypers.limusic.domain.data.model.searchResult.playlists.PlaylistsResult
import com.simohypers.limusic.domain.data.type.PlaylistType
import com.simohypers.limusic.domain.utils.LocalResource
import com.simohypers.limusic.domain.utils.withoutYouTubeTwins
import com.simohypers.limusic.logger.Logger
import com.simohypers.limusic.Platform
import com.simohypers.limusic.extension.copy
import com.simohypers.limusic.extension.isScrollingUp
import com.simohypers.limusic.extension.ultraThinBarStyle
import com.simohypers.limusic.getPlatform
import com.simohypers.limusic.ui.navigation.destination.library.LibraryDynamicPlaylistDestination
import com.simohypers.limusic.viewModel.trackIds
import limusic.composeapp.generated.resources.download_progress_short
import com.simohypers.limusic.ui.component.Chip
import com.simohypers.limusic.ui.component.EndOfPage
import com.simohypers.limusic.ui.component.GridLibraryPlaylist
import com.simohypers.limusic.ui.component.LibrarySectionHeader
import com.simohypers.limusic.ui.component.LibraryTilingBox
import com.simohypers.limusic.ui.component.LimusicTabTopBar
import com.simohypers.limusic.ui.component.NewPlaylistSheet
import com.simohypers.limusic.ui.component.PlaylistShelf
import com.simohypers.limusic.ui.component.RecentlyAddedList
import com.simohypers.limusic.ui.component.RippleIconButton
import com.simohypers.limusic.ui.component.selection.TrackSelectionBar
import com.simohypers.limusic.ui.component.selection.keyedRows
import com.simohypers.limusic.ui.component.selection.rememberTrackSelection
import com.simohypers.limusic.ui.icon.Add
import com.simohypers.limusic.ui.icon.DownloadForOffline
import com.simohypers.limusic.ui.icon.GridView
import com.simohypers.limusic.ui.icon.History
import com.simohypers.limusic.ui.icon.Insights
import com.simohypers.limusic.ui.icon.Notifications
import com.simohypers.limusic.ui.icon.Podcasts
import com.simohypers.limusic.ui.icon.QueueMusic
import com.simohypers.limusic.ui.icon.Album
import com.simohypers.limusic.ui.icon.PeopleAlt
import com.simohypers.limusic.ui.icon.LibraryMusic
import com.simohypers.limusic.ui.icon.LimusicIcons
import com.simohypers.limusic.ui.icon.Search
import com.simohypers.limusic.ui.icon.Sync
import com.simohypers.limusic.ui.navigation.destination.home.NotificationDestination
import com.simohypers.limusic.ui.navigation.destination.home.RecentlySongsDestination
import com.simohypers.limusic.ui.navigation.destination.library.LibrarySearchDestination
import com.simohypers.limusic.ui.navigation.destination.library.SpotifyImportDestination
import com.simohypers.limusic.ui.navigation.destination.library.StatsDestination
import com.simohypers.limusic.viewModel.LibraryViewModel
import com.simohypers.limusic.viewModel.SharedViewModel
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import limusic.composeapp.generated.resources.Res
import limusic.composeapp.generated.resources.no_saved_albums
import limusic.composeapp.generated.resources.songs
import limusic.composeapp.generated.resources.artists
import limusic.composeapp.generated.resources.albums
import limusic.composeapp.generated.resources.all
import limusic.composeapp.generated.resources.library
import limusic.composeapp.generated.resources.library_downloads
import limusic.composeapp.generated.resources.library_sync_to_youtube
import limusic.composeapp.generated.resources.no_favorite_podcasts
import limusic.composeapp.generated.resources.no_playlists_added
import limusic.composeapp.generated.resources.no_playlists_downloaded
import limusic.composeapp.generated.resources.playlists
import limusic.composeapp.generated.resources.podcasts

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    innerPadding: PaddingValues,
    // Set for the tabs that are one chip of Library (Albums, Songs...): that chip, no chip row.
    lockedChip: LibraryChipType? = null,
    viewModel: LibraryViewModel = koinViewModel(),
    sharedViewModel: SharedViewModel = koinInject(),
    navController: NavController,
    onScrolling: (onTop: Boolean) -> Unit = {},
) {
    val density = LocalDensity.current

    val loggedIn by viewModel.youtubeLoggedIn.collectAsStateWithLifecycle(initialValue = false)
    val nowPlaying by viewModel.nowPlayingVideoId.collectAsStateWithLifecycle()
    val youTubePlaylist by viewModel.youTubePlaylist.collectAsStateWithLifecycle()
    val yourLocalPlaylist by viewModel.yourLocalPlaylist.collectAsStateWithLifecycle()
    val savedPlaylists by viewModel.savedPlaylists.collectAsStateWithLifecycle()
    val albums by viewModel.albums.collectAsStateWithLifecycle()
    val artists by viewModel.artists.collectAsStateWithLifecycle()
    val subscriptions by viewModel.subscriptions.collectAsStateWithLifecycle()
    val songs by viewModel.songs.collectAsStateWithLifecycle()
    val downloadedPlaylist by viewModel.downloadedPlaylist.collectAsStateWithLifecycle()
    val favoritePodcasts by viewModel.favoritePodcasts.collectAsStateWithLifecycle()
    val recentlyAdded by viewModel.recentlyAdded.collectAsStateWithLifecycle()
    val libraryOverview by viewModel.libraryOverview.collectAsStateWithLifecycle()
    val unsyncedCount by viewModel.unsyncedCount.collectAsStateWithLifecycle()
    val syncing by viewModel.syncing.collectAsStateWithLifecycle()
    val newReleases by viewModel.newReleases.collectAsStateWithLifecycle()
    // Each time Library shows, so coming back from New releases clears the dot.
    LaunchedEffect(Unit) { viewModel.checkNewReleases() }

    val selection = rememberTrackSelection()
    val hazeState =
        rememberHazeState()

    var topAppBarHeight by remember {
        mutableStateOf(0.dp)
    }
    var showAddSheet by remember { mutableStateOf(false) }

    LaunchedEffect(nowPlaying) {
        Logger.d("LibraryScreen", "Check nowPlaying: $nowPlaying")
        viewModel.getRecentlyAdded()
    }

    val chipRowState = rememberScrollState()
    val chosenChip by viewModel.currentScreen.collectAsStateWithLifecycle()
    val currentFilter = lockedChip ?: chosenChip
    // A chip asked for by a deep link (limusic://library?tab=…), applied once and cleared.
    val libraryTabRequest by sharedViewModel.libraryTabRequest.collectAsStateWithLifecycle()
    LaunchedEffect(libraryTabRequest) {
        libraryTabRequest?.takeIf { lockedChip == null }?.let {
            viewModel.setCurrentScreen(it)
            sharedViewModel.requestLibraryTab(null)
        }
    }

    val youTubePlaylistsVersion by sharedViewModel.youTubePlaylistsVersion.collectAsStateWithLifecycle()
    // Saveable so coming back to Library refetches once per change, not on every visit.
    var seenYouTubePlaylistsVersion by rememberSaveable { mutableIntStateOf(youTubePlaylistsVersion) }
    LaunchedEffect(youTubePlaylistsVersion) {
        if (youTubePlaylistsVersion != seenYouTubePlaylistsVersion) {
            seenYouTubePlaylistsVersion = youTubePlaylistsVersion
            viewModel.getYouTubePlaylist()
        }
    }

    val createdPlaylists by sharedViewModel.createdPlaylists.collectAsStateWithLifecycle()
    val allPlaylists: List<PlaylistType> =
        remember(yourLocalPlaylist, youTubePlaylist, createdPlaylists, savedPlaylists, loggedIn) {
            libraryPlaylists(loggedIn, yourLocalPlaylist.data.orEmpty(), youTubePlaylist.data.orEmpty(), createdPlaylists, savedPlaylists)
        }
    val playlistsLoading = yourLocalPlaylist is LocalResource.Loading || (loggedIn && youTubePlaylist is LocalResource.Loading)
    val loadPlaylists = { force: Boolean ->
        viewModel.getLocalPlaylist()
        viewModel.getSavedPlaylists()
        if (loggedIn && (force || youTubePlaylist.data.isNullOrEmpty())) viewModel.getYouTubePlaylist()
    }

    LaunchedEffect(currentFilter, loggedIn) {
        when (currentFilter) {
            LibraryChipType.YOUR_LIBRARY -> {
                viewModel.getRecentlyAdded()
                loadPlaylists(false)
            }

            LibraryChipType.LOCAL_PLAYLIST -> {
                loadPlaylists(false)
            }

            // Once per visit, not per chip switch: each is a walk through the account's library.
            LibraryChipType.ALBUMS -> {
                if (albums.data == null) viewModel.getAlbums()
            }

            LibraryChipType.ARTISTS -> {
                if (subscriptions.data == null) viewModel.getArtists()
            }

            LibraryChipType.SONGS -> {
                if (songs.data == null) viewModel.getSongs()
            }

            LibraryChipType.DOWNLOADED_PLAYLIST -> {
                viewModel.getDownloadedPlaylist()
            }

            LibraryChipType.FAVORITE_PODCAST -> {
                viewModel.getFavoritePodcasts()
            }

        }
    }

    Crossfade(
        modifier = Modifier.hazeSource(hazeState),
        targetState = currentFilter,
    ) { filter ->
        when (filter) {
            LibraryChipType.YOUR_LIBRARY -> {
                val state = rememberLazyListState()
                val isScrollingUp by state.isScrollingUp()
                LaunchedEffect(state) {
                    snapshotFlow { state.firstVisibleItemIndex }
                        .collect {
                            if (it <= 1) {
                                onScrolling.invoke(true)
                            } else {
                                onScrolling.invoke(isScrollingUp)
                            }
                        }
                }
                // Desktop windows run wide; this tab keeps to the floating capsule player's width
                // so its cards line up with the capsule instead of stretching edge to edge. Done
                // as content padding rather than by narrowing the list, so the side gutters stay
                // part of it and the wheel still scrolls there.
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val layoutDirection = LocalLayoutDirection.current
                    val innerStart = innerPadding.calculateStartPadding(layoutDirection)
                    val innerEnd = innerPadding.calculateEndPadding(layoutDirection)
                    val sideInset =
                        if (getPlatform() == Platform.Desktop) {
                            ((maxWidth - innerStart - innerEnd - YOUR_LIBRARY_MAX_WIDTH) / 2).coerceAtLeast(0.dp)
                        } else {
                            0.dp
                        }
                    LazyColumn(
                        contentPadding =
                            innerPadding.copy(
                                start = innerStart + sideInset,
                                top = topAppBarHeight,
                                end = innerEnd + sideInset,
                            ),
                        state = state,
                    ) {
                        item {
                            LibraryTilingBox(
                                navController,
                                libraryOverview,
                                signedIn = loggedIn,
                                onOpenArtists = { viewModel.setCurrentScreen(LibraryChipType.ARTISTS) },
                            )
                        }
                        item {
                            LibrarySectionHeader(
                                icon = LimusicIcons.QueueMusic,
                                title = stringResource(Res.string.playlists),
                                modifier = Modifier.padding(top = 20.dp),
                                onMore = { viewModel.setCurrentScreen(LibraryChipType.LOCAL_PLAYLIST) },
                            )
                            PlaylistShelf(navController, allPlaylists, loading = playlistsLoading, onNewPlaylist = { showAddSheet = true })
                        }
                        item {
                            RecentlyAddedList(
                                data = recentlyAdded.data ?: emptyList(),
                                playingVideoId = nowPlaying,
                                isLoading = recentlyAdded is LocalResource.Loading,
                                navController = navController,
                                selection = selection,
                            )
                        }
                        item {
                            EndOfPage()
                        }
                    }
                }
            }

            LibraryChipType.LOCAL_PLAYLIST -> {
                GridLibraryPlaylist(
                    navController,
                    innerPadding.copy(top = topAppBarHeight),
                    if (playlistsLoading) LocalResource.Loading() else LocalResource.Success(allPlaylists),
                    onScrolling = onScrolling,
                    emptyText = Res.string.no_playlists_added,
                    createNewPlaylist = {
                        showAddSheet = true
                    },
                ) {
                    loadPlaylists(true)
                }
            }

            LibraryChipType.ALBUMS -> {
                GridLibraryPlaylist(
                    navController,
                    innerPadding.copy(top = topAppBarHeight),
                    albums,
                    emptyText = Res.string.no_saved_albums,
                    onScrolling = onScrolling,
                ) {
                    viewModel.getAlbums()
                }
            }

            LibraryChipType.ARTISTS -> {
                LibraryArtistsTab(
                    navController,
                    innerPadding.copy(top = topAppBarHeight),
                    signedIn = loggedIn,
                    artists = artists,
                    subscriptions = subscriptions,
                    onScrolling = onScrolling,
                    onReload = viewModel::getArtists,
                )
            }

            LibraryChipType.SONGS -> {
                LibrarySongsTab(
                    navController,
                    innerPadding.copy(top = topAppBarHeight),
                    songs = songs,
                    playingVideoId = nowPlaying,
                    onPlay = viewModel::playSong,
                    onLoadMore = viewModel::getMoreSongs,
                    onScrolling = onScrolling,
                    onReload = viewModel::getSongs,
                )
            }

            LibraryChipType.DOWNLOADED_PLAYLIST -> {
                val downloadedIds by viewModel.downloadedIds.collectAsStateWithLifecycle()
                val refusedIds by viewModel.refusedIds.collectAsStateWithLifecycle()
                val checkingLibrary by sharedViewModel.checkingLibrary.collectAsStateWithLifecycle()
                // The library pass adds playlists and albums: show them once it is done.
                LaunchedEffect(checkingLibrary) { if (!checkingLibrary) viewModel.getDownloadedPlaylist() }
                GridLibraryPlaylist(
                    navController,
                    innerPadding.copy(top = topAppBarHeight),
                    downloadedPlaylist,
                    emptyText = Res.string.no_playlists_downloaded,
                    onScrolling = onScrolling,
                    // Read in here, so a queue tick redraws these rows and not the whole screen.
                    header = {
                        val queue by viewModel.downloadQueue.collectAsStateWithLifecycle()
                        val bytes by viewModel.downloadedBytes.collectAsStateWithLifecycle()
                        val missing by viewModel.missingDownloads.collectAsStateWithLifecycle()
                        val keepLibrary by sharedViewModel.keepLibraryDownloaded.collectAsStateWithLifecycle()
                        DownloadsHeader(
                            keepLibrary = keepLibrary,
                            checkingLibrary = checkingLibrary,
                            onKeepLibrary = sharedViewModel::setKeepLibraryDownloaded,
                            queue = queue,
                            songCount = libraryOverview?.downloaded?.count ?: 0,
                            bytes = bytes,
                            missing = missing.size,
                            onPause = viewModel::setDownloadsPaused,
                            onOpenSongs = {
                                navController.navigate(LibraryDynamicPlaylistDestination(type = LibraryDynamicPlaylistType.Downloaded.toStringParams()))
                            },
                            onRetry = viewModel::retryMissingDownloads,
                        )
                    },
                    subtitleOf = { item ->
                        val ids = item.trackIds()
                        val done = remember(ids, downloadedIds) { ids.count { it in downloadedIds } }
                        // Songs YouTube refused will never come: out of the count.
                        val total = remember(ids, refusedIds) { ids.count { it !in refusedIds } }
                        if (done < total) stringResource(Res.string.download_progress_short, done, total) else null
                    },
                ) {
                    viewModel.getDownloadedPlaylist()
                }
            }

            LibraryChipType.FAVORITE_PODCAST -> {
                GridLibraryPlaylist(
                    navController,
                    innerPadding.copy(top = topAppBarHeight),
                    favoritePodcasts,
                    emptyText = Res.string.no_favorite_podcasts,
                    onScrolling = onScrolling,
                ) {
                    viewModel.getFavoritePodcasts()
                }
            }

        }
    }
    if (showAddSheet) {
        val onYouTube by sharedViewModel.newPlaylistOnYouTube.collectAsStateWithLifecycle()
        NewPlaylistSheet(
            signedIn = loggedIn,
            onYouTube = onYouTube,
            onDismiss = { showAddSheet = false },
            // Not on iOS: unpacking Spotify's data export (a zip) has no iOS implementation.
            onImportSpotify =
                if (getPlatform() == Platform.iOS) {
                    null
                } else {
                    {
                        showAddSheet = false
                        navController.navigate(SpotifyImportDestination())
                    }
                },
            onCreate = { title, toYouTube, onResult ->
                sharedViewModel.createPlaylist(title, toYouTube) { created ->
                    onResult(created != null)
                    if (created != null) {
                        viewModel.playlistCreated(title, onPhone = created is LocalPlaylistEntity)
                        showAddSheet = false
                    }
                }
            },
        )
    }
    Column(
        Modifier
            .background(Color.Transparent)
            .hazeBlur(HazeInput.Sources(hazeState), ultraThinBarStyle()).onGloballyPositioned { coordinates ->
                topAppBarHeight = with(density) { coordinates.size.height.toDp() }
            }
            // Blocks taps on the bar's empty parts from reaching the list beneath, as on Home.
            .pointerInput(Unit) {},
    ) {
        LimusicTabTopBar(title = stringResource(LibraryChips.find { it.first == lockedChip }?.third ?: Res.string.library)) {
            // Only with something to push: what was liked, followed or saved while signed out
            // (or before likes went to YouTube) lives on the phone until this puts it on the account.
            if (unsyncedCount > 0) {
                IconButton(onClick = viewModel::syncToYouTube, enabled = !syncing) {
                    BadgedBox(
                        badge = {
                            // Badge's labelSmall comes from typo(), which bakes in a grey; the owner wants white.
                            Badge(containerColor = MaterialTheme.colorScheme.primary) {
                                Text(unsyncedCount.toString(), color = Color.White)
                            }
                        },
                    ) {
                        Icon(
                            imageVector = LimusicIcons.Sync,
                            contentDescription = stringResource(Res.string.library_sync_to_youtube, unsyncedCount),
                            tint = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                }
            }
            RippleIconButton(imageVector = LimusicIcons.Search, tint = MaterialTheme.colorScheme.onBackground) {
                navController.navigate(LibrarySearchDestination(initialFilter = currentFilter.toStringValue()))
            }
            RippleIconButton(imageVector = LimusicIcons.Add, tint = MaterialTheme.colorScheme.onBackground) {
                showAddSheet = true
            }
            RippleIconButton(imageVector = LimusicIcons.History, tint = MaterialTheme.colorScheme.onBackground) {
                navController.navigate(RecentlySongsDestination)
            }
            // New releases from the artists you follow; moved here from Home, next to where they live.
            Box {
                RippleIconButton(imageVector = LimusicIcons.Notifications, tint = MaterialTheme.colorScheme.onBackground) {
                    navController.navigate(NotificationDestination)
                }
                // Releases found since New releases was last opened.
                if (newReleases) {
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 10.dp, end = 10.dp)
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                    )
                }
            }
            // Listening stats; Listen Together lives on Home.
            RippleIconButton(imageVector = LimusicIcons.Insights, tint = MaterialTheme.colorScheme.onBackground) {
                navController.navigate(StatsDestination)
            }
        }
        if (lockedChip == null) {
            Row(
                modifier =
                    Modifier
                        .horizontalScroll(chipRowState)
                        .padding(horizontal = 15.dp)
                        .padding(bottom = 8.dp)
                        .background(Color.Transparent),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                LibraryChips.forEach { (type, icon, label) ->
                    Chip(
                        isAnimated = false,
                        isSelected = type == currentFilter,
                        text = stringResource(label),
                        icon = icon,
                    ) {
                        viewModel.setCurrentScreen(type)
                    }
                }
            }
        }
    }
    // Only All's Recently added list picks songs: another tab has nothing to pick, so it leaves.
    LaunchedEffect(currentFilter) { selection.exit() }
    val recentSongs = recentlyAdded.data
    val rows = remember(recentSongs) { keyedRows(recentSongs.orEmpty().filterIsInstance<SongEntity>().map { it.toTrack() }) }
    TrackSelectionBar(selection = selection, rows = rows, bottomPadding = innerPadding.calculateBottomPadding())
}

/**
 * How wide the Your Library tab may get on Desktop: the floating capsule player's own width plus
 * the 10dp gutter every row of this list already carries, so the cards' edges land on the
 * capsule's. The capsule has no width constant of its own — `MiniPlayer`'s Desktop row sums to
 * 16 + 200 (controls) + 29 (divider) + 300 (track) + 29 (divider) + 232 (heart cell 40 + four
 * 48dp icon buttons) + 16 = 822dp — so this must follow if that row changes.
 */
private val YOUR_LIBRARY_MAX_WIDTH = 842.dp

/**
 * Local first, then the account's: the shelf on All, the Playlists grid and Library search show
 * both. A local playlist synced back when Sync kept two copies shows once, as its YouTube one, and
 * one just made on YouTube shows until YouTube's own list catches up. Saved playlists the
 * account's list doesn't carry (saved signed out, waiting for Sync) sit in front of it, as on
 * desktop.
 */
internal fun libraryPlaylists(
    loggedIn: Boolean,
    local: List<LocalPlaylistEntity>,
    youTube: List<PlaylistsResult>,
    created: List<PlaylistsResult>,
    saved: List<PlaylistEntity>,
): List<PlaylistType> {
    val account = if (loggedIn) youTube else emptyList()
    val listed = account.mapTo(HashSet()) { it.browseId.removePrefix("VL") }
    val made = if (loggedIn) created.filter { it.browseId.removePrefix("VL") !in listed } else emptyList()
    return local.withoutYouTubeTwins(account) + made + saved.filter { it.id.removePrefix("VL") !in listed } + account
}

/** The chip row, in the order it reads. */
private val LibraryChips =
    listOf(
        Triple(LibraryChipType.YOUR_LIBRARY, LimusicIcons.GridView, Res.string.all),
        Triple(LibraryChipType.LOCAL_PLAYLIST, LimusicIcons.QueueMusic, Res.string.playlists),
        Triple(LibraryChipType.ALBUMS, LimusicIcons.Album, Res.string.albums),
        Triple(LibraryChipType.ARTISTS, LimusicIcons.PeopleAlt, Res.string.artists),
        Triple(LibraryChipType.SONGS, LimusicIcons.LibraryMusic, Res.string.songs),
        Triple(LibraryChipType.DOWNLOADED_PLAYLIST, LimusicIcons.DownloadForOffline, Res.string.library_downloads),
        Triple(LibraryChipType.FAVORITE_PODCAST, LimusicIcons.Podcasts, Res.string.podcasts),
    )
