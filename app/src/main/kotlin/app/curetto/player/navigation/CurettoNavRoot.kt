package app.curetto.player.navigation

import android.Manifest
import android.content.pm.PackageManager
import android.view.WindowInsetsController
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.adaptive.layout.calculatePaneScaffoldDirective
import androidx.compose.material3.adaptive.navigation3.ListDetailSceneStrategy
import androidx.compose.material3.adaptive.navigation3.rememberListDetailSceneStrategy
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteItem
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffoldDefaults
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toDrawable
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.scene.OverlayScene
import androidx.navigation3.scene.Scene
import androidx.navigation3.scene.SceneStrategy
import androidx.navigation3.scene.SceneStrategyScope
import androidx.navigation3.scene.SinglePaneSceneStrategy
import androidx.navigation3.scene.rememberNavigationEventState
import androidx.navigation3.scene.rememberSceneState
import androidx.navigation3.ui.NavDisplay
import androidx.navigationevent.NavigationEventTransitionState.InProgress
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.window.core.layout.WindowSizeClass
import app.curetto.player.R
import app.curetto.player.core.designsystem.R as DesignR
import app.curetto.player.core.designsystem.image.AudioArtwork
import app.curetto.player.core.designsystem.theme.CurettoTheme
import app.curetto.player.core.designsystem.theme.LocalMiniPlayerPadding
import app.curetto.player.core.designsystem.theme.LocalTargetColorScheme
import app.curetto.player.core.model.AppThemeMode
import app.curetto.player.feature.library.AlbumDetailScreen
import app.curetto.player.feature.library.ArtistDetailScreen
import app.curetto.player.feature.library.FolderDetailScreen
import app.curetto.player.feature.library.LibraryScreen
import app.curetto.player.feature.library.LibraryViewModel
import app.curetto.player.feature.library.PlaylistDetailScreen
import app.curetto.player.feature.library.navigation.AlbumDetailKey
import app.curetto.player.feature.library.navigation.ArtistDetailKey
import app.curetto.player.feature.library.navigation.FolderDetailKey
import app.curetto.player.feature.library.navigation.PlaylistDetailKey
import app.curetto.player.feature.player.MiniPlayer
import app.curetto.player.feature.player.NowPlayingScreen
import app.curetto.player.feature.settings.AddonDetailScreen
import app.curetto.player.feature.settings.AddonsScreen
import app.curetto.player.feature.settings.FilterAuditScreen
import app.curetto.player.feature.settings.SettingsScreen
import app.curetto.player.feature.settings.navigation.AddonDetailKey
import app.curetto.player.feature.settings.navigation.AddonsKey
import app.curetto.player.feature.settings.navigation.FilterAuditKey
import app.curetto.player.feature.stats.StatsScreen
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/** One-shot request to open a specific add-on in Settings, produced by an external intent. */
data class OpenAddonEvent(val token: Long, val packageName: String, val addonId: String)

@Serializable
data object LibraryHomeKey : NavKey

@Serializable
data object StatsHomeKey : NavKey

@Serializable
data object SettingsHomeKey : NavKey

/**
 * Root destination that renders the whole app shell: the Material 3 [NavigationSuiteScaffold] with
 * its own Navigation 3 [NavDisplay] for the three top-level back stacks.
 */
@Serializable
data object ShellKey : NavKey

/**
 * Root destination for the full-screen Now Playing sheet. It is rendered by
 * [NowPlayingOverlaySceneStrategy] as an [OverlayScene] above the shell, so it covers the
 * navigation rail as well as the content.
 */
@Serializable
data object NowPlayingKey : NavKey

/**
 * App root: a Navigation 3 [NavDisplay] that owns the shell and the Now Playing sheet.
 *
 * [NavDisplay] is deliberately hoisted above [NavigationSuiteScaffold] (which lives inside the
 * [ShellKey] entry) because an [OverlayScene] is rendered inside the [NavDisplay] layout node; only
 * from that position can Now Playing cover the navigation rail. Predictive back for Now Playing is
 * owned by [NavigationBackHandler], which is composed after [NavDisplay] so it registers last and
 * therefore wins over the shell's own back handler while the sheet is open.
 */
