package app.nagisumi.kakehashi.net

import app.nagisumi.kakehashi.data.ProviderConfig
import org.json.JSONArray
import java.io.IOException
import org.json.JSONObject

object AnthropicCodec {
    fun request(
        config: ProviderConfig,
        messages: List<GatewayMessage>,
        tools: List<ToolDefinition>,
        stream: Boolean = false,
    ): JSONObject {
        val body = JSONObject()
            .put("model", config.model)
            .put("max_tokens", 4096)
            .put("messages", JSONArray())
        if (stream) body.put("stream", true)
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

    /**
     * Assembles an Anthropic SSE stream: `text_delta` fragments go to [sink]
     * as they arrive and `input_json_delta` fragments are concatenated per
     * content block. A `tool_use` block start counts as the first token, so
     * a tool-only reply is not aborted while its input is still arriving.
     * Throws on an `error` event, or if the stream ends with no delta and
     * no stop reason, so the router can fail over while nothing was shown.
     */
    fun parseStream(providerId: String, lines: Sequence<String>, sink: StreamSink): GatewayReply {
        val events = SseEvents(lines.iterator())
        val blocks = sortedMapOf<Int, BlockBuilder>()
        var stopReason: String? = null
        var usage: JSONObject? = null
        var sawDelta = false
        while (true) {
            val event = events.next() ?: break
            when (event.optString("type")) {
                "message_start" -> event.optJSONObject("message")
                    ?.optJSONObject("usage")?.let { usage = it }
                "content_block_start" -> {
                    val block = event.optJSONObject("content_block") ?: continue
                    val builder = blocks.getOrPut(event.optInt("index", blocks.size)) { BlockBuilder() }
                    builder.type = block.optString("type")
                    if (builder.type == "tool_use") {
                        builder.id = block.optString("id")
                        builder.name = block.optString("name")
                        // Some compatible providers send the whole input here
                        // and no input_json_delta fragments after it.
                        block.optJSONObject("input")?.takeIf { it.length() > 0 }
                            ?.let { builder.initialInput = it.toString() }
                        sawDelta = true
                        sink.onToolCallDelta()
                    } else if (builder.type == "thinking" || builder.type == "redacted_thinking") {
                        // The model started thinking: a sign of life that
                        // refreshes the first-token deadline. The thinking
                        // itself is not shown or assembled into the reply.
                        sink.onReasoningDelta()
                    } else if (builder.type == "text") {
                        val text = block.optString("text")
                        if (text.isNotEmpty()) {
                            builder.text.append(text)
                            sawDelta = true
                            sink.onTextDelta(text)
                        }
                    }
                }
                "content_block_delta" -> {
                    val delta = event.optJSONObject("delta") ?: continue
                    val builder = blocks.getOrPut(event.optInt("index", blocks.size)) { BlockBuilder() }
                    when (delta.optString("type")) {
                        "text_delta" -> {
                            val text = delta.optString("text")
                            if (text.isNotEmpty()) {
                                if (builder.type.isBlank()) builder.type = "text"
                                builder.text.append(text)
                                sawDelta = true
                                sink.onTextDelta(text)
                            }
                        }
                        "input_json_delta" -> {
                            if (builder.type.isBlank()) builder.type = "tool_use"
                            builder.inputJson.append(delta.optString("partial_json"))
                            sawDelta = true
                            sink.onToolCallDelta()
                        }
                        "thinking_delta" -> {
                            // Not shown and not a first token, but a sign of
                            // life: refreshes the first-token deadline so a
                            // thinking model is not failed over mid-thought.
                            if (delta.optString("thinking").isNotEmpty()) {
                                sink.onReasoningDelta()
                            }
                        }
                        "signature_delta" -> {
                            // End-of-thinking marker; also proof of life.
                            if (delta.optString("signature").isNotEmpty()) {
                                sink.onReasoningDelta()
                            }
                        }
                    }
                }
                "message_delta" -> {
                    event.optJSONObject("delta")?.optString("stop_reason")
                        ?.takeIf { it.isNotBlank() }?.let { stopReason = it }
                    event.optJSONObject("usage")?.let { usage = it }
                }
                "error" -> throw IOException(streamErrorMessage(event, "Provider stream failed"))
                // ping, content_block_stop, message_stop: nothing to assemble.
            }
        }
        if (!sawDelta && stopReason == null) {
            throw IOException("Provider stream ended without a reply")
        }
        val text = StringBuilder()
        val calls = mutableListOf<ToolCall>()
        blocks.entries.forEach { (index, builder) ->
            when (builder.type) {
                "text" -> text.append(builder.text)
                "tool_use" -> if (builder.name.isNotBlank()) {
                    calls.add(
                        ToolCall(
                            id = builder.id.ifBlank { "call_${index}_${builder.name}" },
                            name = builder.name,
                            argumentsJson = builder.inputJson.toString()
                                .ifBlank { builder.initialInput.ifBlank { "{}" } },
                        ),
                    )
                }
            }
        }
        val raw = JSONObject().put("stop_reason", stopReason ?: JSONObject.NULL)
        usage?.let { raw.put("usage", it) }
        return GatewayReply(GatewayMessage("assistant", text.toString(), calls), providerId, raw)
    }

    private class BlockBuilder {
        var type: String = ""
        var id: String = ""
        var name: String = ""
        var initialInput: String = ""
        val text = StringBuilder()
        val inputJson = StringBuilder()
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
