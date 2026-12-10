package app.nagisumi.kakehashi.net

import app.nagisumi.kakehashi.data.ProviderConfig
import app.nagisumi.kakehashi.data.ProxyConfig
import app.nagisumi.kakehashi.data.RouteStrategy
import java.io.IOException

class GatewayRouter(
    private val transport: ChatTransport,
    private val rateLimiter: RateLimiter = RateLimiter(),
) {
    private var roundRobinCursor = 0

    @Synchronized
    fun send(
        providers: List<ProviderConfig>,
        strategy: RouteStrategy,
        proxy: ProxyConfig,
        messages: List<GatewayMessage>,
        tools: List<ToolDefinition>,
        onAttempt: (ProviderConfig) -> Unit = {},
    ): GatewayReply {
        val enabled = providers.filter { it.enabled }
        if (enabled.isEmpty()) throw IOException("No providers are enabled. Open Settings and enable at least one provider.")
        val ordered = if (strategy == RouteStrategy.ROUND_ROBIN) {
            val start = roundRobinCursor++ % enabled.size
            enabled.drop(start) + enabled.take(start)
        } else enabled
        val failures = mutableListOf<String>()
        ordered.forEach { provider ->
            try {
                onAttempt(provider)
                rateLimiter.acquire(provider.id, provider.requestsPerMinute)
                return transport.send(provider, messages, tools, proxy)
            } catch (error: Exception) {
                failures.add("${provider.name}: ${error.message ?: error.javaClass.simpleName}")
            }
        }
        throw IOException("All enabled providers failed.\n${failures.joinToString("\n")}")
    }
}
