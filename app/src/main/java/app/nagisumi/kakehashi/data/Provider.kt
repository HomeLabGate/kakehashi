package app.nagisumi.kakehashi.data

enum class Protocol { OPENAI, ANTHROPIC }
/**
 * SINGLE: one chosen provider, never cycles. FALLBACK: priority order with failover.
 * FASTEST: lowest measured latency first, with failover. ROUND_ROBIN: rotate the
 * starting provider per request, with failover.
 */
enum class RouteStrategy { SINGLE, FALLBACK, FASTEST, ROUND_ROBIN }
enum class AuthType { API_KEY, CHATGPT_OAUTH, OPENROUTER_OAUTH }

data class ProviderConfig(
    val id: String,
    val name: String,
    val protocol: Protocol,
    val baseUrl: String,
    val apiKey: String = "",
    val model: String,
    val enabled: Boolean = false,
    val requestsPerMinute: Int = 60,
    val custom: Boolean = false,
    val authType: AuthType = AuthType.API_KEY,
    val accountLabel: String = "",
    val connected: Boolean = false,
    /**
     * Stream replies token by token. Turn off for a provider that does not
     * support SSE streaming; it then uses the plain request/response path.
     * Stored provider JSON without this field defaults to streaming on.
     */
    val streaming: Boolean = true,
    /** Model ids the user starred in the picker; shown first, grouped. */
    val favouriteModels: List<String> = emptyList(),
)

/**
 * One step of a route combo: a specific model on a specific provider. A combo
 * is an ordered list of these, so a single aggregator provider can fail over
 * across its models, not only across providers.
 */
data class RouteTarget(val providerId: String, val model: String) {
    /** Health/usage identity of this target; distinct per model. */
    val key: String get() = "$providerId\u0000$model"
}

data class ProxyConfig(val host: String = "", val port: Int = 0) {
    val enabled: Boolean get() = host.isNotBlank() && port in 1..65535
}

/** Per-attempt limits. A provider that exceeds them is skipped in failover modes. */
data class RouteTimeouts(
    val connectMs: Int = 10_000,
    val responseMs: Int = 60_000,
    val cooldownMs: Long = 60_000,
    /**
     * Streaming only: abort an attempt that has produced no token (first
     * text or tool-call delta) within this long, so the router can fail
     * over before anything was shown. Once a token has arrived this no
     * longer applies and [responseMs] is the gap limit between events.
     */
    val firstTokenMs: Int = 30_000,
) {
    fun validated(): RouteTimeouts {
        val response = responseMs.coerceIn(MIN_MS, 600_000)
        return copy(
            connectMs = connectMs.coerceIn(MIN_MS, 120_000),
            responseMs = response,
            cooldownMs = cooldownMs.coerceIn(0, 3_600_000),
            // A first token later than the whole-response limit is meaningless.
            firstTokenMs = firstTokenMs.coerceIn(MIN_FIRST_TOKEN_MS, response),
        )
    }
    companion object { const val MIN_MS = 1_000; const val MIN_FIRST_TOKEN_MS = 100 }
}

data class GatewaySettings(
    val providers: List<ProviderConfig>,
    val strategy: RouteStrategy = RouteStrategy.FALLBACK,
    val proxy: ProxyConfig = ProxyConfig(),
    val singleProviderId: String = "",
    val timeouts: RouteTimeouts = RouteTimeouts(),
    /**
     * Ordered (provider, model) route. Empty means "derive from the enabled
     * providers, each with its configured model" (the pre-combo behaviour).
     * Single mode is a combo of one: it uses the first target when a combo
     * is set, else [singleProviderId]'s provider with its configured model.
     */
    val combo: List<RouteTarget> = emptyList(),
    /** Background GET /models probe interval; 0 disables health checks (the default). */
    val healthCheckMinutes: Int = DEFAULT_HEALTH_CHECK_MINUTES,
    /** Local OpenAI-compatible endpoint. Off by default; see docs/LOCAL_ENDPOINT.md. */
    val localEndpointEnabled: Boolean = false,
    val localEndpointPort: Int = DEFAULT_LOCAL_ENDPOINT_PORT,
) {
    /**
     * The combo resolved against the configured providers, in order.
     * Targets naming a deleted provider are dropped; a target's model
     * overrides the provider's configured model for that attempt only.
     */
    fun resolvedCombo(): List<ProviderConfig> {
        if (combo.isEmpty()) return emptyList()
        val byId = providers.associateBy { it.id }
        return combo.mapNotNull { target ->
            byId[target.providerId]?.copy(model = target.model)
        }
    }

    /** The targets a failover strategy tries before ordering/cooldown rules. */
    fun routeTargets(): List<ProviderConfig> =
        resolvedCombo().ifEmpty { providers.filter { it.enabled } }
    /**
     * The provider Single mode uses: the first combo target when a combo is
     * set (Single is a combo of one), else the chosen provider, else the
     * first enabled one.
     */
    fun singleProvider(): ProviderConfig? =
        resolvedCombo().firstOrNull()
            ?: providers.firstOrNull { it.id == singleProviderId }
            ?: providers.firstOrNull { it.enabled }

    /** True when a chat request has at least one provider to try. */
    fun hasRoute(): Boolean =
        if (strategy == RouteStrategy.SINGLE) {
            resolvedCombo().isNotEmpty() || singleProvider() != null
        } else {
            routeTargets().isNotEmpty()
        }

    companion object {
        const val DEFAULT_HEALTH_CHECK_MINUTES = 0
        const val DEFAULT_LOCAL_ENDPOINT_PORT = 8765
        const val MAX_COMBO_TARGETS = 32
    }
}

object ProviderPresets {
    fun defaults(): List<ProviderConfig> = listOf(
        ProviderConfig("chatgpt", "ChatGPT (Plus/Pro)", Protocol.OPENAI, "https://api.openai.com/v1", model = "", authType = AuthType.CHATGPT_OAUTH),
        ProviderConfig("openai", "OpenAI", Protocol.OPENAI, "https://api.openai.com/v1", model = "gpt-4o-mini", enabled = true),
        ProviderConfig("anthropic", "Anthropic", Protocol.ANTHROPIC, "https://api.anthropic.com", model = "claude-3-5-haiku-latest"),
        ProviderConfig("gemini", "Google Gemini", Protocol.OPENAI, "https://generativelanguage.googleapis.com/v1beta/openai", model = "gemini-2.0-flash"),
        ProviderConfig("groq", "Groq", Protocol.OPENAI, "https://api.groq.com/openai/v1", model = "llama-3.3-70b-versatile"),
        ProviderConfig("openrouter", "OpenRouter", Protocol.OPENAI, "https://openrouter.ai/api/v1", model = "openai/gpt-4o-mini"),
        ProviderConfig("deepseek", "DeepSeek", Protocol.OPENAI, "https://api.deepseek.com/v1", model = "deepseek-chat"),
        ProviderConfig("mistral", "Mistral", Protocol.OPENAI, "https://api.mistral.ai/v1", model = "mistral-small-latest"),
        ProviderConfig("xai", "xAI", Protocol.OPENAI, "https://api.x.ai/v1", model = "grok-3-mini"),
        ProviderConfig("nvidia", "NVIDIA NIM", Protocol.OPENAI, "https://integrate.api.nvidia.com/v1", model = "meta/llama-3.3-70b-instruct"),
        ProviderConfig("ollama", "Ollama (local network)", Protocol.OPENAI, "http://10.0.2.2:11434/v1", model = "llama3.2"),
    )
}