@Composable
fun CurettoNavRoot(
    openNowPlayingEvents: StateFlow<Long>,
    openAddonEvents: StateFlow<OpenAddonEvent?>
) {
    val rootViewModel: RootViewModel = hiltViewModel()
    // Hoist the library state to the activity so tab switches and returning from Now Playing
    // reuse warm lists instead of rebuilding the library data on every visit.
    val libraryViewModel: LibraryViewModel = hiltViewModel()
    val currentTrack by rootViewModel.currentTrack.collectAsStateWithLifecycle()
    val preferences by rootViewModel.preferences.collectAsStateWithLifecycle()

    val artwork = currentTrack?.let { track ->
        AudioArtwork(contentUri = track.contentUri, albumKey = track.albumKey)
    }

    val darkTheme = when (preferences.themeMode) {
        AppThemeMode.SYSTEM -> isSystemInDarkTheme()
        AppThemeMode.LIGHT -> false
        AppThemeMode.DARK -> true
    }

    CurettoTheme(
        artwork = artwork,
        artworkColorMode = preferences.artworkColorMode,
        darkTheme = darkTheme
    ) {
        WindowAppearanceSync(darkTheme = darkTheme)

        val rootBackStack = rememberNavBackStack(ShellKey)
        val isNowPlayingOpen = rootBackStack.lastOrNull() is NowPlayingKey
        var isNowPlayingLyricsExpanded by rememberSaveable { mutableStateOf(false) }
        val setNowPlayingLyricsExpanded: (Boolean) -> Unit = remember {
            { expanded: Boolean -> isNowPlayingLyricsExpanded = expanded }
        }
        val currentIsLyricsExpanded by rememberUpdatedState(isNowPlayingLyricsExpanded)
        val skipNextNowPlayingEnter = remember { mutableStateOf(isNowPlayingOpen) }
        // Keeps the last gesture progress so the exit animation starts from the offset the sheet
        // had when the gesture completed; reset on cancel and whenever the sheet opens again.
        val predictiveBackProgress = remember { mutableFloatStateOf(0f) }
        val openNowPlaying: () -> Unit = {
            if (rootBackStack.lastOrNull() !is NowPlayingKey) rootBackStack.add(NowPlayingKey)
        }
        val closeNowPlaying: () -> Unit = {
            isNowPlayingLyricsExpanded = false
            if (rootBackStack.lastOrNull() is NowPlayingKey) rootBackStack.removeLastOrNull()
        }
        val handleNowPlayingBack: () -> Unit = {
            if (isNowPlayingLyricsExpanded) {
                isNowPlayingLyricsExpanded = false
            } else {
                closeNowPlaying()
            }
        }

        val rootEntryProvider: (NavKey) -> NavEntry<NavKey> = remember {
            entryProvider {
                entry(key = ShellKey, contentKey = SHELL_CONTENT_KEY) {
                    CurettoShell(
                        rootViewModel = rootViewModel,
                        libraryViewModel = libraryViewModel,
                        rootBackStack = rootBackStack,
                        openNowPlayingEvents = openNowPlayingEvents,
                        openAddonEvents = openAddonEvents,
                        onOpenNowPlaying = openNowPlaying,
                        onCloseNowPlaying = closeNowPlaying
                    )
                }
                entry(key = NowPlayingKey, contentKey = NOW_PLAYING_CONTENT_KEY) {
                    NowPlayingScreen(
                        onCollapse = closeNowPlaying,
                        isPresented = rootBackStack.lastOrNull() is NowPlayingKey,
                        isLyricsExpanded = isNowPlayingLyricsExpanded,
                        onLyricsExpandedChange = setNowPlayingLyricsExpanded
                    )
                }
            }
        }
        val rootEntries = rememberDecoratedEntries(
            backStack = rootBackStack,
            entryProvider = rootEntryProvider
        )
        val nowPlayingStrategy = remember {
            NowPlayingOverlaySceneStrategy(
                predictiveBackProgress = predictiveBackProgress,
                skipNextEnter = skipNextNowPlayingEnter
            )
        }
        val rootSceneStrategies = remember(nowPlayingStrategy) { listOf(nowPlayingStrategy) }
        val sceneState = rememberSceneState(
            entries = rootEntries,
            sceneStrategies = rootSceneStrategies,
            onBack = handleNowPlayingBack
        )
        val navigationEventState = rememberNavigationEventState(sceneState)

        LaunchedEffect(isNowPlayingOpen) {
            if (isNowPlayingOpen) {
                predictiveBackProgress.floatValue = 0f
            } else {
                isNowPlayingLyricsExpanded = false
            }
        }
        // Read the gesture off the composition: the sheet translates through a graphicsLayer that
        // reads this state at draw time, so a swipe never recomposes the shell or the player.
        LaunchedEffect(navigationEventState) {
            snapshotFlow { navigationEventState.transitionState }
                .collect { transition ->
                    if (transition is InProgress && !currentIsLyricsExpanded) {
                        predictiveBackProgress.floatValue = transition.latestEvent.progress
                    }
                }
        }

        Box(modifier = Modifier.fillMaxSize()) {
            NavDisplay(
                sceneState = sceneState,
                navigationEventState = navigationEventState,
                modifier = Modifier.fillMaxSize()
            )
            // Composed after NavDisplay on purpose: NavigationEventDispatcher checks the most
            // recently registered enabled handler first, so this one has to be registered after the
            // shell's own handler to take over while Now Playing covers it.
            NavigationBackHandler(
                state = navigationEventState,
                isBackEnabled = isNowPlayingOpen,
                onBackCancelled = { predictiveBackProgress.floatValue = 0f },
                onBackCompleted = {
                    predictiveBackProgress.floatValue = 0f
                    handleNowPlayingBack()
                }
            )
        }
    }
}

