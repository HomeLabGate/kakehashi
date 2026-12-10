package app.nagisumi.kakehashi.net

import app.nagisumi.kakehashi.data.GatewaySettings
import app.nagisumi.kakehashi.data.ProviderConfig
import app.nagisumi.kakehashi.data.RouteStrategy
import java.io.IOException
import java.net.SocketTimeoutException

/**
 * Small OmniRoute-style router.
 *
 * - SINGLE: only the chosen provider and model; errors are reported, never rerouted.
 * - FALLBACK / FASTEST / ROUND_ROBIN: build an order, put cooling-down providers
 *   last, skip rate-limited ones when another candidate exists, and fail over on
 *   any error, including connect and response timeouts.
 */
class GatewayRouter(
    private val transport: ChatTransport,
    private val rateLimiter: RateLimiter = RateLimiter(),
    private val health: ProviderHealth = ProviderHealth.shared,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private var roundRobinCursor = 0

    /** The order providers will be tried in, without side effects except round-robin. */
    @Synchronized
    fun plan(settings: GatewaySettings): List<ProviderConfig> = planInternal(settings, advance = false)

    private fun planInternal(settings: GatewaySettings, advance: Boolean): List<ProviderConfig> {
        if (settings.strategy == RouteStrategy.SINGLE) {
            val single = settings.singleProvider()
                ?: throw IOException("Single mode has no provider. Open Settings and choose one.")
            return listOf(single)
        }
        val enabled = settings.providers.filter { it.enabled }
        if (enabled.isEmpty()) throw IOException("No providers are enabled. Open Settings and enable at least one provider.")
        val ordered = when (settings.strategy) {
            RouteStrategy.ROUND_ROBIN -> {
                val start = (if (advance) roundRobinCursor++ else roundRobinCursor) % enabled.size
                enabled.drop(start) + enabled.take(start)
            }
            // Measured providers by average latency, then untested ones in user order.
            RouteStrategy.FASTEST -> enabled.withIndex()
                .sortedWith(compareBy({ health.snapshot(it.value.id)?.avgLatencyMs ?: Long.MAX_VALUE }, { it.index }))
                .map { it.value }
            else -> enabled
        }
        val (cooling, healthy) = ordered.partition { health.isCoolingDown(it.id) }
        return healthy + cooling
    }

    @Synchronized
    fun send(
        settings: GatewaySettings,
        messages: List<GatewayMessage>,
        tools: List<ToolDefinition>,
        onAttempt: (ProviderConfig) -> Unit = {},
        onFailover: (ProviderConfig, String) -> Unit = { _, _ -> },
    ): GatewayReply {
        val timeouts = settings.timeouts.validated()
        val ordered = planInternal(settings, advance = true)
        val single = settings.strategy == RouteStrategy.SINGLE
        val failures = mutableListOf<String>()
        ordered.forEachIndexed { index, provider ->
            val last = index == ordered.lastIndex
            if (single || last) {
                rateLimiter.acquire(provider.id, provider.requestsPerMinute)
            } else if (!rateLimiter.tryAcquire(provider.id, provider.requestsPerMinute)) {
                failures.add("${provider.name}: rate limit reached, skipped")
                onFailover(provider, "rate limit reached")
                return@forEachIndexed
            }
            val started = clock()
            try {
                onAttempt(provider)
                val reply = transport.send(provider, messages, tools, settings.proxy, timeouts)
                health.recordSuccess(provider.id, clock() - started)
                return reply
            } catch (error: Exception) {
                val reason = describe(error, timeouts.responseMs)
                health.recordFailure(provider.id, reason, if (single) 0 else timeouts.cooldownMs)
                failures.add("${provider.name}: $reason")
                if (!last) onFailover(provider, reason)
            }
        }
        val prefix = if (single) "${ordered.first().name} failed (Single mode, no failover)." else "All enabled providers failed."
        throw IOException("$prefix\n${failures.joinToString("\n")}")
    }

    companion object {
        fun describe(error: Exception, responseMs: Int): String = when {
            error is SocketTimeoutException && error.message?.contains("connect", true) == true ->
                "connection timed out"
            error is SocketTimeoutException -> "no response within ${responseMs / 1000}s (slow provider)"
            else -> error.message ?: error.javaClass.simpleName
        }
    }
}
