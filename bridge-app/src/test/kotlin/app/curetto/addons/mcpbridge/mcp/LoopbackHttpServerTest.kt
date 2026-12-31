package app.curetto.addons.mcpbridge.mcp

import app.curetto.addons.mcpbridge.data.SortKeyIpcGateway
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LoopbackHttpServerTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val discoverBody =
        """{"jsonrpc":"2.0","id":1,"method":"server/discover","params":{"_meta":{""" +
            """"io.modelcontextprotocol/protocolVersion":"2026-07-28",""" +
            """"io.modelcontextprotocol/clientCapabilities":{}}}}"""
    private val toolCallBody =
        """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{""" +
            """"name":"search_tracks","arguments":{"query":"x"},"_meta":{""" +
            """"io.modelcontextprotocol/protocolVersion":"2026-07-28",""" +
            """"io.modelcontextprotocol/clientCapabilities":{}}}}"""

    @Test
    fun bindsLoopbackAndServesUnauthenticatedHealth() {
        withServer { server, callbackCount ->
            val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
            assertEquals(loopback, server.boundAddress)
            assertTrue(server.boundPort > 0)

            val response = send(
                server,
                "GET /health HTTP/1.1\r\n" +
                    "Host: 127.0.0.1\r\n" +
                    "Connection: close\r\n\r\n"
            )
            assertEquals(200, response.status)
            assertEquals("""{"ok":true}""", response.body)
            assertEquals(0, callbackCount.get())
        }
    }

    @Test
    fun enforcesMethodsAuthenticationRoutingHeadersHostOriginAndFraming() {
        withServer { server, callbackCount ->
            val getMcp = send(
                server,
                "GET /mcp HTTP/1.1\r\n" +
                    "Host: 127.0.0.1\r\n" +
                    "Connection: close\r\n\r\n"
            )
            assertEquals(405, getMcp.status)

            val deleteMcp = send(
                server,
                "DELETE /mcp HTTP/1.1\r\n" +
                    "Host: 127.0.0.1\r\n" +
                    "Authorization: Bearer $TOKEN\r\n" +
                    "Connection: close\r\n\r\n"
            )
            assertEquals(405, deleteMcp.status)

            val badHost = send(
                server,
                "GET /health HTTP/1.1\r\n" +
                    "Host: evil.example\r\n" +
                    "Connection: close\r\n\r\n"
            )
            assertEquals(403, badHost.status)

            val badOrigin = send(
                server,
                "POST /mcp HTTP/1.1\r\n" +
                    "Host: 127.0.0.1\r\n" +
                    "Origin: https://evil.example\r\n" +
                    "Authorization: Bearer $TOKEN\r\n" +
                    "Mcp-Method: tools/list\r\n" +
                    "MCP-Protocol-Version: 2026-07-28\r\n" +
                    "Content-Length: 2\r\n" +
                    "Connection: close\r\n\r\n{}"
            )
            assertEquals(403, badOrigin.status)

            val wrongToken = send(
                server,
                postRequest(
                    token = "wrong-token",
                    mcpMethod = "server/discover",
                    body = discoverBody
                )
            )
            assertEquals(401, wrongToken.status)
            assertEquals("Bearer", wrongToken.headers["www-authenticate"])

            val missingMcpMethod = send(
                server,
                postRequest(
                    token = TOKEN,
                    mcpMethod = null,
                    body = discoverBody
                )
            )
            assertEquals(400, missingMcpMethod.status)
            assertEquals(-32020, errorCode(missingMcpMethod.body))

            val missingMcpName = send(
                server,
                postRequest(
                    token = TOKEN,
                    mcpMethod = "tools/call",
                    mcpName = null,
                    body = toolCallBody
                )
            )
            assertEquals(400, missingMcpName.status)
            assertEquals(-32020, errorCode(missingMcpName.body))

            val missingProtocolVersion = send(
                server,
                postRequest(
                    token = TOKEN,
                    mcpMethod = "server/discover",
                    body = discoverBody,
                    protocolVersion = null
                )
            )
            assertEquals(400, missingProtocolVersion.status)
            assertEquals(-32020, errorCode(missingProtocolVersion.body))

            val unsupportedProtocolVersion = send(
                server,
                postRequest(
                    token = TOKEN,
                    mcpMethod = "server/discover",
                    body = discoverBody.replace("2026-07-28", "2025-03-26"),
                    protocolVersion = "2025-03-26"
                )
            )
            assertEquals(400, unsupportedProtocolVersion.status)
            assertEquals(-32022, errorCode(unsupportedProtocolVersion.body))

            val unknownMethod = send(
                server,
                postRequest(
                    token = TOKEN,
                    mcpMethod = "ping",
                    body = discoverBody.replace("server/discover", "ping")
                )
            )
            assertEquals(404, unknownMethod.status)
            assertEquals(-32601, errorCode(unknownMethod.body))

            val missingContentLength = send(
                server,
                "POST /mcp HTTP/1.1\r\n" +
                    "Host: 127.0.0.1\r\n" +
                    "Authorization: Bearer $TOKEN\r\n" +
                    "Mcp-Method: tools/list\r\n" +
                    "MCP-Protocol-Version: 2026-07-28\r\n" +
                    "Content-Type: application/json\r\n" +
                    "Connection: close\r\n\r\n"
            )
            assertEquals(411, missingContentLength.status)

            val missingHost = send(
                server,
                "GET /health HTTP/1.1\r\n" +
                    "Connection: close\r\n\r\n"
            )
            assertEquals(403, missingHost.status)

            val dualFraming = send(
                server,
                "POST /mcp HTTP/1.1\r\n" +
                    "Host: 127.0.0.1\r\n" +
                    "Authorization: Bearer $TOKEN\r\n" +
                    "Mcp-Method: tools/list\r\n" +
                    "MCP-Protocol-Version: 2026-07-28\r\n" +
                    "Content-Type: application/json\r\n" +
                    "Transfer-Encoding: chunked\r\n" +
                    "Content-Length: 2\r\n" +
                    "Connection: close\r\n\r\n{}"
            )
            assertEquals(400, dualFraming.status)

            val oversized = send(
                server,
                "POST /mcp HTTP/1.1\r\n" +
                    "Host: 127.0.0.1\r\n" +
                    "Authorization: Bearer $TOKEN\r\n" +
                    "Mcp-Method: tools/list\r\n" +
                    "MCP-Protocol-Version: 2026-07-28\r\n" +
                    "Content-Type: application/json\r\n" +
                    "Content-Length: 2097153\r\n" +
                    "Connection: close\r\n\r\n"
            )
            assertEquals(413, oversized.status)
            assertEquals(0, callbackCount.get())
        }
    }

    @Test
    fun handlesServerDiscoverAndNotificationsOverContentLengthAndChunkedBodies() {
        withServer { server, callbackCount ->
            val discoverByLength = send(
                server,
                postRequest(TOKEN, mcpMethod = "server/discover", body = discoverBody)
            )
            assertEquals(200, discoverByLength.status)
            assertEquals(
                "complete",
                json.parseToJsonElement(discoverByLength.body).jsonObject["result"]!!
                    .jsonObject["resultType"]!!.jsonPrimitive.content
            )
            assertEquals(
                "2026-07-28",
                json.parseToJsonElement(discoverByLength.body).jsonObject["result"]!!
                    .jsonObject["supportedVersions"]!!.jsonArray[0].jsonPrimitive.content
            )
            assertEquals(1, callbackCount.get())

            val notificationBody = """{"jsonrpc":"2.0","method":"tools/list"}"""
            val notificationByLength = send(
                server,
                postRequest(TOKEN, mcpMethod = "tools/list", body = notificationBody)
            )
            assertEquals(202, notificationByLength.status)
            assertTrue(notificationByLength.body.isEmpty())
            assertEquals(2, callbackCount.get())

            val chunkedDiscover = send(
                server,
                chunkedPost(TOKEN, mcpMethod = "server/discover", body = discoverBody)
            )
            assertEquals(200, chunkedDiscover.status)
            assertEquals(
                "complete",
                json.parseToJsonElement(chunkedDiscover.body).jsonObject["result"]!!
                    .jsonObject["resultType"]!!.jsonPrimitive.content
            )
            assertEquals(
                "2026-07-28",
                json.parseToJsonElement(chunkedDiscover.body).jsonObject["result"]!!
                    .jsonObject["supportedVersions"]!!.jsonArray[0].jsonPrimitive.content
            )
            assertEquals(3, callbackCount.get())

            val chunkedNotification = send(
                server,
                chunkedPost(TOKEN, mcpMethod = "tools/list", body = notificationBody)
            )
            assertEquals(202, chunkedNotification.status)
            assertTrue(chunkedNotification.body.isEmpty())
            assertEquals(4, callbackCount.get())
        }
    }

    @Test
    fun rejectsMultiByteUtf8HeadersExceedingRawByteLimit() {
        withServer { server, _ ->
            val extraHeaders = buildString {
                for (index in 0 until 12) {
                    append("X-Pad-")
                    append(index)
                    append(": ")
                    append("汉".repeat(2_000))
                    append("\r\n")
                }
            }
            val headerBlock = "Host: 127.0.0.1\r\n" +
                extraHeaders +
                "Connection: close\r\n\r\n"
            val charCount = headerBlock.length
            val rawByteCount = headerBlock.toByteArray(StandardCharsets.UTF_8).size
            assertTrue(charCount < HEADER_BYTE_LIMIT)
            assertTrue(rawByteCount > HEADER_BYTE_LIMIT)

            val response = sendRaw(
                server,
                "GET /health HTTP/1.1\r\n" + headerBlock
            )
            assertEquals(431, response.status)
        }
    }

    @Test
    fun enforcesRawHeaderByteLimitForAsciiHeadersWithinAndOverBoundary() {
        withServer { server, _ ->
            fun headerBlock(lineCount: Int, valueLength: Int): String = buildString {
                append("Host: 127.0.0.1\r\n")
                for (index in 0 until lineCount) {
                    append("X-Pad-")
                    append(index)
                    append(": ")
                    append("a".repeat(valueLength))
                    append("\r\n")
                }
                append("Connection: close\r\n\r\n")
            }

            val withinBlock = headerBlock(lineCount = 5, valueLength = 12_800)
            assertTrue(withinBlock.toByteArray(StandardCharsets.UTF_8).size <= HEADER_BYTE_LIMIT)
            val withinResponse = send(
                server,
                "GET /health HTTP/1.1\r\n" + withinBlock
            )
            assertEquals(200, withinResponse.status)
            assertEquals("""{"ok":true}""", withinResponse.body)

            val overBlock = headerBlock(lineCount = 6, valueLength = 11_000)
            assertTrue(overBlock.toByteArray(StandardCharsets.UTF_8).size > HEADER_BYTE_LIMIT)
            val overResponse = sendRaw(
                server,
                "GET /health HTTP/1.1\r\n" + overBlock
            )
            assertEquals(431, overResponse.status)
        }
    }

    @Test
    fun notifiesRequestStartedBeforeDispatchAfterAuthAndBodyChecks() {
        val startedCount = AtomicInteger(0)
        val validCount = AtomicInteger(0)
        val startedAtSearch = AtomicInteger(-1)
        val trackingGateway = object : SortKeyIpcGateway {
            override fun getMissingSortKeys(
                limit: Int,
                offset: Int,
                includeAlreadySorted: Boolean,
                includeExcluded: Boolean,
                cursor: String?
            ): Result<String> = gateway.getMissingSortKeys(
                limit,
                offset,
                includeAlreadySorted,
                includeExcluded,
                cursor
            )

            override fun searchTracks(
                query: String,
                limit: Int,
                includeExcluded: Boolean
            ): Result<String> {
                startedAtSearch.set(startedCount.get())
                return Result.success("[]")
            }

            override fun upsertSortKeys(itemsJson: String): Result<String> =
                gateway.upsertSortKeys(itemsJson)

            override fun getPlaybackStats(
                startDate: String?,
                endDate: String?,
                startMs: Long?,
                endMs: Long?,
                topLimit: Int,
                includeDaily: Boolean
            ): Result<String> = gateway.getPlaybackStats(
                startDate,
                endDate,
                startMs,
                endMs,
                topLimit,
                includeDaily
            )
        }
        val server = LoopbackHttpServer(
            port = 0,
            bearerToken = TOKEN,
            dispatcher = McpDispatcher(trackingGateway),
            onMcpRequestStarted = { startedCount.incrementAndGet() },
            onValidMcpRequest = { validCount.incrementAndGet() }
        )
        server.start()
        try {
            val valid = send(
                server,
                postRequest(
                    TOKEN,
                    mcpMethod = "tools/call",
                    body = toolCallBody,
                    mcpName = "search_tracks"
                )
            )
            assertEquals(200, valid.status)
            assertEquals(1, startedCount.get())
            assertEquals(1, startedAtSearch.get())
            assertEquals(1, validCount.get())

            val unauthorized = send(
                server,
                postRequest(
                    "bad-token",
                    mcpMethod = "tools/call",
                    body = toolCallBody,
                    mcpName = "search_tracks"
                )
            )
            assertEquals(401, unauthorized.status)
            assertEquals(1, startedCount.get())
            assertEquals(1, validCount.get())

            val missingLength = send(
                server,
                "POST /mcp HTTP/1.1\r\n" +
                    "Host: 127.0.0.1\r\n" +
                    "Authorization: Bearer $TOKEN\r\n" +
                    "Connection: close\r\n\r\n"
            )
            assertEquals(411, missingLength.status)
            assertEquals(1, startedCount.get())
            assertEquals(1, validCount.get())
        } finally {
            server.stop()
        }
    }

    @Test
    fun allowsRepeatedAcceptHeaderAndSetsAllowHeaderOn405() {
        withServer { server, callbackCount ->
            val repeatedAccept = send(
                server,
                "POST /mcp HTTP/1.1\r\n" +
                    "Host: 127.0.0.1\r\n" +
                    "Accept: application/json\r\n" +
                    "Accept: text/event-stream\r\n" +
                    "Authorization: Bearer $TOKEN\r\n" +
                    "Mcp-Method: server/discover\r\n" +
                    "MCP-Protocol-Version: 2026-07-28\r\n" +
                    "Content-Type: application/json\r\n" +
                    "Content-Length: ${discoverBody.toByteArray(StandardCharsets.UTF_8).size}\r\n" +
                    "Connection: close\r\n\r\n" +
                    discoverBody
            )
            assertEquals(200, repeatedAccept.status)
            assertEquals(1, callbackCount.get())

            val postHealth = send(
                server,
                "POST /health HTTP/1.1\r\n" +
                    "Host: 127.0.0.1\r\n" +
                    "Connection: close\r\n\r\n"
            )
            assertEquals(405, postHealth.status)
            assertEquals("GET", postHealth.headers["allow"])

            val getMcp = send(
                server,
                "GET /mcp HTTP/1.1\r\n" +
                    "Host: 127.0.0.1\r\n" +
                    "Connection: close\r\n\r\n"
            )
            assertEquals(405, getMcp.status)
            assertEquals("POST", getMcp.headers["allow"])
        }
    }

    @Test
    fun rejectsMalformedHostOriginHeadersEncodingAndInvalidUtf8Body() {
        withServer { server, callbackCount ->
            val malformedHosts = listOf("127.0.0.1:80@evil.com", "[::1]evil.com")
            for (host in malformedHosts) {
                val res = send(
                    server,
                    "GET /health HTTP/1.1\r\n" +
                        "Host: $host\r\n" +
                        "Connection: close\r\n\r\n"
                )
                assertEquals(403, res.status)
            }

            val malformedOrigins = listOf(
                "ftp://127.0.0.1",
                "http://evil.com@127.0.0.1",
                "http://127.0.0.1/path"
            )
            for (origin in malformedOrigins) {
                val res = send(
                    server,
                    "GET /health HTTP/1.1\r\n" +
                        "Host: 127.0.0.1\r\n" +
                        "Origin: $origin\r\n" +
                        "Connection: close\r\n\r\n"
                )
                assertEquals(403, res.status)
            }

            val colonlessHeader = send(
                server,
                "GET /health HTTP/1.1\r\n" +
                    "Host: 127.0.0.1\r\n" +
                    "MalformedHeaderWithoutColon\r\n" +
                    "Connection: close\r\n\r\n"
            )
            assertEquals(400, colonlessHeader.status)

            val malformedLength = send(
                server,
                "POST /mcp HTTP/1.1\r\n" +
                    "Host: 127.0.0.1\r\n" +
                    "Authorization: Bearer $TOKEN\r\n" +
                    "Content-Length: abc\r\n" +
                    "Connection: close\r\n\r\n"
            )
            assertEquals(400, malformedLength.status)

            val unsupportedEncoding = send(
                server,
                "POST /mcp HTTP/1.1\r\n" +
                    "Host: 127.0.0.1\r\n" +
                    "Authorization: Bearer $TOKEN\r\n" +
                    "Transfer-Encoding: gzip, chunked\r\n" +
                    "Connection: close\r\n\r\n"
            )
            assertEquals(501, unsupportedEncoding.status)

            val invalidUtf8Bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
            val invalidUtf8Head = (
                "POST /mcp HTTP/1.1\r\n" +
                    "Host: 127.0.0.1\r\n" +
                    "Authorization: Bearer $TOKEN\r\n" +
                    "Mcp-Method: server/discover\r\n" +
                    "MCP-Protocol-Version: 2026-07-28\r\n" +
                    "Content-Type: application/json\r\n" +
                    "Content-Length: ${invalidUtf8Bytes.size}\r\n" +
                    "Connection: close\r\n\r\n"
                ).toByteArray(StandardCharsets.ISO_8859_1)
            val invalidUtf8Res = sendRawBytes(server, invalidUtf8Head + invalidUtf8Bytes)
            assertEquals(400, invalidUtf8Res.status)
            assertEquals(0, callbackCount.get())
        }
    }

    @Test
    fun supportsExpect100ContinueAndRejectsUnknownExpect() {
        withServer { server, callbackCount ->
            val address = requireNotNull(server.boundAddress)
            val bodyBytes = discoverBody.toByteArray(StandardCharsets.UTF_8)
            val responseText = Socket().use { socket ->
                socket.connect(InetSocketAddress(address, server.boundPort), SOCKET_TIMEOUT_MS)
                socket.soTimeout = SOCKET_TIMEOUT_MS
                val output = socket.getOutputStream()
                val header = "POST /mcp HTTP/1.1\r\n" +
                    "Host: 127.0.0.1\r\n" +
                    "Authorization: Bearer $TOKEN\r\n" +
                    "Mcp-Method: server/discover\r\n" +
                    "MCP-Protocol-Version: 2026-07-28\r\n" +
                    "Content-Type: application/json\r\n" +
                    "Content-Length: ${bodyBytes.size}\r\n" +
                    "Expect: 100-continue\r\n" +
                    "Connection: close\r\n\r\n"
                output.write(header.toByteArray(StandardCharsets.ISO_8859_1))
                output.flush()
                val input = socket.getInputStream()
                val interim = StringBuilder()
                while (!interim.endsWith("\r\n\r\n")) {
                    val b = input.read()
                    if (b == -1) error("Unexpected EOF waiting for 100 Continue")
                    interim.append(b.toChar())
                }
                assertEquals("HTTP/1.1 100 Continue\r\n\r\n", interim.toString())
                output.write(bodyBytes)
                output.flush()
                interim.toString() + input.readBytes().toString(StandardCharsets.UTF_8)
            }
            assertTrue(responseText.startsWith("HTTP/1.1 100 Continue\r\n\r\n"))
            val finalResponse = parseResponse(
                responseText.removePrefix("HTTP/1.1 100 Continue\r\n\r\n")
            )
            assertEquals(200, finalResponse.status)
            assertEquals(1, callbackCount.get())

            val badExpect = send(
                server,
                "POST /mcp HTTP/1.1\r\n" +
                    "Host: 127.0.0.1\r\n" +
                    "Authorization: Bearer $TOKEN\r\n" +
                    "Content-Length: 2\r\n" +
                    "Expect: magic\r\n" +
                    "Connection: close\r\n\r\n{}"
            )
            assertEquals(417, badExpect.status)
        }
    }

    private fun withServer(block: (LoopbackHttpServer, AtomicInteger) -> Unit) {
        val callbackCount = AtomicInteger(0)
        val server = LoopbackHttpServer(
            port = 0,
            bearerToken = TOKEN,
            dispatcher = McpDispatcher(gateway),
            onValidMcpRequest = { callbackCount.incrementAndGet() }
        )
        server.start()
        try {
            block(server, callbackCount)
        } finally {
            server.stop()
        }
    }

    private fun postRequest(
        token: String?,
        mcpMethod: String?,
        body: String,
        mcpName: String? = null,
        protocolVersion: String? = McpDispatcher.PROTOCOL_VERSION
    ): String {
        val bytes = body.toByteArray(StandardCharsets.UTF_8).size
        return buildString {
            append("POST /mcp HTTP/1.1\r\n")
            append("Host: 127.0.0.1\r\n")
            if (token != null) {
                append("Authorization: Bearer ")
                append(token)
                append("\r\n")
            }
            if (mcpMethod != null) {
                append("Mcp-Method: ")
                append(mcpMethod)
                append("\r\n")
            }
            if (protocolVersion != null) {
                append("MCP-Protocol-Version: ")
                append(protocolVersion)
                append("\r\n")
            }
            if (mcpName != null) {
                append("Mcp-Name: ")
                append(mcpName)
                append("\r\n")
            }
            append("Content-Type: application/json\r\n")
            append("Content-Length: ")
            append(bytes)
            append("\r\n")
            append("Connection: close\r\n\r\n")
            append(body)
        }
    }

    private fun chunkedPost(
        token: String,
        mcpMethod: String,
        body: String,
        protocolVersion: String = McpDispatcher.PROTOCOL_VERSION
    ): String {
        val first = body.take(10)
        val rest = body.drop(10)
        val chunkedBody = buildString {
            append(first.length.toString(16))
            append(";foo=bar\r\n")
            append(first)
            append("\r\n")
            if (rest.isNotEmpty()) {
                append(rest.length.toString(16))
                append("\r\n")
                append(rest)
                append("\r\n")
            }
            append("0\r\n")
            append("X-Checksum: 1\r\n")
            append("\r\n")
        }
        return buildString {
            append("POST /mcp HTTP/1.1\r\n")
            append("Host: 127.0.0.1\r\n")
            append("Authorization: Bearer ")
            append(token)
            append("\r\n")
            append("Mcp-Method: ")
            append(mcpMethod)
            append("\r\n")
            append("MCP-Protocol-Version: ")
            append(protocolVersion)
            append("\r\n")
            append("Content-Type: application/json\r\n")
            append("Transfer-Encoding: chunked\r\n")
            append("Connection: close\r\n\r\n")
            append(chunkedBody)
        }
    }

    private fun send(server: LoopbackHttpServer, request: String): HttpResponse {
        val address = requireNotNull(server.boundAddress)
        return Socket().use { socket ->
            socket.connect(InetSocketAddress(address, server.boundPort), SOCKET_TIMEOUT_MS)
            socket.soTimeout = SOCKET_TIMEOUT_MS
            socket.getOutputStream().apply {
                write(request.toByteArray(StandardCharsets.UTF_8))
                flush()
            }
            val raw = socket.getInputStream().readBytes()
                .toString(StandardCharsets.UTF_8)
            parseResponse(raw)
        }
    }

    private fun sendRaw(server: LoopbackHttpServer, request: String): HttpResponse =
        sendRawBytes(server, request.toByteArray(StandardCharsets.UTF_8))

    private fun sendRawBytes(server: LoopbackHttpServer, requestBytes: ByteArray): HttpResponse {
        val address = requireNotNull(server.boundAddress)
        return Socket().use { socket ->
            socket.connect(InetSocketAddress(address, server.boundPort), SOCKET_TIMEOUT_MS)
            socket.soTimeout = SOCKET_TIMEOUT_MS
            socket.getOutputStream().apply {
                write(requestBytes)
                flush()
            }
            val buffer = ByteArrayOutputStream()
            val chunk = ByteArray(1024)
            val input = socket.getInputStream()
            try {
                while (true) {
                    val read = input.read(chunk)
                    if (read == -1) break
                    buffer.write(chunk, 0, read)
                }
            } catch (_: SocketException) {
                // Server closed with unread header bytes after sending the rejection response.
            }
            parseResponse(String(buffer.toByteArray(), StandardCharsets.UTF_8))
        }
    }

    private fun parseResponse(raw: String): HttpResponse {
        val separator = raw.indexOf("\r\n\r\n")
        require(separator >= 0) { "Malformed HTTP response" }
        val head = raw.substring(0, separator)
        val body = raw.substring(separator + 4)
        val lines = head.split("\r\n")
        val status = lines.first().split(" ")[1].toInt()
        val headers = lines.drop(1).mapNotNull { line ->
            val colon = line.indexOf(':')
            if (colon <= 0) {
                null
            } else {
                line.substring(0, colon).trim().lowercase(Locale.ROOT) to
                    line.substring(colon + 1).trim()
            }
        }.toMap()
        return HttpResponse(status = status, headers = headers, body = body)
    }

    private data class HttpResponse(
        val status: Int,
        val headers: Map<String, String>,
        val body: String
    )

    private fun errorCode(body: String): Int =
        json.parseToJsonElement(body).jsonObject["error"]!!.jsonObject["code"]!!
            .jsonPrimitive.int

    private val gateway = object : SortKeyIpcGateway {
        override fun getMissingSortKeys(
            limit: Int,
            offset: Int,
            includeAlreadySorted: Boolean,
            includeExcluded: Boolean,
            cursor: String?
        ): Result<String> = Result.success(
            """{"items":[],"totalMissing":0,"hasMore":false,"nextCursor":null}"""
        )

        override fun searchTracks(
            query: String,
            limit: Int,
            includeExcluded: Boolean
        ): Result<String> = Result.success("[]")

        override fun upsertSortKeys(itemsJson: String): Result<String> =
            Result.success("""{"updatedCount":0,"notFoundCount":0}""")

        override fun getPlaybackStats(
            startDate: String?,
            endDate: String?,
            startMs: Long?,
            endMs: Long?,
            topLimit: Int,
            includeDaily: Boolean
        ): Result<String> = Result.success(
            """{"totalValidPlays":0,"topTracks":[],"topArtists":[],""" +
                """"topAlbums":[],"daily":[]}"""
        )
    }

    private companion object {
        const val TOKEN = "test-token"
        const val SOCKET_TIMEOUT_MS = 5_000
        const val HEADER_BYTE_LIMIT = 64 * 1024
    }
}
