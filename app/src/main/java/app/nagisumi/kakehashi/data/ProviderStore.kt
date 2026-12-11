package app.nagisumi.kakehashi.data

import android.content.Context
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

class ProviderStore(context: Context) {
    private val preferences = context.getSharedPreferences("gateway_settings", Context.MODE_PRIVATE)
    private val secrets = SecretStore(context)

    @Synchronized
    fun getSettings(): GatewaySettings {
        val serialized = preferences.getString(KEY_PROVIDERS, null)
        val providers = if (serialized == null) {
            ProviderPresets.defaults()
        } else {
            try {
                val array = JSONArray(serialized)
                buildList {
                    for (index in 0 until array.length()) add(array.getJSONObject(index).toProvider())
                }
            } catch (error: Exception) {
                ProviderPresets.defaults()
            }
        }.let { stored ->
            val missing = ProviderPresets.defaults().filter { preset ->
                stored.none { it.id == preset.id }
            }
            stored + missing
        }.map {
            val secret = secrets.get(it.id)
            it.copy(
                apiKey = if (it.authType == AuthType.CHATGPT_OAUTH) "" else secret,
                connected = secret.isNotBlank(),
            )
        }
        return GatewaySettings(
            providers = providers,
            strategy = runCatching { RouteStrategy.valueOf(preferences.getString(KEY_STRATEGY, null) ?: "FALLBACK") }.getOrDefault(RouteStrategy.FALLBACK),
            proxy = ProxyConfig(preferences.getString(KEY_PROXY_HOST, "") ?: "", preferences.getInt(KEY_PROXY_PORT, 0)),
            singleProviderId = preferences.getString(KEY_SINGLE_PROVIDER, "") ?: "",
            timeouts = RouteTimeouts(
                connectMs = preferences.getInt(KEY_CONNECT_MS, RouteTimeouts().connectMs),
                responseMs = preferences.getInt(KEY_RESPONSE_MS, RouteTimeouts().responseMs),
                cooldownMs = preferences.getLong(KEY_COOLDOWN_MS, RouteTimeouts().cooldownMs),
                firstTokenMs = preferences.getInt(KEY_FIRST_TOKEN_MS, RouteTimeouts().firstTokenMs),
            ).validated(),
            combo = readCombo(),
            healthCheckMinutes = preferences
                .getInt(KEY_HEALTH_CHECK_MINUTES, GatewaySettings.DEFAULT_HEALTH_CHECK_MINUTES)
                .coerceIn(0, MAX_HEALTH_CHECK_MINUTES),
            localEndpointEnabled = preferences.getBoolean(KEY_LOCAL_ENDPOINT_ENABLED, false),
            localEndpointPort = preferences
                .getInt(KEY_LOCAL_ENDPOINT_PORT, GatewaySettings.DEFAULT_LOCAL_ENDPOINT_PORT)
                .takeIf { it in 1024..65535 } ?: GatewaySettings.DEFAULT_LOCAL_ENDPOINT_PORT,
        )
    }

    @Synchronized
    fun saveProvider(config: ProviderConfig) {
        require(config.id.isNotBlank()) { "Provider id is required" }
        require(config.name.isNotBlank()) { "Provider name is required" }
        require(config.model.isNotBlank() || config.authType == AuthType.CHATGPT_OAUTH) { "Model is required" }
        require(config.requestsPerMinute in 1..6000) { "Rate limit must be 1–6000 requests/minute" }
        require(config.baseUrl.startsWith("https://") || config.baseUrl.startsWith("http://")) { "Base URL must use HTTP(S)" }
        if (config.authType != AuthType.CHATGPT_OAUTH) secrets.put(config.id, config.apiKey.trim())
        val providers = getSettings().providers.toMutableList()
        val index = providers.indexOfFirst { it.id == config.id }
        if (index >= 0) providers[index] = config else providers.add(config)
        writeProviders(providers)
    }

    @Synchronized
    fun addCustomProvider(protocol: Protocol): ProviderConfig {
        val config = ProviderConfig(
            id = "custom-${UUID.randomUUID()}",
            name = if (protocol == Protocol.OPENAI) "Custom OpenAI-compatible" else "Custom Anthropic-compatible",
            protocol = protocol,
            baseUrl = "https://",
            model = "model-name",
            custom = true,
        )
        saveProvider(config)
        return config
    }

    @Synchronized
    fun deleteProvider(id: String) {
        val providers = getSettings().providers.filterNot { it.id == id && it.custom }
        secrets.put(id, "")
        writeProviders(providers)
    }

    @Synchronized
    fun moveProvider(id: String, moveUp: Boolean) {
        val providers = getSettings().providers.toMutableList()
        val index = providers.indexOfFirst { it.id == id }
        val target = if (moveUp) index - 1 else index + 1
        if (index >= 0 && target in providers.indices) {
            val item = providers.removeAt(index)
            providers.add(target, item)
            writeProviders(providers)
        }
    }

    fun saveStrategy(strategy: RouteStrategy) = preferences.edit().putString(KEY_STRATEGY, strategy.name).apply()

    fun saveRouting(
        strategy: RouteStrategy,
        singleProviderId: String,
        timeouts: RouteTimeouts,
        healthCheckMinutes: Int = getSettings().healthCheckMinutes,
    ) {
        val safe = timeouts.validated()
        preferences.edit()
            .putString(KEY_STRATEGY, strategy.name)
            .putString(KEY_SINGLE_PROVIDER, singleProviderId)
            .putInt(KEY_CONNECT_MS, safe.connectMs)
            .putInt(KEY_RESPONSE_MS, safe.responseMs)
            .putLong(KEY_COOLDOWN_MS, safe.cooldownMs)
            .putInt(KEY_FIRST_TOKEN_MS, safe.firstTokenMs)
            .putInt(KEY_HEALTH_CHECK_MINUTES, healthCheckMinutes.coerceIn(0, MAX_HEALTH_CHECK_MINUTES))
            .apply()
    }

