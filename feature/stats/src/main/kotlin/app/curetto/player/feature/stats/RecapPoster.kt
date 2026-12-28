package app.curetto.player.feature.stats

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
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

private const val POSTER_ASPECT_RATIO = 9f / 21f
private val POSTER_CANONICAL_WIDTH = 300.dp
private const val POSTER_TOP_LIST_LIMIT = 10
private const val POSTER_ALBUM_COLUMNS = 5

private val POSTER_BASE_COLOR = Color(0xFF0A0612)

/**
 * Footer text alpha kept for the exported PNG so already shared posters stay pixel-identical.
 * On #0A0612 this is about 4.4:1, just under WCAG AA 4.5:1 for text this small.
 */
private const val POSTER_FOOTER_TEXT_ALPHA_EXPORTED = 0.45f

/**
 * Footer text alpha used while the poster is on screen: white at 0.62 over #0A0612 is about
 * 7.8:1, comfortably above WCAG AA 4.5:1 for the 8sp footer line.
 */
private const val POSTER_FOOTER_TEXT_ALPHA_ON_SCREEN = 0.62f

/**
 * 9:21 streaming-style listening recap poster. The gradient background is derived from the top
 * album/track cover through [rememberArtworkColorScheme]. Its fixed-height stack is a brand
 * header, the recap hero numbers, a 5 x 2 wall of the Top 10 albums and single-line Top 10
 * track and artist rankings, with Curetto branding pinned to the bottom edge.
 *
 * [accessibleFooterText] raises the footer line's contrast for the on-screen preview; the
 * exported PNG keeps the original alpha.
 */
