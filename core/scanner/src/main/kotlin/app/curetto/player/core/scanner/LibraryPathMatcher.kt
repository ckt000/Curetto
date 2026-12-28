package app.curetto.player.core.scanner

import app.curetto.player.core.model.WhitelistPathPolicy

/**
 * Normalization and matching for the user-configured folder whitelist and MediaStore
 * RELATIVE_PATH values. Paths are stored as `Dir/Sub/` with forward slashes and a trailing
 * slash, matching MediaStore's format; whitelist entries match exact folders and every
 * descendant (`Music/sync/` matches `Music/sync/` and `Music/sync/Album/`).
 */
object LibraryPathMatcher {
    private val MULTI_SLASH = Regex("/+")

    /**
     * Returns the normalized whitelist prefix (`Music/sync/`), or null when [raw] is blank,
     * root-only (`"/"`, `"\\"`, `"primary:"`), or contains `.` / `..` segments.
     */
    fun normalizeDirectoryPrefix(raw: String): String? = WhitelistPathPolicy.normalize(raw)

    fun normalizeRelativePath(raw: String): String {
        val collapsed = collapse(raw)
        return if (collapsed.isEmpty()) "" else "$collapsed/"
    }

    fun matches(relativePath: String, whitelistPaths: List<String>): Boolean {
        if (whitelistPaths.isEmpty()) return false
        val path = normalizeRelativePath(relativePath)
        return whitelistPaths.any { entry ->
            val prefix = normalizeDirectoryPrefix(entry) ?: return@any false
            path.startsWith(prefix, ignoreCase = true)
        }
    }

    /**
     * True when at least one entry normalizes to a directory prefix, that is when a MediaStore
     * query built from [whitelistPaths] can return anything at all. Callers use it to refuse a
     * scan that would otherwise reconcile the library against an empty result set.
     */
    fun hasUsableDirectoryPrefix(whitelistPaths: List<String>): Boolean =
        whitelistPaths.any { normalizeDirectoryPrefix(it) != null }

    fun likePattern(prefix: String): String {
        val escaped = buildString {
            for (char in prefix) {
                when (char) {
                    '\\', '%', '_' -> {
                        append('\\')
                        append(char)
                    }
                    else -> append(char)
                }
            }
        }
        return "$escaped%"
    }

    private fun collapse(raw: String): String {
        val replaced = raw.trim().replace('\\', '/')
        val withoutPrimary = if (replaced.startsWith("primary:", ignoreCase = true)) {
            replaced.substring("primary:".length)
        } else {
            replaced
        }
        return withoutPrimary.replace(MULTI_SLASH, "/").trim('/')
    }
}
