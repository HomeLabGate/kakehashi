package app.nagisumi.kakehashi.net

import app.nagisumi.kakehashi.data.Protocol
import app.nagisumi.kakehashi.data.ProviderConfig
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class AnthropicCodecTest {
    private val provider = ProviderConfig("claude", "Claude", Protocol.ANTHROPIC, "https://example.test", model = "claude")

    @Test fun `request groups consecutive tool results into one user turn`() {
        val messages = listOf(
            GatewayMessage("system", "Be careful"),
            GatewayMessage("user", "Use tools"),
            GatewayMessage("assistant", toolCalls = listOf(ToolCall("one", "list_files", "{}"), ToolCall("two", "read_file", "{\"path\":\"a\"}"))),
            GatewayMessage("tool", "one result", toolCallId = "one"),
            GatewayMessage("tool", "two result", toolCallId = "two"),
        )
        val request = AnthropicCodec.request(provider, messages, emptyList())
        val wire = request.getJSONArray("messages")
        assertEquals(3, wire.length())
        assertEquals(2, wire.getJSONObject(2).getJSONArray("content").length())
        assertEquals("Be careful", request.getString("system"))
        assertEquals("tool_use", wire.getJSONObject(1).getJSONArray("content").getJSONObject(0).getString("type"))
    }

    @Test fun `parse reads anthropic content blocks`() {
        val raw = JSONObject().put("content", JSONArray()
            .put(JSONObject().put("type", "text").put("text", "Hello"))
            .put(JSONObject().put("type", "tool_use").put("id", "x").put("name", "web_fetch").put("input", JSONObject().put("url", "https://example.test"))))
        val reply = AnthropicCodec.parse("claude", raw)
        assertEquals("Hello", reply.message.content)
        assertEquals("web_fetch", reply.message.toolCalls.single().name)
    }

    @Test fun `parse handles blank id and string input`() {
        val raw = JSONObject().put("content", JSONArray()
            .put(JSONObject().put("type", "tool_use").put("name", "list_files")
                .put("input", "{\"path\":\"\"}")))
        val reply = AnthropicCodec.parse("claude", raw)
        assertEquals("call_0_list_files", reply.message.toolCalls.single().id)
        assertEquals("{\"path\":\"\"}", reply.message.toolCalls.single().argumentsJson)
    }
}
