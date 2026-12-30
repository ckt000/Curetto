package app.curetto.player.feature.stats

import android.graphics.Bitmap
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.curetto.player.core.designsystem.R as DesignR
import app.curetto.player.core.designsystem.component.CurettoSnackbarHost
import app.curetto.player.core.designsystem.component.SectionHeader
import app.curetto.player.core.designsystem.format.formatDurationMs
import app.curetto.player.core.designsystem.image.CurettoArtwork
import app.curetto.player.core.designsystem.text.UiText
import app.curetto.player.core.designsystem.text.resolve
import app.curetto.player.core.model.RankedAlbumStat
import app.curetto.player.core.model.RankedArtistStat
import app.curetto.player.core.model.RankedTrackStat
import app.curetto.player.core.model.RecapReport
import app.curetto.player.core.model.StatsPeriod
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val TOP_LIST_LIMIT = 10
private const val POSTER_CAPTURE_TIMEOUT_MS = 3_000L

@Composable
internal fun PeriodSelector(
    selectedPeriod: StatsPeriod,
    onSelectPeriod: (StatsPeriod) -> Unit,
    onCustomClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        FilterChip(
            selected = selectedPeriod == StatsPeriod.Last7Days,
            onClick = { onSelectPeriod(StatsPeriod.Last7Days) },
            label = { Text(text = stringResource(R.string.period_last_7_days)) },
            modifier = Modifier.testTag("stats_period_7d_chip")
        )
        FilterChip(
            selected = selectedPeriod == StatsPeriod.ThisMonth,
            onClick = { onSelectPeriod(StatsPeriod.ThisMonth) },
            label = { Text(text = stringResource(R.string.period_this_month)) },
            modifier = Modifier.testTag("stats_period_month_chip")
        )
        FilterChip(
            selected = selectedPeriod == StatsPeriod.ThisYear,
            onClick = { onSelectPeriod(StatsPeriod.ThisYear) },
            label = { Text(text = stringResource(R.string.period_this_year)) },
            modifier = Modifier.testTag("stats_period_year_chip")
        )
        FilterChip(
            selected = selectedPeriod == StatsPeriod.AllTime,
            onClick = { onSelectPeriod(StatsPeriod.AllTime) },
            label = { Text(text = stringResource(R.string.period_all_time)) },
            modifier = Modifier.testTag("stats_period_all_chip")
        )
        FilterChip(
            selected = selectedPeriod is StatsPeriod.Custom,
            onClick = onCustomClick,
            label = { Text(text = stringResource(R.string.period_custom)) },
            modifier = Modifier.testTag("stats_period_custom_chip")
        )
    }
}

@Composable
internal fun CustomRangeDialog(
    initialStartUtcMillis: Long?,
    initialEndUtcMillis: Long?,
    onDismiss: () -> Unit,
    onConfirm: (startUtcMillis: Long, endUtcMillis: Long) -> Unit
) {
    val pickerState = rememberDateRangePickerState(
        initialSelectedStartDateMillis = initialStartUtcMillis,
        initialSelectedEndDateMillis = initialEndUtcMillis
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            val start = pickerState.selectedStartDateMillis
            val end = pickerState.selectedEndDateMillis
            TextButton(
                enabled = start != null && end != null,
                onClick = {
                    if (start != null && end != null) {
                        onConfirm(start, end)
                    }
                }
            ) {
                Text(text = stringResource(R.string.action_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(DesignR.string.action_cancel))
            }
        }
    ) {
        DateRangePicker(
            state = pickerState,
            headline = {
                CustomRangeHeadline(
                    startUtcMillis = pickerState.selectedStartDateMillis,
                    endUtcMillis = pickerState.selectedEndDateMillis,
                    modifier = Modifier.padding(start = 24.dp, end = 12.dp, bottom = 12.dp)
                )
            },
            modifier = Modifier.heightIn(max = 500.dp)
        )
    }
}

