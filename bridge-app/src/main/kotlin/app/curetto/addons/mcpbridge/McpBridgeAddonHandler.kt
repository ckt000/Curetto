package app.curetto.addons.mcpbridge

import android.content.Context
import android.os.SystemClock
import app.curetto.addon.api.AddonActionResponse
import app.curetto.addon.api.AddonCodec
import app.curetto.addon.api.AddonContract
import app.curetto.addon.api.AddonDescriptor
import app.curetto.addon.api.AddonStatus
import app.curetto.addon.api.LaunchAddonPermissionActivity
import app.curetto.addon.api.ShowMessage
import app.curetto.addon.api.StartAddonForegroundService
import app.curetto.addons.BuildConfig
import app.curetto.addons.R
import app.curetto.addons.mcpbridge.data.BridgePreferences
import app.curetto.addons.mcpbridge.data.McpLogBus
import app.curetto.addons.mcpbridge.service.BridgeMcpService
import app.curetto.addons.mcpbridge.service.BridgeRuntime
import app.curetto.addons.runtime.AddonHandler
import app.curetto.addons.runtime.AddonLocaleHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Headless add-on handler for the local MCP bridge. */
class McpBridgeAddonHandler : AddonHandler {
    override val addonId: String = ADDON_ID
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val healthCacheLock = Any()
    private var cachedHealth: CachedHealth? = null
    private var healthCacheGeneration: Long = 0L

    private val settingsCacheLock = Any()
    private var lastKnownSettings: CachedSettings? = null

    override suspend fun describe(context: Context, localeTag: String?): AddonDescriptor {
        val localizedContext = AddonLocaleHelper.localizedContext(context, localeTag)
        return AddonDescriptor(
            addonId = ADDON_ID,
            apiVersion = AddonContract.ADDON_API_VERSION,
            minHostApiVersion = AddonContract.ADDON_API_VERSION,
            name = localizedContext.getString(R.string.addon_name),
            summary = localizedContext.getString(R.string.addon_summary),
            version = BuildConfig.VERSION_NAME,
            serviceClassName = SERVICE_CLASS_NAME,
            permissionActivityClassName = PERMISSION_ACTIVITY_CLASS_NAME
        )
    }

    override suspend fun status(context: Context, localeTag: String?): AddonStatus {
        val localizedContext = AddonLocaleHelper.localizedContext(context, localeTag)
        val snapshot = runBounded(PROVIDER_CALL_TIMEOUT_MS) {
            val preferences = BridgePreferences(context)
            val settings = CachedSettings(
                port = preferences.currentPort(),
                token = preferences.ensureBearerToken(),
                idleTimeoutMinutes = preferences.currentIdleTimeoutMinutes()
            )
            synchronized(settingsCacheLock) {
                lastKnownSettings = settings
            }
            StatusSnapshot(
                settings = settings,
                health = cachedOrFreshHealth(localizedContext, localeTag)
            )
        } ?: run {
            val previous = synchronized(settingsCacheLock) {
                lastKnownSettings ?: defaultSettings()
            }
            StatusSnapshot(
                settings = previous,
                health = BridgeHealth.Error(
                    localizedContext.getString(R.string.health_error_not_ready)
                )
            )
        }
        val settings = snapshot.settings
        val serviceState = BridgeRuntime.state.value
        val nowElapsedMs = SystemClock.elapsedRealtime()
        val remainingMs = BridgeRuntime.remainingMsAt(nowElapsedMs)
        val strings = object : BridgeStringProvider {
            override fun get(id: Int, vararg args: Any): String = if (args.isEmpty()) {
                localizedContext.getString(id)
            } else {
                localizedContext.getString(id, *args)
            }

            override fun getQuantity(id: Int, quantity: Int, vararg args: Any): String =
                if (args.isEmpty()) {
                    localizedContext.resources.getQuantityString(id, quantity)
                } else {
                    localizedContext.resources.getQuantityString(id, quantity, *args)
                }
        }
        val schema = BridgeUiSchema.build(
            strings = strings,
            state = BridgeUiState(
                health = snapshot.health,
                ignoringBatteryOptimization = isIgnoringBatteryOptimizations(context),
                notificationsGranted = hasNotificationPermission(context),
                localNetworkGranted = hasLocalNetworkPermission(context),
                isRunning = serviceState.isRunning,
                port = if (serviceState.isRunning) serviceState.port else settings.port,
                error = serviceState.error,
                idleTimeoutMinutes = if (serviceState.isRunning) {
                    serviceState.idleTimeoutMinutes
                } else {
                    settings.idleTimeoutMinutes
                },
                token = settings.token,
                logs = McpLogBus.entries.value,
                buildShortHash = BuildConfig.GIT_SHORT_HASH,
                buildCommitTime = BuildConfig.GIT_COMMIT_TIME,
                buildTime = BuildConfig.BUILD_TIME
            )
        )
        val statusLabel = if (serviceState.isRunning) {
            localizedContext.getString(R.string.service_running, serviceState.port)
        } else {
            localizedContext.getString(R.string.service_stopped)
        }
        val badgeText = if (serviceState.isRunning) {
            localizedContext.getString(R.string.badge_running)
        } else {
            localizedContext.getString(R.string.service_stopped)
        }
        return AddonStatus(
            isRunning = serviceState.isRunning,
            statusLabel = statusLabel,
            badgeText = badgeText,
            countdownRemainingMs = remainingMs.takeIf { serviceState.isRunning },
            serverElapsedRealtimeMs = nowElapsedMs.takeIf { serviceState.isRunning },
            schema = schema
        )
    }