@Composable
private fun WindowAppearanceSync(darkTheme: Boolean) {
    // Reading LocalConfiguration re-invokes only this helper on in-place config changes; its
    // SideEffect re-applies after enableEdgeToEdge()'s onConfigurationChanged hook, which follows
    // system night mode rather than the in-app theme override.
    LocalConfiguration.current
    val activity = LocalActivity.current
    val background = (LocalTargetColorScheme.current ?: MaterialTheme.colorScheme).background
    val windowBackground = remember(background) { background.toArgb().toDrawable() }
    SideEffect {
        val window = activity?.window ?: return@SideEffect
        window.setBackgroundDrawable(windowBackground)
        val appearanceMask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
            WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(
            if (darkTheme) 0 else appearanceMask,
            appearanceMask
        )
    }
}

/**
 * The app shell entry: a Material 3 [NavigationSuiteScaffold] for the Library / Stats / Settings
 * destinations around a Navigation 3 [NavDisplay]. [ListDetailSceneStrategy] arranges the
 * library entries in the adaptive Material 3 ListDetailPaneScaffold when the window is wide
 * enough, and the default single-pane strategy handles compact layouts.
 *
 * Now Playing used to be a hand-rolled overlay hosted here; it is now the [NowPlayingKey] root
 * entry rendered by [NowPlayingOverlaySceneStrategy]. [rootBackStack] is only read to gate the mini
 * player and the shell semantics while that overlay covers the shell.
 */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
