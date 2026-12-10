package cloud.codex.gateway.net

import cloud.codex.gateway.data.ProviderConfig
import cloud.codex.gateway.data.ProxyConfig
import cloud.codex.gateway.data.RouteTimeouts
import org.json.JSONObject

data class ToolCall(val id: String, val name: String, val argumentsJson: String)
data class GatewayMessage(
    val role: String,
    val content: String = "",
    val toolCalls: List<ToolCall> = emptyList(),
    val toolCallId: String? = null,
)
data class ToolDefinition(val name: String, val description: String, val parameters: JSONObject)
data class GatewayReply(
    val message: GatewayMessage,
    val providerId: String,
    val raw: JSONObject,
    /** Model that actually answered, as reported by the provider or the target. */
    val model: String = "",
)

interface ChatTransport {
    fun send(
        config: ProviderConfig,
        messages: List<GatewayMessage>,
        tools: List<ToolDefinition>,
        proxy: ProxyConfig,
        timeouts: RouteTimeouts = RouteTimeouts(),
    ): GatewayReply
}
