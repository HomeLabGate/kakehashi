package app.nagisumi.kakehashi.net

/**
 * In-memory health and latency per provider, shared by the router and Settings.
 * A failed provider cools down (doubling per consecutive failure, capped at 8x)
 * and is moved behind healthy providers until the cooldown ends.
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

    @Synchronized
    fun recordFailure(providerId: String, error: String, cooldownMs: Long) {
        val old = stats[providerId] ?: Stats()
        val streak = old.consecutiveFailures + 1
        val factor = 1L shl (streak - 1).coerceAtMost(3)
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
