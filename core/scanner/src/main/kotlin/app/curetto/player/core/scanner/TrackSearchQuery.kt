package app.curetto.player.core.scanner

import java.util.Locale

private val SEARCH_WHITESPACE_REGEX = Regex("\\s+")

internal data class ParsedTrackSearchQuery(
    val ftsMatchQuery: String,
    val shortLike1: String,
    val shortLike2: String
)

internal fun parseTrackSearchQuery(rawQuery: String): ParsedTrackSearchQuery {
    val trimmed = rawQuery.trim()
    if (trimmed.isEmpty()) return ParsedTrackSearchQuery("", "", "")
    val seen = HashSet<String>()
    val ftsTokens = ArrayList<String>()
    val shortTokens = ArrayList<String>(2)
    for (token in trimmed.split(SEARCH_WHITESPACE_REGEX)) {
        if (token.isBlank()) continue
        if (!seen.add(token.lowercase(Locale.ROOT))) continue
        if (token.length >= 3) {
            ftsTokens.add("\"${token.replace("\"", "\"\"")}\"")
        } else if (shortTokens.size < 2) {
            shortTokens.add(escapeLikeQuery(token))
        }
    }
    return ParsedTrackSearchQuery(
        ftsMatchQuery = ftsTokens.joinToString(separator = " "),
        shortLike1 = shortTokens.getOrElse(0) { "" },
        shortLike2 = shortTokens.getOrElse(1) { "" }
    )
}

internal fun escapeLikeQuery(query: String): String = buildString(query.length) {
    for (char in query) {
        when (char) {
            '\\', '%', '_' -> {
                append('\\')
                append(char)
            }
            else -> append(char)
        }
    }
}