    override suspend fun performAction(
        context: Context,
        actionId: String,
        input: String?,
        localeTag: String?
    ): AddonActionResponse {
        val localizedContext = AddonLocaleHelper.localizedContext(context, localeTag)
        val value = AddonCodec.decodeSingleValueInput(input)
        return when (actionId) {
            ACTION_REFRESH -> {
                synchronized(healthCacheLock) {
                    cachedHealth = null
                    healthCacheGeneration += 1L
                }
                AddonActionResponse(success = true)
            }
            ACTION_START -> if (!hasLocalNetworkPermission(context)) {
                // Launching the permission guidance is itself a handled flow (not an action
                // failure): report success with no snackbar message and ask the permission
                // activity to start the bridge service once ACCESS_LOCAL_NETWORK is granted.
                AddonActionResponse(
                    success = true,
                    message = null,
                    effects = listOf(
                        LaunchAddonPermissionActivity(
                            activityClassName = PERMISSION_ACTIVITY_CLASS_NAME,
                            requestLocalNetwork = true,
                            startServiceClassName = SERVICE_CLASS_NAME
                        )
                    )
                )
            } else {
                AddonActionResponse(
                    success = true,
                    effects = listOf(StartAddonForegroundService(SERVICE_CLASS_NAME))
                )
            }
            ACTION_STOP -> {
                stop(context)
                AddonActionResponse(success = true)
            }
            ACTION_SET_PORT -> {
                if (BridgeRuntime.state.value.isRunning) {
                    return AddonActionResponse(
                        success = false,
                        message = localizedContext.getString(
                            R.string.service_stop_before_settings_change
                        )
                    )
                }
                val port = value?.trim()?.toIntOrNull()
                if (port == null || port !in PORT_MIN..PORT_MAX) {
                    AddonActionResponse(
                        success = false,
                        message = localizedContext.getString(R.string.port_dialog_error)
                    )
                } else {
                    val saved = runBounded(PROVIDER_CALL_TIMEOUT_MS) {
                        BridgePreferences(context).setPort(port)
                        true
                    } == true
                    if (saved) {
                        updateCachedSettings { it.copy(port = port) }
                        AddonActionResponse(success = true)
                    } else {
                        AddonActionResponse(
                            success = false,
                            message = localizedContext.getString(R.string.health_error_not_ready)
                        )
                    }
                }
            }
            ACTION_SET_IDLE_TIMEOUT -> {
                if (BridgeRuntime.state.value.isRunning) {
                    return AddonActionResponse(
                        success = false,
                        message = localizedContext.getString(
                            R.string.service_stop_before_settings_change
                        )
                    )
                }
                val minutes = value?.trim()?.toIntOrNull()
                if (minutes == null || minutes !in BridgePreferences.IDLE_TIMEOUT_OPTIONS) {
                    AddonActionResponse(
                        success = false,
                        message = localizedContext.getString(R.string.idle_timeout_error)
                    )
                } else {
                    val saved = runBounded(PROVIDER_CALL_TIMEOUT_MS) {
                        BridgePreferences(context).setIdleTimeoutMinutes(minutes)
                        true
                    } == true
                    if (saved) {
                        updateCachedSettings { it.copy(idleTimeoutMinutes = minutes) }
                        AddonActionResponse(success = true)
                    } else {
                        AddonActionResponse(
                            success = false,
                            message = localizedContext.getString(R.string.health_error_not_ready)
                        )
                    }
                }
            }
            ACTION_RESET_TOKEN -> {
                val newToken = runBounded(PROVIDER_CALL_TIMEOUT_MS) {
                    BridgePreferences(context).resetBearerToken()
                }
                if (newToken == null) {
                    return AddonActionResponse(
                        success = false,
                        message = localizedContext.getString(R.string.health_error_not_ready)
                    )
                }
                updateCachedSettings { it.copy(token = newToken) }
                stop(context)
                AddonActionResponse(
                    success = true,
                    effects = listOf(
                        ShowMessage(localizedContext.getString(R.string.token_reset_toast))
                    )
                )
            }
            ACTION_CLEAR_LOGS -> {
                McpLogBus.clear()
                AddonActionResponse(success = true)
            }
            else -> AddonActionResponse(
                success = false,
                message = localizedContext.getString(R.string.action_unknown)
            )
        }
    }

