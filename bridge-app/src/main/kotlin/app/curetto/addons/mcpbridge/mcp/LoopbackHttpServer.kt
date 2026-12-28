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

    @Throws(IOException::class)
    fun start() {
        synchronized(lifecycleLock) {
            if (running) return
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
            if (parts.size < 3) {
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
                    writeResponse(output, 405, errorJson("method_not_allowed"))
                path == PATH_MCP && method == "POST" ->
                    handleMcpPost(client, input, output, headers)
                path == PATH_MCP ->
                    writeResponse(output, 405, errorJson("method_not_allowed"))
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
        client.soTimeout = READ_TIMEOUT_MS
        val mcpMethod = headers[HEADER_MCP_METHOD]?.trim()?.takeIf { it.isNotEmpty() }
        val mcpName = headers[HEADER_MCP_NAME]?.trim()?.takeIf { it.isNotEmpty() }
        val protocolVersion = headers[HEADER_MCP_PROTOCOL_VERSION]?.trim()
        val bodyBytes = when (val readResult = readRequestBody(input, headers)) {
            is BodyReadResult.Ok -> readResult.bytes
            BodyReadResult.TooLarge -> {
                writeResponse(output, 413, errorJson("payload_too_large"))
                return
            }
            BodyReadResult.LengthRequired -> {
                writeResponse(output, 411, errorJson("length_required"))
                return
            }
            BodyReadResult.BadRequest -> {
                writeResponse(output, 400, errorJson("bad_request"))
                return
            }
        }
        onMcpRequestStarted()
        val body = String(bodyBytes, StandardCharsets.UTF_8)
        val response = try {
            dispatcher.handle(
                body = body,
                mcpMethodHeader = mcpMethod,
                mcpNameHeader = mcpName,
                protocolVersionHeader = protocolVersion
            )
        } catch (e: Throwable) {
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

    private fun isAuthorized(headerValue: String?): Boolean {
        if (headerValue == null) return false
        val actual = headerValue.toByteArray(StandardCharsets.UTF_8)
        return MessageDigest.isEqual(expectedAuthBytes, actual)
    }

    private fun isAllowedHostAndOrigin(headers: Map<String, String>): Boolean {
        val host = headers[HEADER_HOST]?.trim()?.lowercase(Locale.ROOT)
        if (host.isNullOrEmpty() || !isLoopbackHost(host)) return false
        val origin = headers[HEADER_ORIGIN]?.trim()
        if (!origin.isNullOrEmpty()) {
            val originHost = runCatching { URI(origin).host?.lowercase(Locale.ROOT) }
                .getOrNull() ?: return false
            if (originHost !in ALLOWED_LOOPBACK_HOSTS) return false
        }
        return true
    }

    private fun isLoopbackHost(rawHost: String): Boolean {
        val hostOnly = if (rawHost.startsWith("[")) {
            rawHost.substringBefore("]") + "]"
        } else {
            rawHost.substringBefore(":")
        }
        return hostOnly in ALLOWED_LOOPBACK_HOSTS
    }

    private fun readRequestBody(input: InputStream, headers: Map<String, String>): BodyReadResult {
        val transferEncoding = headers[HEADER_TRANSFER_ENCODING]
        val hasContentLength = headers.containsKey(HEADER_CONTENT_LENGTH)
        // RFC 9112 §6.3: reject messages containing both Transfer-Encoding and Content-Length.
        if (transferEncoding != null && hasContentLength) return BodyReadResult.BadRequest
        val isChunked = transferEncoding?.split(',')?.any { token ->
            token.trim().equals("chunked", ignoreCase = true)
        } == true
        if (isChunked) return readChunkedBody(input)
        val contentLength = headers[HEADER_CONTENT_LENGTH]?.toLongOrNull()
        if (contentLength == null || contentLength < 0L) return BodyReadResult.LengthRequired
        if (contentLength > MAX_BODY_BYTES) return BodyReadResult.TooLarge
        val bytes = readExact(input, contentLength.toInt()) ?: return BodyReadResult.BadRequest
        return BodyReadResult.Ok(bytes)
    }

    private fun readChunkedBody(input: InputStream): BodyReadResult {
        val out = ByteArrayOutputStream()
        while (true) {
            val sizeLine = try {
                readLine(input, MAX_HEADER_LINE_BYTES)?.text
            } catch (e: IOException) {
                null
            }
            if (sizeLine == null) return BodyReadResult.BadRequest
            val sizeText = sizeLine.substringBefore(';').trim()
            val isHex = sizeText.isNotEmpty() && sizeText.all { char ->
                char.digitToIntOrNull(16) != null
            }
            if (!isHex) return BodyReadResult.BadRequest
            val chunkSize = sizeText.toLongOrNull(16)
                ?: return BodyReadResult.TooLarge
            if (chunkSize == 0L) {
                val trailers = try {
                    readHeaders(input)
                } catch (e: IOException) {
                    null
                }
                return if (trailers == null) {
                    BodyReadResult.BadRequest
                } else {
                    BodyReadResult.Ok(out.toByteArray())
                }
            }
            if (chunkSize > MAX_BODY_BYTES - out.size()) {
                return BodyReadResult.TooLarge
            }
            val chunk = readExact(input, chunkSize.toInt())
                ?: return BodyReadResult.BadRequest
            out.write(chunk)
            if (input.read() != '\r'.code || input.read() != '\n'.code) {
                return BodyReadResult.BadRequest
            }
        }
    }

    private fun readHeaders(
        input: InputStream,
        deadlineNanos: Long = Long.MAX_VALUE
    ): Map<String, String>? {
        val headers = LinkedHashMap<String, String>()
        var totalBytes = 0
        while (true) {
            val remainingBytes = (MAX_HEADER_BYTES - totalBytes).coerceAtLeast(0)
            val line = readLine(
                input = input,
                maxBytes = MAX_HEADER_LINE_BYTES,
                deadlineNanos = deadlineNanos,
                maxRawBytes = remainingBytes
            ) ?: return null
            totalBytes += line.byteCount
            if (line.text.isEmpty()) return headers
            val separator = line.text.indexOf(':')
            if (separator <= 0) continue
            val name = line.text.substring(0, separator).trim().lowercase(Locale.ROOT)
            val value = line.text.substring(separator + 1).trim()
            // A repeated header (notably Content-Length) is ambiguous and is rejected.
            if (headers.containsKey(name)) return null
            headers[name] = value
        }
    }

    private fun readLine(
        input: InputStream,
        maxBytes: Int = MAX_REQUEST_LINE_BYTES,
        deadlineNanos: Long = Long.MAX_VALUE,
        maxRawBytes: Int = Int.MAX_VALUE
    ): RawLine? {
        val out = ByteArrayOutputStream(LINE_INITIAL_CAPACITY)
        var rawBytes = 0
        while (true) {
            if (System.nanoTime() > deadlineNanos) throw IOException("HTTP header phase deadline")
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
            if (out.size() > maxBytes) throw IOException("HTTP line too long")
        }
        if (rawBytes > maxRawBytes) throw HeaderTooLargeException()
        return RawLine(out.toString(StandardCharsets.UTF_8.name()), rawBytes)
    }

    private fun readExact(input: InputStream, length: Int): ByteArray? {
        if (length == 0) return ByteArray(0)
        val buffer = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(buffer, offset, length - offset)
            if (read == -1) return null
            offset += read
        }
        return buffer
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
        431 -> "Request Header Fields Too Large"
        500 -> "Internal Server Error"
        503 -> "Service Unavailable"
        else -> "Error"
    }

    private data class RawLine(val text: String, val byteCount: Int)

    private class HeaderTooLargeException : IOException("HTTP headers too large")

    private sealed interface BodyReadResult {
        class Ok(val bytes: ByteArray) : BodyReadResult

        object BadRequest : BodyReadResult

        object LengthRequired : BodyReadResult

        object TooLarge : BodyReadResult
    }

    private fun errorJson(code: String): String = buildJsonObject {
        put("error", code)
    }.toString()

    private companion object {
        // Android's InetAddress.getLoopbackAddress() returns IPv6 ::1, while clients connect to
        // 127.0.0.1, so bind explicitly to the IPv4 loopback address.
        private val LOOPBACK_BIND_ADDRESS = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        private val ALLOWED_LOOPBACK_HOSTS = setOf("127.0.0.1", "localhost", "[::1]", "::1")
        const val PATH_HEALTH = "/health"
        const val PATH_MCP = "/mcp"
        const val HEADER_AUTHORIZATION = "authorization"
        const val HEADER_HOST = "host"
        const val HEADER_ORIGIN = "origin"
        const val HEADER_MCP_PROTOCOL_VERSION = "mcp-protocol-version"
        const val HEADER_MCP_METHOD = "mcp-method"
        const val HEADER_MCP_NAME = "mcp-name"
        const val HEADER_CONTENT_LENGTH = "content-length"
        const val HEADER_TRANSFER_ENCODING = "transfer-encoding"
        const val MAX_BODY_BYTES = 2L * 1024L * 1024L
        const val MAX_REQUEST_LINE_BYTES = 8 * 1024
        const val MAX_HEADER_LINE_BYTES = 16 * 1024
        const val MAX_HEADER_BYTES = 64 * 1024
        const val LINE_INITIAL_CAPACITY = 128
        const val READ_TIMEOUT_MS = 10_000
        const val HEADER_READ_TIMEOUT_MS = 2_000
        const val HEADER_PHASE_TIMEOUT_NANOS = 5_000L * 1_000_000L
        const val MAX_CONCURRENT_CONNECTIONS = 8
        const val WORKER_KEEP_ALIVE_SEC = 60L
        const val STOP_TIMEOUT_MS = 1_000L
        const val ACCEPT_BACKOFF_MS = 50L
    }
}
