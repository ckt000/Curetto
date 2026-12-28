package app.curetto.addons.mcpbridge.mcp

/** HTTP response returned by the stateless Streamable HTTP MCP dispatcher. */
data class McpDispatchResponse(
    val statusCode: Int,
    val body: String?,
    val contentType: String? = "application/json; charset=utf-8"
)
