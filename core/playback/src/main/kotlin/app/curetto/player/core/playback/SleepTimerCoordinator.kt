package app.curetto.player.core.playback

import android.os.SystemClock
import app.curetto.player.core.model.SleepTimerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Process-wide sleep timer shared by the playback service and [PlayerGatewayImpl].
 *
 * The countdown uses [SystemClock.elapsedRealtime], so it is unaffected by wall-clock changes.
 * Remaining time is recomputed from the monotonic deadline on every tick; if the process is
 * suspended (e.g., during audio offload or Doze), the service can pair [countdownDeadlineElapsedMs]
 * with AlarmManager and call [onAlarmWakeup]. All state transitions happen on the main thread.
 */
class SleepTimerCoordinator(
    private val elapsedRealtimeMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
) {
    private val _state = MutableStateFlow(SleepTimerState())
    private val _stopAfterCurrentTrack = MutableStateFlow(false)
    private val _countdownDeadlineElapsedMs = MutableStateFlow<Long?>(null)
    private val _expiryEvents = MutableSharedFlow<Unit>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    private var timerJob: Job? = null

    val state: StateFlow<SleepTimerState> = _state.asStateFlow()

    /** Whether playback should pause after the current track finishes. */
    val stopAfterCurrentTrack: StateFlow<Boolean> = _stopAfterCurrentTrack.asStateFlow()

    /** Active countdown deadline in `elapsedRealtime` milliseconds, or `null` when none runs. */
    val countdownDeadlineElapsedMs: StateFlow<Long?> = _countdownDeadlineElapsedMs.asStateFlow()

    /**
     * Emits when a countdown reaches zero. A stop-after-current-track request is consumed by the
     * playback service through [consumeStopAfterCurrentTrack] and does not emit here.
     */
    val expiryEvents: SharedFlow<Unit> = _expiryEvents.asSharedFlow()

    /** Starts (or replaces) a countdown. Non-positive values cancel the sleep timer. */
    fun setTimerMinutes(minutes: Int) {
        cancelTimerJob()
        _stopAfterCurrentTrack.value = false
        if (minutes <= 0) {
            _countdownDeadlineElapsedMs.value = null
            _state.value = SleepTimerState()
            return
        }
        val durationMs = minutes.toLong() * MILLIS_PER_MINUTE
        val deadlineMs = elapsedRealtimeMs() + durationMs
        _countdownDeadlineElapsedMs.value = deadlineMs
        _state.value = SleepTimerState(isActive = true, remainingMs = durationMs)
        timerJob = scope.launch {
            runCountdown(deadlineMs)
        }
    }

    /** Replaces any countdown with "pause after the current track finishes". */
    fun setStopAfterCurrentTrack() {
        cancelTimerJob()
        _countdownDeadlineElapsedMs.value = null
        _stopAfterCurrentTrack.value = true
        _state.value = SleepTimerState(
            isActive = true,
            remainingMs = 0L,
            stopAfterCurrentTrack = true
        )
    }

    /** Cancels whichever timer mode is active. */
    fun cancel() {
        cancelTimerJob()
        _countdownDeadlineElapsedMs.value = null
        _stopAfterCurrentTrack.value = false
        _state.value = SleepTimerState()
    }

    /**
     * Handles an AlarmManager wakeup for an active countdown. Returns `true` when the deadline has
     * elapsed and the countdown was consumed (emitting on [expiryEvents]).
     */
    fun onAlarmWakeup(): Boolean {
        val deadlineMs = _countdownDeadlineElapsedMs.value ?: return false
        if (elapsedRealtimeMs() < deadlineMs) return false
        cancelTimerJob()
        _countdownDeadlineElapsedMs.value = null
        _stopAfterCurrentTrack.value = false
        _state.value = SleepTimerState()
        _expiryEvents.tryEmit(Unit)
        return true
    }

    /**
     * Consumes an armed stop-after-current-track request. Returns `true` exactly once, when the
     * service has observed a natural track transition (or playback end) that should pause the
     * player.
     */
    fun consumeStopAfterCurrentTrack(): Boolean {
        val current = _state.value
        if (!current.isActive || !current.stopAfterCurrentTrack) return false
        _stopAfterCurrentTrack.value = false
        _state.value = SleepTimerState()
        return true
    }

    private suspend fun runCountdown(deadlineMs: Long) {
        while (true) {
            val remainingMs = (deadlineMs - elapsedRealtimeMs()).coerceAtLeast(0L)
            if (remainingMs == 0L) {
                _countdownDeadlineElapsedMs.value = null
                _stopAfterCurrentTrack.value = false
                _state.value = SleepTimerState()
                _expiryEvents.tryEmit(Unit)
                return
            }
            _state.value = SleepTimerState(isActive = true, remainingMs = remainingMs)
            if (_state.subscriptionCount.value > 0) {
                delay(minOf(remainingMs, TICK_INTERVAL_MS))
            } else {
                withTimeoutOrNull(remainingMs) {
                    _state.subscriptionCount.first { count -> count > 0 }
                }
            }
        }
    }

    private fun cancelTimerJob() {
        timerJob?.cancel()
        timerJob = null
    }

    private companion object {
        const val MILLIS_PER_MINUTE = 60_000L
        const val TICK_INTERVAL_MS = 1_000L
    }
}