private fun CurettoShell(
    rootViewModel: RootViewModel,
    libraryViewModel: LibraryViewModel,
    rootBackStack: NavBackStack<NavKey>,
    openNowPlayingEvents: StateFlow<Long>,
    openAddonEvents: StateFlow<OpenAddonEvent?>,
    onOpenNowPlaying: () -> Unit,
    onCloseNowPlaying: () -> Unit
) {
    val currentTrack by rootViewModel.currentTrack.collectAsStateWithLifecycle()
    val isPlaying by rootViewModel.isPlaying.collectAsStateWithLifecycle()
    val openNowPlayingSignal by openNowPlayingEvents.collectAsStateWithLifecycle()
    val openAddonSignal by openAddonEvents.collectAsStateWithLifecycle()

    val windowAdaptiveInfo = currentWindowAdaptiveInfoV2()
    val isCompactHeight = !windowAdaptiveInfo.windowSizeClass.isHeightAtLeastBreakpoint(
        WindowSizeClass.HEIGHT_DP_MEDIUM_LOWER_BOUND
    )
    val navigationSuiteType = if (isCompactHeight) {
        NavigationSuiteType.NavigationRail
    } else {
        NavigationSuiteScaffoldDefaults.navigationSuiteType(windowAdaptiveInfo)
    }
    val listDetailDirective = remember(windowAdaptiveInfo, isCompactHeight) {
        val defaultDirective = calculatePaneScaffoldDirective(windowAdaptiveInfo)
        if (!isCompactHeight) {
            defaultDirective
        } else {
            defaultDirective.copy(
                maxHorizontalPartitions = 1,
                horizontalPartitionSpacerSize = 0.dp
            )
        }
    }
    val listDetailStrategy = rememberListDetailSceneStrategy<NavKey>(
        directive = listDetailDirective
    )
    val libraryBackStack = rememberNavBackStack(LibraryHomeKey)
    val statsBackStack = rememberNavBackStack(StatsHomeKey)
    val settingsBackStack = rememberNavBackStack(SettingsHomeKey)
    var activeDestination by rememberSaveable { mutableStateOf(RootDestination.LIBRARY) }
    val activeBackStack = when (activeDestination) {
        RootDestination.LIBRARY -> libraryBackStack
        RootDestination.STATS -> statsBackStack
        RootDestination.SETTINGS -> settingsBackStack
    }
    val context = LocalContext.current
    val activity = LocalActivity.current
    val isNowPlayingOpen = rootBackStack.lastOrNull() is NowPlayingKey
    var handledOpenNowPlayingSignal by rememberSaveable { mutableLongStateOf(0L) }
    var handledOpenAddonToken by rememberSaveable { mutableLongStateOf(0L) }
    var notificationPrompted by rememberSaveable { mutableStateOf(false) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }
    val selectRoot: (RootDestination) -> Unit = { destination ->
        val destinationStack = when (destination) {
            RootDestination.LIBRARY -> libraryBackStack
            RootDestination.STATS -> statsBackStack
            RootDestination.SETTINGS -> settingsBackStack
        }
        if (destination == activeDestination) {
            while (destinationStack.size > 1) {
                destinationStack.removeLastOrNull()
            }
        } else {
            activeDestination = destination
        }
    }

    LaunchedEffect(isPlaying) {
        if (isPlaying && !notificationPrompted) {
            notificationPrompted = true
            val granted = context.checkSelfPermission(
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    LaunchedEffect(openNowPlayingSignal, currentTrack) {
        if (openNowPlayingSignal > handledOpenNowPlayingSignal) {
            handledOpenNowPlayingSignal = openNowPlayingSignal
            if (currentTrack != null) {
                onOpenNowPlaying()
            }
        }
    }

    LaunchedEffect(openAddonSignal) {
        val signal = openAddonSignal ?: return@LaunchedEffect
        if (signal.token <= handledOpenAddonToken) return@LaunchedEffect
        handledOpenAddonToken = signal.token
        onCloseNowPlaying()
        while (settingsBackStack.size > 1) {
            settingsBackStack.removeLastOrNull()
        }
        activeDestination = RootDestination.SETTINGS
        settingsBackStack.openAddonDetail(signal.packageName, signal.addonId)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(
                if (isNowPlayingOpen) {
                    Modifier.clearAndSetSemantics {}
                } else {
                    Modifier
                }
            )
    ) {
        NavigationSuiteScaffold(
            navigationSuiteType = navigationSuiteType,
            navigationItems = {
                NavigationSuiteItem(
                    selected = activeDestination == RootDestination.LIBRARY,
                    onClick = { selectRoot(RootDestination.LIBRARY) },
                    icon = {
                        Icon(
                            painter = painterResource(
                                DesignR.drawable.ic_library_music_rounded
                            ),
                            contentDescription = null
                        )
                    },
                    label = { Text(stringResource(R.string.nav_library)) },
                    modifier = Modifier.testTag("nav_library_item")
                )
                NavigationSuiteItem(
                    selected = activeDestination == RootDestination.STATS,
                    onClick = { selectRoot(RootDestination.STATS) },
                    icon = {
                        Icon(
                            painter = painterResource(
                                DesignR.drawable.ic_bar_chart_rounded
                            ),
                            contentDescription = null
                        )
                    },
                    label = { Text(stringResource(R.string.nav_stats)) },
                    modifier = Modifier.testTag("nav_stats_item")
                )
                NavigationSuiteItem(
                    selected = activeDestination == RootDestination.SETTINGS,
                    onClick = { selectRoot(RootDestination.SETTINGS) },
                    icon = {
                        Icon(
                            painter = painterResource(DesignR.drawable.ic_settings_rounded),
                            contentDescription = null
                        )
                    },
                    label = { Text(stringResource(R.string.nav_settings)) },
                    modifier = Modifier.testTag("nav_settings_item")
                )
            }
        ) {
            val density = LocalDensity.current
            var miniPlayerHeightPx by remember { mutableIntStateOf(0) }
            val miniPlayerPadding = with(density) { miniPlayerHeightPx.toDp() }
            LaunchedEffect(isNowPlayingOpen, currentTrack) {
                if (!isNowPlayingOpen && currentTrack == null) {
                    miniPlayerHeightPx = 0
                }
            }
            val singlePaneStrategy = remember { SinglePaneSceneStrategy<NavKey>() }
            val activeSceneStrategies = remember(listDetailStrategy, singlePaneStrategy) {
                listOf(listDetailStrategy, singlePaneStrategy)
            }
            Box(modifier = Modifier.fillMaxSize()) {
                val entriesForNavigation: (NavKey) -> NavEntry<NavKey> =
                    remember {
                        entryProvider {
                            entry(
                                key = LibraryHomeKey,
                                contentKey = LIBRARY_ROOT_CONTENT_KEY,
                                metadata = ListDetailSceneStrategy.listPane()
                            ) {
                                LibraryScreen(
                                    viewModel = libraryViewModel,
                                    onOpenAlbum = {
                                        libraryBackStack.openDetail(AlbumDetailKey(it))
                                    },
                                    onOpenArtist = { artistName, albumArtistOnly ->
                                        libraryBackStack.openDetail(
                                            ArtistDetailKey(
                                                artistName = artistName,
                                                albumArtistOnly = albumArtistOnly
                                            )
                                        )
                                    },
                                    onOpenFolder = {
                                        libraryBackStack.openDetail(FolderDetailKey(it))
                                    },
                                    onOpenPlaylist = {
                                        libraryBackStack.openDetail(PlaylistDetailKey(it))
                                    },
                                    onOpenSettings = {
                                        activeDestination = RootDestination.SETTINGS
                                    }
                                )
                            }
                            entry(
                                key = StatsHomeKey,
                                contentKey = STATS_ROOT_CONTENT_KEY
                            ) {
                                StatsScreen()
                            }
                            entry(
                                key = SettingsHomeKey,
                                contentKey = SETTINGS_ROOT_CONTENT_KEY
                            ) {
                                SettingsScreen(
                                    onOpenFilterAudit = {
                                        settingsBackStack.openDetail(FilterAuditKey)
                                    },
                                    onOpenAddons = {
                                        settingsBackStack.openAddons()
                                    }
                                )
                            }
                            entry<AlbumDetailKey>(
                                metadata = ListDetailSceneStrategy.detailPane()
                            ) { key ->
                                AlbumDetailScreen(
                                    key = key,
                                    onBack = { libraryBackStack.removeLastOrNull() },
                                    onOpenArtist = {
                                        libraryBackStack.openDetail(ArtistDetailKey(it))
                                    }
                                )
                            }
                            entry<ArtistDetailKey>(
                                metadata = ListDetailSceneStrategy.detailPane()
                            ) { key ->
                                ArtistDetailScreen(
                                    key = key,
                                    onBack = { libraryBackStack.removeLastOrNull() }
                                )
                            }
                            entry<FolderDetailKey>(
                                metadata = ListDetailSceneStrategy.detailPane()
                            ) { key ->
                                FolderDetailScreen(
                                    key = key,
                                    onBack = { libraryBackStack.removeLastOrNull() }
                                )
                            }
                            entry<PlaylistDetailKey>(
                                metadata = ListDetailSceneStrategy.detailPane()
                            ) { key ->
                                PlaylistDetailScreen(
                                    key = key,
                                    onBack = { libraryBackStack.removeLastOrNull() }
                                )
                            }
                            entry<FilterAuditKey> {
                                FilterAuditScreen(
                                    onBack = { settingsBackStack.removeLastOrNull() }
                                )
                            }
                            entry(key = AddonsKey) {
                                AddonsScreen(
                                    onBack = { settingsBackStack.removeLastOrNull() },
                                    onOpenAddon = { packageName, addonId ->
                                        settingsBackStack.openAddonDetail(
                                            packageName,
                                            addonId
                                        )
                                    }
                                )
                            }
                            entry<AddonDetailKey> { key ->
                                AddonDetailScreen(
                                    packageName = key.packageName,
                                    addonId = key.addonId,
                                    onBack = { settingsBackStack.removeLastOrNull() }
                                )
                            }
                        }
                    }
                val libraryEntries = rememberDecoratedEntries(
                    libraryBackStack,
                    entriesForNavigation
                )
                val statsEntries = rememberDecoratedEntries(
                    statsBackStack,
                    entriesForNavigation
                )
                val settingsEntries = rememberDecoratedEntries(
                    settingsBackStack,
                    entriesForNavigation
                )
                val activeEntries = when (activeDestination) {
                    RootDestination.LIBRARY -> libraryEntries
                    RootDestination.STATS -> statsEntries
                    RootDestination.SETTINGS -> settingsEntries
                }
                val handleBack: () -> Unit = {
                    when {
                        activeBackStack.size > 1 -> activeBackStack.removeLastOrNull()
                        activeDestination != RootDestination.LIBRARY -> {
                            activeDestination = RootDestination.LIBRARY
                        }
                        else -> activity?.finish()
                    }
                }
                CompositionLocalProvider(
                    LocalMiniPlayerPadding provides miniPlayerPadding
                ) {
                    NavDisplay<NavKey>(
                        entries = activeEntries,
                        onBack = handleBack,
                        sceneStrategies = activeSceneStrategies,
                        transitionSpec = {
                            when {
                                targetState.endsAtRootDestination() ->
                                    tabSwitchTransition()
                                else -> pushTransition()
                            }
                        },
                        popTransitionSpec = { popTransition() },
                        predictivePopTransitionSpec = { popTransition() },
                        modifier = Modifier.fillMaxSize()
                    )
                }

                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .onSizeChanged { size ->
                            // The pill is not composed while Now Playing covers it; keep
                            // the measured height so the content below does not reflow.
                            if (!isNowPlayingOpen) {
                                miniPlayerHeightPx = size.height
                            }
                        }
                ) {
                    if (!isNowPlayingOpen) {
                        ShellMiniPlayer(
                            rootViewModel = rootViewModel,
                            onExpand = onOpenNowPlaying,
                            compactHeight = isCompactHeight,
                            modifier = Modifier.testTag("mini_player")
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ShellMiniPlayer(
    rootViewModel: RootViewModel,
    onExpand: () -> Unit,
    compactHeight: Boolean,
    modifier: Modifier = Modifier
) {
    val playbackState by rootViewModel.playbackState.collectAsStateWithLifecycle()
    MiniPlayer(
        state = playbackState,
        onExpand = onExpand,
        onTogglePlayPause = rootViewModel::togglePlayPause,
        onSkipNext = rootViewModel::skipNext,
        compactHeight = compactHeight,
        modifier = modifier
    )
}

/**
 * Renders the [NowPlayingKey] entry as an [OverlayScene] above the shell scene.
 *
 * [OverlayScene] content is emitted by [NavDisplay] next to (not inside) the shell scene, so the
 * sheet covers the navigation rail as well as the content. [NavDisplay] does not animate overlay
 * scenes, which is why the slide in / slide out is owned by the scene: the enter animation runs
 * when the content is first composed and [OverlayScene.onRemove] runs the exit animation before
 * the scene leaves composition.
 */
private class NowPlayingOverlaySceneStrategy(
    private val predictiveBackProgress: MutableFloatState,
    private val skipNextEnter: MutableState<Boolean>
) : SceneStrategy<NavKey> {

    override fun SceneStrategyScope<NavKey>.calculateScene(
        entries: List<NavEntry<NavKey>>
    ): Scene<NavKey>? {
        val lastEntry = entries.lastOrNull() ?: return null
        if (lastEntry.contentKey != NOW_PLAYING_CONTENT_KEY) return null
        // An OverlayScene must always expose a non-empty overlaidEntries list.
        if (entries.size < 2) return null
        return NowPlayingOverlayScene(
            key = lastEntry.contentKey,
            entry = lastEntry,
            previousEntries = entries.dropLast(1),
            overlaidEntries = entries.dropLast(1),
            predictiveBackProgress = predictiveBackProgress,
            skipNextEnter = skipNextEnter
        )
    }
}

/**
 * Full-screen Now Playing sheet.
 *
 * The scene owns the two offsets that used to be hand-wired in the shell: [slideFraction] (1f is
 * fully below the window, 0f is in place) and the predictive back translation, which is read at
 * draw time from [predictiveBackProgress] so a gesture never recomposes the player subtree.
 */
private class NowPlayingOverlayScene(
    override val key: Any,
    private val entry: NavEntry<NavKey>,
    override val previousEntries: List<NavEntry<NavKey>>,
    override val overlaidEntries: List<NavEntry<NavKey>>,
    private val predictiveBackProgress: MutableFloatState,
    private val skipNextEnter: MutableState<Boolean>
) : OverlayScene<NavKey> {

    override val entries: List<NavEntry<NavKey>> = listOf(entry)

    private val slideFraction = Animatable(if (skipNextEnter.value) 0f else 1f)

    override val content: @Composable () -> Unit = {
        LaunchedEffect(Unit) {
            if (skipNextEnter.value) {
                skipNextEnter.value = false
                slideFraction.snapTo(0f)
            } else {
                slideFraction.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(
                        durationMillis = NOW_PLAYING_ENTER_DURATION_MS,
                        easing = FastOutSlowInEasing
                    )
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationY = slideFraction.value * size.height +
                        predictiveBackProgress.floatValue *
                        size.height *
                        PREDICTIVE_BACK_TRANSLATION_FRACTION
                }
        ) {
            // The shell stays composed underneath an overlay, so keep swallowing every pointer
            // event that does not reach the sheet itself.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                awaitPointerEvent().changes.forEach { it.consume() }
                            }
                        }
                    }
            )
            entry.Content()
        }
    }

    override suspend fun onRemove() {
        slideFraction.animateTo(
            targetValue = 1f,
            animationSpec = tween(
                durationMillis = NOW_PLAYING_EXIT_DURATION_MS,
                easing = FastOutSlowInEasing
            )
        )
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other == null || this::class != other::class) return false

        other as NowPlayingOverlayScene

        return key == other.key &&
            entry == other.entry &&
            previousEntries == other.previousEntries &&
            overlaidEntries == other.overlaidEntries
    }

    override fun hashCode(): Int {
        var result = key.hashCode()
        result = 31 * result + entry.hashCode()
        result = 31 * result + previousEntries.hashCode()
        result = 31 * result + overlaidEntries.hashCode()
        return result
    }

    override fun toString(): String = "NowPlayingOverlayScene(key=$key, entry=$entry, " +
        "previousEntries=$previousEntries, overlaidEntries=$overlaidEntries)"
}

private enum class RootDestination {
    LIBRARY,
    STATS,
    SETTINGS
}

private const val SHELL_CONTENT_KEY = "root:shell"
private const val NOW_PLAYING_CONTENT_KEY = "root:now_playing"
private const val NOW_PLAYING_ENTER_DURATION_MS = 320
private const val NOW_PLAYING_EXIT_DURATION_MS = 280
private const val PREDICTIVE_BACK_TRANSLATION_FRACTION = 0.2f

private const val LIBRARY_ROOT_CONTENT_KEY = "root:library"
private const val STATS_ROOT_CONTENT_KEY = "root:stats"
private const val SETTINGS_ROOT_CONTENT_KEY = "root:settings"

private val ROOT_CONTENT_KEYS: Set<Any> = setOf(
    LIBRARY_ROOT_CONTENT_KEY,
    STATS_ROOT_CONTENT_KEY,
    SETTINGS_ROOT_CONTENT_KEY
)

@Composable
private fun rememberDecoratedEntries(
    backStack: NavBackStack<NavKey>,
    entryProvider: (NavKey) -> NavEntry<NavKey>
): List<NavEntry<NavKey>> {
    val decorators = listOf(
        rememberSaveableStateHolderNavEntryDecorator<NavKey>(),
        rememberViewModelStoreNavEntryDecorator<NavKey>()
    )
    return rememberDecoratedNavEntries(
        backStack = backStack,
        entryDecorators = decorators,
        entryProvider = entryProvider
    )
}

private fun NavBackStack<NavKey>.openDetail(key: NavKey) {
    while (lastOrNull()?.isDetailKey() == true) {
        removeAt(lastIndex)
    }
    add(key)
}

private fun NavBackStack<NavKey>.openAddons() {
    while (lastOrNull()?.isDetailKey() == true) {
        removeAt(lastIndex)
    }
    if (lastOrNull() !is AddonsKey) {
        add(AddonsKey)
    }
}

private fun NavBackStack<NavKey>.openAddonDetail(packageName: String, addonId: String) {
    val current = lastOrNull()
    if (current is AddonDetailKey &&
        current.packageName == packageName &&
        current.addonId == addonId
    ) {
        return
    }
    openAddons()
    add(AddonDetailKey(packageName, addonId))
}

private fun NavKey.isDetailKey(): Boolean = this is AlbumDetailKey ||
    this is ArtistDetailKey ||
    this is FolderDetailKey ||
    this is PlaylistDetailKey ||
    this is FilterAuditKey ||
    this is AddonDetailKey

private fun Scene<NavKey>.endsAtRootDestination(): Boolean {
    val contentKey = entries.lastOrNull()?.contentKey ?: return false
    return contentKey in ROOT_CONTENT_KEYS
}

private fun AnimatedContentTransitionScope<Scene<NavKey>>.tabSwitchTransition(): ContentTransform =
    fadeIn(tween(220)) togetherWith fadeOut(tween(160))

private fun AnimatedContentTransitionScope<Scene<NavKey>>.pushTransition(): ContentTransform = (
    slideIntoContainer(
        towards = AnimatedContentTransitionScope.SlideDirection.Start,
        animationSpec = tween(320)
    ) + fadeIn(tween(220))
    ) togetherWith
    (
        slideOutOfContainer(
            towards = AnimatedContentTransitionScope.SlideDirection.Start,
            animationSpec = tween(320)
        ) + fadeOut(tween(160))
        )

private fun AnimatedContentTransitionScope<Scene<NavKey>>.popTransition(): ContentTransform = (
    slideIntoContainer(
        towards = AnimatedContentTransitionScope.SlideDirection.End,
        animationSpec = tween(320)
    ) + fadeIn(tween(220))
    ) togetherWith
    (
        slideOutOfContainer(
            towards = AnimatedContentTransitionScope.SlideDirection.End,
            animationSpec = tween(320)
        ) + fadeOut(tween(160))
        )
