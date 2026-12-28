package app.curetto.player.navigation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.curetto.player.core.model.PlaybackState
import app.curetto.player.core.model.PlayerGateway
import app.curetto.player.core.model.PreferencesRepository
import app.curetto.player.core.model.UserPreferences
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class RootViewModel @Inject constructor(
    private val playerGateway: PlayerGateway,
    preferencesRepository: PreferencesRepository
) : ViewModel() {

    /**
     * The single playback observation for the app shell. The mini player renders from this instead
     * of collecting the gateway flow through a second view model.
     */
    val playbackState: StateFlow<PlaybackState> = playerGateway.playbackState

    val currentTrack = playerGateway.playbackState
        .map { state -> state.currentTrack }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = playerGateway.playbackState.value.currentTrack
        )

    val isPlaying = playerGateway.playbackState
        .map { state -> state.isPlaying }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = playerGateway.playbackState.value.isPlaying
        )

    val preferences = preferencesRepository.observePreferences().stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = UserPreferences()
    )

    fun togglePlayPause() {
        viewModelScope.launch { playerGateway.togglePlayPause() }
    }

    fun skipNext() {
        viewModelScope.launch { playerGateway.skipNext() }
    }
}
