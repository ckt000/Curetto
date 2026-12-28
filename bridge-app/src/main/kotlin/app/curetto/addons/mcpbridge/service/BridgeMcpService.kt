package app.curetto.addons.mcpbridge.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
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
import java.util.concurrent.Executors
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
    val error: String? = null
)

/** Process-wide service state exposed through the add-on status payload. */
object BridgeRuntime {
    private val _state = MutableStateFlow(BridgeServiceState())
    val state: StateFlow<BridgeServiceState> = _state.asStateFlow()
    private val nextGeneration = AtomicLong(0L)
    private val lock = Any()
    private var activeGeneration = 0L

    internal fun acquireGeneration(): Long = nextGeneration.incrementAndGet()

    internal fun currentGeneration(): Long = synchronized(lock) { activeGeneration }

    internal fun onStarted(generation: Long, port: Int, remainingMs: Long) {
        synchronized(lock) {
            if (generation < activeGeneration) return
            activeGeneration = generation
            _state.value = BridgeServiceState(
                isRunning = true,
                port = port,
                remainingMs = remainingMs,
                error = null
            )
        }
    }

    internal fun onCountdown(generation: Long, remainingMs: Long) {
        synchronized(lock) {
            val current = _state.value
            if (!current.isRunning || activeGeneration != generation) return
            _state.value = current.copy(remainingMs = remainingMs)
        }
    }

    internal fun onStopped(generation: Long) {
        synchronized(lock) {
            if (activeGeneration != generation) return
            _state.value = _state.value.copy(isRunning = false, remainingMs = 0L)
        }
    }

    internal fun onError(generation: Long, message: String) {
        synchronized(lock) {
            if (activeGeneration > generation) return
            activeGeneration = generation
            _state.value = BridgeServiceState(isRunning = false, error = message)
        }
    }
}

/**
 * Short-lived `specialUse` foreground service running the loopback MCP endpoint.
 * It stops itself after the configured idle timeout without a valid request and exposes a
 * "Stop Now" notification action. The `specialUse` type is only passed from API 34; on API 29
 * to 33 the platform is asked to use the manifest-declared type instead (see
 * [foregroundServiceType]).
 */
