package app.nagisumi.kakehashi.net

import app.nagisumi.kakehashi.data.ProviderConfig
import org.json.JSONArray
import org.json.JSONObject

object AnthropicCodec {
    fun request(
        config: ProviderConfig,
        messages: List<GatewayMessage>,
        tools: List<ToolDefinition>,
    ): JSONObject {
        val body = JSONObject()
            .put("model", config.model)
            .put("max_tokens", 4096)
            .put("messages", JSONArray())
        val system = messages.filter { it.role == "system" }
            .joinToString("\n\n") { it.content }
        if (system.isNotBlank()) body.put("system", system)

        val conversation = messages.filterNot { it.role == "system" }
        var index = 0
        while (index < conversation.size) {
            val wireRole =
                if (conversation[index].role == "assistant") "assistant" else "user"
            val content = JSONArray()
            while (index < conversation.size) {
                val message = conversation[index]
                val nextRole = if (message.role == "assistant") "assistant" else "user"
                if (nextRole != wireRole) break
                appendBlocks(content, message)
                index++
            }
            if (content.length() == 0) {
                content.put(JSONObject().put("type", "text").put("text", "(empty)"))
            }
            body.getJSONArray("messages")
                .put(JSONObject().put("role", wireRole).put("content", content))
        }

        if (tools.isNotEmpty()) {
            body.put("tools", JSONArray())
            tools.forEach { tool ->
                body.getJSONArray("tools").put(
                    JSONObject()
                        .put("name", tool.name)
                        .put("description", tool.description)
                        .put("input_schema", tool.parameters),
                )
            }
            body.put("tool_choice", JSONObject().put("type", "auto"))
        }
        return body
    }

    fun parse(providerId: String, raw: JSONObject): GatewayReply {
        val text = StringBuilder()
        val calls = mutableListOf<ToolCall>()
        val content = raw.optJSONArray("content") ?: JSONArray()
        for (index in 0 until content.length()) {
            val block = content.optJSONObject(index) ?: continue
            when (block.optString("type")) {
                "text" -> text.append(block.optString("text"))
                "tool_use" -> {
                    val name = block.optString("name")
                    if (name.isBlank()) continue
                    calls.add(
                        ToolCall(
                            id = block.optString("id").ifBlank { "call_${index}_$name" },
                            name = name,
                            argumentsJson = inputJson(block.opt("input")),
                        ),
                    )
                }
            }
        }
        return GatewayReply(GatewayMessage("assistant", text.toString(), calls), providerId, raw)
    }

    private fun inputJson(value: Any?): String = when (value) {
        null, JSONObject.NULL -> "{}"
        is JSONObject -> value.toString()
        is String -> value.ifBlank { "{}" }
        else -> JSONObject().put("value", value).toString()
    }

    private fun appendBlocks(content: JSONArray, message: GatewayMessage) {
        if (message.role == "tool") {
            content.put(
                JSONObject()
                    .put("type", "tool_result")
                    .put("tool_use_id", message.toolCallId ?: "")
                    .put("content", message.content.ifBlank { "(no output)" }),
            )
        } else if (message.content.isNotBlank()) {
            content.put(
                JSONObject().put("type", "text").put("text", message.content),
            )
        }
        if (message.role == "assistant") {
            message.toolCalls.forEach { call ->
                content.put(
                    JSONObject()
                        .put("type", "tool_use")
                        .put("id", call.id)
                        .put("name", call.name)
                        .put(
                            "input",
                            runCatching { JSONObject(call.argumentsJson) }
                                .getOrElse { JSONObject() },
                        ),
                )
            }
        }
    }
}
