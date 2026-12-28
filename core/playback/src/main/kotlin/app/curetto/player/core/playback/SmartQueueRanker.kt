package app.curetto.player.core.playback

import app.curetto.player.core.database.dao.PlaySignalProjection
import app.curetto.player.core.model.PlayEndReason
import app.curetto.player.core.model.TrackSummary
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.random.Random

/**
 * Builds a weighted random queue for Smart Pick.
 *
 * Positive history decays exponentially and is compressed sublinearly (plus a soft pre-cooldown
 * cap) so heavily replayed tracks do not dominate after cooldowns. Manual selections skipped before
 * becoming valid plays are treated as skip penalties instead of rewards, and valid manual plays do
 * not double-stack passive and manual bonuses. Ordering uses an Efraimidis-Spirakis weighted random
 * permutation without replacement followed by light artist/album spacing.
 */
class SmartQueueRanker(
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val random: Random = Random.Default
) {
    fun rank(
        tracks: List<TrackSummary>,
        signals: List<PlaySignalProjection>,
        anchorTracks: List<TrackSummary> = emptyList()
    ): List<TrackSummary> {
        if (tracks.size <= 1) return tracks
        val now = nowMs()
        val signalIndex = indexSignals(signals, libraryFingerprints(tracks + anchorTracks))
        val weighted = tracks
            .map { track ->
                val weight = computeWeight(signalIndex.signalsFor(track), now)
                track to weightedKey(weight)
            }
            .sortedByDescending { it.second }
            .map { it.first }
        return QueueSpacer.space(weighted, anchorTracks = anchorTracks)
    }

    internal fun weightFor(
        track: TrackSummary,
        signals: List<PlaySignalProjection>,
        now: Long = nowMs()
    ): Double {
        val signalIndex = indexSignals(signals, libraryFingerprints(listOf(track)))
        return computeWeight(signalIndex.signalsFor(track), now)
    }

    private fun libraryFingerprints(tracks: List<TrackSummary>): Set<String> =
        tracks.mapNotNullTo(HashSet()) { track ->
            track.trackFingerprint.takeIf { fingerprint -> fingerprint.isNotBlank() }
        }

    private fun indexSignals(
        signals: List<PlaySignalProjection>,
        libraryFingerprints: Set<String>
    ): SignalIndex {
        val signalsByFingerprint = mutableMapOf<String, MutableList<PlaySignalProjection>>()
        val orphanSignalsBySemanticKey =
            mutableMapOf<String, MutableList<PlaySignalProjection>>()
        for (signal in signals) {
            val fingerprint = signal.trackFingerprint
            if (fingerprint.isNotBlank()) {
                val bucket = signalsByFingerprint.getOrPut(fingerprint) { mutableListOf() }
                bucket += signal
            }
            val isOrphan = fingerprint.isBlank() || fingerprint !in libraryFingerprints
            if (isOrphan && signal.semanticKey.isNotBlank()) {
                val bucket = orphanSignalsBySemanticKey
                    .getOrPut(signal.semanticKey) { mutableListOf() }
                bucket += signal
            }
        }
        return SignalIndex(signalsByFingerprint, orphanSignalsBySemanticKey)
    }

    private fun weightedKey(weight: Double): Double =
        random.nextDouble().coerceAtLeast(MIN_RANDOM).pow(1.0 / weight)

    private fun computeWeight(signals: List<PlaySignalProjection>, now: Long): Double {
        var positiveScore = 0.0
        var negativeScore = 0.0
        var lastPlayedMs: Long? = null
        for (signal in signals) {
            val ageDays = (now - signal.startedAtMs).coerceAtLeast(0L) / MILLIS_PER_DAY
            val endReason = parseEndReason(signal.endReason)
            val isInvalidSkip = !signal.isValidPlay &&
                (endReason == PlayEndReason.SKIPPED || endReason == PlayEndReason.REPLACED)
            val qualifiesManualBonus = signal.isManualSelection &&
                (signal.isValidPlay || signal.listenedMs >= MIN_MANUAL_LISTENED_MS)

            when {
                isInvalidSkip -> {
                    negativeScore += INVALID_SKIP_PENALTY * exp(-ageDays / INVALID_SKIP_DECAY_DAYS)
                }
                signal.isValidPlay && signal.isManualSelection -> {
                    positiveScore +=
                        VALID_MANUAL_WEIGHT * exp(-ageDays / MANUAL_SELECTION_DECAY_DAYS)
                }
                qualifiesManualBonus -> {
                    positiveScore += MANUAL_SELECTION_WEIGHT *
                        exp(-ageDays / MANUAL_SELECTION_DECAY_DAYS)
                }
                signal.isValidPlay -> {
                    positiveScore += VALID_PLAY_WEIGHT * exp(-ageDays / VALID_PLAY_DECAY_DAYS)
                }
            }

            val countsForCooldown = signal.isValidPlay ||
                qualifiesManualBonus ||
                isInvalidSkip
            if (countsForCooldown && (lastPlayedMs == null || signal.startedAtMs > lastPlayedMs)) {
                lastPlayedMs = signal.startedAtMs
            }
        }
        val saturatedPositive = POSITIVE_SCALE * ln(1.0 + positiveScore / POSITIVE_SCALE)
        val rawWeight = (BASE_WEIGHT + saturatedPositive - negativeScore)
            .coerceIn(MIN_WEIGHT_FLOOR, MAX_PRE_COOLDOWN_WEIGHT)
        val cooledWeight = rawWeight * cooldownMultiplier(lastPlayedMs, now)
        return cooledWeight.coerceAtLeast(MIN_WEIGHT_FLOOR)
    }

    private fun parseEndReason(value: String): PlayEndReason =
        PlayEndReason.entries.firstOrNull { it.name == value } ?: PlayEndReason.UNKNOWN

    private fun cooldownMultiplier(lastPlayedMs: Long?, now: Long): Double {
        if (lastPlayedMs == null) return 1.0
        val elapsedMs = (now - lastPlayedMs).coerceAtLeast(0L)
        return when {
            elapsedMs < RECENT_COOLDOWN_WINDOW_MS -> RECENT_COOLDOWN_MULTIPLIER
            elapsedMs < SHORT_COOLDOWN_WINDOW_MS -> SHORT_COOLDOWN_MULTIPLIER
            else -> 1.0
        }
    }

    private class SignalIndex(
        private val signalsByFingerprint: Map<String, List<PlaySignalProjection>>,
        private val orphanSignalsBySemanticKey: Map<String, List<PlaySignalProjection>>
    ) {
        fun signalsFor(track: TrackSummary): List<PlaySignalProjection> {
            val fingerprintMatches = signalsByFingerprint[track.trackFingerprint].orEmpty()
            val orphanMatches = if (track.semanticKey.isBlank()) {
                emptyList()
            } else {
                orphanSignalsBySemanticKey[track.semanticKey].orEmpty()
            }
            if (orphanMatches.isEmpty()) return fingerprintMatches
            return fingerprintMatches + orphanMatches
        }
    }

    companion object {
        /**
         * Queries older than 180 days contribute < 0.3% after decay and are skipped at DB level.
         */
        const val SIGNAL_WINDOW_MS = 180L * 24L * 60L * 60L * 1_000L
        const val RECENT_COOLDOWN_WINDOW_MS = 2L * 60L * 60L * 1_000L

        private const val BASE_WEIGHT = 0.35
        private const val VALID_PLAY_WEIGHT = 1.0
        private const val MANUAL_SELECTION_WEIGHT = 1.2
        private const val VALID_MANUAL_WEIGHT = 1.8
        private const val VALID_PLAY_DECAY_DAYS = 30.0
        private const val MANUAL_SELECTION_DECAY_DAYS = 21.0
        private const val POSITIVE_SCALE = 3.0
        private const val MAX_PRE_COOLDOWN_WEIGHT = 6.0
        private const val MIN_RANDOM = 1e-12
        private const val MILLIS_PER_DAY = 86_400_000.0
        private const val SHORT_COOLDOWN_WINDOW_MS = 12L * 60L * 60L * 1_000L
        private const val RECENT_COOLDOWN_MULTIPLIER = 0.10
        private const val SHORT_COOLDOWN_MULTIPLIER = 0.45
        private const val INVALID_SKIP_PENALTY = 0.25
        private const val INVALID_SKIP_DECAY_DAYS = 14.0
        private const val MIN_MANUAL_LISTENED_MS = 5_000L
        private const val MIN_WEIGHT_FLOOR = 0.05
    }
}
