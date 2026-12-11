package cloud.codex.gateway.net

import cloud.codex.gateway.data.GatewaySettings
import cloud.codex.gateway.data.ProviderConfig
import cloud.codex.gateway.data.RouteStrategy
import cloud.codex.gateway.data.RouteTimeouts
import java.io.IOException
import java.net.SocketTimeoutException

/**
 * Small OmniRoute-style router.
 *
 * - SINGLE: only the chosen provider and model; errors are reported, never rerouted.
 * - FALLBACK / FASTEST / ROUND_ROBIN: build an order, put cooling-down providers
 *   last, skip rate-limited ones when another candidate exists, and fail over on
 *   any error, including connect and response timeouts.
 *
 * Streaming failover is only possible before the first token: once a text or
 * tool-call delta has been delivered to the sink the answer belongs to that
 * provider, and a later error is reported instead of switching mid-answer.
 * A user cancellation likewise never fails over.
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
        sink: StreamSink = StreamSink.NONE,
        cancellation: CallCancellation = CallCancellation(),
    ): GatewayReply {
        val timeouts = settings.timeouts.validated()
        val ordered = planInternal(settings, advance = true)
        val single = settings.strategy == RouteStrategy.SINGLE
        val failures = mutableListOf<String>()
        ordered.forEachIndexed { index, provider ->
            cancellation.throwIfCancelled()
            val last = index == ordered.lastIndex
            if (single || last) {
                rateLimiter.acquire(provider.id, provider.requestsPerMinute)
            } else if (!rateLimiter.tryAcquire(provider.id, provider.requestsPerMinute)) {
                failures.add("${provider.name}: rate limit reached, skipped")
                onFailover(provider, "rate limit reached")
                return@forEachIndexed
            }
            val started = clock()
            var firstTokenAt: Long? = null
            val trackingSink = object : StreamSink {
                override fun onTextDelta(delta: String) {
                    if (firstTokenAt == null) firstTokenAt = clock()
                    sink.onTextDelta(delta)
                }
                override fun onToolCallDelta() {
                    if (firstTokenAt == null) firstTokenAt = clock()
                    sink.onToolCallDelta()
                }
                // Not a first token (nothing shown), so firstTokenAt stays
                // unset; just pass the sign of life on to the caller.
                override fun onReasoningDelta() = sink.onReasoningDelta()
            }
            try {
                onAttempt(provider)
                val reply = transport.sendStreaming(
                    provider, messages, tools, settings.proxy, timeouts, trackingSink, cancellation,
                )
                cancellation.throwIfCancelled()
                // Rank providers by time to first token when they streamed;
                // that is what the user actually waits for.
                val latency = (firstTokenAt ?: clock()) - started
                health.recordSuccess(provider.id, latency)
                return reply
            } catch (error: StreamCancelledException) {
                throw error
            } catch (error: Exception) {
                if (cancellation.isCancelled) throw StreamCancelledException()
                val reason = describe(error, timeouts)
                health.recordFailure(provider.id, reason, if (single) 0 else timeouts.cooldownMs)
                if (firstTokenAt != null) {
                    // Part of the answer is already shown: never switch
                    // provider mid-answer, surface the failure instead.
                    throw IOException(
                        "${provider.name}: $reason " +
                            "(after streaming started; not switching provider)",
                        error,
                    )
                }
                failures.add("${provider.name}: $reason")
                if (!last) onFailover(provider, reason)
            }
        }
        val prefix = if (single) "${ordered.first().name} failed (Single mode, no failover)." else "All enabled providers failed."
        throw IOException("$prefix\n${failures.joinToString("\n")}")
    }

    companion object {
        fun describe(error: Exception, timeouts: RouteTimeouts): String = when {
            error is FirstTokenTimeoutException ->
                "no first token within ${formatSeconds(timeouts.firstTokenMs)} (slow provider)"
            error is SocketTimeoutException && error.message?.contains("connect", true) == true ->
                "connection timed out"
            error is SocketTimeoutException ->
                "no response within ${formatSeconds(timeouts.responseMs)} (slow provider)"
            else -> error.message ?: error.javaClass.simpleName
        }

        private fun formatSeconds(ms: Int): String =
            if (ms % 1000 == 0) "${ms / 1000}s" else "${ms}ms"
    }
}
