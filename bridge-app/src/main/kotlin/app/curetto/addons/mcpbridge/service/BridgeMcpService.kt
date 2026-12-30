package app.curetto.addons.mcpbridge.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import androidx.core.net.toUri
import app.curetto.addon.api.AddonContract
import app.curetto.addons.R
import app.curetto.addons.mcpbridge.McpBridgeAddonHandler
import app.curetto.addons.mcpbridge.data.BridgePreferences
import app.curetto.addons.mcpbridge.data.CurettoIpcClient
import app.curetto.addons.mcpbridge.hasLocalNetworkPermission
import app.curetto.addons.mcpbridge.mcp.LoopbackHttpServer
import app.curetto.addons.mcpbridge.mcp.McpDispatcher
import app.curetto.addons.runtime.AddonHostPreferences
import app.curetto.addons.runtime.AddonLocaleHelper
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class BridgeServiceState(
    val isRunning: Boolean = false,
    val port: Int = BridgePreferences.DEFAULT_PORT,
    val remainingMs: Long = 0L,
    val idleDeadlineElapsedMs: Long = 0L,
    val idleTimeoutMinutes: Int = BridgePreferences.DEFAULT_IDLE_TIMEOUT_MINUTES,
    val error: String? = null
)

/** Process-wide service state exposed through the add-on status payload. */
object BridgeRuntime {
    private val _state = MutableStateFlow(BridgeServiceState())
    val state: StateFlow<BridgeServiceState> = _state.asStateFlow()
    private val nextGeneration = AtomicLong(0L)
    private val lock = Any()
    private var activeGeneration = 0L
    private var closedGeneration = 0L

    internal fun acquireGeneration(): Long = nextGeneration.incrementAndGet()

    internal fun currentGeneration(): Long = synchronized(lock) { activeGeneration }

    internal fun isGenerationClosed(generation: Long): Boolean = synchronized(lock) {
        generation <= closedGeneration
    }

    internal fun remainingMsAt(nowElapsedMs: Long): Long = synchronized(lock) {
        val current = _state.value
        if (!current.isRunning) return@synchronized 0L
        if (current.idleDeadlineElapsedMs > 0L) {
            (current.idleDeadlineElapsedMs - nowElapsedMs).coerceAtLeast(0L)
        } else {
            current.remainingMs.coerceAtLeast(0L)
        }
    }

    internal fun onStarted(
        generation: Long,
        port: Int,
        remainingMs: Long,
        idleTimeoutMinutes: Int = BridgePreferences.DEFAULT_IDLE_TIMEOUT_MINUTES,
        nowElapsedMs: Long = 0L
    ) {
        synchronized(lock) {
            if (generation <= closedGeneration || generation < activeGeneration) return
            activeGeneration = generation
            val safeRemaining = remainingMs.coerceAtLeast(0L)
            val deadline = if (nowElapsedMs > 0L) nowElapsedMs + safeRemaining else 0L
            _state.value = BridgeServiceState(
                isRunning = true,
                port = port,
                remainingMs = safeRemaining,
                idleDeadlineElapsedMs = deadline,
                idleTimeoutMinutes = idleTimeoutMinutes,
                error = null
            )
        }
    }

    internal fun onActivity(generation: Long, remainingMs: Long, nowElapsedMs: Long = 0L) {
        synchronized(lock) {
            val current = _state.value
            if (generation <= closedGeneration ||
                !current.isRunning ||
                activeGeneration != generation
            ) {
                return
            }
            val safeRemaining = remainingMs.coerceAtLeast(0L)
            val deadline = if (nowElapsedMs > 0L) nowElapsedMs + safeRemaining else 0L
            _state.value = current.copy(
                remainingMs = safeRemaining,
                idleDeadlineElapsedMs = deadline
            )
        }
    }

    internal fun onCountdown(generation: Long, remainingMs: Long) {
        synchronized(lock) {
            val current = _state.value
            if (generation <= closedGeneration ||
                !current.isRunning ||
                activeGeneration != generation
            ) {
                return
            }
            _state.value = current.copy(remainingMs = remainingMs.coerceAtLeast(0L))
        }
    }

    internal fun onStopped(generation: Long) {
        synchronized(lock) {
            if (generation > closedGeneration) {
                closedGeneration = generation
            }
            if (activeGeneration != generation) return
            _state.value = _state.value.copy(
                isRunning = false,
                remainingMs = 0L,
                idleDeadlineElapsedMs = 0L
            )
        }
    }

