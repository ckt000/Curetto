package app.curetto.player.core.scanner

/** Decision returned by [ScanObserverGate] when media changes or foreground state transitions. */
internal sealed interface ScanObserverDecision {
    /** No scan should be scheduled right now. */
    data object None : ScanObserverDecision

    /**
     * Schedule a scan after [delayMs].
     *
     * When [uriToInspect] is non-null, it is the sole URI received during the current debounce
     * window and may be inspected before launching the scan. When `null`, run the scan
     * unconditionally.
     */
    data class ScheduleScan(val delayMs: Long, val uriToInspect: String? = null) :
        ScanObserverDecision
}

/**
 * Pure-Kotlin gate that suppresses MediaStore observer scans while the app is in the background,
 * coalescing background changes into a single scan when the app returns to the foreground.
 *
 * Callers must synchronize access if invoking methods from multiple threads.
 */
internal class ScanObserverGate(
    private val debounceMs: Long = DEBOUNCE_MS,
    private val foregroundFlushDelayMs: Long = FOREGROUND_FLUSH_DELAY_MS
) {
    var isForeground: Boolean = false
        private set

    var pendingRescan: Boolean = false
        private set

    private var hasPendingDebounce = false
    private var pendingUriCount = 0
    private var singlePendingUri: String? = null

    fun onMediaChanged(uriString: String?): ScanObserverDecision {
        if (!isForeground) {
            pendingRescan = true
            return ScanObserverDecision.None
        }
        hasPendingDebounce = true
        pendingUriCount += 1
        singlePendingUri = if (pendingUriCount == 1) uriString else null
        return ScanObserverDecision.ScheduleScan(
            delayMs = debounceMs,
            uriToInspect = singlePendingUri
        )
    }

    fun onForegroundChanged(foreground: Boolean): ScanObserverDecision {
        if (foreground) {
            isForeground = true
            if (!pendingRescan) {
                return ScanObserverDecision.None
            }
            pendingRescan = false
            resetPendingDebounce()
            return ScanObserverDecision.ScheduleScan(
                delayMs = foregroundFlushDelayMs,
                uriToInspect = null
            )
        }
        isForeground = false
        if (hasPendingDebounce) {
            resetPendingDebounce()
            pendingRescan = true
        }
        return ScanObserverDecision.None
    }

    /** Marks the currently scheduled debounce scan as dispatched. */
    fun onScanDispatched() {
        resetPendingDebounce()
    }

    private fun resetPendingDebounce() {
        hasPendingDebounce = false
        pendingUriCount = 0
        singlePendingUri = null
    }

    companion object {
        const val DEBOUNCE_MS = 1_500L
        const val FOREGROUND_FLUSH_DELAY_MS = 250L
    }
}

/**
 * Returns `true` when a `MediaStore.Files` row represents an audio file or a sidecar lyric file
 * (`.lrc` / `.ttml`, case-insensitive).
 */
internal fun isRelevantMediaFilesRow(
    mediaType: Int?,
    displayName: String?,
    audioMediaType: Int = DEFAULT_AUDIO_MEDIA_TYPE
): Boolean {
    if (mediaType == audioMediaType) return true
    val name = displayName ?: return false
    return name.endsWith(".lrc", ignoreCase = true) ||
        name.endsWith(".ttml", ignoreCase = true)
}

private const val DEFAULT_AUDIO_MEDIA_TYPE = 2
