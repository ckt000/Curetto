package app.curetto.player.core.model

/**
 * Canonical validation and normalization for user-configured scan whitelist directories.
 * Paths use forward slashes with a trailing slash (e.g. `"Music/sync/"`), matching
 * MediaStore's `RELATIVE_PATH` format.
 */
object WhitelistPathPolicy {
    /** Default whitelist directory, matching MediaStore's `RELATIVE_PATH` convention. */
    const val DEFAULT_PATH: String = "Music/sync/"

    /** Hard cap so SQLite queries built from the whitelist stay below bound-variable limits. */
    const val MAX_PATHS: Int = 100

    private const val PRIMARY_PREFIX = "primary:"
    private val MULTI_SLASH = Regex("/+")

    /**
     * Normalizes [raw] to `"Dir/Sub/"`, returning null for blank paths, root-only paths
     * (`"/"`, `"\\"`, `"primary:"`), or paths containing `.` / `..` segments.
     */
    fun normalize(raw: String): String? {
        val replaced = raw.trim().replace('\\', '/')
        val withoutPrimary = if (replaced.startsWith(PRIMARY_PREFIX, ignoreCase = true)) {
            replaced.substring(PRIMARY_PREFIX.length)
        } else {
            replaced
        }
        val trimmed = withoutPrimary.replace(MULTI_SLASH, "/").trim('/')
        if (trimmed.isEmpty()) return null
        val segments = trimmed.split('/')
        if (segments.any { segment -> segment.isEmpty() || segment == "." || segment == ".." }) {
            return null
        }
        return "$trimmed/"
    }

    /**
     * Normalizes, deduplicates (preserving first occurrence order), and caps [paths] at
     * [maxCount]. Invalid entries are dropped.
     */
    fun normalizeList(paths: List<String>, maxCount: Int = MAX_PATHS): List<String> {
        if (maxCount <= 0) return emptyList()
        val seen = LinkedHashSet<String>()
        for (raw in paths) {
            val normalized = normalize(raw) ?: continue
            if (seen.add(normalized) && seen.size >= maxCount) break
        }
        return seen.toList()
    }

    /**
     * Converts a SAF tree document ID such as `"primary:Music/sync"` or `"1234-5678:Music/sync"`
     * to a normalized scanner relative path.
     */
    fun relativePathFromTreeDocumentId(documentId: String?): String? {
        if (documentId.isNullOrBlank()) return null
        val separator = documentId.indexOf(':')
        if (separator < 0) return null
        return normalize(documentId.substring(separator + 1))
    }

    /** Appends [addedPath] to [current] after normalization, skipping duplicates and overflow. */
    fun append(
        current: List<String>,
        addedPath: String,
        maxCount: Int = MAX_PATHS
    ): List<String> {
        val normalized = normalize(addedPath) ?: return current
        if (current.any { existing -> normalize(existing) == normalized }) return current
        if (current.size >= maxCount) return current
        return current + normalized
    }
}
