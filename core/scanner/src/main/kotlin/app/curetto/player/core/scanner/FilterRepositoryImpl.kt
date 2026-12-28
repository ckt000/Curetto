package app.curetto.player.core.scanner

import androidx.room3.withWriteTransaction
import app.curetto.player.core.database.CurettoDatabase
import app.curetto.player.core.database.dao.FilterRuleDao
import app.curetto.player.core.database.dao.TrackDao
import app.curetto.player.core.database.dao.TrackOverrideDao
import app.curetto.player.core.database.entity.TrackOverrideEntity
import app.curetto.player.core.database.toDomain
import app.curetto.player.core.database.toEntity
import app.curetto.player.core.database.toSummary
import app.curetto.player.core.model.ExclusionAuditItem
import app.curetto.player.core.model.FilterRepository
import app.curetto.player.core.model.FilterRule
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map

/**
 * Filter rules and the exclusion audit list. Rule mutations immediately re-evaluate every stored
 * track (via [LibraryScanner.mutateRulesAndReapplyFilters]), and force-include changes are written
 * to both `track_overrides` and `tracks.isForceIncluded`. Exempted tracks are removed from
 * [observeExcludedTracks].
 *
 * The mutations below only call Room suspend DAO functions, which dispatch themselves, so no
 * dispatcher switch is applied here.
 */
@Singleton
class FilterRepositoryImpl @Inject constructor(
    private val database: CurettoDatabase,
    private val filterRuleDao: FilterRuleDao,
    private val trackDao: TrackDao,
    private val trackOverrideDao: TrackOverrideDao,
    private val scanner: LibraryScanner
) : FilterRepository {
    override fun observeRules(): Flow<List<FilterRule>> =
        filterRuleDao.observeRules().map { entities -> entities.map { it.toDomain() } }

    override fun observeExcludedTracks(): Flow<List<ExclusionAuditItem>> = combine(
        trackDao.observeAllTrackProjections(),
        filterRuleDao.observeRules()
    ) { projections, ruleEntities ->
        val compiled = FilterEngine.compile(ruleEntities.map { it.toDomain() })
        projections.asSequence()
            .filter { it.isExcluded && !it.isForceIncluded }
            .map { projection ->
                val track = projection.toSummary()
                val matched = compiled.firstMatch(FilterTrack.from(track))
                ExclusionAuditItem(track = track, matchedRuleName = matched?.name)
            }
            .toList()
            .sortedWith { left, right ->
                SortKeyGenerator.compareTracks(left.track, right.track)
            }
    }

    override suspend fun upsertRule(rule: FilterRule) {
        requireFiltersReapplied { filterRuleDao.upsert(rule.toEntity()) }
    }

    override suspend fun toggleRule(ruleId: Long, enabled: Boolean) {
        requireFiltersReapplied { filterRuleDao.setEnabled(ruleId, enabled) }
    }

    override suspend fun deleteRule(ruleId: Long) {
        requireFiltersReapplied { filterRuleDao.deleteRule(ruleId) }
    }

    /**
     * A rule change is only reported as applied once the stored exclusion state has been rewritten
     * in the same transaction that carries the rule change.
     * [LibraryScanner.mutateRulesAndReapplyFilters] rolls the rule row back together with the
     * exclusions and returns false when it could not, so the caller must not see a success with a
     * committed rule and stale exclusions.
     */
    private suspend fun requireFiltersReapplied(mutation: suspend () -> Unit) {
        if (!scanner.mutateRulesAndReapplyFilters(mutation)) {
            throw IOException("Failed to re-apply filter rules after the rule change")
        }
    }

    override suspend fun setForceIncluded(trackFingerprint: String, forceInclude: Boolean) {
        // The override row is what the next scan reads, while tracks.isForceIncluded is what the
        // library queries filter on, so the two tables must move in one transaction: two
        // autocommit statements would leave them inconsistent if the process died in between.
        database.withWriteTransaction {
            trackOverrideDao.upsert(
                TrackOverrideEntity(
                    trackFingerprint = trackFingerprint,
                    isForceIncluded = forceInclude
                )
            )
            trackDao.setForceIncludedByFingerprint(trackFingerprint, forceInclude)
        }
    }
}
