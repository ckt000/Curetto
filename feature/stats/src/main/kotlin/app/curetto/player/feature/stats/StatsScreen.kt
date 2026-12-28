package app.curetto.player.feature.stats

import android.graphics.Bitmap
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
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.curetto.player.core.designsystem.component.CurettoSnackbarHost
import app.curetto.player.core.designsystem.text.UiText
import app.curetto.player.core.designsystem.text.resolve
import app.curetto.player.core.designsystem.theme.LocalMiniPlayerPadding
import app.curetto.player.core.model.RecapReport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Listening statistics destination: period switcher, recap metric cards, Top 10
 * tracks/artists/albums and a 9:21 share poster preview with gallery export and system sharing.
 */
@Composable
fun StatsScreen(modifier: Modifier = Modifier) {
    val viewModel: StatsViewModel = hiltViewModel()
    val selectedPeriod by viewModel.selectedPeriod.collectAsStateWithLifecycle()
    val report by viewModel.report.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val posterLayer = rememberGraphicsLayer()

    var exportInProgress by remember { mutableStateOf(false) }
    var showCustomRangeDialog by rememberSaveable { mutableStateOf(false) }
    var customStartUtcMillis by rememberSaveable { mutableStateOf<Long?>(null) }
    var customEndUtcMillis by rememberSaveable { mutableStateOf<Long?>(null) }

    fun startPosterExport(share: Boolean) {
        if (exportInProgress) return
        exportInProgress = true
        scope.launch {
            var bitmap: Bitmap? = null
            val message: UiText = try {
                val exported = posterLayer.toImageBitmap().asAndroidBitmap()
                bitmap = exported
                if (share) {
                    shareRecapPoster(context, exported)
                    UiText.StringResource(R.string.poster_share_ready)
                } else {
                    saveRecapPosterToGallery(context, exported)
                    UiText.StringResource(R.string.poster_saved)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val reason = error.message
                    ?: UiText.StringResource(R.string.unknown_error)
                if (share) {
                    UiText.StringResource(R.string.share_failed, reason)
                } else {
                    UiText.StringResource(R.string.save_failed, reason)
                }
            } finally {
                if (bitmap != null && !bitmap.isRecycled) {
                    bitmap.recycle()
                }
                exportInProgress = false
            }
            snackbarHostState.showSnackbar(message.resolve(context))
        }
    }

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

    Scaffold(
        modifier = modifier,
        snackbarHost = { CurettoSnackbarHost(hostState = snackbarHostState) }
    ) { innerPadding ->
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
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                item(key = "header") {
                    Column(
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.stats_title),
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = stringResource(R.string.stats_subtitle),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                item(key = "period") {
                    PeriodSelector(
                        selectedPeriod = selectedPeriod,
                        onSelectPeriod = viewModel::selectPeriod,
                        onCustomClick = { showCustomRangeDialog = true }
                    )
                }
                val currentReport = report
                when {
                    currentReport == null -> {
                        item(key = "loading") {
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
                        item(key = "empty") {
                            EmptyStatsCard()
                        }
                    }
                    else -> {
                        item(key = "summary") {
                            SummarySection(report = currentReport)
                        }
                        item(key = "tracks") {
                            TopTracksSection(tracks = currentReport.topTracks)
                        }
                        item(key = "artists") {
                            TopArtistsSection(artists = currentReport.topArtists)
                        }
                        item(key = "albums") {
                            TopAlbumsSection(albums = currentReport.topAlbums)
                        }
                        item(key = "poster") {
                            PosterSection(
                                report = currentReport,
                                periodLabel = periodLabel(currentReport.period),
                                layer = posterLayer,
                                exporting = exportInProgress,
                                onSave = { startPosterExport(share = false) },
                                onShare = { startPosterExport(share = true) }
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun RecapReport.hasListeningData(): Boolean =
    totalValidPlays > 0 || totalListenedMs > 0L || topTracks.isNotEmpty()
