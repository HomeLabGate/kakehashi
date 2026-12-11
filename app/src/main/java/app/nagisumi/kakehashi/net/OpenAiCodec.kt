package app.nagisumi.kakehashi.net

import app.nagisumi.kakehashi.data.ProviderConfig
import org.json.JSONArray
import java.io.IOException
import org.json.JSONObject

object OpenAiCodec {
    fun request(
        config: ProviderConfig,
        messages: List<GatewayMessage>,
        tools: List<ToolDefinition>,
        stream: Boolean = false,
    ): JSONObject {
        val body = JSONObject().put("model", config.model).put("messages", JSONArray())
        if (stream) body.put("stream", true)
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

    /**
     * Assembles an SSE `chat.completion.chunk` stream: content deltas are
     * forwarded to [sink] as they arrive and tool-call deltas are assembled
     * by their `index` (id once, name and arguments as fragments). Throws on
     * an error event, or if the stream ends with neither a finish reason nor
     * any delta, so the router can fail over while nothing was shown.
     */
    fun parseStream(providerId: String, lines: Sequence<String>, sink: StreamSink): GatewayReply {
        val events = SseEvents(lines.iterator())
        val content = StringBuilder()
        val tools = sortedMapOf<Int, ToolBuilder>()
        var finishReason: String? = null
        var usage: JSONObject? = null
        var sawDelta = false
        while (true) {
            val event = events.next() ?: break
            if (event.has("error") && !event.isNull("error")) {
                throw IOException(streamErrorMessage(event, "Provider stream failed"))
            }
            event.optJSONObject("usage")?.let { usage = it }
            val choice = event.optJSONArray("choices")?.optJSONObject(0) ?: continue
            choice.optString("finish_reason").takeIf { it.isNotBlank() }?.let { finishReason = it }
            val delta = choice.optJSONObject("delta") ?: choice.optJSONObject("message") ?: continue
            // Reasoning is never shown or assembled into the reply; it only
            // proves the model is alive, refreshing the first-token deadline.
            if (reasoningText(delta).isNotEmpty()) sink.onReasoningDelta()
            val text = deltaText(delta.opt("content"))
            if (text.isNotEmpty()) {
                sawDelta = true
                content.append(text)
                sink.onTextDelta(text)
            }
            delta.optJSONArray("tool_calls")?.let { array ->
                for (i in 0 until array.length()) {
                    val call = array.optJSONObject(i) ?: continue
                    val builder = tools.getOrPut(call.optInt("index", i)) { ToolBuilder() }
                    val function = call.optJSONObject("function") ?: call
                    call.optString("id").takeIf { it.isNotBlank() }?.let {
                        if (builder.id.isBlank()) builder.id = it
                    }
                    builder.name.append(function.optString("name"))
                    builder.arguments.append(argumentsFragment(function.opt("arguments")))
                    sawDelta = true
                    sink.onToolCallDelta()
                }
            }
            // Legacy function_call delta shape.
            delta.optJSONObject("function_call")?.let { function ->
                val builder = tools.getOrPut(0) { ToolBuilder() }
                builder.name.append(function.optString("name"))
                builder.arguments.append(argumentsFragment(function.opt("arguments")))
                sawDelta = true
                sink.onToolCallDelta()
            }
        }
        if (!sawDelta && finishReason == null) {
            throw IOException("Provider stream ended without a reply")
        }
        val calls = tools.entries.mapNotNull { (index, builder) ->
            val name = builder.name.toString()
            if (name.isBlank()) null else ToolCall(
                id = builder.id.ifBlank { "call_${index}_$name" },
                name = name,
                argumentsJson = builder.arguments.toString().ifBlank { "{}" },
            )
        }
        val message = GatewayMessage("assistant", content.toString(), calls)
        val raw = JSONObject().put(
            "choices",
            JSONArray().put(
                JSONObject()
                    .put("finish_reason", finishReason ?: JSONObject.NULL)
                    .put("message", JSONObject().put("role", "assistant").put("content", message.content)),
            ),
        )
        usage?.let { raw.put("usage", it) }
        return GatewayReply(message, providerId, raw)
    }

    private class ToolBuilder {
        var id: String = ""
        val name = StringBuilder()
        val arguments = StringBuilder()
    }

    /**
     * Reasoning fragments under the field names compatible providers use:
     * `reasoning_content` (DeepSeek-style), `reasoning` (OpenRouter-style),
     * or `reasoning_details` entries carrying `text`/`summary`.
     */
    private fun reasoningText(delta: JSONObject): String {
        (delta.opt("reasoning_content") as? String)?.takeIf { it.isNotEmpty() }?.let { return it }
        (delta.opt("reasoning") as? String)?.takeIf { it.isNotEmpty() }?.let { return it }
        val details = delta.optJSONArray("reasoning_details") ?: return ""
        return buildString {
            for (i in 0 until details.length()) {
                val part = details.optJSONObject(i) ?: continue
                append(part.optString("text"))
                append(part.optString("summary"))
            }
        }
    }

    private fun deltaText(value: Any?): String = when (value) {
        is String -> value
        is JSONArray -> buildString {
            for (i in 0 until value.length()) {
                val part = value.optJSONObject(i) ?: continue
                if (part.optString("type") in setOf("text", "output_text")) append(part.optString("text"))
            }
        }
        else -> ""
    }

    private fun argumentsFragment(value: Any?): String = when (value) {
        null, JSONObject.NULL -> ""
        is JSONObject -> value.toString()
        is String -> value
        else -> value.toString()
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
