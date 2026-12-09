package app.nagisumi.kakehashi.net

import app.nagisumi.kakehashi.data.Protocol
import app.nagisumi.kakehashi.data.ProviderConfig
import app.nagisumi.kakehashi.data.ProxyConfig
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class HttpChatTransportTest {
    @Test fun `openai transport sends request and parses response over http`() {
        val response = JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", "local test")))).toString()
        val fixture = RawHttpServer(response)
        try {
            val provider = ProviderConfig("local", "Local test", Protocol.OPENAI, "http://127.0.0.1:${fixture.port}/v1", "fake-test-key", "test-model", true)
            val reply = HttpChatTransport().send(provider, listOf(GatewayMessage("user", "hello")), emptyList(), ProxyConfig())
            fixture.await()
            assertEquals("local test", reply.message.content)
            assertEquals("Bearer fake-test-key", fixture.headers["authorization"])
            assertEquals("test-model", JSONObject(fixture.body).getString("model"))
        } finally { fixture.close() }
    }

    @Test fun `anthropic transport sends versioned headers`() {
        val response = JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", "anthropic test"))).toString()
        val fixture = RawHttpServer(response)
        try {
            val provider = ProviderConfig("local", "Local test", Protocol.ANTHROPIC, "http://127.0.0.1:${fixture.port}", "fake-test-key", "test-model", true)
            val reply = HttpChatTransport().send(provider, listOf(GatewayMessage("user", "hello")), emptyList(), ProxyConfig())
            fixture.await()
            assertEquals("anthropic test", reply.message.content)
            assertEquals("fake-test-key", fixture.headers["x-api-key"])
            assertEquals("2023-06-01", fixture.headers["anthropic-version"])
        } finally { fixture.close() }
    }

    private class RawHttpServer(response: String) {
        private val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val port: Int = server.localPort
        @Volatile var body: String = ""
        @Volatile var headers: Map<String, String> = emptyMap()
        private val worker = thread(isDaemon = true) {
            runCatching {
                server.accept().use { socket ->
                    val input = socket.getInputStream().buffered()
                    val captured = mutableMapOf<String, String>()
                    readLine(input) // HTTP request line.
                    while (true) {
                        val line = readLine(input)
                        if (line.isEmpty()) break
                        val parts = line.split(':', limit = 2)
                        if (parts.size == 2) captured[parts[0].lowercase()] = parts[1].trim()
                    }
                    headers = captured
                    body = String(input.readNBytes(captured["content-length"]?.toIntOrNull() ?: 0), Charsets.UTF_8)
                    val bytes = response.toByteArray(Charsets.UTF_8)
                    socket.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(bytes)
                        flush()
                    }
                }
            }
        }
        fun await() = worker.join(5_000)
        fun close() { server.close(); worker.join(1_000) }
        private fun readLine(input: InputStream): String {
            val output = ByteArrayOutputStream()
            while (true) {
                when (val next = input.read()) {
                    -1, 10 -> return String(output.toByteArray(), Charsets.UTF_8)
                    13 -> Unit
                    else -> output.write(next)
                }
            }
        }
    }
}
