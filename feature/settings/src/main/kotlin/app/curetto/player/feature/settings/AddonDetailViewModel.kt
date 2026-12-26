package app.curetto.player.feature.settings

import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.curetto.addon.api.AddonEffect
import app.curetto.addon.api.AddonStatus
import app.curetto.addon.api.ShowMessage
import app.curetto.player.core.model.AddonGateway
import app.curetto.player.core.model.AddonStartFailureReason
import app.curetto.player.core.model.AddonStartResult
import app.curetto.player.core.model.InstalledAddon
import app.curetto.player.feature.settings.navigation.AddonDetailKey
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** One-shot UI events emitted by [AddonDetailViewModel]. */
sealed interface AddonDetailEvent {
    data class Effect(val effect: AddonEffect) : AddonDetailEvent

    data class Message(@StringRes val messageRes: Int, val detail: String? = null) :
        AddonDetailEvent
}

@HiltViewModel(assistedFactory = AddonDetailViewModel.Factory::class)
class AddonDetailViewModel @AssistedInject constructor(
    @Assisted val key: AddonDetailKey,
    private val addonGateway: AddonGateway
) : ViewModel() {

    private val _addon = MutableStateFlow<InstalledAddon?>(null)
    val addon: StateFlow<InstalledAddon?> = _addon.asStateFlow()

    private val _status = MutableStateFlow<AddonStatus?>(null)
    val status: StateFlow<AddonStatus?> = _status.asStateFlow()

    private val _remainingMs = MutableStateFlow<Long?>(null)
    val remainingMs: StateFlow<Long?> = _remainingMs.asStateFlow()

    private val _isActionInFlight = MutableStateFlow(false)
    val isActionInFlight: StateFlow<Boolean> = _isActionInFlight.asStateFlow()

    private val _events = Channel<AddonDetailEvent>(Channel.BUFFERED)
    val events: Flow<AddonDetailEvent> = _events.receiveAsFlow()

    private var refreshJob: Job? = null
    private var tickerJob: Job? = null
    private var startServiceJob: Job? = null
    private var resumed: Boolean = false

    init {
        viewModelScope.launch {
            addonGateway.addons.collect { addons ->
                val match = addons.firstOrNull { addon ->
                    addon.packageName == key.packageName && addon.addonId == key.addonId
                }
                _addon.value = match
                val addonStatus = match?.status
                if (_status.value == null && addonStatus != null) {
                    applyStatus(addonStatus)
                }
            }
        }
        refresh()
    }

    fun onResume() {
        resumed = true
        refresh()
        restartTickerIfNeeded()
    }

    fun onPause() {
        resumed = false
        tickerJob?.cancel()
        tickerJob = null
    }

    fun refresh() {
        if (refreshJob?.isActive == true) return
        refreshJob = viewModelScope.launch {
            try {
                addonGateway.refreshAddons()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // Ignore transient refresh failures; status polling still reports live state.
            }
            syncStatus()
        }
    }

    fun performAction(actionId: String, input: String? = null) {
        if (_isActionInFlight.value) return
        _isActionInFlight.value = true
        viewModelScope.launch {
            try {
                addonGateway.performAction(key.packageName, key.addonId, actionId, input)
                    .onSuccess { response ->
                        val message = response.message
                        if (message != null) {
                            _events.send(
                                AddonDetailEvent.Effect(
                                    ShowMessage(message = message, isError = !response.success)
                                )
                            )
                        } else if (!response.success && response.effects.isEmpty()) {
                            _events.send(
                                AddonDetailEvent.Message(
                                    messageRes = R.string.addon_action_failed,
                                    detail = null
                                )
                            )
                        }
                        response.effects.forEach { effect ->
                            _events.send(AddonDetailEvent.Effect(effect))
                        }
                        syncStatus()
                    }
                    .onFailure { error ->
                        _events.send(
                            AddonDetailEvent.Message(
                                messageRes = R.string.addon_action_failed,
                                detail = error.message ?: error.javaClass.simpleName
                            )
                        )
                    }
            } finally {
                _isActionInFlight.value = false
            }
        }
    }

    fun startService(serviceClassName: String) {
        if (startServiceJob?.isActive == true) return
        val expectedService = _addon.value?.descriptor?.serviceClassName?.takeIf { it.isNotBlank() }
        if (expectedService == null || expectedService != serviceClassName) {
            viewModelScope.launch {
                _events.send(
                    AddonDetailEvent.Message(
                        messageRes = R.string.addon_start_failed_invalid_state,
                        detail = serviceClassName
                    )
                )
            }
            return
        }
        startServiceJob = viewModelScope.launch {
            when (
                val result = addonGateway.startAddonService(
                    key.packageName,
                    serviceClassName,
                    null
                )
            ) {
                is AddonStartResult.Started -> awaitServiceRunning()
                is AddonStartResult.Failed -> {
                    _events.send(
                        AddonDetailEvent.Message(
                            messageRes = mapStartFailureRes(result.reason),
                            detail = result.detail
                        )
                    )
                }
            }
        }
    }

    private suspend fun awaitServiceRunning() {
        val maxAttempts = (SERVICE_START_TIMEOUT_MS / SERVICE_START_POLL_MS).toInt() + 1
        repeat(maxAttempts) { attempt ->
            syncStatus()
            if (_status.value?.isRunning == true) {
                restartTickerIfNeeded()
                return
            }
            if (attempt < maxAttempts - 1) {
                delay(SERVICE_START_POLL_MS)
            }
        }
    }

    private suspend fun syncStatus() {
        addonGateway.getStatus(key.packageName, key.addonId).onSuccess { status ->
            applyStatus(status)
        }
    }

    private fun applyStatus(status: AddonStatus) {
        _status.value = status
        _remainingMs.value = interpolatedRemainingMs(
            countdownRemainingMs = status.countdownRemainingMs,
            serverElapsedRealtimeMs = status.serverElapsedRealtimeMs,
            nowElapsedRealtimeMs = SystemClock.elapsedRealtime()
        )
        restartTickerIfNeeded()
    }

    private fun restartTickerIfNeeded() {
        if (!resumed || _status.value?.isRunning != true) {
            tickerJob?.cancel()
            tickerJob = null
            return
        }
        if (tickerJob?.isActive == true) return
        tickerJob = viewModelScope.launch {
            var lastSyncElapsedMs = SystemClock.elapsedRealtime()
            var zeroCountdownSynced = false
            while (isActive) {
                val current = _status.value ?: break
                val remainingMs = interpolatedRemainingMs(
                    countdownRemainingMs = current.countdownRemainingMs,
                    serverElapsedRealtimeMs = current.serverElapsedRealtimeMs,
                    nowElapsedRealtimeMs = SystemClock.elapsedRealtime()
                )
                _remainingMs.value = remainingMs
                delay(TICKER_INTERVAL_MS)
                if (!resumed) break
                val latest = _status.value ?: break
                if (!latest.isRunning) break
                val now = SystemClock.elapsedRealtime()
                val zeroReached = remainingMs == 0L && !zeroCountdownSynced
                val periodicSync = now - lastSyncElapsedMs >= STATUS_SYNC_INTERVAL_MS
                if (!zeroReached && !periodicSync) continue
                if (zeroReached) zeroCountdownSynced = true
                lastSyncElapsedMs = now
                val updated = addonGateway.getStatus(key.packageName, key.addonId)
                    .getOrNull() ?: continue
                _status.value = updated
                val updatedRemainingMs = interpolatedRemainingMs(
                    countdownRemainingMs = updated.countdownRemainingMs,
                    serverElapsedRealtimeMs = updated.serverElapsedRealtimeMs,
                    nowElapsedRealtimeMs = SystemClock.elapsedRealtime()
                )
                _remainingMs.value = updatedRemainingMs
                if (!updated.isRunning) break
                if (updatedRemainingMs != null && updatedRemainingMs > 0L) {
                    zeroCountdownSynced = false
                }
            }
        }
    }

    @StringRes
    private fun mapStartFailureRes(reason: AddonStartFailureReason): Int = when (reason) {
        AddonStartFailureReason.NOT_ALLOWED_IN_BACKGROUND ->
            R.string.addon_start_failed_not_allowed
        AddonStartFailureReason.PERMISSION_DENIED -> R.string.addon_start_failed_permission
        AddonStartFailureReason.INVALID_STATE -> R.string.addon_start_failed_invalid_state
        AddonStartFailureReason.UNKNOWN -> R.string.addon_start_failed_unknown
    }

    @AssistedFactory
    interface Factory {
        fun create(key: AddonDetailKey): AddonDetailViewModel
    }
}

private const val TICKER_INTERVAL_MS = 1_000L
private const val STATUS_SYNC_INTERVAL_MS = 10_000L
private const val SERVICE_START_POLL_MS = 500L
private const val SERVICE_START_TIMEOUT_MS = 5_000L
