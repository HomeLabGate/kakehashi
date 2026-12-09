package app.nagisumi.kakehashi.data

enum class Protocol { OPENAI, ANTHROPIC }
enum class RouteStrategy { FALLBACK, ROUND_ROBIN }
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
)

data class ProxyConfig(val host: String = "", val port: Int = 0) {
    val enabled: Boolean get() = host.isNotBlank() && port in 1..65535
}

data class GatewaySettings(
    val providers: List<ProviderConfig>,
    val strategy: RouteStrategy = RouteStrategy.FALLBACK,
    val proxy: ProxyConfig = ProxyConfig(),
)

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
