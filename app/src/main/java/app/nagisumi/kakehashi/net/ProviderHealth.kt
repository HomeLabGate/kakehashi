package app.nagisumi.kakehashi.net

/**
 * In-memory health and latency, shared by the router, health checks and
 * Settings. Keys are provider ids for provider-level state (probes, Settings)
 * and "providerId\u0000model" target keys for per-model router state, so one
 * model cooling down does not bench the provider's other models. A failed
 * target cools down (doubling per consecutive failure, capped at 8x) and is
 * moved behind healthy targets until the cooldown ends.
 */
class ProviderHealth(private val clock: () -> Long = { System.currentTimeMillis() }) {
    data class Stats(
        val successes: Int = 0,
        val failures: Int = 0,
        val consecutiveFailures: Int = 0,
        val avgLatencyMs: Long? = null,
        val lastLatencyMs: Long? = null,
        val lastError: String? = null,
        val cooldownUntil: Long = 0,
    )

    private val stats = mutableMapOf<String, Stats>()

    @Synchronized
    fun recordSuccess(providerId: String, latencyMs: Long) {
        val old = stats[providerId] ?: Stats()
        val avg = old.avgLatencyMs?.let { (it * 0.7 + latencyMs * 0.3).toLong() } ?: latencyMs
        stats[providerId] = old.copy(
            successes = old.successes + 1,
            consecutiveFailures = 0,
            avgLatencyMs = avg,
            lastLatencyMs = latencyMs,
            lastError = null,
            cooldownUntil = 0,
        )
    }

    /**
     * Records a failure. By default the cooldown doubles per consecutive
     * failure (capped at 8x). [exactCooldown] honours [cooldownMs] as given —
     * used for a 429's Retry-After and for health-probe failures, where the
     * wait is already decided. [penalize] false records the error for display
     * without a streak or cooldown (a bad request is not the target's fault).
     */
    @Synchronized
    fun recordFailure(
        providerId: String,
        error: String,
        cooldownMs: Long,
        exactCooldown: Boolean = false,
        penalize: Boolean = true,
    ) {
        val old = stats[providerId] ?: Stats()
        if (!penalize) {
            stats[providerId] = old.copy(
                failures = old.failures + 1,
                lastError = error.take(200),
            )
            return
        }
        val streak = old.consecutiveFailures + 1
        val factor = if (exactCooldown) 1L else 1L shl (streak - 1).coerceAtMost(3)
        stats[providerId] = old.copy(
            failures = old.failures + 1,
            consecutiveFailures = streak,
            lastError = error.take(200),
            cooldownUntil = if (cooldownMs > 0) clock() + cooldownMs * factor else 0,
        )
    }

    @Synchronized fun snapshot(providerId: String): Stats? = stats[providerId]

    @Synchronized
    fun cooldownRemainingMs(providerId: String): Long =
        ((stats[providerId]?.cooldownUntil ?: 0) - clock()).coerceAtLeast(0)

    fun isCoolingDown(providerId: String): Boolean = cooldownRemainingMs(providerId) > 0

    @Synchronized fun reset(providerId: String) { stats.remove(providerId) }

    companion object {
        /** Process-wide instance so Settings shows what the chat router measured. */
        val shared = ProviderHealth()
    }
}
