package app.curetto.player.core.scanner

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.core.net.toUri
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Registers the MediaStore content observer and schedules periodic scanning. The app injects
 * this singleton and calls [start] once from `Application.onCreate` (after Hilt injection).
 *
 * [start] is idempotent and returns immediately: the initial scan runs on an IO coroutine, and
 * every MediaStore change triggers a debounced incremental scan. Periodic work is enqueued as a
 * unique 12 hour job so the library stays current even when no observer event arrives.
 */
@Singleton
class ScanBootstrap @Inject constructor(
    @ApplicationContext private val context: Context,
    private val scanner: LibraryScanner
) {
    private val lock = Any()
    private val gate = ScanObserverGate()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val registeredUris = HashSet<Uri>()
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            handleMediaChanged(null)
        }

        override fun onChange(selfChange: Boolean, uri: Uri?) {
            handleMediaChanged(uri?.toString())
        }
    }
    private var started = false
    private var observerRegistered = false
    private var debounceJob: Job? = null

    fun start() {
        val shouldStartInitial: Boolean
        val shouldRegisterObserver: Boolean
        synchronized(lock) {
            shouldStartInitial = !started
            started = true
            shouldRegisterObserver = !observerRegistered
        }
        if (shouldRegisterObserver) {
            registerMediaObserver()
        }
        if (!shouldStartInitial) return
        schedulePeriodicScan()
        scope.launch {
            try {
                // LibraryScanner.scan() checks device identity inside scanMutex and upgrades to a
                // full scan if tracks were cleared.
                scanner.scan(forceFull = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                scanner.recordScanError(e)
            }
        }
    }

    fun onForegroundChanged(foreground: Boolean) {
        val decision: ScanObserverDecision
        val shouldRegisterObserver: Boolean
        synchronized(lock) {
            decision = gate.onForegroundChanged(foreground)
            if (!foreground) {
                debounceJob?.cancel()
                debounceJob = null
            }
            shouldRegisterObserver = foreground && !observerRegistered
        }
        if (shouldRegisterObserver) {
            registerMediaObserver()
        }
        if (decision is ScanObserverDecision.ScheduleScan) {
            scheduleScan(decision)
        }
    }

    private fun handleMediaChanged(uriString: String?) {
        val decision = synchronized(lock) { gate.onMediaChanged(uriString) }
        if (decision is ScanObserverDecision.ScheduleScan) {
            scheduleScan(decision)
        }
    }

    private fun registerMediaObserver() {
        val uris = listOf(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        )
        var allRegistered = true
        for (uri in uris) {
            val alreadyRegistered = synchronized(lock) { uri in registeredUris }
            if (alreadyRegistered) continue
            try {
                context.contentResolver.registerContentObserver(uri, true, observer)
                synchronized(lock) { registeredUris.add(uri) }
            } catch (_: SecurityException) {
                // Missing media permission: retry on a later start() or foreground transition.
                allRegistered = false
            }
        }
        if (allRegistered) {
            synchronized(lock) { observerRegistered = true }
        }
    }

    private fun scheduleScan(decision: ScanObserverDecision.ScheduleScan) {
        synchronized(lock) {
            debounceJob?.cancel()
            debounceJob = scope.launch {
                delay(decision.delayMs)
                val shouldContinue = synchronized(lock) {
                    if (!isActive || !gate.isForeground) {
                        false
                    } else {
                        gate.onScanDispatched()
                        debounceJob = null
                        true
                    }
                }
                if (!shouldContinue) return@launch
                val uriToInspect = decision.uriToInspect
                if (uriToInspect != null && shouldSkipSingleFilesUri(uriToInspect)) {
                    return@launch
                }
                try {
                    scanner.scan(forceFull = false)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The failure is recorded in ScanProgress.lastScanError.
                }
            }
        }
    }

    private fun shouldSkipSingleFilesUri(uriString: String): Boolean {
        val uri = uriString.toUri()
        if (!isInspectableMediaFilesItemUri(uri)) return false
        return try {
            val projection = arrayOf(
                MediaStore.Files.FileColumns.MEDIA_TYPE,
                MediaStore.MediaColumns.DISPLAY_NAME
            )
            context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return false
                val mediaTypeIndex = cursor.getColumnIndex(MediaStore.Files.FileColumns.MEDIA_TYPE)
                val displayNameIndex = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                val mediaType = if (mediaTypeIndex >= 0 && !cursor.isNull(mediaTypeIndex)) {
                    cursor.getInt(mediaTypeIndex)
                } else {
                    null
                }
                val displayName = if (displayNameIndex >= 0 && !cursor.isNull(displayNameIndex)) {
                    cursor.getString(displayNameIndex)
                } else {
                    null
                }
                !isRelevantMediaFilesRow(
                    mediaType = mediaType,
                    displayName = displayName,
                    audioMediaType = MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO
                )
            } ?: false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    private fun isInspectableMediaFilesItemUri(uri: Uri): Boolean {
        val authority = uri.authority ?: return false
        if (authority != MediaStore.AUTHORITY) return false
        val segments = uri.pathSegments
        if (segments.size < 3) return false
        if (segments.any { it.equals("audio", ignoreCase = true) }) return false
        if (!segments[segments.lastIndex - 1].equals("file", ignoreCase = true)) return false
        return segments.last().toLongOrNull() != null
    }

    private fun schedulePeriodicScan() {
        try {
            val constraints = Constraints.Builder()
                .setRequiresBatteryNotLow(true)
                .build()
            val request = PeriodicWorkRequestBuilder<ScanWorker>(
                PERIODIC_INTERVAL_HOURS,
                TimeUnit.HOURS
            ).setConstraints(constraints).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                ScanWorker.PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        } catch (e: RuntimeException) {
            // WorkManager may be unavailable (for example in isolated processes); the
            // observer and initial in-process scan still work.
        }
    }

    companion object {
        private const val PERIODIC_INTERVAL_HOURS = 12L
    }
}