@Composable
fun RecapPoster(
    report: RecapReport,
    periodLabel: String,
    modifier: Modifier = Modifier,
    accessibleFooterText: Boolean = false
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
    val background = remember(colorScheme.primary, colorScheme.tertiary) {
        Brush.verticalGradient(
            colors = listOf(
                lerp(POSTER_BASE_COLOR, colorScheme.primary, 0.62f),
                lerp(POSTER_BASE_COLOR, colorScheme.tertiary, 0.42f),
                POSTER_BASE_COLOR
            )
        )
    }
    val topGlow = remember(colorScheme.tertiary) {
        Brush.radialGradient(
            colors = listOf(colorScheme.tertiary.copy(alpha = 0.55f), Color.Transparent)
        )
    }
    val bottomGlow = remember(colorScheme.primary) {
        Brush.radialGradient(
            colors = listOf(colorScheme.primary.copy(alpha = 0.45f), Color.Transparent)
        )
    }
    val density = LocalDensity.current

    BoxWithConstraints(
        modifier = modifier
            .widthIn(max = POSTER_CANONICAL_WIDTH)
            .fillMaxWidth()
            .aspectRatio(POSTER_ASPECT_RATIO)
            .clip(RoundedCornerShape(24.dp))
            .background(background)
    ) {
        val scale = (maxWidth / POSTER_CANONICAL_WIDTH).coerceIn(0.1f, 1f)
        val scaledDensity = Density(density = density.density * scale, fontScale = 1f)
        CompositionLocalProvider(LocalDensity provides scaledDensity) {
            Box(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 56.dp, y = (-48).dp)
                        .size(200.dp)
                        .background(topGlow)
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .offset(x = (-56).dp, y = 48.dp)
                        .size(220.dp)
                        .background(bottomGlow)
                )
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 18.dp, vertical = 14.dp)
                ) {
                    PosterHeader(periodLabel = periodLabel)
                    Spacer(modifier = Modifier.height(11.dp))
                    PosterHero(report = report)
                    if (albums.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(11.dp))
                        PosterAlbumWall(albums = albums)
                    }
                    if (tracks.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(11.dp))
                        PosterTrackList(tracks = tracks)
                    }
                    if (artists.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(11.dp))
                        PosterArtistList(artists = artists)
                    }
                    if (albums.isEmpty() && tracks.isEmpty() && artists.isEmpty()) {
                        Spacer(modifier = Modifier.height(11.dp))
                        Text(
                            text = stringResource(R.string.poster_empty_rankings),
                            color = Color.White.copy(alpha = 0.62f),
                            fontSize = 10.sp,
                            lineHeight = 13.sp
                        )
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    PosterFooter(accessibleFooterText = accessibleFooterText)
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
private fun PosterHeader(periodLabel: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = stringResource(R.string.poster_brand),
            color = Color.White,
            fontSize = 18.sp,
            lineHeight = 22.sp,
            fontWeight = FontWeight.Black,
            letterSpacing = 0.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.weight(1f))
        Box(
            modifier = Modifier
                .widthIn(max = 170.dp)
                .clip(RoundedCornerShape(50))
                .background(Color.White.copy(alpha = 0.18f))
                .padding(horizontal = 8.dp, vertical = 3.dp)
        ) {
            Text(
                text = periodLabel,
                color = Color.White,
                fontSize = 8.5.sp,
                lineHeight = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun PosterHero(report: RecapReport) {
    val peakHour = if (report.peakHourRangeLabel.isBlank()) {
        stringResource(R.string.empty_value)
    } else {
        report.peakHourRangeLabel
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = stringResource(R.string.poster_recap_title),
            color = Color.White.copy(alpha = 0.72f),
            fontSize = 8.5.sp,
            lineHeight = 10.sp,
            letterSpacing = 1.4.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = formatDurationMs(report.totalListenedMs),
            color = Color.White,
            fontSize = 30.sp,
            lineHeight = 36.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = pluralStringResource(
                R.plurals.poster_valid_plays_hires,
                report.totalValidPlays,
                report.totalValidPlays,
                formatHiResRatio(report.hiResPlayRatio)
            ),
            color = Color.White.copy(alpha = 0.78f),
            fontSize = 9.5.sp,
            lineHeight = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = stringResource(R.string.poster_peak_hour, peakHour),
            color = Color.White.copy(alpha = 0.62f),
            fontSize = 8.5.sp,
            lineHeight = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun PosterAlbumWall(albums: List<RankedAlbumStat>) {
    Column {
        PosterSectionLabel(text = stringResource(R.string.poster_section_top_albums))
        Spacer(modifier = Modifier.height(6.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            albums.chunked(POSTER_ALBUM_COLUMNS).forEachIndexed { rowIndex, rowAlbums ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    rowAlbums.forEachIndexed { columnIndex, album ->
                        PosterAlbumTile(
                            rank = rowIndex * POSTER_ALBUM_COLUMNS + columnIndex + 1,
                            album = album,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    repeat(POSTER_ALBUM_COLUMNS - rowAlbums.size) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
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
                shape = RoundedCornerShape(8.dp)
            )
            PosterRankBadge(
                rank = rank,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(3.dp)
            )
        }
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = localizedAlbumName(album.albumName),
            color = Color.White.copy(alpha = 0.78f),
            fontSize = 7.5.sp,
            lineHeight = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun PosterRankBadge(rank: Int, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(14.dp)
            .background(Color.Black.copy(alpha = 0.58f), CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = rank.toString(),
            color = Color.White,
            fontSize = 7.5.sp,
            lineHeight = 9.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun PosterSectionLabel(text: String) {
    Text(
        text = text,
        color = Color.White.copy(alpha = 0.55f),
        fontSize = 8.sp,
        lineHeight = 10.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 1.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
private fun PosterTrackList(tracks: List<RankedTrackStat>) {
    Column {
        PosterSectionLabel(text = stringResource(R.string.poster_section_top_tracks))
        Spacer(modifier = Modifier.height(6.dp))
        tracks.forEachIndexed { index, stat ->
            PosterTrackRow(rank = index + 1, stat = stat)
        }
    }
}

@Composable
private fun PosterTrackRow(rank: Int, stat: RankedTrackStat) {
    val title = localizedTrackTitle(stat.title)
    val artist = localizedArtistName(stat.artistDisplay)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(17.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = rank.toString(),
            modifier = Modifier.width(16.dp),
            color = Color.White.copy(alpha = 0.7f),
            fontSize = 9.5.sp,
            lineHeight = 12.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = buildAnnotatedString {
                append(title)
                append(" · ")
                withStyle(
                    SpanStyle(
                        color = Color.White.copy(alpha = 0.62f),
                        fontSize = 8.sp
                    )
                ) {
                    append(artist)
                }
            },
            modifier = Modifier.weight(1f),
            color = Color.White,
            fontSize = 10.5.sp,
            lineHeight = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = pluralStringResource(
                R.plurals.plays_count,
                stat.validPlayCount,
                stat.validPlayCount
            ),
            color = Color.White.copy(alpha = 0.8f),
            fontSize = 8.5.sp,
            lineHeight = 11.sp,
            maxLines = 1
        )
    }
}

@Composable
private fun PosterArtistList(artists: List<RankedArtistStat>) {
    Column {
        PosterSectionLabel(text = stringResource(R.string.poster_section_top_artists))
        Spacer(modifier = Modifier.height(6.dp))
        artists.forEachIndexed { index, stat ->
            PosterArtistRow(rank = index + 1, stat = stat)
        }
    }
}

@Composable
private fun PosterArtistRow(rank: Int, stat: RankedArtistStat) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(15.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = rank.toString(),
            modifier = Modifier.width(16.dp),
            color = Color.White.copy(alpha = 0.7f),
            fontSize = 9.5.sp,
            lineHeight = 12.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = localizedArtistName(stat.artistName),
            modifier = Modifier.weight(1f),
            color = Color.White,
            fontSize = 9.5.sp,
            lineHeight = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = pluralStringResource(
                R.plurals.plays_count,
                stat.validPlayCount,
                stat.validPlayCount
            ),
            color = Color.White.copy(alpha = 0.8f),
            fontSize = 8.5.sp,
            lineHeight = 11.sp,
            maxLines = 1
        )
    }
}

@Composable
private fun PosterFooter(accessibleFooterText: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = stringResource(R.string.poster_brand),
            color = Color.White.copy(alpha = 0.55f),
            fontSize = 8.sp,
            lineHeight = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = stringResource(R.string.poster_footer),
            color = Color.White.copy(
                alpha = if (accessibleFooterText) {
                    POSTER_FOOTER_TEXT_ALPHA_ON_SCREEN
                } else {
                    POSTER_FOOTER_TEXT_ALPHA_EXPORTED
                }
            ),
            fontSize = 8.sp,
            lineHeight = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
    }
}
