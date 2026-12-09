package app.nagisumi.kakehashi.oauth

import app.nagisumi.kakehashi.data.Protocol
import app.nagisumi.kakehashi.data.ProviderConfig
import app.nagisumi.kakehashi.net.GatewayMessage
import app.nagisumi.kakehashi.net.ResponsesCodec
import app.nagisumi.kakehashi.net.ToolCall
import app.nagisumi.kakehashi.net.ToolDefinition
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OAuthLogicTest {
    @Test fun `pkce challenge is base64url sha256 without padding`() {
        // RFC 7636 appendix B test vector.
        assertEquals(
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            Pkce.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"),
        )
        assertFalse(Pkce.verifier().contains('='))
    }

    @Test fun `chatgpt authorize url carries required parameters`() {
        val url = Pkce.chatGptAuthorizeUrl(
            clientId = Pkce.DYNAMIC_CLIENT_ID,
            hostId = "urn:uuid:1234",
            redirectUri = "http://127.0.0.1:51234/auth/callback",
            state = "state value",
            nonce = "nonce",
            codeChallenge = "challenge",
            agentNameHint = "Kakehashi",
        )
        assertTrue(url.startsWith("https://auth.openai.com/api/accounts/authorize?"))
        assertTrue(url.contains("client_id=dynamic_agent_client"))
        assertTrue(url.contains("agent_name_hint=Kakehashi"))
        assertTrue(url.contains("ext_agent_host_id=urn%3Auuid%3A1234"))
        assertTrue(url.contains("redirect_uri=http%3A%2F%2F127.0.0.1%3A51234%2Fauth%2Fcallback"))
        assertTrue(url.contains("chatgpt.tokens.use.direct"))
        assertTrue(url.contains("resource=https%3A%2F%2Fapi.openai.com%2Fv1"))
        assertTrue(url.contains("code_challenge_method=S256"))
    }

    @Test fun `callback parsing decodes parameters`() {
        val params = Pkce.parseCallback(
            "/auth/callback?code=abc%2F123&state=s%20t&client_id=oaiapp_x",
        )
        assertEquals("abc/123", params["code"])
        assertEquals("s t", params["state"])
        assertEquals("oaiapp_x", params["client_id"])
    }

    @Test fun `token response parsing rotates and sets expiry`() {
        val json = JSONObject()
            .put("access_token", "access")
            .put("refresh_token", "refresh")
            .put("id_token", "id")
            .put("expires_in", 3600)
            .put("scope", Pkce.CHATGPT_SCOPES)
        val bundle = TokenBundle.fromTokenResponse(json, "oaiapp_x", 1000)
        assertEquals("access", bundle.accessToken)
        assertEquals(4600, bundle.expiresAtEpochSeconds)
        assertEquals(bundle, TokenBundle.fromJson(bundle.toJson()))
    }

    @Test fun `responses request uses instructions namespace tools and no store`() {
        val provider = ProviderConfig(
            "chatgpt",
            "ChatGPT",
            Protocol.OPENAI,
            "https://api.openai.com/v1",
            model = "model-slug",
        )
        val messages = listOf(
            GatewayMessage("system", "Be careful"),
            GatewayMessage("user", "List files"),
            GatewayMessage(
                "assistant",
                toolCalls = listOf(ToolCall("call1", "list_files", "{}")),
            ),
            GatewayMessage("tool", "result", toolCallId = "call1"),
        )
        val tools = listOf(
            ToolDefinition("list_files", "List", JSONObject().put("type", "object")),
        )
        val request = ResponsesCodec.request(provider, messages, tools)
        assertEquals(false, request.getBoolean("store"))
        assertEquals(true, request.getBoolean("stream"))
        assertEquals("Be careful", request.getString("instructions"))
        val namespace = request.getJSONArray("tools").getJSONObject(0)
        assertEquals("namespace", namespace.getString("type"))
        assertEquals(
            "list_files",
            namespace.getJSONArray("tools").getJSONObject(0).getString("name"),
        )
        assertEquals(
            "function_call_output",
            request.getJSONArray("input").getJSONObject(2).getString("type"),
        )
    }

    @Test fun `responses stream parses completed tool call`() {
        val completed = JSONObject()
            .put("type", "response.completed")
            .put(
                "response",
                JSONObject().put(
                    "output",
                    JSONArray().put(
                        JSONObject()
                            .put("type", "function_call")
                            .put("call_id", "call9")
                            .put("name", "list_files")
                            .put("namespace", "kakehashi")
                            .put("arguments", "{\"path\":\"\"}"),
                    ),
                ),
            )
        val lines = sequenceOf(
            "event: response.completed",
            "data: $completed",
            "data: [DONE]",
        )
        val reply = ResponsesCodec.parseStream("chatgpt", lines)
        assertEquals("list_files", reply.message.toolCalls.single().name)
        assertEquals("call9", reply.message.toolCalls.single().id)
    }

    @Test(expected = Exception::class)
    fun `responses stream without completion fails`() {
        ResponsesCodec.parseStream(
            "chatgpt",
            sequenceOf("data: {\"type\":\"response.output_text.delta\",\"delta\":\"hi\"}"),
        )
    }
}
