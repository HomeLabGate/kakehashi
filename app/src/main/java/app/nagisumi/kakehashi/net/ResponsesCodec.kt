package app.nagisumi.kakehashi.net

import app.nagisumi.kakehashi.data.ProviderConfig
import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject

/**
 * Responses API codec for Sign in with ChatGPT plan usage: store=false,
 * stream=true, history resent in input, function tools grouped in a
 * namespace as the SIWC preview limitations require.
 */
object ResponsesCodec {
    fun request(
        config: ProviderConfig,
        messages: List<GatewayMessage>,
        tools: List<ToolDefinition>,
    ): JSONObject {
        val body = JSONObject()
            .put("model", config.model)
            .put("store", false)
            .put("stream", true)
        val instructions = messages.filter { it.role == "system" }
            .joinToString("\n\n") { it.content }
        if (instructions.isNotBlank()) body.put("instructions", instructions)
        val input = JSONArray()
        messages.filterNot { it.role == "system" }.forEach { message ->
            when (message.role) {
                "user" -> input.put(
                    JSONObject().put("type", "message").put("role", "user").put(
                        "content",
                        JSONArray().put(
                            JSONObject().put("type", "input_text")
                                .put("text", message.content),
                        ),
                    ),
                )
                "assistant" -> {
                    if (message.content.isNotBlank()) {
                        input.put(
                            JSONObject().put("type", "message").put("role", "assistant")
                                .put(
                                    "content",
                                    JSONArray().put(
                                        JSONObject().put("type", "output_text")
                                            .put("text", message.content),
                                    ),
                                ),
                        )
                    }
                    message.toolCalls.forEach { call ->
                        input.put(
                            JSONObject()
                                .put("type", "function_call")
                                .put("call_id", call.id)
                                .put("name", call.name)
                                .put("namespace", NAMESPACE)
                                .put("arguments", call.argumentsJson.ifBlank { "{}" }),
                        )
                    }
                }
                "tool" -> input.put(
                    JSONObject()
                        .put("type", "function_call_output")
                        .put("call_id", message.toolCallId ?: "")
                        .put("output", message.content),
                )
            }
        }
        body.put("input", input)
        if (tools.isNotEmpty()) {
            val namespaceTools = JSONArray()
            tools.forEach { tool ->
                namespaceTools.put(
                    JSONObject()
                        .put("type", "function")
                        .put("name", tool.name)
                        .put("description", tool.description)
                        .put("parameters", tool.parameters),
                )
            }
            body.put(
                "tools",
                JSONArray().put(
                    JSONObject()
                        .put("type", "namespace")
                        .put("name", NAMESPACE)
                        .put(
                            "description",
                            "Kakehashi workspace and web tools, executed on device.",
                        )
                        .put("tools", namespaceTools),
                ),
            )
        }
        return body
    }

    /**
     * Parses an SSE stream. Success requires response.completed; failed,
     * incomplete, and interrupted streams throw with a safe message.
     */
    fun parseStream(providerId: String, lines: Sequence<String>, sink: StreamSink = StreamSink.NONE): GatewayReply {
        val deltaText = StringBuilder()
        var completed: JSONObject? = null
        for (line in lines) {
            val trimmed = line.trim()
            if (!trimmed.startsWith("data:")) continue
            val data = trimmed.removePrefix("data:").trim()
            if (data.isBlank() || data == "[DONE]") continue
            val event = runCatching { JSONObject(data) }.getOrNull() ?: continue
            when (event.optString("type")) {
                "response.output_text.delta" -> {
                    val delta = event.optString("delta")
                    if (delta.isNotEmpty()) {
                        deltaText.append(delta)
                        sink.onTextDelta(delta)
                    }
                }
                "response.function_call_arguments.delta" -> sink.onToolCallDelta()
                // Reasoning summary/text: not shown, but a sign of life that
                // refreshes the first-token deadline.
                "response.reasoning_summary_text.delta",
                "response.reasoning_text.delta" -> {
                    if (event.optString("delta").isNotEmpty()) sink.onReasoningDelta()
                }
                "response.output_item.added" -> {
                    when (event.optJSONObject("item")?.optString("type")) {
                        "function_call" -> sink.onToolCallDelta()
                        "reasoning" -> sink.onReasoningDelta()
                    }
                }
                "response.completed" -> completed = event.optJSONObject("response")
                "response.failed", "response.incomplete", "error" -> {
                    val error = event.optJSONObject("response")?.optJSONObject("error")
                        ?: event.optJSONObject("error")
                    val code = error?.optString("code").orEmpty()
                    val message = error?.optString("message").orEmpty()
                    throw IOException(
                        listOf(code, message).filter { it.isNotBlank() }
                            .joinToString(": ")
                            .ifBlank { "ChatGPT response failed" },
                    )
                }
            }
        }
        val response = completed
            ?: throw IOException("ChatGPT stream ended without completion")
        val text = StringBuilder()
        val calls = mutableListOf<ToolCall>()
        val output = response.optJSONArray("output") ?: JSONArray()
        for (index in 0 until output.length()) {
            val item = output.optJSONObject(index) ?: continue
            when (item.optString("type")) {
                "message" -> {
                    val content = item.optJSONArray("content") ?: JSONArray()
                    for (partIndex in 0 until content.length()) {
                        val part = content.optJSONObject(partIndex) ?: continue
                        if (part.optString("type") in setOf("output_text", "text")) {
                            text.append(part.optString("text"))
                        }
                    }
                }
                "function_call" -> {
                    val name = item.optString("name")
                    if (name.isBlank()) continue
                    calls.add(
                        ToolCall(
                            id = item.optString("call_id")
                                .ifBlank { item.optString("id") }
                                .ifBlank { "call_${index}_$name" },
                            name = name,
                            argumentsJson = when (val args = item.opt("arguments")) {
                                is JSONObject -> args.toString()
                                is String -> args.ifBlank { "{}" }
                                else -> "{}"
                            },
                        ),
                    )
                }
            }
        }
        val content = text.toString().ifBlank { deltaText.toString() }
        return GatewayReply(GatewayMessage("assistant", content, calls), providerId, response)
    }

    private const val NAMESPACE = "kakehashi"
}
