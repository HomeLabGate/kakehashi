package app.nagisumi.kakehashi.net

import app.nagisumi.kakehashi.data.AuthType
import app.nagisumi.kakehashi.data.GatewaySettings
import app.nagisumi.kakehashi.data.ProviderConfig

/**
 * Background provider health probes. Each enabled provider gets one light
 * `GET /models` (see [ModelCatalog.probe]); the result feeds [ProviderHealth]
 * at provider level, so a provider that is down or rejecting its key is
 * ordered behind healthy targets until a probe (or a real request) succeeds.
 *
 * ChatGPT OAuth has no model-list endpoint and is skipped, never marked
 * unhealthy. A probe failure cools the provider down until roughly the next
 * scheduled probe, or for the server's Retry-After when it sends one.
 */
class HealthChecker(
    private val probe: (ProviderConfig, GatewaySettings) -> Unit,
    private val health: ProviderHealth = ProviderHealth.shared,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    data class Result(val providerId: String, val ok: Boolean, val skipped: Boolean = false)

    /** Probes every enabled provider once, sequentially. Blocking; call off the UI thread. */
    fun probeAll(settings: GatewaySettings): List<Result> =
        settings.providers.filter { it.enabled }.map { provider -> probeOne(provider, settings) }

    fun probeOne(provider: ProviderConfig, settings: GatewaySettings): Result {
        if (provider.authType == AuthType.CHATGPT_OAUTH) {
            return Result(provider.id, ok = true, skipped = true)
        }
        val started = clock()
        return try {
            probe(provider, settings)
            health.recordSuccess(provider.id, clock() - started)
            Result(provider.id, ok = true)
        } catch (error: Exception) {
            val retryAfter = (error as? ProviderHttpException)?.retryAfterMs
            val intervalMs = settings.healthCheckMinutes.coerceAtLeast(1) * 60_000L
            // A server without a /models endpoint (404/405/501) may still
            // answer chat fine; record it, but do not bench the provider.
            val noModelsEndpoint = error is ProviderHttpException &&
                error.status in setOf(404, 405, 501)
            health.recordFailure(
                provider.id,
                "health check: ${error.message ?: error.javaClass.simpleName}",
                cooldownMs = if (noModelsEndpoint) 0 else retryAfter ?: intervalMs,
                exactCooldown = true,
                penalize = !noModelsEndpoint,
            )
            Result(provider.id, ok = false)
        }
    }
}
