package app.curetto.player.core.scanner

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker.Result
import androidx.work.WorkerParameters
import app.curetto.player.core.database.dao.PlayEventDao
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException

/**
 * WorkManager entry point for background library scans. The worker is created by the
 * application's [HiltWorkerFactory]; permanent refusals (missing permission, repaired preferences,
 * untrusted whitelist) fail the run without spinning on retries, and transient failures retry up
 * to [MAX_RETRY_ATTEMPTS] times.
 */
@HiltWorker
class ScanWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val scanner: LibraryScanner,
    private val playEventDao: PlayEventDao
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result = try {
        val outcome = scanner.scanWithOutcome(forceFull = false)
        pruneExpiredTransientEvents()
        when (outcome) {
            LibraryScanner.ScanOutcome.SUCCESS -> Result.success()
            LibraryScanner.ScanOutcome.REFUSED_PERMANENT -> Result.failure()
            LibraryScanner.ScanOutcome.FAILED_TRANSIENT ->
                if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        pruneExpiredTransientEvents()
        if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()
    }

    private suspend fun pruneExpiredTransientEvents() {
        runCatching {
            playEventDao.pruneExpiredTransientEvents(
                System.currentTimeMillis() - TRANSIENT_RETENTION_MS
            )
        }.onFailure { error ->
            if (error is CancellationException) throw error
        }
    }

    companion object {
        const val PERIODIC_WORK_NAME = "curetto_library_scan"
        private const val TRANSIENT_RETENTION_MS = 90L * 24L * 60L * 60L * 1000L
        private const val MAX_RETRY_ATTEMPTS = 3
    }
}
