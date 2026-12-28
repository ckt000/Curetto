package app.curetto.player.feature.library

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.window.core.layout.WindowSizeClass
import app.curetto.player.core.designsystem.R as DesignR
import app.curetto.player.core.designsystem.component.CurettoSnackbarHost
import app.curetto.player.core.designsystem.text.resolve
import app.curetto.player.core.model.AlbumSortField
import app.curetto.player.core.model.ArtistSortField
import app.curetto.player.core.model.ScanProgress
import app.curetto.player.core.model.TrackSummary
import app.curetto.player.feature.library.components.AddToPlaylistDialog
import app.curetto.player.feature.library.components.CreatePlaylistDialog
import kotlin.math.roundToInt

/**
 * Top-level library destination with a unified pinned title row and collapsible controls region
 * (search field, category chips, and active tab action/sort bar) shared across portrait and
 * landscape orientations.
 */
@Composable
fun LibraryScreen(
    onOpenAlbum: (String) -> Unit,
    onOpenArtist: (String) -> Unit,
    onOpenFolder: (String) -> Unit,
    onOpenPlaylist: (Long) -> Unit,
    onOpenSettings: () -> Unit,
    viewModel: LibraryViewModel,
    modifier: Modifier = Modifier
) {
    val libraryEmpty by viewModel.libraryEmpty.collectAsStateWithLifecycle()
    val preferences by viewModel.preferences.collectAsStateWithLifecycle()
    val scanProgress by viewModel.scanProgress.collectAsStateWithLifecycle()
    val query by viewModel.searchQuery.collectAsStateWithLifecycle()
    val currentPlayingFileId by viewModel.currentPlayingFileId.collectAsStateWithLifecycle()
    val locateRequest by viewModel.locateRequest.collectAsStateWithLifecycle()

    var selectedTab by rememberSaveable { mutableStateOf(LibraryTab.SONGS) }
    var addToPlaylistTarget by remember { mutableStateOf<TrackSummary?>(null) }
    var showCreatePlaylistDialog by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val tabStateHolder = rememberSaveableStateHolder()
    val tabScrollable = remember { mutableStateMapOf<LibraryTab, Boolean>() }

    LaunchedEffect(viewModel, snackbarHostState) {
        viewModel.messages.collect { message ->
            snackbarHostState.showSnackbar(message.resolve(context))
        }
    }

    val headerState = rememberCollapsibleHeaderState(
        isCollapseEnabled = { !libraryEmpty && query.isEmpty() },
        canCollapse = { tabScrollable[selectedTab] ?: false }
    )

    LaunchedEffect(selectedTab, libraryEmpty, query.isNotEmpty()) {
        headerState.expand(animate = true)
    }

    val gridMinSize = preferences.gridDensity.gridCellMinSize()
    val windowSizeClass = currentWindowAdaptiveInfoV2().windowSizeClass
    val isCompactHeight = !windowSizeClass.isHeightAtLeastBreakpoint(
        WindowSizeClass.HEIGHT_DP_MEDIUM_LOWER_BOUND
    )
    val surfaceColor = MaterialTheme.colorScheme.background

    Scaffold(
        modifier = modifier,
        snackbarHost = { CurettoSnackbarHost(hostState = snackbarHostState) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .nestedScroll(headerState.nestedScrollConnection)
        ) {
            LibraryPinnedHeader(
                showLocateButton = currentPlayingFileId != null,
                onLocateClick = {
                    selectedTab = LibraryTab.SONGS
                    headerState.expand(animate = true)
                    viewModel.requestLocateCurrentTrack()
                },
                compactHeight = isCompactHeight,
                modifier = Modifier.background(surfaceColor)
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(surfaceColor)
                    .clipToBounds()
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints.copy(minHeight = 0))
                        val fullHeight = placeable.height
                        headerState.updateMeasuredHeight(fullHeight.toFloat())
                        val clampedOffset = headerState.offsetPx
                            .coerceIn(-fullHeight.toFloat(), 0f)
                        val visibleHeight = (fullHeight + clampedOffset.roundToInt())
                            .coerceIn(0, fullHeight)
                        layout(placeable.width, visibleHeight) {
                            placeable.placeRelative(0, clampedOffset.roundToInt())
                        }
                    }
            ) {
                LibrarySearchField(
                    query = query,
                    onQueryChange = viewModel::onQueryChange,
                    compactHeight = isCompactHeight,
                    modifier = Modifier.padding(
                        horizontal = 16.dp,
                        vertical = if (isCompactHeight) 4.dp else 6.dp
                    )
                )
                LibraryTabChips(
                    selected = selectedTab,
                    onSelect = { selectedTab = it },
                    compactHeight = isCompactHeight
                )
                if (!libraryEmpty) {
                    when (selectedTab) {
                        LibraryTab.SONGS -> SongsActionBar(
                            sortField = preferences.trackSortField,
                            sortDirection = preferences.trackSortDirection,
                            onPlayAll = viewModel::playAll,
                            onPlayRandom = { viewModel.playRandom(smartPick = false) },
                            onSmartPick = { viewModel.playRandom(smartPick = true) },
                            onSortSelect = viewModel::setTrackSort,
                            compactHeight = isCompactHeight
                        )
                        LibraryTab.ALBUMS -> CollectionSortBar(
                            field = preferences.albumSortField,
                            direction = preferences.albumSortDirection,
                            options = AlbumSortField.entries,
                            labelFor = { field -> stringResource(albumSortLabelRes(field)) },
                            onSelect = viewModel::setAlbumSort,
                            compactHeight = isCompactHeight
                        )
                        LibraryTab.ARTISTS,
                        LibraryTab.ALBUM_ARTISTS -> CollectionSortBar(
                            field = preferences.artistSortField,
                            direction = preferences.artistSortDirection,
                            options = ArtistSortField.entries,
                            labelFor = { field -> stringResource(artistSortLabelRes(field)) },
                            onSelect = viewModel::setArtistSort,
                            compactHeight = isCompactHeight
                        )
                        LibraryTab.PLAYLISTS -> PlaylistsActionBar(
                            sortField = preferences.playlistSortField,
                            sortDirection = preferences.playlistSortDirection,
                            onSortSelect = viewModel::setPlaylistSort,
                            onCreateClick = { showCreatePlaylistDialog = true },
                            compactHeight = isCompactHeight
                        )
                        LibraryTab.FOLDERS,
                        LibraryTab.GENRES -> Unit
                    }
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clipToBounds()
            ) {
                if (libraryEmpty) {
                    EmptyLibraryCard(
                        scanProgress = scanProgress,
                        onTriggerScan = viewModel::triggerScan,
                        onOpenSettings = onOpenSettings,
                        onPermissionGranted = viewModel::onPermissionGranted,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp)
                    )
                } else {
                    AnimatedContent(
                        targetState = selectedTab,
                        transitionSpec = {
                            fadeIn(tween(180)) togetherWith fadeOut(tween(120))
                        },
                        label = "libraryTab",
                        modifier = Modifier.fillMaxSize()
                    ) { targetTab ->
                        when (targetTab) {
                            LibraryTab.SONGS -> tabStateHolder.SaveableStateProvider(
                                targetTab.name
                            ) {
                                val pagedTracks = viewModel.pagedTracks.collectAsLazyPagingItems()
                                val sectionStarts by
                                    viewModel.sectionStarts.collectAsStateWithLifecycle()
                                SongsTab(
                                    pagingItems = pagedTracks,
                                    sectionStarts = sectionStarts,
                                    query = query,
                                    currentPlayingFileId = currentPlayingFileId,
                                    locateRequest = locateRequest,
                                    onLocateConsumed = viewModel::consumeLocateRequest,
                                    onPlay = { track -> viewModel.playAt(track) },
                                    sortField = preferences.trackSortField,
                                    onEnqueueNext = viewModel::enqueueNext,
                                    onAddToPlaylist = { track -> addToPlaylistTarget = track },
                                    onScrollableChange = { canScroll ->
                                        tabScrollable[LibraryTab.SONGS] = canScroll
                                    },
                                    isCompactHeight = isCompactHeight
                                )
                            }
                            LibraryTab.ALBUMS -> tabStateHolder.SaveableStateProvider(
                                targetTab.name
                            ) {
                                val albums by viewModel.albums.collectAsStateWithLifecycle()
                                AlbumsTab(
                                    albums = albums,
                                    query = query,
                                    gridMinSize = gridMinSize,
                                    gridDensity = preferences.gridDensity,
                                    onOpenAlbum = onOpenAlbum,
                                    onScrollableChange = { canScroll ->
                                        tabScrollable[LibraryTab.ALBUMS] = canScroll
                                    }
                                )
                            }
                            LibraryTab.ARTISTS -> tabStateHolder.SaveableStateProvider(
                                targetTab.name
                            ) {
                                val artists by viewModel.artists.collectAsStateWithLifecycle()
                                ArtistsTab(
                                    artists = artists,
                                    query = query,
                                    gridMinSize = gridMinSize,
                                    gridDensity = preferences.gridDensity,
                                    onOpenArtist = onOpenArtist,
                                    onScrollableChange = { canScroll ->
                                        tabScrollable[LibraryTab.ARTISTS] = canScroll
                                    }
                                )
                            }
                            LibraryTab.ALBUM_ARTISTS -> tabStateHolder.SaveableStateProvider(
                                targetTab.name
                            ) {
                                val artists by viewModel.albumArtists.collectAsStateWithLifecycle()
                                ArtistsTab(
                                    artists = artists,
                                    query = query,
                                    gridMinSize = gridMinSize,
                                    gridDensity = preferences.gridDensity,
                                    onOpenArtist = onOpenArtist,
                                    onScrollableChange = { canScroll ->
                                        tabScrollable[LibraryTab.ALBUM_ARTISTS] = canScroll
                                    }
                                )
                            }
                            LibraryTab.FOLDERS -> tabStateHolder.SaveableStateProvider(
                                targetTab.name
                            ) {
                                val folders by viewModel.folders.collectAsStateWithLifecycle()
                                FoldersTab(
                                    folders = folders,
                                    query = query,
                                    onOpenFolder = onOpenFolder,
                                    onScrollableChange = { canScroll ->
                                        tabScrollable[LibraryTab.FOLDERS] = canScroll
                                    }
                                )
                            }
                            LibraryTab.PLAYLISTS -> tabStateHolder.SaveableStateProvider(
                                targetTab.name
                            ) {
                                val playlists by viewModel.playlists.collectAsStateWithLifecycle()
                                PlaylistsTab(
                                    playlists = playlists,
                                    query = query,
                                    gridMinSize = gridMinSize,
                                    gridDensity = preferences.gridDensity,
                                    onOpenPlaylist = onOpenPlaylist,
                                    onScrollableChange = { canScroll ->
                                        tabScrollable[LibraryTab.PLAYLISTS] = canScroll
                                    }
                                )
                            }
                            LibraryTab.GENRES -> tabStateHolder.SaveableStateProvider(
                                targetTab.name
                            ) {
                                val genres by viewModel.genres.collectAsStateWithLifecycle()
                                GenresTab(
                                    genres = genres,
                                    query = query,
                                    onLoadGenreTracks = viewModel::loadGenreTracks,
                                    onLoadGenreTracksFailed = viewModel::onGenreTracksLoadFailed,
                                    onPlayTracks = viewModel::playTracks,
                                    onScrollableChange = { canScroll ->
                                        tabScrollable[LibraryTab.GENRES] = canScroll
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreatePlaylistDialog) {
        CreatePlaylistDialog(
            onDismiss = { showCreatePlaylistDialog = false },
            onCreate = { name ->
                showCreatePlaylistDialog = false
                viewModel.createPlaylist(name)
            }
        )
    }

    val target = addToPlaylistTarget
    if (target != null) {
        val playlists by viewModel.allPlaylists.collectAsStateWithLifecycle()
        val fallbackPlaylistName = stringResource(R.string.playlist_default_name)
        AddToPlaylistDialog(
            playlists = playlists,
            onDismiss = { addToPlaylistTarget = null },
            onSelectPlaylist = { playlistId ->
                val playlistName = playlists.firstOrNull { it.id == playlistId }?.name
                    ?: fallbackPlaylistName
                addToPlaylistTarget = null
                viewModel.addToPlaylist(playlistId, playlistName, target)
            },
            onCreatePlaylist = { name ->
                addToPlaylistTarget = null
                viewModel.createPlaylistAndAdd(name, target)
            }
        )
    }
}

@Composable
private fun EmptyLibraryCard(
    scanProgress: ScanProgress,
    onTriggerScan: () -> Unit,
    onOpenSettings: () -> Unit,
    onPermissionGranted: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val permission = remember { audioReadPermission() }
    var hasPermission by remember { mutableStateOf(hasAudioPermission(context, permission)) }
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val nowGranted = granted || hasAudioPermission(context, permission)
            hasPermission = nowGranted
            if (nowGranted) onPermissionGranted()
        }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        hasPermission = hasAudioPermission(context, permission)
    }
    Card(modifier = modifier) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                painter = painterResource(DesignR.drawable.ic_library_music),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
            Text(
                text = stringResource(R.string.library_empty_title),
                style = MaterialTheme.typography.titleLarge
            )
            Text(
                text = stringResource(R.string.library_empty_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (!hasPermission) {
                Button(onClick = { launcher.launch(permission) }) {
                    Text(stringResource(R.string.library_grant_permission))
                }
                TextButton(onClick = onOpenSettings) {
                    Text(stringResource(R.string.library_setup_allowlist))
                }
            } else {
                Text(
                    text = stringResource(R.string.library_permission_granted_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(onClick = onTriggerScan, enabled = !scanProgress.isScanning) {
                        Text(
                            if (scanProgress.isScanning) {
                                stringResource(R.string.library_scanning)
                            } else {
                                stringResource(R.string.library_rescan)
                            }
                        )
                    }
                    OutlinedButton(onClick = onOpenSettings) {
                        Text(stringResource(R.string.library_reselect_folders))
                    }
                }
            }
            if (scanProgress.isScanning) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    text = stringResource(
                        R.string.library_scan_progress,
                        scanProgress.scannedCount,
                        scanProgress.totalFound
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            val error = scanProgress.lastScanError
            if (!error.isNullOrBlank()) {
                Text(
                    text = stringResource(R.string.library_scan_failed, error),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

private fun audioReadPermission(): String =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        legacyExternalStoragePermission()
    }

/** Android 10-12 (API 29-32) still gate audio access behind READ_EXTERNAL_STORAGE. */
@Suppress("DEPRECATION")
private fun legacyExternalStoragePermission(): String = Manifest.permission.READ_EXTERNAL_STORAGE

private fun hasAudioPermission(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
