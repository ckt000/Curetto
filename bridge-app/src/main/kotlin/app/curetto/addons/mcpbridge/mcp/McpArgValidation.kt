package app.curetto.addons.mcpbridge.mcp

import java.time.LocalDate
import java.time.format.DateTimeParseException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** Strict JSON argument extraction and log-summary helpers for [McpDispatcher]. */
internal object McpArgValidation {
    private val DATE_PATTERN = Regex("""\d{4}-\d{2}-\d{2}""")

    /** Returns the string value only for actual JSON string primitives. */
    fun JsonElement?.strictString(): String? {
        val primitive = this as? JsonPrimitive ?: return null
        if (primitive is JsonNull || !primitive.isString) return null
        return primitive.content
    }

    /** Returns an Int only for unquoted JSON integer primitives. */
    fun JsonElement?.strictInt(): Int? {
        val primitive = this as? JsonPrimitive ?: return null
        if (primitive is JsonNull || primitive.isString) return null
        val longValue = primitive.longOrNull ?: return null
        return if (longValue in Int.MIN_VALUE..Int.MAX_VALUE) longValue.toInt() else null
    }

    /** Returns a Long only for unquoted JSON integer primitives. */
    fun JsonElement?.strictLong(): Long? {
        val primitive = this as? JsonPrimitive ?: return null
        if (primitive is JsonNull || primitive.isString) return null
        return primitive.longOrNull
    }

    /** Returns a Boolean only for unquoted JSON boolean primitives. */
    fun JsonElement?.strictBoolean(): Boolean? {
        val primitive = this as? JsonPrimitive ?: return null
        if (primitive is JsonNull || primitive.isString) return null
        return primitive.booleanOrNull
    }

    fun JsonElement?.primitiveContent(): String? {
        val primitive = this as? JsonPrimitive ?: return null
        if (primitive is JsonNull) return null
        return primitive.contentOrNull
    }

    fun parseIsoDateOrNull(value: String): LocalDate? {
        if (!DATE_PATTERN.matches(value)) return null
        return try {
            LocalDate.parse(value)
        } catch (_: DateTimeParseException) {
            null
        }
    }

    fun isValidUpsertItem(item: JsonObject): Boolean {
        val fingerprint = item["trackFingerprint"].strictString()
        val titleSortKey = item["titleSortKey"].strictString()
        val artistSortKey = item["artistSortKey"].strictString()
        val hasSortKey = !titleSortKey.isNullOrBlank() || !artistSortKey.isNullOrBlank()
        return !fingerprint.isNullOrBlank() && hasSortKey
    }

    fun playbackErrorSummary(json: Json, text: String): String? = runCatching {
        val obj = json.parseToJsonElement(text) as? JsonObject
        val errorElement = obj?.get("error") ?: return@runCatching null
        errorElement.primitiveContent()?.takeIf { it.isNotBlank() } ?: "Playback stats error"
    }.getOrNull()

    fun statsSummary(json: Json, rangeLabel: String, text: String): String = runCatching {
        val obj = json.parseToJsonElement(text) as JsonObject
        val totalPlays = obj["totalValidPlays"].primitiveContent()
        if (totalPlays == null) "Stats $rangeLabel" else "Stats $rangeLabel ($totalPlays plays)"
    }.getOrDefault("Stats $rangeLabel")

    fun missingSummary(json: Json, text: String): String = runCatching {
        val obj = json.parseToJsonElement(text) as JsonObject
        val total = obj["totalMissing"].primitiveContent() ?: "?"
        val returned = (obj["items"] as? JsonArray)?.size ?: 0
        val hasMore = obj["hasMore"].strictBoolean()
        val pagination = when (hasMore) {
            true -> ", more remaining"
            false -> ", all returned"
            null -> ""
        }
        "Missing $total, returned $returned$pagination"
    }.getOrDefault("Loaded missing sort keys")

    fun parseUpsertCounts(json: Json, text: String): Pair<Int, Int>? = runCatching {
        val obj = json.parseToJsonElement(text) as JsonObject
        val updated = obj["updatedCount"].intOrNullFallback() ?: 0
        val notFound = obj["notFoundCount"].intOrNullFallback() ?: 0
        updated to notFound
    }.getOrNull()

    private fun JsonElement?.intOrNullFallback(): Int? =
        (this as? JsonPrimitive)?.takeUnless { it is JsonNull }?.intOrNull
}
