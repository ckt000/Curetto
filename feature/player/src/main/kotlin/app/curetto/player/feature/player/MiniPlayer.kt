package app.curetto.player.feature.player

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.curetto.player.core.designsystem.R as DesignR
import app.curetto.player.core.designsystem.component.MarqueeText
import app.curetto.player.core.designsystem.format.formatArtistsLocalized
import app.curetto.player.core.designsystem.image.CurettoArtwork
import app.curetto.player.core.model.PlaybackState
import app.curetto.player.core.model.PlayerGateway
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

@HiltViewModel
class MiniPlayerViewModel @Inject constructor(private val playerGateway: PlayerGateway) :
    ViewModel() {

    val playbackState: StateFlow<PlaybackState> = playerGateway.playbackState

    fun togglePlayPause() {
        viewModelScope.launch { playerGateway.togglePlayPause() }
    }

    fun skipNext() {
        viewModelScope.launch { playerGateway.skipNext() }
    }
}

/**
 * Floating pill mini player. Renders nothing while no track is loaded; tapping the pill calls
 * [onExpand] (the app opens the NowPlaying overlay). Covers, text and the progress bar stay inside
 * a single clickable Surface.
 */
@Composable
fun MiniPlayer(
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
    compactHeight: Boolean = false
) {
    val viewModel: MiniPlayerViewModel = hiltViewModel()
    val state by viewModel.playbackState.collectAsStateWithLifecycle()
    val track = state.currentTrack ?: return
    val durationMs = state.durationMs.takeIf { it > 0L } ?: track.durationMs
    val progress = if (durationMs > 0L) {
        (state.positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
    } else {
        0f
    }
    val cornerRadius = if (compactHeight) 22.dp else 28.dp
    val artworkSize = if (compactHeight) 36.dp else 44.dp
    val controlIconSize = if (compactHeight) 24.dp else 28.dp
    val progressHeight = if (compactHeight) 2.dp else 3.dp
    val bottomSpacer = if (compactHeight) 4.dp else 8.dp
    val surfaceWidthModifier = if (compactHeight) {
        Modifier.widthIn(max = 560.dp)
    } else {
        Modifier
    }

    Surface(
        onClick = onExpand,
        modifier = modifier
            .then(surfaceWidthModifier)
            .fillMaxWidth()
            .padding(
                horizontal = 16.dp,
                vertical = if (compactHeight) 6.dp else 8.dp
            ),
        shape = RoundedCornerShape(cornerRadius),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 3.dp,
        shadowElevation = 6.dp
    ) {
        Column {
            Row(
                modifier = Modifier.padding(
                    start = if (compactHeight) 8.dp else 10.dp,
                    end = if (compactHeight) 4.dp else 6.dp,
                    top = if (compactHeight) 4.dp else 8.dp,
                    bottom = if (compactHeight) 2.dp else 6.dp
                ),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CurettoArtwork(
                    contentUri = track.contentUri,
                    albumKey = track.albumKey,
                    contentDescription = track.title,
                    modifier = Modifier.size(artworkSize),
                    shape = RoundedCornerShape(artworkSize / 2)
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 10.dp)
                ) {
                    MarqueeText(
                        text = track.title,
                        style = MaterialTheme.typography.titleSmall
                    )
                    MarqueeText(
                        text = formatArtistsLocalized(track),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = { viewModel.togglePlayPause() }) {
                    Icon(
                        painter = painterResource(
                            if (state.isPlaying) {
                                DesignR.drawable.ic_pause
                            } else {
                                DesignR.drawable.ic_play_arrow
                            }
                        ),
                        contentDescription = if (state.isPlaying) {
                            stringResource(R.string.action_pause)
                        } else {
                            stringResource(R.string.action_play)
                        },
                        modifier = Modifier.size(controlIconSize)
                    )
                }
                IconButton(onClick = { viewModel.skipNext() }) {
                    Icon(
                        painter = painterResource(DesignR.drawable.ic_skip_next),
                        contentDescription = stringResource(R.string.action_next),
                        modifier = Modifier.size(controlIconSize)
                    )
                }
            }
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (compactHeight) 14.dp else 18.dp)
                    .height(progressHeight)
                    .clip(RoundedCornerShape(2.dp)),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )
            Spacer(modifier = Modifier.height(bottomSpacer))
        }
    }
}