    override suspend fun stop(context: Context) {
        BridgeMcpService.stop(context)
    }

    private suspend fun <T> runBounded(timeoutMs: Long, block: suspend () -> T): T? {
        val deferred = CompletableDeferred<T>()
        val job = ioScope.launch {
            try {
                deferred.complete(block())
            } catch (cancelled: CancellationException) {
                deferred.cancel(cancelled)
                throw cancelled
            } catch (error: Throwable) {
                deferred.completeExceptionally(error)
            }
        }
        val result = withTimeoutOrNull(timeoutMs) { deferred.await() }
        if (result == null) {
            job.cancel()
        }
        return result
    }

    private fun cachedOrFreshHealth(localizedContext: Context, localeTag: String?): BridgeHealth {
        val now = SystemClock.elapsedRealtime()
        var startGeneration = 0L
        synchronized(healthCacheLock) {
            val cached = cachedHealth
            if (cached != null &&
                cached.localeTag == localeTag &&
                now - cached.checkedAtMs in 0..HEALTH_CACHE_TTL_MS
            ) {
                return cached.health
            }
            startGeneration = healthCacheGeneration
        }
        val health = checkHealth(localizedContext, localeTag)
        synchronized(healthCacheLock) {
            if (healthCacheGeneration == startGeneration) {
                cachedHealth = CachedHealth(
                    localeTag = localeTag,
                    health = health,
                    checkedAtMs = SystemClock.elapsedRealtime()
                )
            }
        }
        return health
    }

    private data class CachedHealth(
        val localeTag: String?,
        val health: BridgeHealth,
        val checkedAtMs: Long
    )

    private fun updateCachedSettings(transform: (CachedSettings) -> CachedSettings) {
        synchronized(settingsCacheLock) {
            lastKnownSettings = transform(lastKnownSettings ?: defaultSettings())
        }
    }

    private fun defaultSettings(): CachedSettings = CachedSettings(
        port = BridgePreferences.DEFAULT_PORT,
        token = "",
        idleTimeoutMinutes = BridgePreferences.DEFAULT_IDLE_TIMEOUT_MINUTES
    )

    private data class CachedSettings(val port: Int, val token: String, val idleTimeoutMinutes: Int)

    private data class StatusSnapshot(val settings: CachedSettings, val health: BridgeHealth)

    companion object {
        private const val HEALTH_CACHE_TTL_MS = 3_000L
        private const val PROVIDER_CALL_TIMEOUT_MS = 5_000L
        const val ADDON_ID = "mcp_bridge"
        const val SERVICE_CLASS_NAME = "app.curetto.addons.mcpbridge.service.BridgeMcpService"
        const val PERMISSION_ACTIVITY_CLASS_NAME =
            "app.curetto.addons.runtime.AddonPermissionActivity"
        const val ACTION_REFRESH = "refresh"
        const val ACTION_START = "start"
        const val ACTION_STOP = "stop"
        const val ACTION_SET_PORT = "set_port"
        const val ACTION_SET_IDLE_TIMEOUT = "set_idle_timeout"
        const val ACTION_RESET_TOKEN = "reset_token"
        const val ACTION_CLEAR_LOGS = "clear_logs"
    }
}
