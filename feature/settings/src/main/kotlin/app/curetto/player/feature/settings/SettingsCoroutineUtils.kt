package app.curetto.player.feature.settings

import kotlinx.coroutines.CancellationException

/**
 * Runs [block], returning failures as [Result.failure] while rethrowing [CancellationException]
 * and letting JVM [Error]s propagate untouched.
 */
internal suspend fun <T> runSuspendCatching(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Exception) {
    Result.failure(error)
}
