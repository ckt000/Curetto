package app.curetto.player.feature.stats

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.curetto.player.core.designsystem.format.formatDurationMs
import app.curetto.player.core.designsystem.image.AudioArtwork
import app.curetto.player.core.designsystem.image.CurettoArtwork
import app.curetto.player.core.designsystem.theme.rememberArtworkColorScheme
import app.curetto.player.core.model.ArtworkColorMode
import app.curetto.player.core.model.RankedAlbumStat
import app.curetto.player.core.model.RankedArtistStat
import app.curetto.player.core.model.RankedTrackStat
import app.curetto.player.core.model.RecapReport

private val POSTER_CANONICAL_WIDTH = 360.dp
private const val POSTER_TOP_LIST_LIMIT = 10
private const val POSTER_FEATURED_ALBUMS = 2
private const val POSTER_ALBUM_GRID_COLUMNS = 4
private val POSTER_BASE_COLOR = Color(0xFF09080E)
private val POSTER_TABULAR_NUMS_STYLE = TextStyle(fontFeatureSettings = "tnum")
private val POSTER_CARD_SHAPE = RoundedCornerShape(16.dp)
private val POSTER_PILL_SHAPE = RoundedCornerShape(50)
private val POSTER_ART_SHAPE_12 = RoundedCornerShape(12.dp)
private val POSTER_ART_SHAPE_8 = RoundedCornerShape(8.dp)
private val POSTER_ART_SHAPE_6 = RoundedCornerShape(6.dp)
private val POSTER_FEATURED_ROW_SHAPE = RoundedCornerShape(12.dp)
private val POSTER_BAR_SHAPE = RoundedCornerShape(50)

/** Proportion bar width in `[0, 1]` for an artist row relative to the top artist. */
internal fun posterArtistBarFraction(playCount: Int, maxPlayCount: Int): Float {
    if (playCount <= 0 || maxPlayCount <= 0) return 0f
    return (playCount.toFloat() / maxPlayCount.toFloat()).coerceIn(0.08f, 1f)
}

/**
 * Editorial Hi-Fi listening recap share poster rendered on a full-bleed rectangular canvas.
 * Its backdrop gradient and ambient glows are derived from the top album or track cover via
 * [rememberArtworkColorScheme], and its height wraps content naturally with no clipping.
 */
@Composable
fun RecapPoster(
    report: RecapReport,
    periodLabel: String,
    modifier: Modifier = Modifier,
    periodDateRange: String? = null
) {
    val albums = remember(report) { report.topAlbums.take(POSTER_TOP_LIST_LIMIT) }
    val tracks = remember(report) { report.topTracks.take(POSTER_TOP_LIST_LIMIT) }
    val artists = remember(report) { report.topArtists.take(POSTER_TOP_LIST_LIMIT) }
    val seedArtwork = remember(albums, tracks) { posterSeedArtwork(albums, tracks) }
    val colorScheme = rememberArtworkColorScheme(
        artwork = seedArtwork,
        colorMode = ArtworkColorMode.VIBRANT_FIRST,
        animate = false
    )
    val accent = remember(colorScheme.primary) { lerp(colorScheme.primary, Color.White, 0.36f) }
    val backdropStops = remember(
        colorScheme.primary,
        colorScheme.secondary,
        colorScheme.tertiary
    ) {
        listOf(
            lerp(POSTER_BASE_COLOR, colorScheme.primary, 0.56f),
            lerp(POSTER_BASE_COLOR, colorScheme.tertiary, 0.34f),
            lerp(POSTER_BASE_COLOR, colorScheme.secondary, 0.16f),
            POSTER_BASE_COLOR
        )
    }
    val density = LocalDensity.current

    BoxWithConstraints(
        modifier = modifier
            .widthIn(max = POSTER_CANONICAL_WIDTH)
            .fillMaxWidth()
    ) {
        val scale = (maxWidth / POSTER_CANONICAL_WIDTH).coerceIn(0.1f, 1f)
        val scaledDensity = Density(density = density.density * scale, fontScale = 1f)
        CompositionLocalProvider(LocalDensity provides scaledDensity) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .drawWithCache {
                        val verticalBrush = Brush.verticalGradient(colors = backdropStops)
                        val hasBounds = size.width > 0f && size.height > 0f
                        val orbRadius = size.width * 0.85f
                        val topOrbBrush = if (hasBounds) {
                            Brush.radialGradient(
                                colors = listOf(
                                    colorScheme.tertiary.copy(alpha = 0.42f),
                                    Color.Transparent
                                ),
                                center = Offset(size.width * 0.88f, size.height * 0.04f),
                                radius = orbRadius
                            )
                        } else {
                            null
                        }
                        val bottomOrbBrush = if (hasBounds) {
                            Brush.radialGradient(
                                colors = listOf(
                                    colorScheme.primary.copy(alpha = 0.32f),
                                    Color.Transparent
                                ),
                                center = Offset(size.width * 0.10f, size.height * 0.94f),
                                radius = orbRadius
                            )
                        } else {
                            null
                        }
                        onDrawBehind {
                            drawRect(brush = verticalBrush)
                            if (topOrbBrush != null) drawRect(brush = topOrbBrush)
                            if (bottomOrbBrush != null) drawRect(brush = bottomOrbBrush)
                        }
                    }
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    PosterHeader(
                        periodLabel = periodLabel,
                        periodDateRange = periodDateRange,
                        accent = accent
                    )
                    PosterHeroCard(
                        report = report,
                        seedArtwork = seedArtwork,
                        accent = accent
                    )
                    if (albums.isNotEmpty()) {
                        PosterAlbumCard(albums = albums, accent = accent)
                    }
                    if (tracks.isNotEmpty()) {
                        PosterTrackCard(tracks = tracks, accent = accent)
                    }
                    if (artists.isNotEmpty()) {
                        PosterArtistCard(artists = artists, accent = accent)
                    }
                    if (albums.isEmpty() && tracks.isEmpty() && artists.isEmpty()) {
                        PosterGlassCard {
                            Text(
                                text = stringResource(R.string.poster_empty_rankings),
                                color = Color.White.copy(alpha = 0.62f),
                                fontSize = 10.sp,
                                lineHeight = 13.sp
                            )
                        }
                    }
                    PosterFooter()
                }
            }
        }
    }
}

