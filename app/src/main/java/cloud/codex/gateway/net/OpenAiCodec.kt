package cloud.codex.gateway.net

import cloud.codex.gateway.data.ProviderConfig
import org.json.JSONArray
import org.json.JSONObject

object OpenAiCodec {
    fun request(config: ProviderConfig, messages: List<GatewayMessage>, tools: List<ToolDefinition>): JSONObject {
        val body = JSONObject().put("model", config.model).put("messages", JSONArray())
        messages.forEach { message -> body.getJSONArray("messages").put(encodeMessage(message)) }
        if (tools.isNotEmpty()) {
            body.put("tools", JSONArray())
            tools.forEach { tool ->
                body.getJSONArray("tools").put(JSONObject().put("type", "function").put("function", JSONObject()
                    .put("name", tool.name).put("description", tool.description).put("parameters", tool.parameters)))
            }
        }
        return body
    }

    fun parse(providerId: String, raw: JSONObject): GatewayReply {
        val choice = raw.getJSONArray("choices").getJSONObject(0)
        val message = choice.getJSONObject("message")
        val calls = mutableListOf<ToolCall>()
        message.optJSONArray("tool_calls")?.let { array ->
            for (index in 0 until array.length()) {
                val call = array.getJSONObject(index)
                val function = call.getJSONObject("function")
                calls.add(ToolCall(call.getString("id"), function.getString("name"), function.optString("arguments", "{}")))
            }
        }
        val content = when (val value = message.opt("content")) {
            is String -> value
            is JSONArray -> buildString {
                for (index in 0 until value.length()) {
                    val part = value.optJSONObject(index)
                    if (part?.optString("type") == "text") append(part.optString("text"))
                }
            }
            else -> ""
        }
        return GatewayReply(GatewayMessage("assistant", content, calls), providerId, raw)
    }

    private fun encodeMessage(message: GatewayMessage): JSONObject {
        val json = JSONObject().put("role", message.role).put("content", message.content)
        if (message.role == "assistant" && message.toolCalls.isNotEmpty()) {
            json.put("tool_calls", JSONArray())
            message.toolCalls.forEach { call ->
                json.getJSONArray("tool_calls").put(JSONObject()
                    .put("id", call.id).put("type", "function")
                    .put("function", JSONObject().put("name", call.name).put("arguments", call.argumentsJson)))
            }
        }
        if (message.role == "tool") json.put("tool_call_id", message.toolCallId)
        return json
    }
}