@Composable
private fun CustomRangeHeadline(
    startUtcMillis: Long?,
    endUtcMillis: Long?,
    modifier: Modifier = Modifier
) {
    val placeholder = stringResource(R.string.empty_value)
    val label = when {
        startUtcMillis != null && endUtcMillis != null -> {
            val start = minOf(startUtcMillis, endUtcMillis)
            val end = maxOf(startUtcMillis, endUtcMillis)
            customRangeLabel(StatsPeriod.Custom(start, end), ZoneOffset.UTC)
        }
        startUtcMillis != null -> {
            val startLabel = customRangeLabel(
                StatsPeriod.Custom(startUtcMillis, startUtcMillis),
                ZoneOffset.UTC
            )
            "$startLabel - $placeholder"
        }
        endUtcMillis != null -> {
            val endLabel = customRangeLabel(
                StatsPeriod.Custom(endUtcMillis, endUtcMillis),
                ZoneOffset.UTC
            )
            "$placeholder - $endLabel"
        }
        else -> stringResource(R.string.period_custom)
    }
    Text(
        text = label,
        style = MaterialTheme.typography.titleMedium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
    )
}

@Composable
internal fun EmptyStatsCard() {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                painter = painterResource(DesignR.drawable.ic_music_note),
                contentDescription = null,
                modifier = Modifier.size(40.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = stringResource(R.string.empty_stats_title),
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                text = stringResource(R.string.empty_stats_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
internal fun SummarySection(report: RecapReport) {
    val peakHour = if (report.peakHourRangeLabel.isBlank()) {
        stringResource(R.string.empty_value)
    } else {
        report.peakHourRangeLabel
    }
    Column(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MetricCard(
                title = stringResource(R.string.metric_total_listening),
                value = formatDurationMs(report.totalListenedMs),
                modifier = Modifier.weight(1f)
            )
            MetricCard(
                title = stringResource(R.string.metric_valid_plays),
                value = pluralStringResource(
                    R.plurals.plays_count,
                    report.totalValidPlays,
                    report.totalValidPlays
                ),
                modifier = Modifier.weight(1f)
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MetricCard(
                title = stringResource(R.string.metric_hires_ratio),
                value = formatHiResRatio(report.hiResPlayRatio),
                modifier = Modifier.weight(1f)
            )
            MetricCard(
                title = stringResource(R.string.metric_peak_hour),
                value = peakHour,
                modifier = Modifier.weight(1f)
            )
        }
        Text(
            text = pluralStringResource(
                R.plurals.summary_distinct_tracks,
                report.distinctTracksPlayed,
                report.distinctTracksPlayed
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun MetricCard(title: String, value: String, modifier: Modifier = Modifier) {
    Card(modifier = modifier) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

internal fun LazyListScope.topTracksItems(tracks: List<RankedTrackStat>) {
    item(key = "tracks_header", contentType = "section_header") {
        SectionHeader(
            title = stringResource(R.string.section_top_tracks),
            subtitle = stringResource(R.string.section_top_tracks_subtitle)
        )
    }
    if (tracks.isEmpty()) {
        item(key = "tracks_empty", contentType = "empty_card") {
            EmptySectionCard(text = stringResource(R.string.empty_top_tracks))
        }
    } else {
        val top = tracks.take(TOP_LIST_LIMIT)
        itemsIndexed(
            items = top,
            key = { index, stat ->
                "track_${stat.trackFingerprint}_${stat.semanticKey}_$index"
            },
            contentType = { _, _ -> "tracks_row" }
        ) { index, stat ->
            GroupedCardRow(index = index, totalCount = top.size) {
                TopTrackRow(rank = index + 1, stat = stat)
            }
        }
    }
}

@Composable
private fun TopTrackRow(rank: Int, stat: RankedTrackStat) {
    val resolved = stat.resolvedTrack
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (resolved == null) 0.55f else 1f)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = rank.toString(),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.widthIn(min = 24.dp)
        )
        CurettoArtwork(
            contentUri = resolved?.contentUri,
            albumKey = resolved?.albumKey.orEmpty(),
            contentDescription = null,
            modifier = Modifier.size(44.dp),
            shape = RoundedCornerShape(8.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = localizedTrackTitle(stat.title),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = localizedArtistName(stat.artistDisplay),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (resolved == null) {
                Text(
                    text = stringResource(R.string.track_file_missing),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = pluralStringResource(
                    R.plurals.plays_count,
                    stat.validPlayCount,
                    stat.validPlayCount
                ),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1
            )
            Text(
                text = formatDurationMs(stat.totalListenedMs),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

internal fun LazyListScope.topArtistsItems(artists: List<RankedArtistStat>) {
    item(key = "artists_header", contentType = "section_header") {
        SectionHeader(
            title = stringResource(R.string.section_top_artists),
            subtitle = stringResource(R.string.section_top_artists_subtitle)
        )
    }
    if (artists.isEmpty()) {
        item(key = "artists_empty", contentType = "empty_card") {
            EmptySectionCard(text = stringResource(R.string.empty_top_artists))
        }
    } else {
        val top = artists.take(TOP_LIST_LIMIT)
        itemsIndexed(
            items = top,
            key = { index, stat -> "artist_${stat.artistName}_$index" },
            contentType = { _, _ -> "artists_row" }
        ) { index, stat ->
            GroupedCardRow(index = index, totalCount = top.size) {
                TopArtistRow(rank = index + 1, stat = stat)
            }
        }
    }
}

@Composable
private fun TopArtistRow(rank: Int, stat: RankedArtistStat) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = rank.toString(),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.widthIn(min = 24.dp)
        )
        CurettoArtwork(
            contentUri = stat.artworkUri,
            albumKey = stat.artistName,
            contentDescription = null,
            modifier = Modifier.size(40.dp),
            shape = CircleShape
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = localizedArtistName(stat.artistName),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = pluralStringResource(
                    R.plurals.artist_plays_summary,
                    stat.validPlayCount,
                    stat.validPlayCount,
                    formatDurationMs(stat.totalListenedMs)
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

internal fun LazyListScope.topAlbumsItems(albums: List<RankedAlbumStat>) {
    item(key = "albums_header", contentType = "section_header") {
        SectionHeader(
            title = stringResource(R.string.section_top_albums),
            subtitle = stringResource(R.string.section_top_albums_subtitle)
        )
    }
    if (albums.isEmpty()) {
        item(key = "albums_empty", contentType = "empty_card") {
            EmptySectionCard(text = stringResource(R.string.empty_top_albums))
        }
    } else {
        val top = albums.take(TOP_LIST_LIMIT)
        itemsIndexed(
            items = top,
            key = { index, stat -> "album_${stat.albumKey}_$index" },
            contentType = { _, _ -> "albums_row" }
        ) { index, stat ->
            GroupedCardRow(index = index, totalCount = top.size) {
                TopAlbumRow(rank = index + 1, stat = stat)
            }
        }
    }
}

@Composable
private fun GroupedCardRow(index: Int, totalCount: Int, content: @Composable () -> Unit) {
    val colors = CardDefaults.cardColors()
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        shape = groupedCardItemShape(index, totalCount),
        color = colors.containerColor,
        contentColor = colors.contentColor
    ) {
        Column(
            modifier = Modifier.padding(
                top = if (index == 0) 6.dp else 0.dp,
                bottom = if (index == totalCount - 1) 6.dp else 0.dp
            )
        ) {
            if (index > 0) {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 12.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )
            }
            content()
        }
    }
}

@Composable
private fun groupedCardItemShape(index: Int, totalCount: Int): Shape {
    val base = CardDefaults.shape
    if (totalCount <= 1) return base
    val cornerShape = base as? CornerBasedShape ?: return RectangleShape
    val zero = CornerSize(0.dp)
    return when (index) {
        0 -> cornerShape.copy(bottomStart = zero, bottomEnd = zero)
        totalCount - 1 -> cornerShape.copy(topStart = zero, topEnd = zero)
        else -> RectangleShape
    }
}

@Composable
private fun TopAlbumRow(rank: Int, stat: RankedAlbumStat) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = rank.toString(),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.widthIn(min = 24.dp)
        )
        CurettoArtwork(
            contentUri = stat.artworkUri,
            albumKey = stat.albumKey,
            contentDescription = null,
            modifier = Modifier.size(48.dp),
            shape = RoundedCornerShape(8.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = localizedAlbumName(stat.albumName),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = localizedArtistName(stat.artistDisplay),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = stringResource(
                    R.string.album_summary,
                    stat.distinctTracksPlayed,
                    stat.validPlayCount
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = formatDurationMs(stat.totalListenedMs),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1
        )
    }
}

@Composable
private fun EmptySectionCard(text: String) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp)
        )
    }
}

@Composable
internal fun PosterEntryCard(onPreviewClick: () -> Unit, enabled: Boolean = true) {
    Column {
        SectionHeader(
            title = stringResource(R.string.section_poster_title)
        )
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        painter = painterResource(DesignR.drawable.ic_auto_awesome),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = stringResource(R.string.section_poster_subtitle),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                }
                Button(
                    onClick = onPreviewClick,
                    enabled = enabled,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("stats_poster_preview_button")
                ) {
                    Text(text = stringResource(R.string.poster_preview_button))
                }
            }
        }
    }
}

@Composable
internal fun PosterPreviewDialog(report: RecapReport, periodLabel: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val timeoutMessage = stringResource(R.string.poster_capture_timeout)
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val posterLayer = rememberGraphicsLayer()
    var pendingCapture by remember { mutableStateOf<CompletableDeferred<Unit>?>(null) }
    var exportInProgress by remember { mutableStateOf(false) }

    fun startPosterExport(share: Boolean) {
        if (exportInProgress) return
        exportInProgress = true
        val capture = CompletableDeferred<Unit>()
        pendingCapture = capture
        scope.launch {
            var bitmap: Bitmap? = null
            val message: UiText = try {
                val captured = withTimeoutOrNull(POSTER_CAPTURE_TIMEOUT_MS) {
                    capture.await()
                }
                checkNotNull(captured) { timeoutMessage }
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
                pendingCapture = null
                if (bitmap != null && !bitmap.isRecycled) {
                    bitmap.recycle()
                }
                exportInProgress = false
            }
            snackbarHostState.showSnackbar(message.resolve(context))
        }
    }

    Dialog(
        onDismissRequest = { if (!exportInProgress) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .padding(16.dp)
                .widthIn(max = 440.dp)
                .fillMaxWidth()
                .fillMaxHeight(0.9f),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp
        ) {
            Box(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.section_poster_title),
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = onDismiss,
                            enabled = !exportInProgress
                        ) {
                            Icon(
                                painter = painterResource(DesignR.drawable.ic_close),
                                contentDescription = stringResource(
                                    R.string.poster_preview_close_cd
                                )
                            )
                        }
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(modifier = Modifier.clip(RoundedCornerShape(24.dp))) {
                            RecapPoster(
                                report = report,
                                periodLabel = periodLabel,
                                periodDateRange = posterDateRangeLabel(
                                    report.period,
                                    report.generatedAtMs
                                ),
                                modifier = Modifier.drawWithContent {
                                    val activeCapture = pendingCapture
                                    if (activeCapture != null) {
                                        posterLayer.record { this@drawWithContent.drawContent() }
                                        drawLayer(posterLayer)
                                        if (!activeCapture.isCompleted) {
                                            activeCapture.complete(Unit)
                                        }
                                    } else {
                                        drawContent()
                                    }
                                }
                            )
                        }
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { startPosterExport(share = false) },
                                enabled = !exportInProgress,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("stats_poster_save_button")
                            ) {
                                Text(text = stringResource(R.string.poster_save_button))
                            }
                            OutlinedButton(
                                onClick = { startPosterExport(share = true) },
                                enabled = !exportInProgress,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("stats_poster_share_button")
                            ) {
                                Text(text = stringResource(R.string.poster_share_button))
                            }
                        }
                        if (exportInProgress) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.poster_generating),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
                CurettoSnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 72.dp)
                )
            }
        }
    }
}