    internal fun onError(generation: Long, message: String) {
        synchronized(lock) {
            if (generation <= closedGeneration || activeGeneration > generation) return
            activeGeneration = generation
            closedGeneration = generation
            _state.value = BridgeServiceState(isRunning = false, error = message)
        }
    }
}

/**
 * Short-lived `specialUse` foreground service running the loopback MCP endpoint.
 * It stops itself after the configured idle timeout without a valid request and exposes a
 * "Stop Now" notification action.
 */
class BridgeMcpService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile
    private var serviceGeneration = BridgeRuntime.acquireGeneration()
    private lateinit var preferences: BridgePreferences
    private lateinit var ipcClient: CurettoIpcClient

    @Volatile
    private var server: LoopbackHttpServer? = null

    @Volatile
    private var startingServer: LoopbackHttpServer? = null

    private var startJob: Job? = null
    private var idleJob: Job? = null
    private var localeJob: Job? = null

    @Volatile
    private var idleDeadlineElapsedMs = 0L

    @Volatile
    private var idleTimeoutMs = BridgePreferences.DEFAULT_IDLE_TIMEOUT_MINUTES * 60_000L

    @Volatile
    private var activeIdleTimeoutMinutes = BridgePreferences.DEFAULT_IDLE_TIMEOUT_MINUTES

    @Volatile
    private var activePort = BridgePreferences.DEFAULT_PORT

    @Volatile
    private var activeLocaleTag: String? = null

    @Volatile
    private var latestStartId = 0

    override fun onCreate() {
        super.onCreate()
        preferences = BridgePreferences(applicationContext)
        ipcClient = CurettoIpcClient(applicationContext)
        activeLocaleTag = AddonHostPreferences.cachedHostLocaleTag()
        createNotificationChannel(this, activeLocaleTag)
        localeJob = serviceScope.launch {
            AddonHostPreferences.hostLocaleTagFlow(applicationContext)
                .filterNotNull()
                .distinctUntilChanged()
                .collect { localeTag ->
                    // Ignore stale DataStore emissions superseded by a newer in-memory update.
                    if (localeTag != AddonHostPreferences.cachedHostLocaleTag()) {
                        return@collect
                    }
                    if (localeTag == activeLocaleTag) return@collect
                    activeLocaleTag = localeTag
                    refreshLocalizedNotification(localeTag)
                }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return Service.START_NOT_STICKY
        }
        val reopenedGeneration = BridgeRuntime.isGenerationClosed(serviceGeneration)
        if (reopenedGeneration) {
            serviceGeneration = BridgeRuntime.acquireGeneration()
        }
        val localeTag = intent?.getStringExtra(AddonContract.EXTRA_LOCALE_TAG)
            ?.takeIf { it.isNotBlank() }
        if (localeTag != null) {
            AddonHostPreferences.updateHostLocaleTagAsync(applicationContext, localeTag)
            if (activeLocaleTag != localeTag) {
                activeLocaleTag = localeTag
                createNotificationChannel(this, activeLocaleTag)
            }
        }
        try {
            startForeground(
                NOTIFICATION_ID,
                buildNotification(activePort, activeLocaleTag),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } catch (e: Exception) {
            // ForegroundServiceStartNotAllowedException (IllegalStateException) and
            // SecurityException must surface as runtime state, never as a process crash.
            val fallback = localizedContext().getString(R.string.service_error_start_failed)
            BridgeRuntime.onError(serviceGeneration, e.message ?: fallback)
            stopSelfResult(startId)
            return Service.START_NOT_STICKY
        }
        when {
            startJob?.isActive == true -> {
                // Startup is already in progress; latestStartId tracks this newer start.
            }
            server != null -> {
                if (reopenedGeneration) {
                    val now = SystemClock.elapsedRealtime()
                    idleDeadlineElapsedMs = now + idleTimeoutMs
                    BridgeRuntime.onStarted(
                        generation = serviceGeneration,
                        port = activePort,
                        remainingMs = idleTimeoutMs,
                        idleTimeoutMinutes = activeIdleTimeoutMinutes,
                        nowElapsedMs = now
                    )
                } else {
                    markActivity()
                }
            }
            else -> {
                startJob = serviceScope.launch { startServer(startId) }
            }
        }
        return Service.START_NOT_STICKY
    }

    private suspend fun startServer(initialStartId: Int) {
        var currentStartId = initialStartId
        while (currentCoroutineContext().isActive) {
            var attemptServer: LoopbackHttpServer? = null
            try {
                // Android 17 blocks accepting an incoming TCP connection without this permission
                // and fails silently (a TCP timeout) rather than throwing, so the check happens
                // before the socket is bound instead of relying on an exception.
                if (!hasLocalNetworkPermission(this)) {
                    if (latestStartId != currentStartId) {
                        currentStartId = latestStartId
                        continue
                    }
                    BridgeRuntime.onError(
                        serviceGeneration,
                        localizedContext().getString(R.string.service_error_local_network)
                    )
                    // stopSelfResult avoids discarding a newer queued startId; onStartCommand
                    // reopens a fresh generation if this service instance stays alive.
                    stopSelfResult(currentStartId)
                    return
                }
                val port = preferences.currentPort()
                val token = preferences.ensureBearerToken()
                val idleTimeoutMinutes = preferences.currentIdleTimeoutMinutes()
                activePort = port
                activeIdleTimeoutMinutes = idleTimeoutMinutes
                idleTimeoutMs = idleTimeoutMinutes * 60_000L
                val dispatcher = McpDispatcher(ipcClient)
                // Construct without binding the socket and track it in startingServer so
                // onDestroy and cancellation cleanup always have a handle while starting.
                val newServer = LoopbackHttpServer(
                    port = port,
                    bearerToken = token,
                    dispatcher = dispatcher,
                    onMcpRequestStarted = { markActivity() },
                    onValidMcpRequest = { markActivity() }
                )
                attemptServer = newServer
                startingServer = newServer
                try {
                    val shutdownToWait = pendingShutdown
                    withContext(Dispatchers.IO) {
                        try {
                            shutdownToWait.get(SHUTDOWN_WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                        } catch (_: Exception) {
                            // Proceed to bind attempt if waiting on prior shutdown timed out.
                        }
                        newServer.start()
                    }
                } catch (e: CancellationException) {
                    if (startingServer === newServer) startingServer = null
                    withContext(NonCancellable + Dispatchers.IO) { newServer.stop() }
                    throw e
                }
                server = newServer
                if (startingServer === newServer) startingServer = null
                val now = SystemClock.elapsedRealtime()
                idleDeadlineElapsedMs = now + idleTimeoutMs
                BridgeRuntime.onStarted(
                    generation = serviceGeneration,
                    port = port,
                    remainingMs = idleTimeoutMs,
                    idleTimeoutMinutes = idleTimeoutMinutes,
                    nowElapsedMs = now
                )
                getSystemService(NotificationManager::class.java)?.notify(
                    NOTIFICATION_ID,
                    buildNotification(port, activeLocaleTag)
                )
                idleJob?.cancel()
                idleJob = serviceScope.launch { monitorIdle() }
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val failedServer = attemptServer
                if (failedServer != null) {
                    if (server === failedServer) server = null
                    if (startingServer === failedServer) startingServer = null
                    withContext(NonCancellable + Dispatchers.IO) { failedServer.stop() }
                }
                if (latestStartId != currentStartId) {
                    currentStartId = latestStartId
                    continue
                }
                val fallback = localizedContext().getString(R.string.service_error_start_failed)
                BridgeRuntime.onError(serviceGeneration, e.message ?: fallback)
                // stopSelfResult avoids discarding a newer queued startId; onStartCommand
                // reopens a fresh generation if this service instance stays alive.
                stopSelfResult(currentStartId)
                return
            }
        }
    }

    private fun markActivity() {
        val now = SystemClock.elapsedRealtime()
        idleDeadlineElapsedMs = now + idleTimeoutMs
        if (server != null) {
            BridgeRuntime.onActivity(
                generation = serviceGeneration,
                remainingMs = idleTimeoutMs,
                nowElapsedMs = now
            )
        }
    }

    private suspend fun monitorIdle() {
        while (currentCoroutineContext().isActive) {
            val observedStartId = latestStartId
            val now = SystemClock.elapsedRealtime()
            val remaining = (idleDeadlineElapsedMs - now).coerceAtLeast(0L)
            BridgeRuntime.onCountdown(serviceGeneration, remaining)
            if (remaining <= 0L) {
                if (observedStartId == latestStartId && stopSelfResult(observedStartId)) {
                    return
                }
                delay(MIN_IDLE_POLL_MS)
                continue
            }
            delay(remaining.coerceIn(MIN_IDLE_POLL_MS, MAX_IDLE_POLL_MS))
        }
    }

    override fun onDestroy() {
        idleJob?.cancel()
        startJob?.cancel()
        localeJob?.cancel()
        val serverToStop = server ?: startingServer
        server = null
        startingServer = null
        serviceScope.cancel()
        stopForeground(Service.STOP_FOREGROUND_REMOVE)
        BridgeRuntime.onStopped(serviceGeneration)
        if (serverToStop != null) {
            val future = CompletableFuture<Void>()
            val previous = pendingShutdown
            pendingShutdown = future
            shutdownExecutor.execute {
                try {
                    try {
                        previous.get(SHUTDOWN_WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    } catch (_: Exception) {
                    }
                    serverToStop.stop()
                } finally {
                    future.complete(null)
                }
            }
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun localizedContext(localeTag: String? = activeLocaleTag): Context =
        AddonLocaleHelper.localizedContext(this, localeTag)

    private suspend fun refreshLocalizedNotification(localeTag: String?) {
        withContext(Dispatchers.IO) {
            createNotificationChannel(this@BridgeMcpService, localeTag)
        }
        if (currentCoroutineContext().isActive && server != null) {
            getSystemService(NotificationManager::class.java)?.notify(
                NOTIFICATION_ID,
                buildNotification(activePort, localeTag)
            )
        }
    }

    private fun buildNotification(port: Int, localeTag: String?): Notification {
        val localized = localizedContext(localeTag)
        val stopIntent = Intent(this, BridgeMcpService::class.java).setAction(ACTION_STOP)
        val stopPendingIntent = PendingIntent.getService(
            this,
            STOP_REQUEST_CODE,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val hostIntent = Intent().apply {
            setClassName(HOST_PACKAGE_NAME, HOST_MAIN_ACTIVITY_NAME)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(AddonContract.EXTRA_OPEN_ADDON_PACKAGE, packageName)
            putExtra(AddonContract.EXTRA_OPEN_ADDON_ID, McpBridgeAddonHandler.ADDON_ID)
        }
        val openIntent = if (hostIntent.resolveActivity(packageManager) != null) {
            hostIntent
        } else {
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                "package:$packageName".toUri()
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            OPEN_REQUEST_CODE,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_bridge)
            .setContentTitle(localized.getString(R.string.notification_title))
            .setContentText(
                localized.getString(
                    R.string.notification_text,
                    "http://127.0.0.1:$port/mcp"
                )
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setContentIntent(openPendingIntent)
            .addAction(
                Notification.Action.Builder(
                    null,
                    localized.getString(R.string.notification_stop),
                    stopPendingIntent
                ).build()
            )
            .build()
    }

    companion object {
        const val ACTION_STOP = "app.curetto.addons.mcpbridge.action.STOP"
        const val HOST_PACKAGE_NAME = "app.curetto.player"
        const val HOST_MAIN_ACTIVITY_NAME = "app.curetto.player.MainActivity"
        private const val NOTIFICATION_ID = 38420
        private const val CHANNEL_ID = "curetto_bridge_mcp"
        private const val STOP_REQUEST_CODE = 1
        private const val OPEN_REQUEST_CODE = 2
        private const val MIN_IDLE_POLL_MS = 50L
        private const val MAX_IDLE_POLL_MS = 1_000L
        private const val SHUTDOWN_WAIT_TIMEOUT_MS = 3_000L

        @Volatile
        private var pendingShutdown: CompletableFuture<Void> =
            CompletableFuture.completedFuture(null)
        private val shutdownExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "curetto-bridge-shutdown").apply { isDaemon = true }
        }

        fun stop(context: Context) {
            val expectedGeneration = BridgeRuntime.currentGeneration()
            val stopped = context.stopService(Intent(context, BridgeMcpService::class.java))
            if (!stopped) {
                BridgeRuntime.onStopped(expectedGeneration)
            }
        }

        fun createNotificationChannel(context: Context, localeTag: String? = null) {
            val manager = context.getSystemService(NotificationManager::class.java)
            val effectiveLocaleTag = localeTag ?: AddonHostPreferences.cachedHostLocaleTag()
            val localizedContext = AddonLocaleHelper.localizedContext(
                context,
                effectiveLocaleTag
            )
            val channel = NotificationChannel(
                CHANNEL_ID,
                localizedContext.getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = localizedContext.getString(
                    R.string.notification_channel_description
                )
                setShowBadge(false)
            }
            manager?.createNotificationChannel(channel)
        }
    }
}
