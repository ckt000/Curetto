package app.curetto.player.feature.stats

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.curetto.player.core.model.LibraryStorageReport
import app.curetto.player.core.model.PreferencesRepository
import app.curetto.player.core.model.RecapReport
import app.curetto.player.core.model.StatsPeriod
import app.curetto.player.core.model.StatsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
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

    /** Null only during initial load; period switches retain the previous report until ready. */
    val report: StateFlow<RecapReport?> = _selectedPeriod
        .flatMapLatest { period -> statsRepository.observeRecapReport(period) }
        .distinctUntilChanged { old, new -> old.hasSameDisplayContent(new) }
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

/**
 * Returns true when two [RecapReport] instances render identically. [RecapReport.generatedAtMs]
 * only affects the displayed calendar date range for rolling/current periods.
 */
internal fun RecapReport.hasSameDisplayContent(
    other: RecapReport,
    zoneId: ZoneId = ZoneId.systemDefault()
): Boolean {
    if (period != other.period ||
        totalListenedMs != other.totalListenedMs ||
        totalValidPlays != other.totalValidPlays ||
        distinctTracksPlayed != other.distinctTracksPlayed ||
        hiResPlayRatio != other.hiResPlayRatio ||
        peakHourRangeLabel != other.peakHourRangeLabel ||
        topTracks != other.topTracks ||
        topArtists != other.topArtists ||
        topAlbums != other.topAlbums
    ) {
        return false
    }
    val dateDependentPeriod = when (period) {
        StatsPeriod.Last7Days,
        StatsPeriod.ThisMonth,
        StatsPeriod.ThisYear -> true
        StatsPeriod.AllTime,
        is StatsPeriod.Custom -> false
    }
    if (!dateDependentPeriod) return true
    val thisDate = Instant.ofEpochMilli(generatedAtMs).atZone(zoneId).toLocalDate()
    val otherDate = Instant.ofEpochMilli(other.generatedAtMs).atZone(zoneId).toLocalDate()
    return thisDate == otherDate
}
