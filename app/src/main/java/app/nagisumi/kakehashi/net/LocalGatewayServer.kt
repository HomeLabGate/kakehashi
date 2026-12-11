package app.nagisumi.kakehashi.net

import app.nagisumi.kakehashi.integration.LocalGatewayHandler
import java.io.BufferedInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import org.json.JSONObject

/**
 * Minimal HTTP/1.1 server for the local OpenAI-compatible endpoint.
 * Binds 127.0.0.1 only — never a LAN or wildcard address — accepts a bounded
 * number of concurrent connections, caps header/body sizes, and answers one
 * request per connection. All routing/auth decisions live in
 * [LocalGatewayHandler]; this class only moves bytes.
 */
class LocalGatewayServer(
    private val port: Int,
    private val handler: LocalGatewayHandler,
) {
    private var socket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private val workers = Executors.newFixedThreadPool(MAX_CONCURRENT) { runnable ->
        Thread(runnable, "kakehashi-local-endpoint").apply { isDaemon = true }
    }
    private val permits = Semaphore(MAX_CONCURRENT)

    @Volatile
    var running: Boolean = false
        private set

    @Synchronized
    fun start() {
        if (running) return
        val server = ServerSocket(port, BACKLOG, InetAddress.getByName("127.0.0.1"))
        socket = server
        running = true
        acceptThread = Thread({
            while (running) {
                val client = try {
                    server.accept()
                } catch (error: Exception) {
                    break // socket closed by stop(), or unrecoverable
                }
                if (!client.inetAddress.isLoopbackAddress || !permits.tryAcquire()) {
                    runCatching { client.close() }
                    continue
                }
                workers.execute {
                    try {
                        serve(client)
                    } catch (error: Exception) {
                        runCatching { client.close() }
                    } finally {
                        permits.release()
                    }
                }
            }
        }, "kakehashi-local-endpoint-accept").apply { isDaemon = true; start() }
    }

    @Synchronized
    fun stop() {
        running = false
        runCatching { socket?.close() }
        socket = null
        acceptThread = null
        workers.shutdownNow()
    }

    private fun serve(client: Socket) {
        client.use { socket ->
            socket.soTimeout = READ_TIMEOUT_MS
            val input = BufferedInputStream(socket.getInputStream())
            val headerBytes = readUntilHeaderEnd(input) ?: return
            val headerText = headerBytes.toString(Charsets.ISO_8859_1)
            val lines = headerText.split("\r\n")
            val requestParts = lines.firstOrNull()?.split(' ').orEmpty()
            if (requestParts.size < 2) return respond(socket, 400, errorBody("Malformed request"))
            val headers = mutableMapOf<String, String>()
            for (line in lines.drop(1)) {
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim()] = line.substring(colon + 1).trim()
                }
            }
            if (headers.keys.any { it.equals("Transfer-Encoding", ignoreCase = true) }) {
                return respond(socket, 400, errorBody("Chunked requests are not supported"))
            }
            val contentLength = headers.entries
                .firstOrNull { it.key.equals("Content-Length", ignoreCase = true) }
                ?.value?.toIntOrNull() ?: 0
            if (contentLength < 0 || contentLength > MAX_BODY_BYTES) {
                return respond(socket, 413, errorBody("Request body too large"))
            }
            val bodyBytes = ByteArray(contentLength)
            var offset = 0
            while (offset < contentLength) {
                val read = input.read(bodyBytes, offset, contentLength - offset)
                if (read < 0) return respond(socket, 400, errorBody("Truncated request body"))
                offset += read
            }
            val response = handler.handle(
                method = requestParts[0],
                path = requestParts[1],
                headers = headers,
                body = bodyBytes.toString(Charsets.UTF_8),
            )
            respond(socket, response.status, response.body.toString())
        }
    }

    /** Reads up to the blank line ending the headers; null when oversized/EOF. */
    private fun readUntilHeaderEnd(input: BufferedInputStream): ByteArray? {
        val buffer = java.io.ByteArrayOutputStream()
        var matched = 0 // progress through "\r\n\r\n"
        while (buffer.size() <= MAX_HEADER_BYTES) {
            val next = input.read()
            if (next < 0) return null
            buffer.write(next)
            matched = when {
                next == '\r'.code && (matched == 0 || matched == 2) -> matched + 1
                next == '\n'.code && (matched == 1 || matched == 3) -> matched + 1
                else -> 0
            }
            if (matched == 4) return buffer.toByteArray()
        }
        return null
    }

    private fun respond(socket: Socket, status: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $status ${reason(status)}\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        socket.getOutputStream().apply {
            write(head.toByteArray(Charsets.ISO_8859_1))
            write(bytes)
            flush()
        }
    }

    private fun errorBody(message: String): String = JSONObject().put(
        "error",
        JSONObject()
            .put("message", message)
            .put("type", "invalid_request_error")
            .put("code", "invalid_request"),
    ).toString()

    private fun reason(status: Int): String = when (status) {
        200 -> "OK"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        413 -> "Payload Too Large"
        429 -> "Too Many Requests"
        502 -> "Bad Gateway"
        else -> "Error"
    }

    companion object {
        private const val BACKLOG = 8
        private const val MAX_CONCURRENT = 4
        private const val MAX_HEADER_BYTES = 16 * 1024
        private const val MAX_BODY_BYTES = 1024 * 1024
        private const val READ_TIMEOUT_MS = 30_000
    }
}
