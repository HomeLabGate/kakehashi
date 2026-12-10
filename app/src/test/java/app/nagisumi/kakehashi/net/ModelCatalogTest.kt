package app.nagisumi.kakehashi.net

import app.nagisumi.kakehashi.data.Protocol
import app.nagisumi.kakehashi.data.ProviderConfig
import app.nagisumi.kakehashi.data.ProxyConfig
import app.nagisumi.kakehashi.data.RouteTimeouts
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import kotlin.concurrent.thread
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ModelCatalogTest {
    @Test fun `openai list is parsed, deduplicated and sorted`() {
        val json = JSONObject("""{"object":"list","data":[{"id":"zeta"},{"id":"Alpha"},{"id":"zeta"},{"id":""}]}""")
        assertEquals(listOf("Alpha", "zeta"), ModelListCodec.parseOpenAi(json).map { it.id })
    }

    @Test fun `gemini model names lose the models prefix`() {
        val compat = JSONObject("""{"data":[{"id":"models/gemini-2.0-flash"}]}""")
        val native = JSONObject("""{"models":[{"name":"models/gemini-pro","displayName":"Gemini Pro"}]}""")
        assertEquals("gemini-2.0-flash", ModelListCodec.parseOpenAi(compat).single().id)
        assertEquals("Gemini Pro", ModelListCodec.parseOpenAi(native).single().label)
    }

    @Test fun `anthropic page returns cursor only when more pages exist`() {
        val more = JSONObject("""{"data":[{"id":"claude-a","display_name":"Claude A"}],"has_more":true,"last_id":"claude-a"}""")
        val (models, next) = ModelListCodec.parseAnthropic(more)
        assertEquals("Claude A", models.single().label)
        assertEquals("claude-a", next)
        assertNull(ModelListCodec.parseAnthropic(JSONObject("""{"data":[],"has_more":false}""")).second)
    }

    @Test fun `model urls follow each protocol`() {
        val openAi = ProviderConfig("o", "o", Protocol.OPENAI, "https://api.example.com/v1/", model = "m")
        val anthropic = openAi.copy(protocol = Protocol.ANTHROPIC, baseUrl = "https://api.example.com")
        assertEquals("https://api.example.com/v1/models", ModelListCodec.firstUrl(openAi))
        assertEquals("https://api.example.com/v1/models?limit=1000", ModelListCodec.firstUrl(anthropic))
    }

    @Test fun `fetch sends bearer key and parses models over http`() {
        val server = OneShotServer("""{"data":[{"id":"b-model"},{"id":"a-model"}]}""")
        try {
            val provider = ProviderConfig("p", "p", Protocol.OPENAI, "http://127.0.0.1:${server.port}/v1", "fake-test-key", "m")
            val models = ModelCatalog(null).fetch(provider, ProxyConfig())
            server.await()
            assertEquals(listOf("a-model", "b-model"), models.map { it.id })
            assertEquals("GET /v1/models HTTP/1.1", server.requestLine)
            assertEquals("Bearer fake-test-key", server.headers["authorization"])
        } finally { server.close() }
    }

    @Test fun `chat transport gives up on a provider that never answers`() {
        val silent = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val holder = thread(isDaemon = true) { runCatching { silent.accept().use { Thread.sleep(5_000) } } }
        try {
            val provider = ProviderConfig("p", "p", Protocol.OPENAI, "http://127.0.0.1:${silent.localPort}/v1", "k", "m")
            val started = System.currentTimeMillis()
            try {
                HttpChatTransport().send(provider, listOf(GatewayMessage("user", "hi")), emptyList(), ProxyConfig(), RouteTimeouts(connectMs = 1_000, responseMs = 1_000))
                fail("expected timeout")
            } catch (error: SocketTimeoutException) {
                assertTrue(System.currentTimeMillis() - started < 4_000)
            }
        } finally { silent.close(); holder.interrupt() }
    }

    private class OneShotServer(response: String) {
        private val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val port: Int = server.localPort
        @Volatile var requestLine = ""
        @Volatile var headers: Map<String, String> = emptyMap()
        private val worker = thread(isDaemon = true) {
            runCatching {
                server.accept().use { socket ->
                    val input = socket.getInputStream().buffered()
                    requestLine = readLine(input)
                    val captured = mutableMapOf<String, String>()
                    while (true) {
                        val line = readLine(input)
                        if (line.isEmpty()) break
                        val parts = line.split(':', limit = 2)
                        if (parts.size == 2) captured[parts[0].lowercase()] = parts[1].trim()
                    }
                    headers = captured
                    val bytes = response.toByteArray()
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
                    -1, 10 -> return String(output.toByteArray())
                    13 -> Unit
                    else -> output.write(next)
                }
            }
        }
    }
}
