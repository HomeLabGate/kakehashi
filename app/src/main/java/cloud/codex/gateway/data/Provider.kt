package cloud.codex.gateway.data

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
)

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
) {
    /** The provider Single mode uses: the chosen one, else the first enabled one. */
    fun singleProvider(): ProviderConfig? =
        providers.firstOrNull { it.id == singleProviderId } ?: providers.firstOrNull { it.enabled }

    /** True when a chat request has at least one provider to try. */
    fun hasRoute(): Boolean =
        if (strategy == RouteStrategy.SINGLE) singleProvider() != null else providers.any { it.enabled }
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
