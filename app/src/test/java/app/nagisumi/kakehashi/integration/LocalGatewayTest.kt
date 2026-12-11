package app.nagisumi.kakehashi.integration

import app.nagisumi.kakehashi.data.GatewaySettings
import app.nagisumi.kakehashi.data.Protocol
import app.nagisumi.kakehashi.data.ProviderConfig
import app.nagisumi.kakehashi.data.RouteStrategy
import app.nagisumi.kakehashi.data.RouteTarget
import app.nagisumi.kakehashi.net.GatewayMessage
import app.nagisumi.kakehashi.net.GatewayReply
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalGatewayTest {
    private val provider = ProviderConfig(
        "agg", "Aggregator", Protocol.OPENAI, "https://example.test",
        model = "vendor/one", enabled = true,
    )
    private val settings = GatewaySettings(
        providers = listOf(provider),
        strategy = RouteStrategy.FALLBACK,
        combo = listOf(RouteTarget("agg", "vendor/one"), RouteTarget("agg", "vendor/two")),
    )

    private var chatCalls = 0
    private var lastSettings: GatewaySettings? = null

    private fun handler(token: String? = "secret-token") = LocalGatewayHandler(
        settings = { settings },
        chat = { current, _ ->
            chatCalls++
            lastSettings = current
            GatewayReply(
                GatewayMessage("assistant", "hello"),
                "agg",
                JSONObject("""{"usage":{"prompt_tokens":2,"completion_tokens":1,"total_tokens":3}}"""),
                model = "vendor/one",
            )
        },
        tokenMatches = { presented -> LocalEndpointAuth.matches(presented, token) },
        clock = { 1_700_000_000_000 },
        newId = { "chatcmpl-test" },
    )

    private fun auth(token: String = "secret-token") = mapOf("Authorization" to "Bearer $token")

    private val chatBody =
        """{"model":"kakehashi/auto","messages":[{"role":"user","content":"hi"}]}"""

    @Test fun `unauthenticated requests are rejected and never reach providers`() {
        val h = handler()
        assertEquals(401, h.handle("POST", "/v1/chat/completions", emptyMap(), chatBody).status)
        assertEquals(401, h.handle("POST", "/v1/chat/completions", auth("wrong"), chatBody).status)
        assertEquals(401, h.handle("GET", "/v1/models", emptyMap(), "").status)
        assertEquals(0, chatCalls)
        // No token configured at all: still closed, never open.
        val closed = handler(token = null)
        assertEquals(401, closed.handle("POST", "/v1/chat/completions", auth("anything"), chatBody).status)
        assertEquals(0, chatCalls)
    }

    @Test fun `models lists auto plus route targets`() {
        val response = handler().handle("GET", "/v1/models", auth(), "")
        assertEquals(200, response.status)
        val ids = response.body.getJSONArray("data").let { array ->
            (0 until array.length()).map { array.getJSONObject(it).getString("id") }
        }
        assertEquals(listOf("kakehashi/auto", "agg/vendor/one", "agg/vendor/two"), ids)
    }

    @Test fun `chat completion uses the route and returns openai shape`() {
        val response = handler().handle("POST", "/v1/chat/completions", auth(), chatBody)
        assertEquals(200, response.status)
        assertEquals("chat.completion", response.body.getString("object"))
        assertEquals("agg/vendor/one", response.body.getString("model"))
        val choice = response.body.getJSONArray("choices").getJSONObject(0)
        assertEquals("hello", choice.getJSONObject("message").getString("content"))
        assertEquals(3, response.body.getJSONObject("usage").getInt("total_tokens"))
        assertEquals(RouteStrategy.FALLBACK, lastSettings!!.strategy)
    }

    @Test fun `named model becomes a combo of one, unknown model is 404`() {
        val h = handler()
        val named = """{"model":"agg/vendor/two","messages":[{"role":"user","content":"hi"}]}"""
        assertEquals(200, h.handle("POST", "/v1/chat/completions", auth(), named).status)
        assertEquals(RouteStrategy.SINGLE, lastSettings!!.strategy)
        assertEquals(listOf(RouteTarget("agg", "vendor/two")), lastSettings!!.combo)

        val unknown = """{"model":"agg/vendor/three","messages":[{"role":"user","content":"hi"}]}"""
        val response = h.handle("POST", "/v1/chat/completions", auth(), unknown)
        assertEquals(404, response.status)
        assertEquals(
            "model_not_found",
            response.body.getJSONObject("error").getString("code"),
        )
    }

    @Test fun `tools streaming and bad bodies are rejected`() {
        val h = handler()
        val tools = """{"model":"kakehashi/auto","tools":[{"type":"function"}],"messages":[{"role":"user","content":"hi"}]}"""
        assertEquals(400, h.handle("POST", "/v1/chat/completions", auth(), tools).status)
        val stream = """{"model":"kakehashi/auto","stream":true,"messages":[{"role":"user","content":"hi"}]}"""
        assertEquals(400, h.handle("POST", "/v1/chat/completions", auth(), stream).status)
        assertEquals(400, h.handle("POST", "/v1/chat/completions", auth(), "not json").status)
        assertEquals(
            400,
            h.handle("POST", "/v1/chat/completions", auth(), """{"messages":[]}""").status,
        )
        assertEquals(0, chatCalls)
    }

    @Test fun `unknown paths and methods`() {
        val h = handler()
        assertEquals(404, h.handle("GET", "/v1/embeddings", auth(), "").status)
        assertEquals(405, h.handle("GET", "/v1/chat/completions", auth(), "").status)
        assertEquals(405, h.handle("POST", "/v1/models", auth(), "").status)
    }

    @Test fun `provider failures do not leak raw errors`() {
        val failing = LocalGatewayHandler(
            settings = { settings },
            chat = { _, _ -> throw RuntimeException("HTTP 401: key sk-secret for account x") },
            tokenMatches = { LocalEndpointAuth.matches(it, "secret-token") },
        )
        val response = failing.handle("POST", "/v1/chat/completions", auth(), chatBody)
        assertEquals(502, response.status)
        assertFalse(response.body.toString().contains("sk-secret"))
    }

    @Test fun `token comparison`() {
        assertTrue(LocalEndpointAuth.matches("abc", "abc"))
        assertFalse(LocalEndpointAuth.matches("abd", "abc"))
        assertFalse(LocalEndpointAuth.matches("", "abc"))
        assertFalse(LocalEndpointAuth.matches("abc", ""))
        assertFalse(LocalEndpointAuth.matches(null, "abc"))
        assertFalse(LocalEndpointAuth.matches("abc", null))
    }
}
