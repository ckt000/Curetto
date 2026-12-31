package app.curetto.addons.mcpbridge.mcp

import app.curetto.addons.mcpbridge.data.McpLogBus
import app.curetto.addons.mcpbridge.data.SortKeyIpcGateway
import app.curetto.addons.mcpbridge.mcp.McpArgValidation.isPresentNonNull
import app.curetto.addons.mcpbridge.mcp.McpArgValidation.isValidRequestId
import app.curetto.addons.mcpbridge.mcp.McpArgValidation.isValidUpsertItem
import app.curetto.addons.mcpbridge.mcp.McpArgValidation.missingSummary
import app.curetto.addons.mcpbridge.mcp.McpArgValidation.parseIsoDateOrNull
import app.curetto.addons.mcpbridge.mcp.McpArgValidation.parseUpsertCounts
import app.curetto.addons.mcpbridge.mcp.McpArgValidation.statsSummary
import app.curetto.addons.mcpbridge.mcp.McpArgValidation.strictBoolean
import app.curetto.addons.mcpbridge.mcp.McpArgValidation.strictInt
import app.curetto.addons.mcpbridge.mcp.McpArgValidation.strictLong
import app.curetto.addons.mcpbridge.mcp.McpArgValidation.strictString
import java.nio.charset.StandardCharsets
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * Stateless JSON-RPC 2.0 / MCP (2026-07-28) dispatcher for Streamable HTTP.
 *
 * Tool schemas live in [McpToolSchemas] and strict argument validation lives in [McpArgValidation].
 */
