package app.curetto.addons.mcpbridge.mcp

import app.curetto.addons.mcpbridge.SORT_KEY_INSTRUCTIONS
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Static MCP discovery metadata and JSON Schema definitions for Bridge tools. */
internal object McpToolSchemas {
    const val DEFAULT_SEARCH_LIMIT = 30
    const val MAX_SEARCH_LIMIT = 200
    const val DEFAULT_TOP_LIMIT = 10
    const val MAX_TOP_LIMIT = 50
    const val MAX_UPSERT_ITEMS = 200
    const val MAX_QUERY_LENGTH = 200
    const val MAX_CURSOR_LENGTH = 2048

    fun discoverResult(): JsonObject = buildJsonObject {
        put(
            "supportedVersions",
            buildJsonArray {
                add(JsonPrimitive(McpDispatcher.PROTOCOL_VERSION))
            }
        )
        put(
            "capabilities",
            buildJsonObject {
                put(
                    "tools",
                    buildJsonObject {
                        put("listChanged", false)
                    }
                )
            }
        )
        put("instructions", SORT_KEY_INSTRUCTIONS)
        put("ttlMs", JsonPrimitive(McpDispatcher.CACHE_TTL_MS))
        put("cacheScope", McpDispatcher.CACHE_SCOPE_PUBLIC)
    }

    fun toolsListResult(): JsonObject = buildJsonObject {
        put(
            "tools",
            buildJsonArray {
                add(getMissingSortKeysTool())
                add(searchTracksTool())
                add(upsertSortKeysTool())
                add(getPlaybackStatsTool())
            }
        )
        put("ttlMs", JsonPrimitive(McpDispatcher.CACHE_TTL_MS))
        put("cacheScope", McpDispatcher.CACHE_SCOPE_PUBLIC)
    }

    private fun getMissingSortKeysTool(): JsonObject = buildJsonObject {
        put("name", McpDispatcher.TOOL_GET_MISSING_SORT_KEYS)
        put(
            "description",
            """
                List tracks missing a title sort key with pagination:
                visible tracks (unless includeExcluded=true) where
                needsSortKey=true or currentSortKey is null/empty,
                usually Kanji titles without a reading. Items include
                trackFingerprint, currentSortKey, and
                currentArtistSortKey. Pass nextCursor as cursor when
                paging while upserting (avoid combining cursor with
                offset > 0). Upsert a non-blank titleSortKey to clear
                missing state; artistSortKey alone does not. Set
                includeAlreadySorted=true to list all tracks.
            """.trimIndent().replace("\n", " ")
        )
        put(
            "inputSchema",
            objectSchema(
                properties = buildJsonObject {
                    put(
                        "limit",
                        integerProperty(
                            description = "Page size, default 50, max 200",
                            defaultValue = 50,
                            minimum = 1,
                            maximum = 200
                        )
                    )
                    put(
                        "offset",
                        integerProperty(
                            description = "Pagination offset, default 0 " +
                                "(do not combine offset > 0 with cursor)",
                            defaultValue = 0,
                            minimum = 0,
                            maximum = null
                        )
                    )
                    put(
                        "cursor",
                        stringProperty(
                            description = "Opaque pagination cursor returned as nextCursor; " +
                                "recommended when paging while upserting",
                            maxLength = MAX_CURSOR_LENGTH
                        )
                    )
                    put(
                        "includeAlreadySorted",
                        booleanProperty(
                            description = "When true, include tracks that already have sort keys",
                            defaultValue = false
                        )
                    )
                    put(
                        "includeExcluded",
                        booleanProperty(
                            description = "When true, include hidden/excluded tracks " +
                                "(default only visible tracks)",
                            defaultValue = false
                        )
                    )
                }
            )
        )
    }

    private fun searchTracksTool(): JsonObject = buildJsonObject {
        put("name", McpDispatcher.TOOL_SEARCH_TRACKS)
        put(
            "description",
            """
                Search tracks using hybrid FTS5 (trigram) and short-token
                matching across title, album, fileName, artists,
                albumArtists, and sort keys. Space-separated tokens act as
                AND. Returns up to limit matches (default 30, max 200) with
                their current sort keys; set includeExcluded=true to include
                hidden/excluded tracks.
            """.trimIndent().replace("\n", " ")
        )
        put(
            "inputSchema",
            objectSchema(
                properties = buildJsonObject {
                    put("query", stringProperty("Search keyword", maxLength = MAX_QUERY_LENGTH))
                    put(
                        "limit",
                        integerProperty(
                            description = "Max results to return, default 30, max 200",
                            defaultValue = DEFAULT_SEARCH_LIMIT,
                            minimum = 1,
                            maximum = MAX_SEARCH_LIMIT
                        )
                    )
                    put(
                        "includeExcluded",
                        booleanProperty(
                            description = "When true, include hidden/excluded tracks " +
                                "(default only visible tracks)",
                            defaultValue = false
                        )
                    )
                },
                required = listOf("query")
            )
        )
    }

