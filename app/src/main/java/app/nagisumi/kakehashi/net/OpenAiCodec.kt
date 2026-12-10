package app.nagisumi.kakehashi.net

import app.nagisumi.kakehashi.data.ProviderConfig
import org.json.JSONArray
import org.json.JSONObject

object OpenAiCodec {
    fun request(
        config: ProviderConfig,
        messages: List<GatewayMessage>,
        tools: List<ToolDefinition>,
    ): JSONObject {
        val body = JSONObject().put("model", config.model).put("messages", JSONArray())
        messages.forEach { body.getJSONArray("messages").put(encodeMessage(it)) }
        if (tools.isNotEmpty()) {
            body.put("tools", JSONArray())
            tools.forEach { tool ->
                body.getJSONArray("tools").put(
                    JSONObject().put("type", "function").put(
                        "function",
                        JSONObject()
                            .put("name", tool.name)
                            .put("description", tool.description)
                            .put("parameters", tool.parameters),
                    ),
                )
            }
            body.put("tool_choice", "auto")
        }
        return body
    }

    fun parse(providerId: String, raw: JSONObject): GatewayReply {
        val message = raw.optJSONArray("choices")
            ?.optJSONObject(0)
            ?.optJSONObject("message")
            ?: JSONObject()
        val calls = mutableListOf<ToolCall>()
        message.optJSONArray("tool_calls")?.let { array ->
            for (index in 0 until array.length()) {
                val call = array.optJSONObject(index) ?: continue
                val function = call.optJSONObject("function") ?: call
                val name = function.optString("name").ifBlank { call.optString("name") }
                if (name.isBlank()) continue
                calls.add(
                    ToolCall(
                        id = call.optString("id").ifBlank { "call_${index}_$name" },
                        name = name,
                        argumentsJson = argumentsJson(function.opt("arguments")),
                    ),
                )
            }
        }
        // Legacy function_call shape some compatible providers still return.
        if (calls.isEmpty()) {
            message.optJSONObject("function_call")?.let { function ->
                val name = function.optString("name")
                if (name.isNotBlank()) {
                    calls.add(
                        ToolCall(
                            id = "call_0_$name",
                            name = name,
                            argumentsJson = argumentsJson(function.opt("arguments")),
                        ),
                    )
                }
            }
        }
        val content = when (val value = message.opt("content")) {
            is String -> value
            is JSONArray -> buildString {
                for (index in 0 until value.length()) {
                    val part = value.optJSONObject(index) ?: continue
                    if (part.optString("type") in setOf("text", "output_text")) {
                        append(part.optString("text"))
                    }
                }
            }
            else -> ""
        }
        return GatewayReply(GatewayMessage("assistant", content, calls), providerId, raw)
    }

    private fun argumentsJson(value: Any?): String = when (value) {
        null, JSONObject.NULL -> "{}"
        is JSONObject -> value.toString()
        is String -> value.ifBlank { "{}" }
        else -> JSONObject().put("value", value).toString()
    }

    private fun encodeMessage(message: GatewayMessage): JSONObject {
        val json = JSONObject().put("role", message.role)
        if (message.role == "assistant" && message.toolCalls.isNotEmpty()) {
            json.put(
                "content",
                if (message.content.isBlank()) JSONObject.NULL else message.content,
            )
            json.put("tool_calls", JSONArray())
            message.toolCalls.forEach { call ->
                json.getJSONArray("tool_calls").put(
                    JSONObject()
                        .put("id", call.id)
                        .put("type", "function")
                        .put(
                            "function",
                            JSONObject()
                                .put("name", call.name)
                                .put("arguments", call.argumentsJson.ifBlank { "{}" }),
                        ),
                )
            }
        } else {
            json.put("content", message.content)
        }
        if (message.role == "tool") json.put("tool_call_id", message.toolCallId ?: "")
        return json
    }
}
