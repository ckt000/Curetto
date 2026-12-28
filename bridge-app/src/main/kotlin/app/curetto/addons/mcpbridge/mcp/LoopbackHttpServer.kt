package app.curetto.addons.mcpbridge.mcp

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.Semaphore
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Stateless Streamable HTTP MCP (2026-07-28) endpoint bound strictly to the IPv4 loopback
 * interface.
 *
 * - `GET /health` is unauthenticated.
 * - `GET /mcp` and `DELETE /mcp` return `405 Method Not Allowed` (MCP 2026-07-28 is sessionless).
 * - `POST /mcp` enforces:
 *   - Loopback-only `Host` and (if present) `Origin` headers for DNS rebinding protection.
 *   - Constant-time `Authorization: Bearer <token>` validation.
 *   - Required `MCP-Protocol-Version`, `Mcp-Method`, and (for `tools/call`) `Mcp-Name`
 *     headers, validated against the JSON-RPC body by [McpDispatcher].
 *   - UTF-8 body up to 2 MB framed with `Content-Length` or `Transfer-Encoding: chunked`.
 */
class LoopbackHttpServer(
    private val port: Int,
    private val bearerToken: String,
    private val dispatcher: McpDispatcher,
    private val onMcpRequestStarted: () -> Unit = {},
    private val onValidMcpRequest: () -> Unit = {}
) {
    @Volatile
    private var running = false

    private var closed = false

    @Volatile
    var boundPort: Int = port
        private set

    internal var boundAddress: InetAddress? = null
        private set

    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private val lifecycleLock = Any()
    private val expectedAuthBytes =
        "Bearer $bearerToken".toByteArray(StandardCharsets.UTF_8)
    private val openSockets: MutableSet<Socket> =
        Collections.newSetFromMap(ConcurrentHashMap<Socket, Boolean>())
    private val connectionPermits = Semaphore(MAX_CONCURRENT_CONNECTIONS)
    private val workers: ExecutorService = ThreadPoolExecutor(
        MAX_CONCURRENT_CONNECTIONS,
        MAX_CONCURRENT_CONNECTIONS,
        WORKER_KEEP_ALIVE_SEC,
        TimeUnit.SECONDS,
        ArrayBlockingQueue(MAX_CONCURRENT_CONNECTIONS),
        { runnable ->
            Thread(runnable, "curetto-bridge-http-worker").apply { isDaemon = true }
        },
        ThreadPoolExecutor.AbortPolicy()
    ).apply { allowCoreThreadTimeOut(true) }

    init {
        require(bearerToken.isNotBlank()) { "bearerToken must not be blank" }
    }

    @Throws(IOException::class)
    fun start() {
        synchronized(lifecycleLock) {
            if (running || closed) return
            val socket = ServerSocket()
            try {
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(LOOPBACK_BIND_ADDRESS, port), 50)
            } catch (e: IOException) {
                try {
                    socket.close()
                } catch (_: Throwable) { }
                throw e
            }
            serverSocket = socket
            boundPort = socket.localPort
            boundAddress = socket.inetAddress
            running = true
            acceptThread = Thread({ acceptLoop(socket) }, "curetto-bridge-http").apply {
                isDaemon = true
                start()
            }
        }
    }

    fun stop() {
        synchronized(lifecycleLock) {
            if (closed && !running) return
            closed = true
            if (!running) return
            running = false
            try {
                serverSocket?.close()
            } catch (_: Throwable) { }
            val thread = acceptThread
            acceptThread = null
            thread?.interrupt()
            openSockets.forEach { socket ->
                try {
                    socket.close()
                } catch (_: Throwable) { }
            }
            openSockets.clear()
            workers.shutdownNow()
            try {
                thread?.join(STOP_TIMEOUT_MS)
            } catch (_: Throwable) { }
            try {
                workers.awaitTermination(STOP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            } catch (_: Throwable) { }
        }
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (running) {
            val client = try {
                socket.accept()
            } catch (e: IOException) {
                if (!running || socket.isClosed) break
                try {
                    Thread.sleep(ACCEPT_BACKOFF_MS)
                } catch (interrupted: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
                if (!running || socket.isClosed) break
                continue
            }
            openSockets.add(client)
            if (!connectionPermits.tryAcquire()) {
                rejectBusy(client)
                continue
            }
            try {
                workers.execute {
                    try {
                        handleConnection(client)
                    } finally {
                        connectionPermits.release()
                    }
                }
            } catch (e: RejectedExecutionException) {
                connectionPermits.release()
                rejectBusy(client)
            }
        }
    }

    private fun rejectBusy(client: Socket) {
        try {
            client.getOutputStream().let { output ->
                writeResponse(output, 503, errorJson("server_busy"))
            }
        } catch (_: Throwable) { }
        closeClient(client)
    }

    private fun closeClient(client: Socket) {
        openSockets.remove(client)
        try {
            client.close()
        } catch (_: Throwable) { }
    }

    private fun handleConnection(client: Socket) {
        try {
            // The request line and headers are parsed before authentication, so the header
            // phase is bounded by a per-read timeout and a total deadline.
            client.soTimeout = HEADER_READ_TIMEOUT_MS
            val headerDeadlineNanos = System.nanoTime() + HEADER_PHASE_TIMEOUT_NANOS
            val input = BufferedInputStream(client.getInputStream())
            val output = client.getOutputStream()
            val requestLine = readLine(
                input,
                MAX_REQUEST_LINE_BYTES,
                headerDeadlineNanos
            )?.text
            if (requestLine.isNullOrBlank()) {
                writeResponse(output, 400, errorJson("bad_request"))
                return
            }
            val parts = requestLine.split(' ')
            if (parts.size != 3 ||
                !isValidToken(parts[0]) ||
                !parts[1].startsWith("/") ||
                (parts[2] != "HTTP/1.1" && parts[2] != "HTTP/1.0")
            ) {
                writeResponse(output, 400, errorJson("bad_request"))
                return
            }
            val method = parts[0].uppercase(Locale.ROOT)
            val path = parts[1].substringBefore('?')
            val headers = readHeaders(input, headerDeadlineNanos)
            if (headers == null) {
                writeResponse(output, 400, errorJson("bad_request"))
                return
            }
            if (!isAllowedHostAndOrigin(headers)) {
                writeResponse(output, 403, errorJson("forbidden_origin"))
                return
            }
            when {
                path == PATH_HEALTH && method == "GET" ->
                    writeResponse(output, 200, "{\"ok\":true}")
                path == PATH_HEALTH ->
                    writeResponse(
                        output = output,
                        status = 405,
                        body = errorJson("method_not_allowed"),
                        extraHeaders = mapOf("Allow" to "GET")
                    )
                path == PATH_MCP && method == "POST" ->
                    handleMcpPost(client, input, output, headers)
                path == PATH_MCP ->
                    writeResponse(
                        output = output,
                        status = 405,
                        body = errorJson("method_not_allowed"),
                        extraHeaders = mapOf("Allow" to "POST")
                    )
                else -> writeResponse(output, 404, errorJson("not_found"))
            }
        } catch (e: HeaderTooLargeException) {
            try {
                writeResponse(client.getOutputStream(), 431, errorJson("headers_too_large"))
            } catch (_: Throwable) { }
        } catch (e: IOException) {
            // Client disconnected, timed out, or exceeded the header-phase deadline.
        } finally {
            closeClient(client)
        }
    }

    private fun handleMcpPost(
        client: Socket,
        input: InputStream,
        output: OutputStream,
        headers: Map<String, String>
    ) {
        val authorization = headers[HEADER_AUTHORIZATION]
        if (!isAuthorized(authorization)) {
            writeResponse(
                output = output,
                status = 401,
                body = errorJson("unauthorized"),
                extraHeaders = mapOf("WWW-Authenticate" to "Bearer")
            )
            return
        }
        val expect = headers[HEADER_EXPECT]?.trim()
        if (expect != null && !expect.equals("100-continue", ignoreCase = true)) {
            writeResponse(output, 417, errorJson("expectation_failed"))
            return
        }
        val framing = when (val result = validateBodyFraming(headers)) {
            is FramingResult.Ok -> result
            FramingResult.BadRequest -> {
                writeResponse(output, 400, errorJson("bad_request"))
                return
            }
            FramingResult.LengthRequired -> {
                writeResponse(output, 411, errorJson("length_required"))
                return
            }
            FramingResult.TooLarge -> {
                writeResponse(output, 413, errorJson("payload_too_large"))
                return
            }
            FramingResult.NotImplemented -> {
                writeResponse(output, 501, errorJson("unsupported_transfer_encoding"))
                return
            }
        }
        if (expect != null) {
            output.write(CONTINUE_RESPONSE_BYTES)
            output.flush()
        }
        client.soTimeout = READ_TIMEOUT_MS
        val bodyDeadlineNanos = System.nanoTime() + BODY_PHASE_TIMEOUT_NANOS
        val mcpMethod = headers[HEADER_MCP_METHOD]?.trim()?.takeIf { it.isNotEmpty() }
        val mcpName = headers[HEADER_MCP_NAME]?.trim()?.takeIf { it.isNotEmpty() }
        val protocolVersion = headers[HEADER_MCP_PROTOCOL_VERSION]?.trim()
        val bodyBytes = when (val readResult = readRequestBody(input, framing, bodyDeadlineNanos)) {
            is BodyReadResult.Ok -> readResult.bytes
            BodyReadResult.TooLarge -> {
                writeResponse(output, 413, errorJson("payload_too_large"))
                return
            }
            BodyReadResult.BadRequest -> {
                writeResponse(output, 400, errorJson("bad_request"))
                return
            }
        }
        val body = decodeUtf8Strict(bodyBytes)
        if (body == null) {
            writeResponse(output, 400, errorJson("invalid_utf8"))
            return
        }
        onMcpRequestStarted()
        val response = try {
            dispatcher.handle(
                body = body,
                mcpMethodHeader = mcpMethod,
                mcpNameHeader = mcpName,
                protocolVersionHeader = protocolVersion
            )
        } catch (e: Exception) {
            McpDispatchResponse(statusCode = 500, body = errorJson("internal_error"))
        }
        if (response.statusCode == 200 || response.statusCode == 202) {
            onValidMcpRequest()
        }
        writeResponse(
            output = output,
            status = response.statusCode,
            body = response.body,
            contentType = response.contentType
        )
    }

    private fun decodeUtf8Strict(bytes: ByteArray): String? = try {
        StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: CharacterCodingException) {
        null
    }

    private fun isAuthorized(headerValue: String?): Boolean {
        if (headerValue == null) return false
        val actual = headerValue.toByteArray(StandardCharsets.UTF_8)
        return MessageDigest.isEqual(expectedAuthBytes, actual)
    }

    private fun isAllowedHostAndOrigin(headers: Map<String, String>): Boolean {
        val host = headers[HEADER_HOST]?.trim()?.lowercase(Locale.ROOT)
        if (host.isNullOrEmpty() || !isLoopbackHost(host)) return false
        val origin = headers[HEADER_ORIGIN]?.trim()
        if (!origin.isNullOrEmpty() && !isAllowedOrigin(origin)) return false
        return true
    }

    private fun isAllowedOrigin(origin: String): Boolean {
        val uri = try {
            URI(origin)
        } catch (_: Exception) {
            return false
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return false
        if (uri.rawUserInfo != null) return false
        if (!uri.rawPath.isNullOrEmpty()) return false
        if (uri.rawQuery != null || uri.rawFragment != null) return false
        val rawAuthority = uri.rawAuthority?.lowercase(Locale.ROOT) ?: return false
        return isLoopbackHost(rawAuthority)
    }

    private fun isLoopbackHost(rawHost: String): Boolean {
        val hostOnly: String
        val portText: String?
        if (rawHost.startsWith("[")) {
            val closeBracket = rawHost.indexOf(']')
            if (closeBracket <= 0) return false
            hostOnly = rawHost.substring(0, closeBracket + 1)
            val rest = rawHost.substring(closeBracket + 1)
            portText = when {
                rest.isEmpty() -> null
                rest.startsWith(":") -> rest.substring(1)
                else -> return false
            }
        } else {
            val colon = rawHost.indexOf(':')
            if (colon < 0) {
                hostOnly = rawHost
                portText = null
            } else {
                hostOnly = rawHost.substring(0, colon)
                portText = rawHost.substring(colon + 1)
            }
        }
        if (hostOnly !in ALLOWED_LOOPBACK_HOSTS) return false
        return portText == null || isValidPort(portText)
    }

    private fun isValidPort(portText: String): Boolean {
        if (portText.isEmpty() || !portText.all { it in '0'..'9' }) return false
        val port = portText.toIntOrNull() ?: return false
        return port in 1..65535
    }

    private fun validateBodyFraming(headers: Map<String, String>): FramingResult {
        val transferEncoding = headers[HEADER_TRANSFER_ENCODING]
        val contentLengthRaw = headers[HEADER_CONTENT_LENGTH]
        // RFC 9112 §6.3: reject messages containing both Transfer-Encoding and Content-Length.
        if (transferEncoding != null && contentLengthRaw != null) return FramingResult.BadRequest
        if (transferEncoding != null) {
            val tokens = transferEncoding.split(',').map { it.trim().lowercase(Locale.ROOT) }
            if (tokens.any { it.isEmpty() }) return FramingResult.BadRequest
            return if (tokens.size == 1 && tokens[0] == "chunked") {
                FramingResult.Ok.Chunked
            } else {
                FramingResult.NotImplemented
            }
        }
        if (contentLengthRaw == null) return FramingResult.LengthRequired
        if (contentLengthRaw.isEmpty() || !contentLengthRaw.all { it in '0'..'9' }) {
            return FramingResult.BadRequest
        }
        val contentLength = contentLengthRaw.toLongOrNull() ?: return FramingResult.TooLarge
        if (contentLength > MAX_BODY_BYTES) return FramingResult.TooLarge
        return FramingResult.Ok.Fixed(contentLength.toInt())
    }

    private fun readRequestBody(
        input: InputStream,
        framing: FramingResult.Ok,
        deadlineNanos: Long
    ): BodyReadResult = when (framing) {
        is FramingResult.Ok.Fixed -> {
            val bytes = readExact(input, framing.contentLength, deadlineNanos)
            if (bytes == null) BodyReadResult.BadRequest else BodyReadResult.Ok(bytes)
        }
        FramingResult.Ok.Chunked -> readChunkedBody(input, deadlineNanos)
    }

    private fun readChunkedBody(input: InputStream, deadlineNanos: Long): BodyReadResult {
        val out = ByteArrayOutputStream()
        val copyBuffer = ByteArray(COPY_BUFFER_SIZE)
        var chunkCount = 0
        var wireBytesRead = 0L
        while (true) {
            val remainingWire = (MAX_CHUNKED_WIRE_BYTES - wireBytesRead)
                .coerceAtLeast(0L)
                .coerceAtMost(MAX_HEADER_LINE_BYTES.toLong())
                .toInt()
            val sizeLine = try {
                readLine(
                    input = input,
                    maxBytes = MAX_HEADER_LINE_BYTES,
                    deadlineNanos = deadlineNanos,
                    maxRawBytes = remainingWire
                )
            } catch (e: IOException) {
                null
            } ?: return BodyReadResult.BadRequest
            wireBytesRead += sizeLine.byteCount
            if (wireBytesRead > MAX_CHUNKED_WIRE_BYTES) return BodyReadResult.TooLarge
            val sizeText = sizeLine.text.substringBefore(';').trim()
            val isHex = sizeText.isNotEmpty() && sizeText.all(::isAsciiHexDigit)
            if (!isHex) return BodyReadResult.BadRequest
            val chunkSize = sizeText.toLongOrNull(16)
                ?: return BodyReadResult.TooLarge
            if (chunkSize == 0L) {
                val trailerBudget = (MAX_CHUNKED_WIRE_BYTES - wireBytesRead)
                    .coerceAtLeast(0L)
                    .coerceAtMost(MAX_HEADER_BYTES.toLong())
                    .toInt()
                val trailers = try {
                    readHeaders(input, deadlineNanos, maxTotalBytes = trailerBudget)
                } catch (e: IOException) {
                    null
                }
                return if (trailers == null) {
                    BodyReadResult.BadRequest
                } else {
                    BodyReadResult.Ok(out.toByteArray())
                }
            }
            chunkCount += 1
            if (chunkCount > MAX_CHUNKS) return BodyReadResult.BadRequest
            if (chunkSize > MAX_BODY_BYTES - out.size()) {
                return BodyReadResult.TooLarge
            }
            wireBytesRead += chunkSize + 2L
            if (wireBytesRead > MAX_CHUNKED_WIRE_BYTES) return BodyReadResult.TooLarge
            var remaining = chunkSize.toInt()
            while (remaining > 0) {
                checkDeadline(deadlineNanos)
                val toRead = remaining.coerceAtMost(copyBuffer.size)
                val read = input.read(copyBuffer, 0, toRead)
                if (read == -1) return BodyReadResult.BadRequest
                out.write(copyBuffer, 0, read)
                remaining -= read
            }
            checkDeadline(deadlineNanos)
            if (input.read() != '\r'.code || input.read() != '\n'.code) {
                return BodyReadResult.BadRequest
            }
        }
    }

    private fun readHeaders(
        input: InputStream,
        deadlineNanos: Long? = null,
        maxTotalBytes: Int = MAX_HEADER_BYTES
    ): Map<String, String>? {
        val headers = LinkedHashMap<String, String>()
        var totalBytes = 0
        var headerCount = 0
        while (true) {
            val remainingBytes = (maxTotalBytes - totalBytes).coerceAtLeast(0)
            val line = readLine(
                input = input,
                maxBytes = MAX_HEADER_LINE_BYTES,
                deadlineNanos = deadlineNanos,
                maxRawBytes = remainingBytes
            ) ?: return null
            totalBytes += line.byteCount
            if (line.text.isEmpty()) return headers
            headerCount += 1
            if (headerCount > MAX_HEADER_COUNT) throw HeaderTooLargeException()
            val separator = line.text.indexOf(':')
            if (separator <= 0) return null
            val rawName = line.text.substring(0, separator)
            if (!isValidToken(rawName)) return null
            val name = rawName.lowercase(Locale.ROOT)
            val value = line.text.substring(separator + 1).trim { it == ' ' || it == '\t' }
            if (containsInvalidHeaderValueChar(value)) return null
            if (name in SINGLETON_HEADERS) {
                if (headers.containsKey(name)) return null
                headers[name] = value
            } else {
                val existing = headers[name]
                headers[name] = if (existing == null) value else "$existing, $value"
            }
        }
    }

    private fun readLine(
        input: InputStream,
        maxBytes: Int = MAX_REQUEST_LINE_BYTES,
        deadlineNanos: Long? = null,
        maxRawBytes: Int = Int.MAX_VALUE
    ): RawLine? {
        val out = ByteArrayOutputStream(LINE_INITIAL_CAPACITY)
        var rawBytes = 0
        while (true) {
            checkDeadline(deadlineNanos)
            val value = input.read()
            if (value == -1) {
                if (out.size() == 0) return null
                break
            }
            rawBytes += 1
            if (value == '\n'.code) break
            if (value == '\r'.code) {
                // Only CRLF terminates a line; a bare CR anywhere in the line is rejected.
                if (input.read() != '\n'.code) throw IOException("Bare CR in HTTP line")
                rawBytes += 1
                break
            }
            if (rawBytes > maxRawBytes) throw HeaderTooLargeException()
            out.write(value)
            if (out.size() > maxBytes) throw HeaderTooLargeException()
        }
        if (rawBytes > maxRawBytes) throw HeaderTooLargeException()
        return RawLine(out.toString(StandardCharsets.UTF_8.name()), rawBytes)
    }

    private fun readExact(input: InputStream, length: Int, deadlineNanos: Long): ByteArray? {
        if (length == 0) return ByteArray(0)
        val buffer = ByteArray(length)
        var offset = 0
        while (offset < length) {
            checkDeadline(deadlineNanos)
            val toRead = (length - offset).coerceAtMost(COPY_BUFFER_SIZE)
            val read = input.read(buffer, offset, toRead)
            if (read == -1) return null
            offset += read
        }
        return buffer
    }

    private fun checkDeadline(deadlineNanos: Long?) {
        if (deadlineNanos != null && System.nanoTime() - deadlineNanos > 0L) {
            throw IOException("HTTP deadline exceeded")
        }
    }

    private fun isAsciiHexDigit(char: Char): Boolean =
        char in '0'..'9' || char in 'a'..'f' || char in 'A'..'F'

    private fun isValidToken(value: String): Boolean {
        if (value.isEmpty()) return false
        return value.all(::isTokenChar)
    }

    private fun isTokenChar(char: Char): Boolean = when {
        char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' -> true
        else -> char in TOKEN_SYMBOLS
    }

    private fun containsInvalidHeaderValueChar(value: String): Boolean = value.any { char ->
        (char.code < 0x20 && char != '\t') || char.code == 0x7f
    }

    private fun writeResponse(
        output: OutputStream,
        status: Int,
        body: String?,
        contentType: String? = "application/json; charset=utf-8",
        extraHeaders: Map<String, String> = emptyMap()
    ) {
        val bytes = body?.toByteArray(StandardCharsets.UTF_8) ?: ByteArray(0)
        val header = buildString {
            append("HTTP/1.1 ")
            append(status)
            append(' ')
            append(reasonPhrase(status))
            append("\r\n")
            if (body != null && contentType != null) {
                append("Content-Type: ")
                append(contentType)
                append("\r\n")
            }
            append("Content-Length: ")
            append(bytes.size)
            append("\r\n")
            for ((name, value) in extraHeaders) {
                append(name)
                append(": ")
                append(value)
                append("\r\n")
            }
            append("Connection: close\r\n\r\n")
        }
        output.write(header.toByteArray(StandardCharsets.ISO_8859_1))
        if (bytes.isNotEmpty()) output.write(bytes)
        output.flush()
    }

    private fun reasonPhrase(status: Int): String = when (status) {
        200 -> "OK"
        202 -> "Accepted"
        204 -> "No Content"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        411 -> "Length Required"
        413 -> "Payload Too Large"
        417 -> "Expectation Failed"
        431 -> "Request Header Fields Too Large"
        500 -> "Internal Server Error"
        501 -> "Not Implemented"
        503 -> "Service Unavailable"
        else -> "Error"
    }

    private data class RawLine(val text: String, val byteCount: Int)

    private class HeaderTooLargeException : IOException("HTTP headers too large")

    private sealed interface FramingResult {
        sealed interface Ok : FramingResult {
            class Fixed(val contentLength: Int) : Ok

            object Chunked : Ok
        }

        object BadRequest : FramingResult

        object LengthRequired : FramingResult

        object TooLarge : FramingResult

        object NotImplemented : FramingResult
    }

    private sealed interface BodyReadResult {
        class Ok(val bytes: ByteArray) : BodyReadResult

        object BadRequest : BodyReadResult

        object TooLarge : BodyReadResult
    }

    private fun errorJson(code: String): String = buildJsonObject {
        put("error", code)
    }.toString()

    private companion object {
        // Android's InetAddress.getLoopbackAddress() returns IPv6 ::1, while clients connect to
        // 127.0.0.1, so bind explicitly to the IPv4 loopback address.
        private val LOOPBACK_BIND_ADDRESS = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        private val ALLOWED_LOOPBACK_HOSTS = setOf("127.0.0.1", "localhost", "[::1]")
        private val CONTINUE_RESPONSE_BYTES =
            "HTTP/1.1 100 Continue\r\n\r\n".toByteArray(StandardCharsets.ISO_8859_1)
        private const val TOKEN_SYMBOLS = "!#$%&'*+-.^_`|~"
        const val PATH_HEALTH = "/health"
        const val PATH_MCP = "/mcp"
        const val HEADER_AUTHORIZATION = "authorization"
        const val HEADER_HOST = "host"
        const val HEADER_ORIGIN = "origin"
        const val HEADER_MCP_PROTOCOL_VERSION = "mcp-protocol-version"
        const val HEADER_MCP_METHOD = "mcp-method"
        const val HEADER_MCP_NAME = "mcp-name"
        const val HEADER_MCP_SESSION_ID = "mcp-session-id"
        const val HEADER_CONTENT_LENGTH = "content-length"
        const val HEADER_CONTENT_TYPE = "content-type"
        const val HEADER_TRANSFER_ENCODING = "transfer-encoding"
        const val HEADER_EXPECT = "expect"
        private val SINGLETON_HEADERS = setOf(
            HEADER_HOST,
            HEADER_ORIGIN,
            HEADER_AUTHORIZATION,
            HEADER_CONTENT_LENGTH,
            HEADER_TRANSFER_ENCODING,
            HEADER_CONTENT_TYPE,
            HEADER_MCP_PROTOCOL_VERSION,
            HEADER_MCP_METHOD,
            HEADER_MCP_NAME,
            HEADER_MCP_SESSION_ID,
            HEADER_EXPECT
        )
        const val MAX_BODY_BYTES = 2L * 1024L * 1024L
        const val MAX_CHUNKED_WIRE_BYTES = MAX_BODY_BYTES + 1024L * 1024L
        const val MAX_CHUNKS = 10_000
        const val COPY_BUFFER_SIZE = 8 * 1024
        const val MAX_REQUEST_LINE_BYTES = 8 * 1024
        const val MAX_HEADER_LINE_BYTES = 16 * 1024
        const val MAX_HEADER_BYTES = 64 * 1024
        const val MAX_HEADER_COUNT = 100
        const val LINE_INITIAL_CAPACITY = 128
        const val READ_TIMEOUT_MS = 10_000
        const val HEADER_READ_TIMEOUT_MS = 2_000
        const val HEADER_PHASE_TIMEOUT_NANOS = 5_000L * 1_000_000L
        const val BODY_PHASE_TIMEOUT_NANOS = 30_000L * 1_000_000L
        const val MAX_CONCURRENT_CONNECTIONS = 8
        const val WORKER_KEEP_ALIVE_SEC = 60L
        const val STOP_TIMEOUT_MS = 1_000L
        const val ACCEPT_BACKOFF_MS = 50L
    }
}
