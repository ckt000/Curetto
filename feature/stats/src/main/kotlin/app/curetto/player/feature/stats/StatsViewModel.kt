package app.curetto.player.feature.stats

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.curetto.player.core.model.LibraryStorageReport
import app.curetto.player.core.model.PreferencesRepository
import app.curetto.player.core.model.RecapReport
import app.curetto.player.core.model.StatsPeriod
import app.curetto.player.core.model.StatsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class StatsViewModel @Inject constructor(
    statsRepository: StatsRepository,
    preferencesRepository: PreferencesRepository
) : ViewModel() {

    private val _selectedPeriod = MutableStateFlow<StatsPeriod>(StatsPeriod.Last7Days)
    val selectedPeriod: StateFlow<StatsPeriod> = _selectedPeriod.asStateFlow()

    /** Null while the report for the newly selected period is loading. */
    val report: StateFlow<RecapReport?> = _selectedPeriod
        .flatMapLatest { period ->
            flow<RecapReport?> {
                emit(null)
                emitAll(statsRepository.observeRecapReport(period))
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val storageReport: StateFlow<LibraryStorageReport?> = statsRepository
        .observeLibraryStorageReport()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val whitelistPaths: StateFlow<List<String>> = preferencesRepository
        .observePreferences()
        .map { it.whitelistPaths }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun selectPeriod(period: StatsPeriod) {
        _selectedPeriod.value = period
    }
}