class McpDispatcher(private val ipcClient: SortKeyIpcGateway) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun handle(
        body: String,
        mcpMethodHeader: String? = null,
        mcpNameHeader: String? = null,
        protocolVersionHeader: String? = null
    ): McpDispatchResponse {
        val root = try {
            if (exceedsMaxNestingDepth(body)) {
                return errorResponse(null, -32700, "Parse error")
            }
            json.parseToJsonElement(body)
        } catch (_: Exception) {
            return errorResponse(null, -32700, "Parse error")
        }
        return when (root) {
            is JsonObject -> handleObject(
                obj = root,
                mcpMethodHeader = mcpMethodHeader,
                mcpNameHeader = mcpNameHeader,
                protocolVersionHeader = protocolVersionHeader
            )
            // MCP 2026-07-28 removes JSON-RPC batching.
            is JsonArray -> errorResponse(null, -32600, "Batch requests are not supported")
            else -> errorResponse(null, -32600, "Invalid Request")
        }
    }

    private fun handleObject(
        obj: JsonObject,
        mcpMethodHeader: String?,
        mcpNameHeader: String?,
        protocolVersionHeader: String?
    ): McpDispatchResponse {
        if (obj["jsonrpc"].strictString() != "2.0") {
            return errorResponse(null, -32600, "Invalid Request")
        }
        val id = obj["id"]
        val isNotification = id == null || id is JsonNull
        if (!isNotification && !id.isValidRequestId()) {
            return errorResponse(null, -32600, "Invalid Request")
        }
        val method = obj["method"].strictString()
        if (method.isNullOrBlank()) {
            return errorResponse(if (isNotification) null else id, -32600, "Invalid Request")
        }
        if (isNotification) return McpDispatchResponse(202, null)

        val methodHeader = mcpMethodHeader?.trim().orEmpty()
        if (methodHeader.isEmpty() || methodHeader != method) {
            return headerMismatch(id, "Mcp-Method header does not match JSON-RPC method")
        }
        val params = obj["params"] as? JsonObject
            ?: return errorResponse(id, -32602, "params must be an object")
        val meta = params["_meta"] as? JsonObject
            ?: return headerMismatch(
                id,
                "Missing params._meta; MCP-Protocol-Version cannot be validated"
            )
        val bodyProtocolVersion = meta[META_PROTOCOL_VERSION].strictString()
        val headerProtocolVersion = protocolVersionHeader?.trim().orEmpty()
        if (headerProtocolVersion.isEmpty() ||
            bodyProtocolVersion.isNullOrBlank() ||
            headerProtocolVersion != bodyProtocolVersion
        ) {
            return headerMismatch(
                id,
                "MCP-Protocol-Version header does not match params._meta[$META_PROTOCOL_VERSION]"
            )
        }
        if (bodyProtocolVersion != PROTOCOL_VERSION) {
            return unsupportedProtocolVersion(id, bodyProtocolVersion)
        }
        if (meta[META_CLIENT_CAPABILITIES] !is JsonObject) {
            return errorResponse(
                id,
                -32602,
                "Missing required $META_CLIENT_CAPABILITIES in params._meta"
            )
        }
        if (method == METHOD_TOOLS_CALL) {
            val toolName = params["name"].strictString()
            val nameHeader = mcpNameHeader?.trim().orEmpty()
            if (nameHeader.isEmpty() || nameHeader != toolName) {
                return headerMismatch(id, "Mcp-Name header does not match requested tool name")
            }
        }
        return when (method) {
            METHOD_SERVER_DISCOVER -> successResponse(id, McpToolSchemas.discoverResult())
            METHOD_TOOLS_LIST -> successResponse(id, McpToolSchemas.toolsListResult())
            METHOD_TOOLS_CALL -> when (val outcome = callTool(params)) {
                is ToolCallOutcome.Result -> successResponse(id, outcome.value)
                is ToolCallOutcome.ProtocolError ->
                    errorResponse(id, outcome.code, outcome.message, statusCode = 200)
            }
            else -> errorResponse(id, -32601, "Method not found: $method", statusCode = 404)
        }
    }

    private fun callTool(params: JsonObject): ToolCallOutcome {
        val name = params["name"].strictString()
            ?: return ToolCallOutcome.ProtocolError(-32602, "Missing tool name")
        val rawArguments = params["arguments"]
        val arguments = when (rawArguments) {
            null -> JsonObject(emptyMap())
            is JsonObject -> rawArguments
            else -> return ToolCallOutcome.ProtocolError(-32602, "arguments must be an object")
        }
        return when (name) {
            TOOL_GET_MISSING_SORT_KEYS -> callGetMissingSortKeys(arguments)
            TOOL_SEARCH_TRACKS -> callSearchTracks(arguments)
            TOOL_UPSERT_SORT_KEYS -> callUpsertSortKeys(arguments)
            TOOL_GET_PLAYBACK_STATS -> callGetPlaybackStats(arguments)
            else -> ToolCallOutcome.ProtocolError(-32602, "Unknown tool: $name")
        }
    }

    private fun callGetMissingSortKeys(arguments: JsonObject): ToolCallOutcome {
        val limit = arguments["limit"]?.let { elem ->
            elem.strictInt()
                ?: return ToolCallOutcome.ProtocolError(-32602, "limit must be an integer")
        }?.coerceIn(1, 200) ?: DEFAULT_LIMIT
        val offset = arguments["offset"]?.let { elem ->
            elem.strictInt()
                ?: return ToolCallOutcome.ProtocolError(-32602, "offset must be an integer")
        }?.coerceAtLeast(0) ?: 0
        val includeAlreadySorted = arguments["includeAlreadySorted"]?.let { elem ->
            elem.strictBoolean()
                ?: return ToolCallOutcome.ProtocolError(
                    -32602,
                    "includeAlreadySorted must be a boolean"
                )
        } ?: false
        val includeExcluded = arguments["includeExcluded"]?.let { elem ->
            elem.strictBoolean()
                ?: return ToolCallOutcome.ProtocolError(
                    -32602,
                    "includeExcluded must be a boolean"
                )
        } ?: false
        val cursorElement = arguments["cursor"]
        val cursor = when {
            cursorElement == null || cursorElement is JsonNull -> null
            else -> {
                val raw = cursorElement.strictString()
                    ?: return ToolCallOutcome.ProtocolError(-32602, "cursor must be a string")
                val trimmed = raw.trim()
                if (trimmed.isEmpty()) {
                    return ToolCallOutcome.ProtocolError(-32602, "cursor must not be blank")
                }
                if (trimmed.length > MAX_CURSOR_LENGTH) {
                    return ToolCallOutcome.ProtocolError(
                        -32602,
                        "cursor exceeds maximum length of $MAX_CURSOR_LENGTH characters"
                    )
                }
                trimmed
            }
        }
        if (cursor != null && offset > 0) {
            return ToolCallOutcome.ProtocolError(
                -32602,
                "Provide either cursor or offset, not both"
            )
        }
        return ipcClient.getMissingSortKeys(
            limit = limit,
            offset = offset,
            includeAlreadySorted = includeAlreadySorted,
            includeExcluded = includeExcluded,
            cursor = cursor
        ).fold(
            onSuccess = { jsonText ->
                val element = parseProviderJson(jsonText)
                val errorMessage = providerErrorMessage(element)
                when {
                    errorMessage != null ->
                        recordAndReturnMessageError(TOOL_GET_MISSING_SORT_KEYS, errorMessage)
                    element !is JsonObject ->
                        recordAndReturnMessageError(
                            TOOL_GET_MISSING_SORT_KEYS,
                            INVALID_PROVIDER_RESPONSE_MESSAGE
                        )
                    else -> {
                        McpLogBus.record(
                            toolName = TOOL_GET_MISSING_SORT_KEYS,
                            summary = missingSummary(json, jsonText)
                        )
                        ToolCallOutcome.Result(toolResult(jsonText, isError = false))
                    }
                }
            },
            onFailure = { error -> recordAndReturnError(TOOL_GET_MISSING_SORT_KEYS, error) }
        )
    }

    private fun callSearchTracks(arguments: JsonObject): ToolCallOutcome {
        val query = arguments["query"].strictString()
            ?: return ToolCallOutcome.ProtocolError(-32602, "query is required")
        if (query.length > MAX_QUERY_LENGTH) {
            return ToolCallOutcome.ProtocolError(
                -32602,
                "query exceeds maximum length of $MAX_QUERY_LENGTH characters"
            )
        }
        val limit = arguments["limit"]?.let { elem ->
            elem.strictInt()
                ?: return ToolCallOutcome.ProtocolError(-32602, "limit must be an integer")
        }?.coerceIn(1, McpToolSchemas.MAX_SEARCH_LIMIT) ?: McpToolSchemas.DEFAULT_SEARCH_LIMIT
        val includeExcluded = arguments["includeExcluded"]?.let { elem ->
            elem.strictBoolean()
                ?: return ToolCallOutcome.ProtocolError(
                    -32602,
                    "includeExcluded must be a boolean"
                )
        } ?: false
        return ipcClient.searchTracks(query, limit, includeExcluded).fold(
            onSuccess = { jsonText ->
                val element = parseProviderJson(jsonText)
                val errorMessage = providerErrorMessage(element)
                when {
                    errorMessage != null ->
                        recordAndReturnMessageError(TOOL_SEARCH_TRACKS, errorMessage)
                    element !is JsonArray ->
                        recordAndReturnMessageError(
                            TOOL_SEARCH_TRACKS,
                            UNEXPECTED_SEARCH_RESPONSE_MESSAGE
                        )
                    else -> {
                        McpLogBus.record(
                            toolName = TOOL_SEARCH_TRACKS,
                            summary = "Search \"${query.take(30)}\""
                        )
                        ToolCallOutcome.Result(toolResult(jsonText, isError = false))
                    }
                }
            },
            onFailure = { error -> recordAndReturnError(TOOL_SEARCH_TRACKS, error) }
        )
    }

    private fun callUpsertSortKeys(arguments: JsonObject): ToolCallOutcome {
        val items = arguments["items"] as? JsonArray
            ?: return ToolCallOutcome.ProtocolError(-32602, "items is required")
        if (items.isEmpty()) {
            return ToolCallOutcome.ProtocolError(-32602, "items must not be empty")
        }
        if (items.size > MAX_UPSERT_ITEMS) {
            return ToolCallOutcome.ProtocolError(
                -32602,
                "items exceeds maximum batch size of $MAX_UPSERT_ITEMS"
            )
        }
        val sanitizedItems = ArrayList<JsonElement>(items.size)
        for (element in items) {
            val item = element as? JsonObject
            if (item == null || !isValidUpsertItem(item)) {
                return ToolCallOutcome.ProtocolError(-32602, INVALID_UPSERT_ITEM_MESSAGE)
            }
            sanitizedItems.add(sanitizedUpsertItem(item))
        }
        val payload = JsonArray(sanitizedItems).toString()
        if (payload.toByteArray(StandardCharsets.UTF_8).size > MAX_UPSERT_PAYLOAD_BYTES) {
            return ToolCallOutcome.ProtocolError(
                -32602,
                "items payload exceeds maximum size of $MAX_UPSERT_PAYLOAD_BYTES bytes"
            )
        }
        return ipcClient.upsertSortKeys(payload).fold(
            onSuccess = { jsonText ->
                val element = parseProviderJson(jsonText)
                val errorMessage = providerErrorMessage(element)
                when {
                    errorMessage != null ->
                        recordAndReturnMessageError(TOOL_UPSERT_SORT_KEYS, errorMessage)
                    element !is JsonObject ->
                        recordAndReturnMessageError(
                            TOOL_UPSERT_SORT_KEYS,
                            INVALID_PROVIDER_RESPONSE_MESSAGE
                        )
                    else -> {
                        val counts = parseUpsertCounts(json, jsonText)
                        val updated = counts?.first ?: 0
                        val notFound = counts?.second ?: 0
                        McpLogBus.record(
                            toolName = TOOL_UPSERT_SORT_KEYS,
                            summary = "Updated $updated, not found $notFound",
                            updatedCount = updated
                        )
                        ToolCallOutcome.Result(toolResult(jsonText, isError = false))
                    }
                }
            },
            onFailure = { error -> recordAndReturnError(TOOL_UPSERT_SORT_KEYS, error) }
        )
    }

    /** Rebuilds one item from the schema's known keys so unknown fields never reach the host. */
    private fun sanitizedUpsertItem(item: JsonObject): JsonObject = buildJsonObject {
        item["trackFingerprint"].strictString()?.trim()?.let { put("trackFingerprint", it) }
        item["semanticKey"].strictString()?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { put("semanticKey", it) }
        item["titleSortKey"].strictString()?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { put("titleSortKey", it) }
        item["artistSortKey"].strictString()?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { put("artistSortKey", it) }
    }

    /** Returns whether [body] nests containers deeper than the recursive parser tolerates. */
    private fun exceedsMaxNestingDepth(body: String): Boolean {
        var depth = 0
        var inString = false
        var escaped = false
        for (char in body) {
            if (inString) {
                when {
                    escaped -> escaped = false
                    char == '\\' -> escaped = true
                    char == '"' -> inString = false
                }
                continue
            }
            when (char) {
                '"' -> inString = true
                '{', '[' -> {
                    depth += 1
                    if (depth > MAX_JSON_DEPTH) return true
                }
                '}', ']' -> depth -= 1
            }
        }
        return false
    }

    private fun callGetPlaybackStats(arguments: JsonObject): ToolCallOutcome {
        val hasDateRange = arguments["startDate"].isPresentNonNull() ||
            arguments["endDate"].isPresentNonNull()
        val hasMsRange = arguments["startMs"].isPresentNonNull() ||
            arguments["endMs"].isPresentNonNull()
        if (!hasDateRange && !hasMsRange) {
            return ToolCallOutcome.ProtocolError(
                -32602,
                "Provide either startDate/endDate or startMs/endMs"
            )
        }
        if (hasDateRange && hasMsRange) {
            return ToolCallOutcome.ProtocolError(
                -32602,
                "Provide only one of date range or millisecond range"
            )
        }
        val startDate: String?
        val endDate: String?
        val startMs: Long?
        val endMs: Long?
        val rangeLabel: String
        if (hasDateRange) {
            val startDateRaw = arguments["startDate"].strictString()
            val endDateRaw = arguments["endDate"].strictString()
            if (startDateRaw == null || endDateRaw == null) {
                return ToolCallOutcome.ProtocolError(
                    -32602,
                    "Both startDate and endDate are required"
                )
            }
            val parsedStart = parseIsoDateOrNull(startDateRaw)
                ?: return ToolCallOutcome.ProtocolError(
                    -32602,
                    "startDate must be a valid YYYY-MM-DD date"
                )
            val parsedEnd = parseIsoDateOrNull(endDateRaw)
                ?: return ToolCallOutcome.ProtocolError(
                    -32602,
                    "endDate must be a valid YYYY-MM-DD date"
                )
            if (parsedStart.isAfter(parsedEnd)) {
                return ToolCallOutcome.ProtocolError(-32602, "startDate must not be after endDate")
            }
            startDate = startDateRaw
            endDate = endDateRaw
            startMs = null
            endMs = null
            rangeLabel = "$startDateRaw..$endDateRaw"
        } else {
            val parsedStartMs = arguments["startMs"]?.strictLong()
                ?: return ToolCallOutcome.ProtocolError(
                    -32602,
                    if (!arguments["startMs"].isPresentNonNull()) {
                        "Both startMs and endMs are required"
                    } else {
                        "startMs must be an integer epoch millisecond value"
                    }
                )
            val parsedEndMs = arguments["endMs"]?.strictLong()
                ?: return ToolCallOutcome.ProtocolError(
                    -32602,
                    if (!arguments["endMs"].isPresentNonNull()) {
                        "Both startMs and endMs are required"
                    } else {
                        "endMs must be an integer epoch millisecond value"
                    }
                )
            if (parsedStartMs > parsedEndMs) {
                return ToolCallOutcome.ProtocolError(
                    -32602,
                    "startMs must not be greater than endMs"
                )
            }
            startDate = null
            endDate = null
            startMs = parsedStartMs
            endMs = parsedEndMs
            rangeLabel = "$parsedStartMs..$parsedEndMs"
        }
        val topLimit = arguments["topLimit"]?.let { elem ->
            elem.strictInt()
                ?: return ToolCallOutcome.ProtocolError(-32602, "topLimit must be an integer")
        }?.coerceIn(1, McpToolSchemas.MAX_TOP_LIMIT) ?: McpToolSchemas.DEFAULT_TOP_LIMIT
        val includeDaily = arguments["includeDaily"]?.let { elem ->
            elem.strictBoolean()
                ?: return ToolCallOutcome.ProtocolError(-32602, "includeDaily must be a boolean")
        } ?: false
        return ipcClient.getPlaybackStats(
            startDate = startDate,
            endDate = endDate,
            startMs = startMs,
            endMs = endMs,
            topLimit = topLimit,
            includeDaily = includeDaily
        ).fold(
            onSuccess = { jsonText ->
                val element = parseProviderJson(jsonText)
                val errorMessage = providerErrorMessage(element)
                when {
                    errorMessage != null ->
                        recordAndReturnMessageError(TOOL_GET_PLAYBACK_STATS, errorMessage)
                    element !is JsonObject ->
                        recordAndReturnMessageError(
                            TOOL_GET_PLAYBACK_STATS,
                            INVALID_PROVIDER_RESPONSE_MESSAGE
                        )
                    else -> {
                        McpLogBus.record(
                            toolName = TOOL_GET_PLAYBACK_STATS,
                            summary = statsSummary(json, rangeLabel, jsonText)
                        )
                        ToolCallOutcome.Result(toolResult(jsonText, isError = false))
                    }
                }
            },
            onFailure = { error -> recordAndReturnError(TOOL_GET_PLAYBACK_STATS, error) }
        )
    }

    private fun parseProviderJson(jsonText: String): JsonElement? = try {
        json.parseToJsonElement(jsonText)
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun providerErrorMessage(element: JsonElement?): String? {
        val obj = element as? JsonObject ?: return null
        val errorElement = obj["error"] ?: return null
        if (errorElement is JsonNull) return null
        val primitive = errorElement as? JsonPrimitive ?: return null
        return primitive.contentOrNull?.takeIf { it.isNotBlank() }
    }

    private fun recordAndReturnError(toolName: String, error: Throwable): ToolCallOutcome.Result =
        recordAndReturnMessageError(toolName, error.message ?: error.javaClass.simpleName)

    private fun recordAndReturnMessageError(
        toolName: String,
        message: String
    ): ToolCallOutcome.Result {
        McpLogBus.record(toolName = toolName, summary = message, isError = true)
        return ToolCallOutcome.Result(toolResult(message, isError = true))
    }

    private fun toolResult(text: String, isError: Boolean): JsonObject = buildJsonObject {
        put(
            "content",
            buildJsonArray {
                add(
                    buildJsonObject {
                        put("type", "text")
                        put("text", text)
                    }
                )
            }
        )
        if (isError) put("isError", true)
    }

    private fun successResponse(id: JsonElement?, result: JsonObject): McpDispatchResponse =
        McpDispatchResponse(200, successBody(id, result).toString())

    private fun successBody(id: JsonElement?, result: JsonObject): JsonObject = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id ?: JsonNull)
        put(
            "result",
            buildJsonObject {
                put("resultType", RESULT_TYPE_COMPLETE)
                result.forEach { (key, value) -> put(key, value) }
                put("_meta", serverMeta())
            }
        )
    }

    private fun headerMismatch(id: JsonElement?, message: String): McpDispatchResponse =
        errorResponse(id, ERROR_CODE_HEADER_MISMATCH, message, statusCode = 400)

    private fun unsupportedProtocolVersion(
        id: JsonElement?,
        requested: String
    ): McpDispatchResponse {
        val body = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id ?: JsonNull)
            put(
                "error",
                buildJsonObject {
                    put("code", ERROR_CODE_UNSUPPORTED_PROTOCOL_VERSION)
                    put("message", "Unsupported protocol version")
                    put(
                        "data",
                        buildJsonObject {
                            put(
                                "supported",
                                buildJsonArray { add(JsonPrimitive(PROTOCOL_VERSION)) }
                            )
                            put("requested", requested)
                        }
                    )
                }
            )
        }
        return McpDispatchResponse(400, body.toString())
    }

    private fun serverMeta(): JsonObject = buildJsonObject {
        put(
            "io.modelcontextprotocol/serverInfo",
            buildJsonObject {
                put("name", SERVER_NAME)
                put("version", SERVER_VERSION)
            }
        )
    }

    private fun errorResponse(
        id: JsonElement?,
        code: Int,
        message: String,
        statusCode: Int = 400
    ): McpDispatchResponse = McpDispatchResponse(
        statusCode = statusCode,
        body = errorBody(id, code, message).toString()
    )

    private fun errorBody(id: JsonElement?, code: Int, message: String): JsonObject =
        buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id ?: JsonNull)
            put(
                "error",
                buildJsonObject {
                    put("code", code)
                    put("message", message)
                }
            )
        }

    private sealed interface ToolCallOutcome {
        data class Result(val value: JsonObject) : ToolCallOutcome

        data class ProtocolError(val code: Int, val message: String) : ToolCallOutcome
    }

    companion object {
        const val PROTOCOL_VERSION = "2026-07-28"
        const val METHOD_SERVER_DISCOVER = "server/discover"
        const val METHOD_TOOLS_LIST = "tools/list"
        const val METHOD_TOOLS_CALL = "tools/call"
        const val TOOL_GET_MISSING_SORT_KEYS = "get_missing_sort_keys"
        const val TOOL_SEARCH_TRACKS = "search_tracks"
        const val TOOL_UPSERT_SORT_KEYS = "upsert_sort_keys"
        const val TOOL_GET_PLAYBACK_STATS = "get_playback_stats"
        const val META_PROTOCOL_VERSION = "io.modelcontextprotocol/protocolVersion"
        const val META_CLIENT_CAPABILITIES = "io.modelcontextprotocol/clientCapabilities"
        const val RESULT_TYPE_COMPLETE = "complete"
        const val CACHE_TTL_MS = 3_600_000L
        const val CACHE_SCOPE_PUBLIC = "public"
        const val ERROR_CODE_HEADER_MISMATCH = -32020
        const val ERROR_CODE_UNSUPPORTED_PROTOCOL_VERSION = -32022
        const val MAX_UPSERT_ITEMS = McpToolSchemas.MAX_UPSERT_ITEMS
        private const val MAX_JSON_DEPTH = 64
        private const val MAX_QUERY_LENGTH = McpToolSchemas.MAX_QUERY_LENGTH
        private const val MAX_CURSOR_LENGTH = McpToolSchemas.MAX_CURSOR_LENGTH
        private const val MAX_UPSERT_PAYLOAD_BYTES = 256 * 1024
        private const val SERVER_NAME = "curetto-sortkey-bridge"
        private const val SERVER_VERSION = "1.0.0"
        private const val DEFAULT_LIMIT = 50
        private const val INVALID_UPSERT_ITEM_MESSAGE =
            "each item requires a valid trackFingerprint and at least one non-blank " +
                "titleSortKey or artistSortKey within field length limits"
        private const val INVALID_PROVIDER_RESPONSE_MESSAGE =
            "Invalid JSON response from provider"
        private const val UNEXPECTED_SEARCH_RESPONSE_MESSAGE =
            "Unexpected search_tracks response: expected a JSON array"
    }
}
