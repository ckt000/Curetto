package app.curetto.player.feature.stats

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.curetto.player.core.designsystem.R as DesignR
import app.curetto.player.core.designsystem.format.formatDurationMs
import app.curetto.player.core.designsystem.format.formatFileSize
import app.curetto.player.core.designsystem.format.formatSharePercent
import app.curetto.player.core.designsystem.theme.chartSliceColors
import app.curetto.player.core.model.AudioQualityTier
import app.curetto.player.core.model.FormatStatBucket
import app.curetto.player.core.model.LibraryStorageReport

internal enum class StorageChartMetric {
    COUNT,
    SIZE
}

private data class BreakdownRow(
    val key: String,
    val label: String,
    val trackCount: Int,
    val totalSizeBytes: Long,
    val countShare: Float,
    val sizeShare: Float
)

@Composable
internal fun LibraryStorageOverviewCard(
    whitelistPaths: List<String>,
    report: LibraryStorageReport,
    onOpenSettings: () -> Unit
) {
    val cleanPaths = remember(whitelistPaths) {
        whitelistPaths.map(String::trim).filter(String::isNotEmpty)
    }
    val pathsText = if (cleanPaths.isEmpty()) {
        stringResource(R.string.empty_value)
    } else {
        cleanPaths.joinToString(separator = "\n")
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    painter = painterResource(DesignR.drawable.ic_folder),
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = pathsText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.storage_include_subfolders),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onOpenSettings) {
                    Icon(
                        painter = painterResource(DesignR.drawable.ic_settings_rounded),
                        contentDescription = stringResource(R.string.storage_manage_folders_cd)
                    )
                }
            }

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 12.dp),
                color = MaterialTheme.colorScheme.outlineVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OverviewMetricColumn(
                    label = stringResource(R.string.stats_library_tracks_label),
                    value = report.totalTrackCount.toString(),
                    caption = if (report.excludedTrackCount > 0) {
                        pluralStringResource(
                            R.plurals.storage_excluded_tracks_count,
                            report.excludedTrackCount,
                            report.excludedTrackCount
                        )
                    } else {
                        null
                    },
                    modifier = Modifier.weight(1f)
                )
                OverviewMetricColumn(
                    label = stringResource(R.string.stats_library_size_label),
                    value = formatFileSize(report.totalSizeBytes),
                    caption = null,
                    modifier = Modifier.weight(1f)
                )
                OverviewMetricColumn(
                    label = stringResource(R.string.stats_library_duration_label),
                    value = formatDurationMs(report.totalDurationMs),
                    caption = null,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun OverviewMetricColumn(
    label: String,
    value: String,
    caption: String?,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.Start
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (caption != null) {
            Text(
                text = caption,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
internal fun EmptyLibraryStorageCard(onOpenSettings: () -> Unit) {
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
                painter = painterResource(DesignR.drawable.ic_folder),
                contentDescription = null,
                modifier = Modifier.size(40.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = stringResource(R.string.stats_library_empty_title),
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                text = stringResource(R.string.stats_library_empty_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(4.dp))
            Button(onClick = onOpenSettings) {
                Text(text = stringResource(R.string.stats_library_open_settings))
            }
        }
    }
}

@Composable
internal fun AudioFormatStatisticsCard(report: LibraryStorageReport) {
    var metric by rememberSaveable { mutableStateOf(StorageChartMetric.COUNT) }
    var selectedKey by rememberSaveable { mutableStateOf<String?>(null) }

    val rows = remember(report.formatBuckets, metric) {
        val sorted = when (metric) {
            StorageChartMetric.COUNT -> report.formatBuckets.sortedWith(
                compareByDescending<FormatStatBucket> { it.trackCount }
                    .thenByDescending { it.totalSizeBytes }
                    .thenBy { it.format }
            )
            StorageChartMetric.SIZE -> report.formatBuckets.sortedWith(
                compareByDescending<FormatStatBucket> { it.totalSizeBytes }
                    .thenByDescending { it.trackCount }
                    .thenBy { it.format }
            )
        }
        sorted.map { bucket ->
            BreakdownRow(
                key = bucket.format,
                label = bucket.format,
                trackCount = bucket.trackCount,
                totalSizeBytes = bucket.totalSizeBytes,
                countShare = bucket.countShare,
                sizeShare = bucket.sizeShare
            )
        }
    }

    LibraryBreakdownCard(
        title = stringResource(R.string.storage_format_stats_title),
        chartDescription = stringResource(R.string.storage_format_chart_cd),
        rows = rows,
        totalTrackCount = report.totalTrackCount,
        totalSizeBytes = report.totalSizeBytes,
        metric = metric,
        onMetricChange = { metric = it },
        selectedKey = selectedKey,
        onSelectedKeyChange = { selectedKey = it }
    )
}

@Composable
internal fun AudioQualityStatisticsCard(report: LibraryStorageReport) {
    var metric by rememberSaveable { mutableStateOf(StorageChartMetric.COUNT) }
    var selectedTierName by rememberSaveable { mutableStateOf<String?>(null) }

    val hiResLabel = stringResource(R.string.quality_tier_hi_res)
    val losslessLabel = stringResource(R.string.quality_tier_lossless)
    val hqLabel = stringResource(R.string.quality_tier_hq)
    val standardLabel = stringResource(R.string.quality_tier_standard)
    val unknownLabel = stringResource(R.string.quality_tier_unknown)
    val rows = remember(
        report.qualityBuckets,
        hiResLabel,
        losslessLabel,
        hqLabel,
        standardLabel,
        unknownLabel
    ) {
        report.qualityBuckets.map { bucket ->
            val label = when (bucket.tier) {
                AudioQualityTier.HI_RES -> hiResLabel
                AudioQualityTier.LOSSLESS -> losslessLabel
                AudioQualityTier.HIGH_QUALITY -> hqLabel
                AudioQualityTier.STANDARD -> standardLabel
                AudioQualityTier.UNKNOWN -> unknownLabel
            }
            BreakdownRow(
                key = bucket.tier.name,
                label = label,
                trackCount = bucket.trackCount,
                totalSizeBytes = bucket.totalSizeBytes,
                countShare = bucket.countShare,
                sizeShare = bucket.sizeShare
            )
        }
    }

    LibraryBreakdownCard(
        title = stringResource(R.string.storage_quality_stats_title),
        chartDescription = stringResource(R.string.storage_quality_chart_cd),
        rows = rows,
        totalTrackCount = report.totalTrackCount,
        totalSizeBytes = report.totalSizeBytes,
        metric = metric,
        onMetricChange = { metric = it },
        selectedKey = selectedTierName,
        onSelectedKeyChange = { selectedTierName = it }
    )
}

@Composable
private fun LibraryBreakdownCard(
    title: String,
    chartDescription: String,
    rows: List<BreakdownRow>,
    totalTrackCount: Int,
    totalSizeBytes: Long,
    metric: StorageChartMetric,
    onMetricChange: (StorageChartMetric) -> Unit,
    selectedKey: String?,
    onSelectedKeyChange: (String?) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val resources = LocalResources.current
    val configuration = LocalConfiguration.current
    val colors = remember(colorScheme, rows.size) {
        chartSliceColors(colorScheme, rows.size)
    }
    val effectiveSelectedIndex = remember(rows, selectedKey) {
        selectedKey?.let { key -> rows.indexOfFirst { it.key == key }.takeIf { it >= 0 } }
    }

    val slices = remember(rows, metric, colors, colorScheme, resources, configuration) {
        rows.mapIndexed { index, row ->
            val share = if (metric == StorageChartMetric.COUNT) row.countShare else row.sizeShare
            val value = if (metric == StorageChartMetric.COUNT) {
                row.trackCount.toFloat()
            } else {
                row.totalSizeBytes.toFloat()
            }
            val primary = if (metric == StorageChartMetric.COUNT) {
                row.trackCount.toString()
            } else {
                formatFileSize(row.totalSizeBytes)
            }
            val secondary = if (metric == StorageChartMetric.COUNT) {
                formatFileSize(row.totalSizeBytes)
            } else {
                resources.getQuantityString(
                    R.plurals.storage_tracks_short,
                    row.trackCount,
                    row.trackCount
                )
            }
            DonutSlice(
                key = row.key,
                label = row.label,
                value = value,
                shareText = formatSharePercent(share),
                centerPrimary = primary,
                centerSecondary = secondary,
                color = colors.getOrElse(index) { colorScheme.primary }
            )
        }
    }

    val centerDefaultPrimary = if (metric == StorageChartMetric.COUNT) {
        totalTrackCount.toString()
    } else {
        formatFileSize(totalSizeBytes)
    }
    val centerDefaultSecondary = if (metric == StorageChartMetric.COUNT) {
        formatFileSize(totalSizeBytes)
    } else {
        pluralStringResource(R.plurals.storage_tracks_short, totalTrackCount, totalTrackCount)
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                FilterChip(
                    selected = metric == StorageChartMetric.COUNT,
                    onClick = { onMetricChange(StorageChartMetric.COUNT) },
                    label = { Text(text = stringResource(R.string.storage_metric_count)) }
                )
                FilterChip(
                    selected = metric == StorageChartMetric.SIZE,
                    onClick = { onMetricChange(StorageChartMetric.SIZE) },
                    label = { Text(text = stringResource(R.string.storage_metric_size)) }
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            InteractiveDonutChart(
                slices = slices,
                selectedIndex = effectiveSelectedIndex,
                onSelectIndex = { index ->
                    onSelectedKeyChange(index?.let { rows.getOrNull(it)?.key })
                },
                centerDefaultPrimary = centerDefaultPrimary,
                centerDefaultSecondary = centerDefaultSecondary,
                contentDescription = chartDescription
            )

            Spacer(modifier = Modifier.height(8.dp))

            rows.forEachIndexed { index, row ->
                val isSelected = effectiveSelectedIndex == index
                val activeShare = if (metric == StorageChartMetric.COUNT) {
                    row.countShare
                } else {
                    row.sizeShare
                }
                BreakdownTableRow(
                    dotColor = colors.getOrElse(index) { colorScheme.primary },
                    label = row.label,
                    countText = row.trackCount.toString(),
                    shareText = formatSharePercent(activeShare),
                    sizeText = formatFileSize(row.totalSizeBytes),
                    selected = isSelected,
                    onClick = {
                        onSelectedKeyChange(if (isSelected) null else row.key)
                    }
                )
            }

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 6.dp),
                color = MaterialTheme.colorScheme.outlineVariant
            )

            BreakdownTableRow(
                dotColor = null,
                label = stringResource(R.string.storage_table_all),
                countText = totalTrackCount.toString(),
                shareText = "100%",
                sizeText = formatFileSize(totalSizeBytes),
                selected = false,
                bold = true,
                onClick = { onSelectedKeyChange(null) }
            )
        }
    }
}

@Composable
private fun BreakdownTableRow(
    dotColor: Color?,
    label: String,
    countText: String,
    shareText: String,
    sizeText: String,
    selected: Boolean,
    onClick: () -> Unit,
    bold: Boolean = false
) {
    val bgColor = if (selected) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
    } else {
        Color.Transparent
    }
    val fontWeight = if (bold || selected) FontWeight.SemiBold else FontWeight.Normal
    val textColor = if (bold || selected) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(bgColor)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (dotColor != null) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Spacer(modifier = Modifier.width(8.dp))
        } else {
            Spacer(modifier = Modifier.width(18.dp))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            fontWeight = fontWeight,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = countText,
            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
            color = textColor,
            fontWeight = fontWeight,
            textAlign = TextAlign.End,
            maxLines = 1,
            modifier = Modifier.widthIn(min = 40.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = shareText,
            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
            color = textColor,
            fontWeight = fontWeight,
            textAlign = TextAlign.End,
            maxLines = 1,
            modifier = Modifier.widthIn(min = 40.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = sizeText,
            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
            color = textColor,
            fontWeight = fontWeight,
            textAlign = TextAlign.End,
            maxLines = 1,
            modifier = Modifier.widthIn(min = 72.dp)
        )
    }
}
