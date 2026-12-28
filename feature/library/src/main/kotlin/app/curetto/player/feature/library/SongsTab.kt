package app.curetto.player.feature.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.itemContentType
import androidx.paging.compose.itemKey
import app.curetto.player.core.designsystem.theme.LocalMiniPlayerPadding
import app.curetto.player.core.model.TrackSortField
import app.curetto.player.core.model.TrackSummary
import app.curetto.player.feature.library.components.DraggableFastIndexBar
import app.curetto.player.feature.library.components.TrackOverflowMenu
import app.curetto.player.feature.library.components.TrackRow
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach

// Right-hand slot reserved for the fast index touch target so it never overlaps row actions:
// 4.dp outer end margin + 48.dp rail touch width (FastIndexBar RAIL_TOUCH_WIDTH).
private val FAST_INDEX_TOUCH_GUTTER = 52.dp

@Composable
internal fun SongsTab(
    pagingItems: LazyPagingItems<SongListItem>,
    sectionStarts: Map<String, Int>,
    query: String,
    currentPlayingFileId: Long?,
    locateRequest: LocateTrackRequest?,
    onLocateConsumed: (Long) -> Unit,
    onPlay: (TrackSummary) -> Unit,
    sortField: TrackSortField,
    onEnqueueNext: (TrackSummary) -> Unit,
    onAddToPlaylist: (TrackSummary) -> Unit,
    onScrollableChange: (Boolean) -> Unit,
    isCompactHeight: Boolean = false
) {
    val listState = rememberLazyListState()
    val miniPlayerPadding = LocalMiniPlayerPadding.current
    val canScroll by remember(listState) {
        derivedStateOf { listState.canScrollForward || listState.canScrollBackward }
    }
    LaunchedEffect(canScroll) {
        onScrollableChange(canScroll)
    }

    if (pagingItems.itemCount == 0) {
        if (pagingItems.loadState.refresh is LoadState.Loading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else {
            EmptyTabMessage(
                if (query.isBlank()) {
                    stringResource(R.string.songs_empty)
                } else {
                    stringResource(R.string.songs_no_match)
                }
            )
        }
        return
    }
    val albumFallback = stringResource(R.string.unknown_album)
    var highlightedFileId by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(locateRequest, pagingItems.loadState.refresh, pagingItems.itemCount) {
        val request = locateRequest ?: return@LaunchedEffect
        if (pagingItems.loadState.refresh !is LoadState.NotLoading) return@LaunchedEffect
        val targetIndex = request.itemIndex
        if (targetIndex !in 0 until pagingItems.itemCount) return@LaunchedEffect

        suspend fun scrollToTarget() {
            if (abs(listState.firstVisibleItemIndex - targetIndex) > 30) {
                listState.scrollToItem(targetIndex, scrollOffset = -120)
            } else {
                listState.animateScrollToItem(targetIndex, scrollOffset = -120)
            }
        }

        snapshotFlow {
            if (targetIndex !in 0 until pagingItems.itemCount) {
                null
            } else {
                pagingItems.peek(targetIndex)
            }
        }
            .onEach { row ->
                when {
                    targetIndex !in 0 until pagingItems.itemCount -> Unit
                    row == null -> scrollToTarget()
                    row is SongListItem.Track && row.summary.fileId == request.fileId ->
                        scrollToTarget()
                }
            }
            .first { row ->
                row is SongListItem.Track && row.summary.fileId == request.fileId
            }

        highlightedFileId = request.fileId
        onLocateConsumed(request.token)
    }

    LaunchedEffect(highlightedFileId) {
        val highlighted = highlightedFileId ?: return@LaunchedEffect
        delay(1_800L)
        if (highlightedFileId == highlighted) {
            highlightedFileId = null
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        val showFastIndex = sortField == TrackSortField.TITLE ||
            sortField == TrackSortField.ARTIST
        val showFastIndexRail = showFastIndex && sectionStarts.isNotEmpty()
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            // End-only inset keeps the rail touch strip clear of rows and their trailing
            // overflow buttons without changing top/bottom spacing or item indices.
            contentPadding = if (showFastIndexRail) {
                PaddingValues(end = FAST_INDEX_TOUCH_GUTTER)
            } else {
                PaddingValues(end = 0.dp)
            }
        ) {
            items(
                count = pagingItems.itemCount,
                key = pagingItems.itemKey { item ->
                    when (item) {
                        is SongListItem.Header -> "header_${item.anchorFileId}"
                        is SongListItem.Track -> item.summary.fileId
                    }
                },
                contentType = pagingItems.itemContentType { item ->
                    when (item) {
                        is SongListItem.Header -> "header"
                        is SongListItem.Track -> "track"
                    }
                }
            ) { index ->
                when (val item = pagingItems[index]) {
                    null -> SongPlaceholderRow()
                    is SongListItem.Header -> SectionTitle(
                        text = item.sectionKey.ifBlank { albumFallback },
                        compactHeight = isCompactHeight
                    )
                    is SongListItem.Track -> {
                        val track = item.summary
                        SongTrackRow(
                            track = track,
                            onClick = { onPlay(track) },
                            isCurrentPlaying = track.fileId == currentPlayingFileId,
                            isHighlighted = track.fileId == highlightedFileId,
                            onEnqueueNext = { onEnqueueNext(track) },
                            onAddToPlaylist = { onAddToPlaylist(track) }
                        )
                    }
                }
            }
            item(key = "songs_end_spacer") {
                Spacer(modifier = Modifier.height(miniPlayerPadding + 16.dp))
            }
        }
        if (showFastIndexRail) {
            DraggableFastIndexBar(
                sections = sectionStarts.keys.toList(),
                sectionStarts = sectionStarts,
                listState = listState,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .padding(top = 8.dp, bottom = miniPlayerPadding + 12.dp, end = 4.dp)
            )
        }
    }
}

@Composable
private fun SectionTitle(text: String, compactHeight: Boolean = false) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = 16.dp,
                end = 16.dp,
                top = if (compactHeight) 6.dp else 12.dp,
                bottom = if (compactHeight) 2.dp else 4.dp
            )
    )
}

@Composable
private fun SongTrackRow(
    track: TrackSummary,
    onClick: () -> Unit,
    isCurrentPlaying: Boolean,
    isHighlighted: Boolean,
    onEnqueueNext: () -> Unit,
    onAddToPlaylist: () -> Unit
) {
    TrackRow(
        track = track,
        onClick = onClick,
        isCurrentPlaying = isCurrentPlaying,
        isHighlighted = isHighlighted,
        trailing = {
            TrackOverflowMenu(
                onEnqueueNext = onEnqueueNext,
                onAddToPlaylist = onAddToPlaylist
            )
        }
    )
}

/** Fixed-height stand-in for an unloaded paging row so scroll positions stay stable. */
@Composable
private fun SongPlaceholderRow() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
    )
}
