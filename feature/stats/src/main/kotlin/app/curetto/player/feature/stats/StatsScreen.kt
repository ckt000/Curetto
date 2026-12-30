package app.curetto.player.feature.stats

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.curetto.player.core.designsystem.theme.LocalMiniPlayerPadding
import app.curetto.player.core.model.LibraryStorageReport
import app.curetto.player.core.model.RecapReport
import app.curetto.player.core.model.StatsPeriod

/**
 * Listening and library storage statistics destination: period switcher, recap metric cards,
 * Top 10 tracks/artists/albums, share poster export, and library format/quality breakdowns.
 */
@Composable
fun StatsScreen(modifier: Modifier = Modifier, onOpenSettings: () -> Unit = {}) {
    val viewModel: StatsViewModel = hiltViewModel()
    var selectedTab by rememberSaveable { mutableStateOf(StatsTab.LISTENING) }
    var showCustomRangeDialog by rememberSaveable { mutableStateOf(false) }
    var showPosterDialog by rememberSaveable { mutableStateOf(false) }
    var customStartUtcMillis by rememberSaveable { mutableStateOf<Long?>(null) }
    var customEndUtcMillis by rememberSaveable { mutableStateOf<Long?>(null) }

    val selectedPeriod: StatsPeriod?
    val currentReport: RecapReport?
    val currentStorage: LibraryStorageReport?
    val whitelistPaths: List<String>
    if (selectedTab == StatsTab.LISTENING) {
        selectedPeriod = viewModel.selectedPeriod.collectAsStateWithLifecycle().value
        currentReport = viewModel.report.collectAsStateWithLifecycle().value
        currentStorage = null
        whitelistPaths = emptyList()
    } else {
        selectedPeriod = null
        currentReport = null
        currentStorage = viewModel.storageReport.collectAsStateWithLifecycle().value
        whitelistPaths = viewModel.whitelistPaths.collectAsStateWithLifecycle().value
    }
    val isPeriodRefreshing = selectedTab == StatsTab.LISTENING &&
        currentReport != null &&
        selectedPeriod != null &&
        currentReport.period != selectedPeriod

    if (showCustomRangeDialog) {
        CustomRangeDialog(
            initialStartUtcMillis = customStartUtcMillis,
            initialEndUtcMillis = customEndUtcMillis,
            onDismiss = { showCustomRangeDialog = false },
            onConfirm = { startUtcMillis, endUtcMillis ->
                customStartUtcMillis = startUtcMillis
                customEndUtcMillis = endUtcMillis
                viewModel.selectPeriod(
                    customPeriodFromPickerSelection(startUtcMillis, endUtcMillis)
                )
                showCustomRangeDialog = false
            }
        )
    }

    if (selectedTab == StatsTab.LISTENING &&
        showPosterDialog &&
        currentReport != null &&
        currentReport.hasListeningData()
    ) {
        PosterPreviewDialog(
            report = currentReport,
            periodLabel = periodLabel(currentReport.period),
            onDismiss = { showPosterDialog = false }
        )
    }

    val cacheWindow = remember { LazyLayoutCacheWindow(ahead = 400.dp, behind = 200.dp) }
    val listState = rememberLazyListState()

    Scaffold(modifier = modifier) { innerPadding ->
        val layoutDirection = LocalLayoutDirection.current
        Box(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(
                    WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)
                ),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                state = listState,
                cacheWindow = cacheWindow,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 720.dp),
                contentPadding = PaddingValues(
                    start = innerPadding.calculateStartPadding(layoutDirection),
                    top = innerPadding.calculateTopPadding(),
                    end = innerPadding.calculateEndPadding(layoutDirection),
                    bottom = innerPadding.calculateBottomPadding() +
                        LocalMiniPlayerPadding.current + 16.dp
                ),
                verticalArrangement = Arrangement.Top
            ) {
                item(key = "header", contentType = "header") {
                    Column(
                        modifier = Modifier.padding(
                            start = 16.dp,
                            end = 16.dp,
                            top = 12.dp,
                            bottom = 4.dp
                        )
                    ) {
                        Text(
                            text = stringResource(R.string.stats_title),
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = stringResource(
                                when (selectedTab) {
                                    StatsTab.LISTENING -> R.string.stats_subtitle
                                    StatsTab.LIBRARY -> R.string.stats_library_subtitle
                                }
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                item(key = "tabs", contentType = "tabs") {
                    SingleChoiceSegmentedButtonRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                    ) {
                        StatsTab.entries.forEachIndexed { index, tab ->
                            SegmentedButton(
                                selected = selectedTab == tab,
                                onClick = { selectedTab = tab },
                                shape = SegmentedButtonDefaults.itemShape(
                                    index = index,
                                    count = StatsTab.entries.size
                                ),
                                label = {
                                    Text(
                                        text = stringResource(
                                            when (tab) {
                                                StatsTab.LISTENING -> R.string.stats_tab_listening
                                                StatsTab.LIBRARY -> R.string.stats_tab_library
                                            }
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            )
                        }
                    }
                }
                if (selectedTab == StatsTab.LISTENING) {
                    item(key = "period", contentType = "period_selector") {
                        Column {
                            PeriodSelector(
                                selectedPeriod = selectedPeriod ?: StatsPeriod.Last7Days,
                                onSelectPeriod = viewModel::selectPeriod,
                                onCustomClick = { showCustomRangeDialog = true }
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp)
                                    .height(4.dp)
                            ) {
                                if (isPeriodRefreshing) {
                                    LinearProgressIndicator(modifier = Modifier.fillMaxSize())
                                }
                            }
                        }
                    }
                    when {
                        currentReport == null -> {
                            item(key = "loading", contentType = "loading") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(48.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    CircularProgressIndicator()
                                }
                            }
                        }
                        !currentReport.hasListeningData() -> {
                            item(key = "empty", contentType = "empty_card") {
                                EmptyStatsCard()
                            }
                        }
                        else -> {
                            item(key = "summary", contentType = "summary") {
                                SummarySection(report = currentReport)
                            }
                            topTracksItems(tracks = currentReport.topTracks)
                            topArtistsItems(artists = currentReport.topArtists)
                            topAlbumsItems(albums = currentReport.topAlbums)
                            item(key = "poster_entry", contentType = "poster_entry") {
                                PosterEntryCard(
                                    onPreviewClick = { showPosterDialog = true },
                                    enabled = !isPeriodRefreshing
                                )
                            }
                        }
                    }
                } else {
                    when {
                        currentStorage == null -> {
                            item(key = "storage_loading", contentType = "loading") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(48.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    CircularProgressIndicator()
                                }
                            }
                        }
                        else -> {
                            item(key = "storage_overview", contentType = "storage_overview") {
                                LibraryStorageOverviewCard(
                                    whitelistPaths = whitelistPaths,
                                    report = currentStorage,
                                    onOpenSettings = onOpenSettings
                                )
                            }
                            if (currentStorage.totalTrackCount == 0) {
                                item(key = "storage_empty", contentType = "empty_card") {
                                    EmptyLibraryStorageCard(onOpenSettings = onOpenSettings)
                                }
                            } else {
                                item(key = "storage_formats", contentType = "storage_breakdown") {
                                    AudioFormatStatisticsCard(report = currentStorage)
                                }
                                item(key = "storage_qualities", contentType = "storage_breakdown") {
                                    AudioQualityStatisticsCard(report = currentStorage)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private enum class StatsTab {
    LISTENING,
    LIBRARY
}

private fun RecapReport.hasListeningData(): Boolean =
    totalValidPlays > 0 || totalListenedMs > 0L || topTracks.isNotEmpty()