    private fun upsertSortKeysTool(): JsonObject = buildJsonObject {
        put("name", McpDispatcher.TOOL_UPSERT_SORT_KEYS)
        put(
            "description",
            """
                Persist sort keys and sync them to the library (matches
                trackFingerprint first, then semanticKey). Provide a
                non-blank titleSortKey to clear missing state;
                artistSortKey is optional. Use official full-width
                Hiragana for Japanese Kanji/ateji
                (e.g. 「涙×」->「なみだじゃない」); do not transliterate
                pure English titles.
            """.trimIndent().replace("\n", " ")
        )
        put(
            "inputSchema",
            objectSchema(
                properties = buildJsonObject {
                    put(
                        "items",
                        buildJsonObject {
                            put("type", "array")
                            put("minItems", 1)
                            put("maxItems", MAX_UPSERT_ITEMS)
                            put(
                                "description",
                                "Each item requires trackFingerprint and a non-blank " +
                                    "titleSortKey and/or artistSortKey"
                            )
                            put("items", upsertItemSchema())
                        }
                    )
                },
                required = listOf("items")
            )
        )
    }

    private fun getPlaybackStatsTool(): JsonObject = buildJsonObject {
        put("name", McpDispatcher.TOOL_GET_PLAYBACK_STATS)
        put(
            "description",
            """
                Query playback stats for a local date range
                (startDate/endDate) or Unix epoch-ms range
                (startMs/endMs); provide exactly one pair. Returns
                totals, top tracks, top artists, top albums, and an
                optional daily breakdown.
            """.trimIndent().replace("\n", " ")
        )
        put(
            "inputSchema",
            objectSchema(
                properties = buildJsonObject {
                    put(
                        "startDate",
                        stringProperty(
                            "Inclusive start date (YYYY-MM-DD, local device timezone); " +
                                "pair with endDate"
                        )
                    )
                    put(
                        "endDate",
                        stringProperty(
                            "Inclusive end date (YYYY-MM-DD, local device timezone); " +
                                "pair with startDate"
                        )
                    )
                    put(
                        "startMs",
                        optionalIntegerProperty(
                            "Inclusive start Unix epoch milliseconds; pair with endMs"
                        )
                    )
                    put(
                        "endMs",
                        optionalIntegerProperty(
                            "Inclusive end Unix epoch milliseconds; pair with startMs"
                        )
                    )
                    put(
                        "topLimit",
                        integerProperty(
                            description = "Number of top tracks/artists/albums to return, " +
                                "default 10, max 50",
                            defaultValue = DEFAULT_TOP_LIMIT,
                            minimum = 1,
                            maximum = MAX_TOP_LIMIT
                        )
                    )
                    put(
                        "includeDaily",
                        booleanProperty(
                            description = "When true, include a per-day summary array named daily",
                            defaultValue = false
                        )
                    )
                },
                required = emptyList()
            )
        )
    }

    private fun upsertItemSchema(): JsonObject = objectSchema(
        properties = buildJsonObject {
            put("trackFingerprint", stringProperty("Track audio fingerprint"))
            put("semanticKey", stringProperty("Track semantic key (optional fallback match)"))
            put(
                "titleSortKey",
                stringProperty(
                    "Title sort key (e.g. full-width Hiragana reading); non-blank " +
                        "clears missing state"
                )
            )
            put(
                "artistSortKey",
                stringProperty("Artist sort key (optional); does not clear missing state")
            )
        },
        required = listOf("trackFingerprint")
    )

    private fun objectSchema(
        properties: JsonObject,
        required: List<String> = emptyList()
    ): JsonObject = buildJsonObject {
        put("type", "object")
        put("properties", properties)
        if (required.isNotEmpty()) {
            put("required", JsonArray(required.map { JsonPrimitive(it) }))
        }
        put("additionalProperties", false)
    }

    private fun stringProperty(description: String, maxLength: Int? = null): JsonObject =
        buildJsonObject {
            put("type", "string")
            put("description", description)
            if (maxLength != null) put("maxLength", maxLength)
        }

    private fun booleanProperty(description: String, defaultValue: Boolean): JsonObject =
        buildJsonObject {
            put("type", "boolean")
            put("description", description)
            put("default", defaultValue)
        }

    private fun integerProperty(
        description: String,
        defaultValue: Int,
        minimum: Int,
        maximum: Int?
    ): JsonObject = buildJsonObject {
        put("type", "integer")
        put("description", description)
        put("default", defaultValue)
        put("minimum", minimum)
        if (maximum != null) put("maximum", maximum)
    }

    private fun optionalIntegerProperty(description: String): JsonObject = buildJsonObject {
        put("type", "integer")
        put("description", description)
    }
}
