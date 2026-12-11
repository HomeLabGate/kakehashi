package app.nagisumi.kakehashi.net

import app.nagisumi.kakehashi.data.Protocol
import app.nagisumi.kakehashi.data.ProviderConfig
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAiCodecTest {
    private val provider = ProviderConfig("test", "Test", Protocol.OPENAI, "https://example.test/v1", model = "model")

    @Test fun `request preserves tools and tool responses`() {
        val messages = listOf(
            GatewayMessage("user", "Read a file"),
            GatewayMessage("assistant", toolCalls = listOf(ToolCall("call1", "read_file", "{\"path\":\"a.txt\"}"))),
            GatewayMessage("tool", "file text", toolCallId = "call1"),
        )
        val tools = listOf(ToolDefinition("read_file", "Read", JSONObject().put("type", "object")))
        val request = OpenAiCodec.request(provider, messages, tools).toString()
        assertTrue(request.contains("tool_call_id"))
        assertTrue(request.contains("read_file"))
        assertTrue(request.contains("a.txt"))
    }

    @Test fun `parse reads text and tool calls`() {
        val call = JSONObject().put("id", "abc").put("type", "function").put("function", JSONObject().put("name", "list_files").put("arguments", "{}"))
        val message = JSONObject().put("role", "assistant").put("content", "Checking").put("tool_calls", JSONArray().put(call))
        val raw = JSONObject().put("choices", JSONArray().put(JSONObject().put("message", message)))
        val reply = OpenAiCodec.parse("test", raw)
        assertEquals("Checking", reply.message.content)
        assertEquals("list_files", reply.message.toolCalls.single().name)
        assertEquals("test", reply.providerId)
    }

    @Test fun `parse handles blank id object arguments and legacy function call`() {
        val call = JSONObject().put("type", "function")
            .put("function", JSONObject().put("name", "list_files")
                .put("arguments", JSONObject().put("path", "")))
        val message = JSONObject().put("role", "assistant")
            .put("content", JSONObject.NULL)
            .put("tool_calls", JSONArray().put(call))
        val raw = JSONObject().put("choices", JSONArray().put(JSONObject().put("message", message)))
        val reply = OpenAiCodec.parse("test", raw)
        assertEquals("call_0_list_files", reply.message.toolCalls.single().id)
        assertTrue(reply.message.toolCalls.single().argumentsJson.contains("path"))

        val legacy = JSONObject().put("choices", JSONArray().put(JSONObject().put("message",
            JSONObject().put("function_call",
                JSONObject().put("name", "read_file").put("arguments", "{\"path\":\"a\"}")))))
        assertEquals("read_file", OpenAiCodec.parse("test", legacy).message.toolCalls.single().name)
    }

    @Test fun `request encodes blank assistant content with tool calls as null`() {
        val messages = listOf(GatewayMessage("assistant",
            toolCalls = listOf(ToolCall("a", "list_files", "{}"))))
        val wire = OpenAiCodec.request(provider, messages, emptyList())
            .getJSONArray("messages").getJSONObject(0)
        assertTrue(wire.isNull("content"))
        assertEquals("a", wire.getJSONArray("tool_calls").getJSONObject(0).getString("id"))
    }
}