/** Seeds the poster gradient from the first Top 10 album cover, then the Top 10 track covers. */
private fun posterSeedArtwork(
    albums: List<RankedAlbumStat>,
    tracks: List<RankedTrackStat>
): AudioArtwork? {
    val albumArtwork = albums.firstNotNullOfOrNull { album ->
        val uri = album.artworkUri?.takeIf { it.isNotBlank() } ?: return@firstNotNullOfOrNull null
        AudioArtwork(contentUri = uri, albumKey = album.albumKey)
    }
    if (albumArtwork != null) return albumArtwork
    return tracks.firstNotNullOfOrNull { stat ->
        val track = stat.resolvedTrack ?: return@firstNotNullOfOrNull null
        val uri = track.contentUri.takeIf { it.isNotBlank() } ?: return@firstNotNullOfOrNull null
        AudioArtwork(contentUri = uri, albumKey = track.albumKey)
    }
}

@Composable
private fun PosterGlassCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(POSTER_CARD_SHAPE)
            .background(Color.White.copy(alpha = 0.065f))
            .border(0.75.dp, Color.White.copy(alpha = 0.13f), POSTER_CARD_SHAPE)
            .padding(12.dp),
        content = content
    )
}

@Composable
private fun PosterHeader(periodLabel: String, periodDateRange: String?, accent: Color) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.poster_brand),
                color = Color.White,
                fontSize = 20.sp,
                lineHeight = 24.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 0.4.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = stringResource(R.string.poster_recap_title),
                color = accent,
                fontSize = 8.5.sp,
                lineHeight = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.4.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            Box(
                modifier = Modifier
                    .widthIn(max = 170.dp)
                    .clip(POSTER_PILL_SHAPE)
                    .background(Color.White.copy(alpha = 0.14f))
                    .border(0.75.dp, Color.White.copy(alpha = 0.22f), POSTER_PILL_SHAPE)
                    .padding(horizontal = 10.dp, vertical = 3.dp)
            ) {
                Text(
                    text = periodLabel,
                    color = Color.White,
                    fontSize = 9.sp,
                    lineHeight = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!periodDateRange.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = periodDateRange,
                    color = Color.White.copy(alpha = 0.62f),
                    fontSize = 7.5.sp,
                    lineHeight = 10.sp,
                    style = POSTER_TABULAR_NUMS_STYLE,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun PosterHeroCard(report: RecapReport, seedArtwork: AudioArtwork?, accent: Color) {
    val peakHour = report.peakHourRangeLabel.ifBlank { stringResource(R.string.empty_value) }
    PosterGlassCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.metric_total_listening),
                    color = Color.White.copy(alpha = 0.62f),
                    fontSize = 8.5.sp,
                    lineHeight = 11.sp,
                    letterSpacing = 0.8.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = formatDurationMs(report.totalListenedMs),
                    color = Color.White,
                    fontSize = 36.sp,
                    lineHeight = 40.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = (-0.8).sp,
                    style = POSTER_TABULAR_NUMS_STYLE,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (seedArtwork != null) {
                Spacer(modifier = Modifier.width(12.dp))
                CurettoArtwork(
                    model = seedArtwork,
                    contentDescription = null,
                    modifier = Modifier
                        .size(58.dp)
                        .border(1.dp, Color.White.copy(alpha = 0.22f), POSTER_ART_SHAPE_12),
                    shape = POSTER_ART_SHAPE_12
                )
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(0.75.dp)
                .background(Color.White.copy(alpha = 0.10f))
        )
        Spacer(modifier = Modifier.height(10.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PosterKpiCell(
                    label = stringResource(R.string.metric_valid_plays),
                    value = report.totalValidPlays.toString(),
                    modifier = Modifier.weight(1f)
                )
                PosterKpiCell(
                    label = stringResource(R.string.poster_metric_unique_tracks),
                    value = report.distinctTracksPlayed.toString(),
                    modifier = Modifier.weight(1f)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PosterKpiCell(
                    label = stringResource(R.string.metric_hires_ratio),
                    value = formatHiResRatio(report.hiResPlayRatio),
                    valueColor = accent,
                    modifier = Modifier.weight(1f)
                )
                PosterKpiCell(
                    label = stringResource(R.string.metric_peak_hour),
                    value = peakHour,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun PosterKpiCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = Color.White
) {
    Column(modifier = modifier) {
        Text(
            text = label,
            color = Color.White.copy(alpha = 0.58f),
            fontSize = 7.5.sp,
            lineHeight = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = value,
            color = valueColor,
            fontSize = 13.5.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.Bold,
            style = POSTER_TABULAR_NUMS_STYLE,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun PosterSectionHeader(title: String, hint: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = title,
            color = Color.White.copy(alpha = 0.68f),
            fontSize = 8.5.sp,
            lineHeight = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.2.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = hint,
            color = Color.White.copy(alpha = 0.46f),
            fontSize = 7.5.sp,
            lineHeight = 10.sp,
            maxLines = 1
        )
    }
}

@Composable
private fun PosterAlbumCard(albums: List<RankedAlbumStat>, accent: Color) {
    val featuredAlbums = albums.take(POSTER_FEATURED_ALBUMS)
    val restAlbums = albums.drop(POSTER_FEATURED_ALBUMS)
    PosterGlassCard {
        PosterSectionHeader(
            title = stringResource(R.string.poster_section_top_albums),
            hint = stringResource(R.string.poster_albums_sort_hint)
        )
        Spacer(modifier = Modifier.height(8.dp))
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            featuredAlbums.forEachIndexed { index, album ->
                PosterFeaturedAlbumRow(rank = index + 1, album = album, accent = accent)
            }
        }
        if (restAlbums.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                restAlbums.chunked(POSTER_ALBUM_GRID_COLUMNS).forEachIndexed { rowIdx, rowAlbums ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        rowAlbums.forEachIndexed { colIdx, album ->
                            val rank = POSTER_FEATURED_ALBUMS +
                                rowIdx * POSTER_ALBUM_GRID_COLUMNS + colIdx + 1
                            PosterAlbumTile(
                                rank = rank,
                                album = album,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        repeat(POSTER_ALBUM_GRID_COLUMNS - rowAlbums.size) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PosterFeaturedAlbumRow(rank: Int, album: RankedAlbumStat, accent: Color) {
    val isTop = rank == 1
    val fillColor = if (isTop) accent.copy(alpha = 0.11f) else Color.White.copy(alpha = 0.045f)
    val borderColor = if (isTop) accent.copy(alpha = 0.28f) else Color.White.copy(alpha = 0.08f)
    val durationColor = if (isTop) accent else Color.White.copy(alpha = 0.82f)
    val playsText = pluralStringResource(
        R.plurals.plays_count,
        album.validPlayCount,
        album.validPlayCount
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(POSTER_FEATURED_ROW_SHAPE)
            .background(fillColor)
            .border(0.75.dp, borderColor, POSTER_FEATURED_ROW_SHAPE)
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(modifier = Modifier.size(52.dp)) {
            CurettoArtwork(
                contentUri = album.artworkUri?.takeIf { it.isNotBlank() },
                albumKey = album.albumKey,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                shape = POSTER_ART_SHAPE_8
            )
            PosterRankBadge(
                rank = rank,
                badgeSize = 15.dp,
                containerColor = if (isTop) accent else Color.Black.copy(alpha = 0.68f),
                contentColor = if (isTop) POSTER_BASE_COLOR else Color.White,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(3.dp)
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = localizedAlbumName(album.albumName),
                color = Color.White,
                fontSize = 10.5.sp,
                lineHeight = 13.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = localizedArtistName(album.artistDisplay),
                color = Color.White.copy(alpha = 0.62f),
                fontSize = 8.sp,
                lineHeight = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = buildAnnotatedString {
                    withStyle(SpanStyle(color = durationColor)) {
                        append(formatDurationMs(album.totalListenedMs))
                    }
                    withStyle(SpanStyle(color = Color.White.copy(alpha = 0.62f))) {
                        append(" · ")
                        append(playsText)
                    }
                },
                fontSize = 8.sp,
                lineHeight = 10.sp,
                style = POSTER_TABULAR_NUMS_STYLE,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun PosterAlbumTile(rank: Int, album: RankedAlbumStat, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
        ) {
            CurettoArtwork(
                contentUri = album.artworkUri?.takeIf { it.isNotBlank() },
                albumKey = album.albumKey,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                shape = POSTER_ART_SHAPE_8
            )
            PosterRankBadge(
                rank = rank,
                badgeSize = 14.dp,
                containerColor = Color.Black.copy(alpha = 0.62f),
                contentColor = Color.White,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(3.dp)
            )
        }
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = localizedAlbumName(album.albumName),
            color = Color.White.copy(alpha = 0.84f),
            fontSize = 8.sp,
            lineHeight = 10.5.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = formatDurationMs(album.totalListenedMs),
            color = Color.White.copy(alpha = 0.50f),
            fontSize = 7.5.sp,
            lineHeight = 10.sp,
            style = POSTER_TABULAR_NUMS_STYLE,
            maxLines = 1
        )
    }
}

@Composable
private fun PosterRankBadge(
    rank: Int,
    badgeSize: Dp,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(badgeSize)
            .background(containerColor, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = rank.toString(),
            color = contentColor,
            fontSize = 7.5.sp,
            lineHeight = 9.sp,
            fontWeight = FontWeight.Bold,
            style = POSTER_TABULAR_NUMS_STYLE
        )
    }
}

@Composable
private fun PosterTrackCard(tracks: List<RankedTrackStat>, accent: Color) {
    PosterGlassCard {
        PosterSectionHeader(
            title = stringResource(R.string.poster_section_top_tracks),
            hint = stringResource(R.string.poster_plays_sort_hint)
        )
        Spacer(modifier = Modifier.height(6.dp))
        tracks.forEachIndexed { index, stat ->
            if (index > 0) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(0.5.dp)
                        .background(Color.White.copy(alpha = 0.08f))
                )
            }
            PosterTrackRow(rank = index + 1, stat = stat, accent = accent)
        }
    }
}

@Composable
private fun PosterTrackRow(rank: Int, stat: RankedTrackStat, accent: Color) {
    val isTopThree = rank <= 3
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = rank.toString(),
            modifier = Modifier.width(18.dp),
            color = if (isTopThree) accent else Color.White.copy(alpha = 0.54f),
            fontSize = 9.5.sp,
            lineHeight = 12.sp,
            fontWeight = FontWeight.Bold,
            style = POSTER_TABULAR_NUMS_STYLE
        )
        Spacer(modifier = Modifier.width(4.dp))
        CurettoArtwork(
            contentUri = stat.resolvedTrack?.contentUri,
            albumKey = stat.resolvedTrack?.albumKey.orEmpty(),
            contentDescription = null,
            modifier = Modifier.size(26.dp),
            shape = POSTER_ART_SHAPE_6
        )
        Spacer(modifier = Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = localizedTrackTitle(stat.title),
                color = Color.White,
                fontSize = 10.sp,
                lineHeight = 13.sp,
                fontWeight = if (isTopThree) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = localizedArtistName(stat.artistDisplay),
                color = Color.White.copy(alpha = 0.60f),
                fontSize = 8.sp,
                lineHeight = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = pluralStringResource(
                    R.plurals.plays_count,
                    stat.validPlayCount,
                    stat.validPlayCount
                ),
                color = if (isTopThree) accent else Color.White.copy(alpha = 0.85f),
                fontSize = 9.sp,
                lineHeight = 11.sp,
                fontWeight = FontWeight.SemiBold,
                style = POSTER_TABULAR_NUMS_STYLE,
                maxLines = 1
            )
            Text(
                text = formatDurationMs(stat.totalListenedMs),
                color = Color.White.copy(alpha = 0.50f),
                fontSize = 7.5.sp,
                lineHeight = 10.sp,
                style = POSTER_TABULAR_NUMS_STYLE,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun PosterArtistCard(artists: List<RankedArtistStat>, accent: Color) {
    val maxPlayCount = remember(artists) { artists.maxOfOrNull { it.validPlayCount } ?: 0 }
    PosterGlassCard {
        PosterSectionHeader(
            title = stringResource(R.string.poster_section_top_artists),
            hint = stringResource(R.string.poster_plays_sort_hint)
        )
        Spacer(modifier = Modifier.height(6.dp))
        artists.forEachIndexed { index, stat ->
            if (index > 0) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(0.5.dp)
                        .background(Color.White.copy(alpha = 0.08f))
                )
            }
            PosterArtistRow(
                rank = index + 1,
                stat = stat,
                maxPlayCount = maxPlayCount,
                accent = accent
            )
        }
    }
}

@Composable
private fun PosterArtistRow(rank: Int, stat: RankedArtistStat, maxPlayCount: Int, accent: Color) {
    val isTopThree = rank <= 3
    val fraction = posterArtistBarFraction(stat.validPlayCount, maxPlayCount)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = rank.toString(),
            modifier = Modifier.width(18.dp),
            color = if (isTopThree) accent else Color.White.copy(alpha = 0.54f),
            fontSize = 9.5.sp,
            lineHeight = 12.sp,
            fontWeight = FontWeight.Bold,
            style = POSTER_TABULAR_NUMS_STYLE
        )
        Spacer(modifier = Modifier.width(4.dp))
        CurettoArtwork(
            contentUri = stat.artworkUri,
            albumKey = stat.artistName,
            contentDescription = null,
            modifier = Modifier.size(24.dp),
            shape = CircleShape
        )
        Spacer(modifier = Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = localizedArtistName(stat.artistName),
                color = Color.White,
                fontSize = 9.5.sp,
                lineHeight = 12.sp,
                fontWeight = if (isTopThree) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(3.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(POSTER_BAR_SHAPE)
                    .background(Color.White.copy(alpha = 0.08f))
            ) {
                if (fraction > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(fraction)
                            .height(3.dp)
                            .clip(POSTER_BAR_SHAPE)
                            .background(if (isTopThree) accent else Color.White.copy(alpha = 0.42f))
                    )
                }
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
                color = if (isTopThree) accent else Color.White.copy(alpha = 0.85f),
                fontSize = 9.sp,
                lineHeight = 11.sp,
                fontWeight = FontWeight.SemiBold,
                style = POSTER_TABULAR_NUMS_STYLE,
                maxLines = 1
            )
            Text(
                text = formatDurationMs(stat.totalListenedMs),
                color = Color.White.copy(alpha = 0.50f),
                fontSize = 7.5.sp,
                lineHeight = 10.sp,
                style = POSTER_TABULAR_NUMS_STYLE,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun PosterFooter() {
    Column(modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(0.75.dp)
                .background(Color.White.copy(alpha = 0.10f))
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = stringResource(R.string.poster_brand),
                color = Color.White.copy(alpha = 0.68f),
                fontSize = 8.5.sp,
                lineHeight = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.2.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.poster_footer),
                color = Color.White.copy(alpha = 0.65f),
                fontSize = 8.sp,
                lineHeight = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
        }
    }
}
