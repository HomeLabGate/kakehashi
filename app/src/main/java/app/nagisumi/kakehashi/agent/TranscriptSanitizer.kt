package app.nagisumi.kakehashi.agent

import app.nagisumi.kakehashi.net.GatewayMessage

/**
 * Repairs a stored transcript before it is sent to a provider. Providers
 * reject histories with orphan tool results or assistant tool calls that
 * never got a result, and stale system/error rows must never be replayed.
 * The fresh system prompt is added by the caller, not stored here.
 */
object TranscriptSanitizer {
    fun sanitize(messages: List<GatewayMessage>): List<GatewayMessage> {
        val resultIds = messages
            .filter { it.role == "tool" }
            .mapNotNull { it.toolCallId?.takeIf(String::isNotBlank) }
            .toSet()
        val keptCallIds = mutableSetOf<String>()
        val seenResultIds = mutableSetOf<String>()
        val output = mutableListOf<GatewayMessage>()
        for (message in messages) {
            when (message.role) {
                "user" -> if (message.content.isNotBlank()) {
                    output.add(message.copy(toolCalls = emptyList(), toolCallId = null))
                }
                "assistant" -> {
                    val calls = message.toolCalls
                        .filter { it.id.isNotBlank() && it.name.isNotBlank() && it.id in resultIds }
                        .distinctBy { it.id }
                    if (message.content.isNotBlank() || calls.isNotEmpty()) {
                        keptCallIds.addAll(calls.map { it.id })
                        output.add(message.copy(toolCalls = calls, toolCallId = null))
                    }
                }
                "tool" -> {
                    val id = message.toolCallId
                    if (!id.isNullOrBlank() && id in keptCallIds && seenResultIds.add(id)) {
                        output.add(message.copy(toolCalls = emptyList()))
                    }
                }
                // system, error, and unknown roles are dropped.
                else -> Unit
            }
        }
        return output
    }
}
