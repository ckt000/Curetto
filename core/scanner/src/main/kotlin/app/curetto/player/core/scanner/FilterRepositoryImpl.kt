package app.curetto.player.core.scanner

import app.curetto.player.core.database.dao.FilterRuleDao
import app.curetto.player.core.database.dao.TrackDao
import app.curetto.player.core.database.toDomain
import app.curetto.player.core.database.toEntity
import app.curetto.player.core.database.toSummary
import app.curetto.player.core.model.ExclusionAuditItem
import app.curetto.player.core.model.FilterPatternPolicy
import app.curetto.player.core.model.FilterRepository
import app.curetto.player.core.model.FilterRule
import app.curetto.player.core.model.RuleMatchType
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/**
 * Filter rules and the exclusion audit list. Rule mutations immediately re-evaluate every stored
 * track (via [LibraryScanner.mutateRulesAndReapplyFilters]), and force-include changes are written
 * to both `track_overrides` and `tracks.isForceIncluded` under [LibraryScanner]'s scan mutex and
 * write transaction. Exempted tracks are removed from [observeExcludedTracks].
 */
@Singleton
class FilterRepositoryImpl @Inject constructor(
    private val filterRuleDao: FilterRuleDao,
    private val trackDao: TrackDao,
    private val scanner: LibraryScanner
) : FilterRepository {
    override fun observeRules(): Flow<List<FilterRule>> =
        filterRuleDao.observeRules().map { entities -> entities.map { it.toDomain() } }

    override fun observeExcludedTracks(): Flow<List<ExclusionAuditItem>> = combine(
        trackDao.observeExcludedTrackProjections(),
        filterRuleDao.observeRules()
    ) { projections, ruleEntities ->
        val compiled = FilterEngine.compile(ruleEntities.map { it.toDomain() })
        projections.map { projection ->
            val track = projection.toSummary()
            val matched = compiled.firstMatch(FilterTrack.from(track))
            ExclusionAuditItem(track = track, matchedRuleName = matched?.name)
        }.sortedWith { left, right ->
            SortKeyGenerator.compareTracks(left.track, right.track)
        }
    }.flowOn(Dispatchers.Default)

    override suspend fun upsertRule(rule: FilterRule) {
        val maxDurationSec = rule.maxDurationSec
        require(maxDurationSec == null || maxDurationSec > 0) {
            "maxDurationSec must be positive"
        }
        require(rule.pattern.isNotBlank() || maxDurationSec != null) {
            "Filter rule requires a pattern or a positive maxDurationSec"
        }
        if (rule.matchType == RuleMatchType.REGEX && rule.pattern.isNotBlank()) {
            require(FilterPatternPolicy.compileRegex(rule.pattern) != null) {
                "Invalid regular expression pattern"
            }
        }
        scanner.mutateRulesAndReapplyFilters { filterRuleDao.upsert(rule.toEntity()) }
    }

    override suspend fun toggleRule(ruleId: Long, enabled: Boolean) {
        scanner.mutateRulesAndReapplyFilters { filterRuleDao.setEnabled(ruleId, enabled) }
    }

    override suspend fun deleteRule(ruleId: Long) {
        scanner.mutateRulesAndReapplyFilters {
            val existing = filterRuleDao.getRule(ruleId) ?: return@mutateRulesAndReapplyFilters
            check(!existing.isPreset) { "Preset filter rules cannot be deleted" }
            filterRuleDao.deleteRule(ruleId)
        }
    }

    override suspend fun setForceIncluded(trackFingerprint: String, forceInclude: Boolean) {
        scanner.setForceIncluded(trackFingerprint, forceInclude)
    }
}
