package app.nagisumi.kakehashi.net

import app.nagisumi.kakehashi.data.ProviderConfig
import app.nagisumi.kakehashi.data.ProxyConfig
import app.nagisumi.kakehashi.data.RouteTimeouts
import org.json.JSONObject

data class ToolCall(val id: String, val name: String, val argumentsJson: String)
data class GatewayMessage(
    val role: String,
    val content: String = "",
    val toolCalls: List<ToolCall> = emptyList(),
    val toolCallId: String? = null,
)
data class ToolDefinition(val name: String, val description: String, val parameters: JSONObject)
data class GatewayReply(val message: GatewayMessage, val providerId: String, val raw: JSONObject)

interface ChatTransport {
    fun send(
        config: ProviderConfig,
        messages: List<GatewayMessage>,
        tools: List<ToolDefinition>,
        proxy: ProxyConfig,
        timeouts: RouteTimeouts = RouteTimeouts(),
    ): GatewayReply
}