class BridgeMcpService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val serviceGeneration = BridgeRuntime.acquireGeneration()
    private lateinit var preferences: BridgePreferences
    private lateinit var ipcClient: CurettoIpcClient

    @Volatile
    private var server: LoopbackHttpServer? = null

    private var startJob: Job? = null
    private var idleJob: Job? = null
    private var localeJob: Job? = null

    @Volatile
    private var lastActivityElapsedMs = 0L

    @Volatile
    private var idleTimeoutMs = BridgePreferences.DEFAULT_IDLE_TIMEOUT_MINUTES * 60_000L

    @Volatile
    private var activePort = BridgePreferences.DEFAULT_PORT

    @Volatile
    private var activeLocaleTag: String? = null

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
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return Service.START_NOT_STICKY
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
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification(activePort, activeLocaleTag),
                foregroundServiceType()
            )
        } catch (e: Exception) {
            // ForegroundServiceStartNotAllowedException (IllegalStateException) and
            // SecurityException must surface as runtime state, never as a process crash.
            val fallback = localizedContext().getString(R.string.service_error_start_failed)
            BridgeRuntime.onError(serviceGeneration, e.message ?: fallback)
            stopSelf()
            return Service.START_NOT_STICKY
        }
        if (server == null && startJob?.isActive != true) {
            startJob = serviceScope.launch { startServer() }
        }
        return Service.START_NOT_STICKY
    }

    /**
     * `FOREGROUND_SERVICE_TYPE_SPECIAL_USE` was added in API 34, while the 3-argument
     * `startForeground` (API 29) throws `IllegalArgumentException` for a type that is not a
     * subset of the manifest `android:foregroundServiceType` attribute. Below API 34 the
     * platform knows no `specialUse` type and enforces neither a per-type permission nor a
     * per-type time limit, so `FOREGROUND_SERVICE_TYPE_MANIFEST` (API 29) is passed to use
     * whatever the manifest declares. `FOREGROUND_SERVICE_TYPE_NONE` is deliberately not used
     * because it is deprecated in API 34.
     */
    private fun foregroundServiceType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MANIFEST
        }

    private suspend fun startServer() {
        try {
            // Android 17 blocks accepting an incoming TCP connection without this permission and
            // fails silently (a TCP timeout) rather than throwing, so the check happens before the
            // socket is bound instead of relying on an exception.
            if (!hasLocalNetworkPermission(this)) {
                BridgeRuntime.onError(
                    serviceGeneration,
                    localizedContext().getString(R.string.service_error_local_network)
                )
                stopSelf()
                return
            }
            val port = preferences.currentPort()
            val token = preferences.ensureBearerToken()
            val idleTimeoutMinutes = preferences.currentIdleTimeoutMinutes()
            activePort = port
            idleTimeoutMs = idleTimeoutMinutes * 60_000L
            val dispatcher = McpDispatcher(ipcClient)
            // Construct without binding the socket and publish immediately so onDestroy and
            // cancellation cleanup always have a handle to the instance being started.
            val newServer = LoopbackHttpServer(
                port = port,
                bearerToken = token,
                dispatcher = dispatcher,
                onMcpRequestStarted = { markActivity() },
                onValidMcpRequest = { markActivity() }
            )
            server = newServer
            try {
                withContext(Dispatchers.IO) { newServer.start() }
            } catch (e: CancellationException) {
                if (server === newServer) server = null
                withContext(NonCancellable + Dispatchers.IO) { newServer.stop() }
                throw e
            }
            markActivity()
            getSystemService(NotificationManager::class.java)?.notify(
                NOTIFICATION_ID,
                buildNotification(port, activeLocaleTag)
            )
            idleJob?.cancel()
            idleJob = serviceScope.launch { monitorIdle() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val failedServer = server
            server = null
            if (failedServer != null) {
                withContext(NonCancellable + Dispatchers.IO) { failedServer.stop() }
            }
            val fallback = localizedContext().getString(R.string.service_error_start_failed)
            BridgeRuntime.onError(serviceGeneration, e.message ?: fallback)
            stopSelf()
        }
    }

    private fun markActivity() {
        lastActivityElapsedMs = SystemClock.elapsedRealtime()
        if (server != null) {
            BridgeRuntime.onStarted(serviceGeneration, activePort, idleTimeoutMs)
        }
    }

    private suspend fun monitorIdle() {
        while (currentCoroutineContext().isActive) {
            delay(1_000L)
            val elapsed = SystemClock.elapsedRealtime() - lastActivityElapsedMs
            val remaining = (idleTimeoutMs - elapsed).coerceAtLeast(0L)
            BridgeRuntime.onCountdown(serviceGeneration, remaining)
            if (remaining <= 0L) {
                stopSelf()
                return
            }
        }
    }

    override fun onDestroy() {
        idleJob?.cancel()
        startJob?.cancel()
        localeJob?.cancel()
        val serverToStop = server
        server = null
        serviceScope.cancel()
        stopForeground(Service.STOP_FOREGROUND_REMOVE)
        BridgeRuntime.onStopped(serviceGeneration)
        if (serverToStop != null) {
            shutdownExecutor.execute {
                serverToStop.stop()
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
            if (server != null) {
                getSystemService(NotificationManager::class.java)?.notify(
                    NOTIFICATION_ID,
                    buildNotification(activePort, localeTag)
                )
            }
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
        return NotificationCompat.Builder(this, CHANNEL_ID)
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
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openPendingIntent)
            .addAction(
                0,
                localized.getString(R.string.notification_stop),
                stopPendingIntent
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
