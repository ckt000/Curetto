package app.curetto.player.feature.settings

import app.curetto.player.core.model.WhitelistPathPolicy

/** Default whitelist directory, matching the scanner's MediaStore RELATIVE_PATH convention. */
internal const val DEFAULT_WHITELIST_PATH = WhitelistPathPolicy.DEFAULT_PATH

/**
 * Normalizes a directory path to the `"Dir/Sub/"` form used by the scanner. Blank paths,
 * root-only paths and paths containing `.` / `..` segments are rejected.
 */
internal fun normalizeWhitelistPath(raw: String): String? = WhitelistPathPolicy.normalize(raw)

/**
 * Converts a SAF tree document ID to a scanner relative path. External storage document IDs look
 * like `"primary:Music/sync"` or `"1234-5678:Music/sync"`; the part after the first `:` is used so
 * both primary and removable volumes resolve to the same MediaStore RELATIVE_PATH prefix.
 */
internal fun relativePathFromTreeDocumentId(documentId: String?): String? =
    WhitelistPathPolicy.relativePathFromTreeDocumentId(documentId)

/** Appends [addedPath] to [current] after normalization, ignoring duplicates and overflow. */
internal fun appendWhitelistPath(current: List<String>, addedPath: String): List<String> =
    WhitelistPathPolicy.append(current, addedPath)
