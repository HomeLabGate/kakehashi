package app.nagisumi.kakehashi.net

import app.nagisumi.kakehashi.data.GatewaySettings
import app.nagisumi.kakehashi.data.ProviderConfig
import app.nagisumi.kakehashi.data.RouteStrategy
import app.nagisumi.kakehashi.data.RouteTimeouts
import app.nagisumi.kakehashi.data.RouteTarget
import java.io.IOException
import java.net.SocketTimeoutException

/**
 * Small OmniRoute-style router over (provider, model) combo targets.
 *
 * - SINGLE: a combo of one — only the first combo target (or the chosen
 *   provider); errors are reported, never rerouted.
 * - FALLBACK / FASTEST / ROUND_ROBIN: order the combo targets (the explicit
 *   combo when set, else enabled providers with their configured models),
 *   put cooling-down targets last, skip rate-limited providers when another
 *   candidate exists, and fail over per [ErrorClassification]: bad requests
 *   (400/422) stop immediately, auth/model-not-found/408/429/5xx/timeouts
 *   move to the next target. A 429's Retry-After becomes the cooldown.
 *
 * Health is tracked per target, so one model failing on an aggregator does
 * not bench that provider's other models; a provider-level entry (fed by
 * health probes) cooling down benches all of its targets.
 *
 * Streaming failover is only possible before the first token: once a text or
 * tool-call delta has been delivered to the sink the answer belongs to that
 * target, and a later error is reported instead of switching mid-answer.
 * A user cancellation likewise never fails over.
 */
class GatewayRouter(
    private val transport: ChatTransport,
    private val rateLimiter: RateLimiter = RateLimiter(),
    private val health: ProviderHealth = ProviderHealth.shared,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val usage: UsageTracker = UsageTracker.shared,
) {
    private var roundRobinCursor = 0

    /** The order targets will be tried in, without side effects except round-robin. */
    @Synchronized
    fun plan(settings: GatewaySettings): List<ProviderConfig> = planInternal(settings, advance = false)

    private fun targetKey(provider: ProviderConfig) = RouteTarget(provider.id, provider.model).key

    private fun isCoolingDown(provider: ProviderConfig): Boolean =
        health.isCoolingDown(targetKey(provider)) || health.isCoolingDown(provider.id)

    private fun avgLatencyMs(provider: ProviderConfig): Long? =
        health.snapshot(targetKey(provider))?.avgLatencyMs
            ?: health.snapshot(provider.id)?.avgLatencyMs

    private fun planInternal(settings: GatewaySettings, advance: Boolean): List<ProviderConfig> {
        if (settings.strategy == RouteStrategy.SINGLE) {
            val single = settings.singleProvider()
                ?: throw IOException("Single mode has no provider. Open Settings and choose one.")
            return listOf(single)
        }
        val targets = settings.routeTargets()
        if (targets.isEmpty()) {
            throw IOException(
                if (settings.combo.isEmpty()) {
                    "No providers are enabled. Open Settings and enable at least one provider."
                } else {
                    "The route combo names no configured provider. Open Settings and fix the combo."
                },
            )
        }
        val ordered = when (settings.strategy) {
            RouteStrategy.ROUND_ROBIN -> {
                val start = (if (advance) roundRobinCursor++ else roundRobinCursor) % targets.size
                targets.drop(start) + targets.take(start)
            }
            // Measured targets by average latency, then untested ones in combo order.
            RouteStrategy.FASTEST -> targets.withIndex()
                .sortedWith(compareBy({ avgLatencyMs(it.value) ?: Long.MAX_VALUE }, { it.index }))
                .map { it.value }
            else -> targets
        }
        val (cooling, healthy) = ordered.partition { isCoolingDown(it) }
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
                failures.add("${provider.name} · ${provider.model}: rate limit reached, skipped")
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
                // Rank targets by time to first token when they streamed;
                // that is what the user actually waits for.
                val latency = (firstTokenAt ?: clock()) - started
                health.recordSuccess(targetKey(provider), latency)
                health.recordSuccess(provider.id, latency)
                val usedModel = reply.raw.optString("model").ifBlank { provider.model }
                usage.record(
                    provider.id, usedModel, success = true, latencyMs = latency,
                    usage = UsageParser.parse(reply.raw),
                )
                return if (reply.model == usedModel) reply else reply.copy(model = usedModel)
            } catch (error: StreamCancelledException) {
                throw error
            } catch (error: Exception) {
                if (cancellation.isCancelled) throw StreamCancelledException()
                val reason = describe(error, timeouts)
                val decision = ErrorClassification.classify(error)
                val penalize = !single && ErrorClassification.penalizesTarget(error)
                health.recordFailure(
                    targetKey(provider),
                    reason,
                    if (penalize) ErrorClassification.cooldownMs(error, timeouts.cooldownMs) else 0,
                    exactCooldown = ErrorClassification.hasServerCooldown(error),
                    penalize = penalize,
                )
                usage.record(
                    provider.id, provider.model, success = false,
                    latencyMs = clock() - started,
                )
                if (firstTokenAt != null) {
                    // Part of the answer is already shown: never switch
                    // provider mid-answer, surface the failure instead.
                    throw IOException(
                        "${provider.name}: $reason " +
                            "(after streaming started; not switching provider)",
                        error,
                    )
                }
                failures.add("${provider.name} · ${provider.model}: $reason")
                if (!single && decision == FailoverDecision.DO_NOT_FAIL_OVER) {
                    // Same request, same rejection everywhere: stop here.
                    throw IOException(
                        "${provider.name} rejected the request (no failover for this error).\n" +
                            failures.joinToString("\n"),
                    )
                }
                if (!last) onFailover(provider, reason)
            }
        }
        val prefix = if (single) {
            "${ordered.first().name} failed (Single mode, no failover)."
        } else {
            "All route targets failed."
        }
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