    /**
     * Saves the route combo. Targets are validated against the configured
     * providers, de-duplicated in order and capped; an empty list clears the
     * combo back to "enabled providers in order".
     */
    @Synchronized
    fun saveCombo(combo: List<RouteTarget>) {
        val known = getSettings().providers.map { it.id }.toSet()
        val cleaned = combo
            .map { RouteTarget(it.providerId.trim(), it.model.trim()) }
            .filter { it.providerId in known && it.model.isNotBlank() }
            .distinct()
            .take(GatewaySettings.MAX_COMBO_TARGETS)
        val array = JSONArray()
        cleaned.forEach {
            array.put(JSONObject().put("providerId", it.providerId).put("model", it.model))
        }
        preferences.edit().putString(KEY_COMBO, array.toString()).apply()
    }

    fun saveLocalEndpoint(enabled: Boolean, port: Int) {
        require(port in 1024..65535) { "Port must be 1024–65535" }
        preferences.edit()
            .putBoolean(KEY_LOCAL_ENDPOINT_ENABLED, enabled)
            .putInt(KEY_LOCAL_ENDPOINT_PORT, port)
            .apply()
    }

    /** Stars/unstars a model for the picker without touching other fields. */
    @Synchronized
    fun toggleFavouriteModel(providerId: String, model: String): Boolean {
        val providers = getSettings().providers.toMutableList()
        val index = providers.indexOfFirst { it.id == providerId }
        if (index < 0) return false
        val current = providers[index].favouriteModels
        val nowFavourite = model !in current
        providers[index] = providers[index].copy(
            favouriteModels = if (nowFavourite) current + model else current - model,
        )
        writeProviders(providers)
        return nowFavourite
    }

    private fun readCombo(): List<RouteTarget> {
        val raw = preferences.getString(KEY_COMBO, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val providerId = item.optString("providerId")
                    val model = item.optString("model")
                    if (providerId.isNotBlank() && model.isNotBlank()) {
                        add(RouteTarget(providerId, model))
                    }
                }
            }.distinct().take(GatewaySettings.MAX_COMBO_TARGETS)
        }.getOrDefault(emptyList())
    }
    fun saveProxy(proxy: ProxyConfig) = preferences.edit()
        .putString(KEY_PROXY_HOST, proxy.host.trim())
        .putInt(KEY_PROXY_PORT, proxy.port)
        .apply()

    private fun writeProviders(providers: List<ProviderConfig>) {
        val array = JSONArray()
        providers.forEach { provider ->
            array.put(JSONObject()
                .put("id", provider.id)
                .put("name", provider.name)
                .put("protocol", provider.protocol.name)
                .put("baseUrl", provider.baseUrl.trim().trimEnd('/'))
                .put("model", provider.model)
                .put("enabled", provider.enabled)
                .put("requestsPerMinute", provider.requestsPerMinute)
                .put("custom", provider.custom)
                .put("authType", provider.authType.name)
                .put("accountLabel", provider.accountLabel)
                .put("streaming", provider.streaming)
                .put("favouriteModels", JSONArray(provider.favouriteModels)))
        }
        preferences.edit().putString(KEY_PROVIDERS, array.toString()).apply()
    }

    private fun JSONObject.toProvider() = ProviderConfig(
        id = getString("id"),
        name = getString("name"),
        protocol = Protocol.valueOf(getString("protocol")),
        baseUrl = getString("baseUrl"),
        model = getString("model"),
        enabled = optBoolean("enabled"),
        requestsPerMinute = optInt("requestsPerMinute", 60).coerceIn(1, 6000),
        custom = optBoolean("custom"),
        authType = runCatching { AuthType.valueOf(optString("authType", "API_KEY")) }
            .getOrDefault(AuthType.API_KEY),
        accountLabel = optString("accountLabel"),
        // Absent in provider JSON stored before streaming existed: default on.
        streaming = optBoolean("streaming", true),
        favouriteModels = optJSONArray("favouriteModels")?.let { array ->
            (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
        }.orEmpty(),
    )

    companion object {
        private const val KEY_PROVIDERS = "providers"
        private const val KEY_STRATEGY = "strategy"
        private const val KEY_PROXY_HOST = "proxy_host"
        private const val KEY_PROXY_PORT = "proxy_port"
        private const val KEY_SINGLE_PROVIDER = "single_provider"
        private const val KEY_CONNECT_MS = "connect_timeout_ms"
        private const val KEY_RESPONSE_MS = "response_timeout_ms"
        private const val KEY_COOLDOWN_MS = "failure_cooldown_ms"
        private const val KEY_FIRST_TOKEN_MS = "first_token_timeout_ms"
        private const val KEY_COMBO = "route_combo"
        private const val KEY_HEALTH_CHECK_MINUTES = "health_check_minutes"
        private const val KEY_LOCAL_ENDPOINT_ENABLED = "local_endpoint_enabled"
        private const val KEY_LOCAL_ENDPOINT_PORT = "local_endpoint_port"
        private const val MAX_HEALTH_CHECK_MINUTES = 24 * 60
    }
}
