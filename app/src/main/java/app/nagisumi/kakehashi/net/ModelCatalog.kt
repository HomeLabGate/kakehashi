package app.nagisumi.kakehashi.net

import android.content.Context
import app.nagisumi.kakehashi.data.AuthType
import app.nagisumi.kakehashi.data.Protocol
import app.nagisumi.kakehashi.data.ProviderConfig
import app.nagisumi.kakehashi.data.ProxyConfig
import app.nagisumi.kakehashi.data.RouteTimeouts
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.net.URLEncoder
import org.json.JSONArray
import org.json.JSONObject

data class ModelInfo(val id: String, val label: String = id)
data class CachedModels(val baseUrl: String, val fetchedAt: Long, val models: List<ModelInfo>)

/** Wire formats for provider model lists. Pure, so it is unit tested. */
object ModelListCodec {
    fun firstUrl(config: ProviderConfig): String {
        val base = config.baseUrl.trim().trimEnd('/')
        return if (config.protocol == Protocol.ANTHROPIC) "$base/v1/models?limit=1000" else "$base/models"
    }

    /** Light health-probe URL: one page entry is enough to prove reachability. */
    fun probeUrl(config: ProviderConfig): String {
        val base = config.baseUrl.trim().trimEnd('/')
        return if (config.protocol == Protocol.ANTHROPIC) "$base/v1/models?limit=1" else "$base/models"
    }

    /** OpenAI-compatible `{data:[{id}]}`; also Gemini native `{models:[{name, displayName}]}`. */
    fun parseOpenAi(json: JSONObject): List<ModelInfo> {
        val out = mutableListOf<ModelInfo>()
        json.optJSONArray("data")?.forEachObject { item ->
            val id = item.optString("id")
            if (id.isNotBlank()) out.add(ModelInfo(cleanId(id), item.optString("name").ifBlank { cleanId(id) }))
        }
        json.optJSONArray("models")?.forEachObject { item ->
            val id = item.optString("name").ifBlank { item.optString("id") }
            if (id.isNotBlank()) out.add(ModelInfo(cleanId(id), item.optString("displayName").ifBlank { cleanId(id) }))
        }
        return normalize(out)
    }

    /** Anthropic `{data:[{id, display_name}], has_more, last_id}`; returns the next cursor. */
    fun parseAnthropic(json: JSONObject): Pair<List<ModelInfo>, String?> {
        val out = mutableListOf<ModelInfo>()
        json.optJSONArray("data")?.forEachObject { item ->
            val id = item.optString("id")
            if (id.isNotBlank()) out.add(ModelInfo(id, item.optString("display_name").ifBlank { id }))
        }
        val next = if (json.optBoolean("has_more")) json.optString("last_id").ifBlank { null } else null
        return out to next
    }

    fun normalize(models: List<ModelInfo>): List<ModelInfo> =
        models.distinctBy { it.id }.sortedBy { it.id.lowercase() }

    // Gemini lists "models/gemini-x"; its OpenAI-compatible chat endpoint takes "gemini-x".
    private fun cleanId(id: String) = id.removePrefix("models/")

    private inline fun JSONArray.forEachObject(block: (JSONObject) -> Unit) {
        for (i in 0 until length()) optJSONObject(i)?.let(block)
    }
}

/** Fetches and caches the models a provider offers (`GET /models`, Anthropic `GET /v1/models`). */
class ModelCatalog(context: Context?) {
    private val prefs = context?.getSharedPreferences("model_cache", Context.MODE_PRIVATE)

    fun fetch(config: ProviderConfig, proxy: ProxyConfig, timeouts: RouteTimeouts = RouteTimeouts()): List<ModelInfo> {
        if (config.authType == AuthType.CHATGPT_OAUTH) {
            throw IOException("ChatGPT sign-in has no model list endpoint. Type the model name.")
        }
        val all = mutableListOf<ModelInfo>()
        var url = ModelListCodec.firstUrl(config)
        repeat(MAX_PAGES) {
            val json = get(url, config, proxy, timeouts)
            if (config.protocol == Protocol.ANTHROPIC) {
                val (page, next) = ModelListCodec.parseAnthropic(json)
                all += page
                if (next == null) return finish(config, all)
                url = ModelListCodec.firstUrl(config) + "&after_id=" + URLEncoder.encode(next, "UTF-8")
            } else {
                all += ModelListCodec.parseOpenAi(json)
                return finish(config, all)
            }
        }
        return finish(config, all)
    }

    private fun finish(config: ProviderConfig, models: List<ModelInfo>): List<ModelInfo> {
        val result = ModelListCodec.normalize(models)
        if (result.isEmpty()) throw IOException("The provider returned no models")
        save(config, result)
        return result
    }

    /**
     * Light reachability probe for background health checks: GET /models,
     * status only. The body is not parsed or cached, so an aggregator with
     * thousands of ids costs one small request. Throws [ProviderHttpException]
     * on a non-2xx reply; ChatGPT OAuth has no list endpoint and is rejected
     * here so callers can skip it instead of marking it unhealthy.
     */
    fun probe(config: ProviderConfig, proxy: ProxyConfig, timeouts: RouteTimeouts = RouteTimeouts()) {
        if (config.authType == AuthType.CHATGPT_OAUTH) {
            throw IOException("ChatGPT sign-in has no model list endpoint to probe")
        }
        val target = URL(ModelListCodec.probeUrl(config))
        val connection = (if (proxy.enabled) {
            target.openConnection(Proxy(Proxy.Type.HTTP, InetSocketAddress(proxy.host, proxy.port)))
        } else target.openConnection()) as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = timeouts.connectMs
            connection.readTimeout = timeouts.responseMs.coerceAtMost(PROBE_READ_TIMEOUT_MS)
            connection.setRequestProperty("Accept", "application/json")
            if (config.protocol == Protocol.ANTHROPIC) {
                connection.setRequestProperty("anthropic-version", "2023-06-01")
                if (config.apiKey.isNotBlank()) connection.setRequestProperty("x-api-key", config.apiKey)
            } else if (config.apiKey.isNotBlank()) {
                connection.setRequestProperty("Authorization", "Bearer ${config.apiKey}")
            }
            val status = connection.responseCode
            if (status !in 200..299) {
                val text = connection.errorStream?.bufferedReader(Charsets.UTF_8)
                    ?.use { it.readText() }.orEmpty()
                throw ProviderHttpException(
                    status,
                    errorMessage(text),
                    ErrorClassification.parseRetryAfterMs(
                        connection.getHeaderField("Retry-After"),
                        System.currentTimeMillis(),
                    ),
                )
            }
            // Drain a little so the connection can close cleanly, then stop:
            // the full list is never read into memory.
            connection.inputStream.use { stream ->
                val buffer = ByteArray(4096)
                var remaining = PROBE_MAX_BODY_BYTES
                while (remaining > 0) {
                    val read = stream.read(buffer, 0, minOf(buffer.size, remaining))
                    if (read < 0) break
                    remaining -= read
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    fun cached(config: ProviderConfig): CachedModels? {
        val raw = prefs?.getString(config.id, null) ?: return null
        return runCatching {
            val json = JSONObject(raw)
            val array = json.getJSONArray("models")
            val models = (0 until array.length()).map {
                val item = array.getJSONObject(it)
                ModelInfo(item.getString("id"), item.optString("label").ifBlank { item.getString("id") })
            }
            CachedModels(json.getString("baseUrl"), json.getLong("at"), models)
        }.getOrNull()?.takeIf { it.baseUrl == config.baseUrl.trim().trimEnd('/') }
    }

    private fun save(config: ProviderConfig, models: List<ModelInfo>) {
        val array = JSONArray()
        models.forEach { array.put(JSONObject().put("id", it.id).put("label", it.label)) }
        prefs?.edit()?.putString(
            config.id,
            JSONObject().put("baseUrl", config.baseUrl.trim().trimEnd('/'))
                .put("at", System.currentTimeMillis()).put("models", array).toString(),
        )?.apply()
    }

    private fun get(url: String, config: ProviderConfig, proxy: ProxyConfig, timeouts: RouteTimeouts): JSONObject {
        val target = URL(url)
        val connection = (if (proxy.enabled) {
            target.openConnection(Proxy(Proxy.Type.HTTP, InetSocketAddress(proxy.host, proxy.port)))
        } else target.openConnection()) as HttpURLConnection
        return try {
            connection.requestMethod = "GET"
            connection.connectTimeout = timeouts.connectMs
            connection.readTimeout = timeouts.responseMs.coerceAtMost(30_000)
            connection.setRequestProperty("Accept", "application/json")
            if (config.protocol == Protocol.ANTHROPIC) {
                connection.setRequestProperty("anthropic-version", "2023-06-01")
                if (config.apiKey.isNotBlank()) connection.setRequestProperty("x-api-key", config.apiKey)
            } else if (config.apiKey.isNotBlank()) {
                connection.setRequestProperty("Authorization", "Bearer ${config.apiKey}")
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                throw ProviderHttpException(
                    status,
                    errorMessage(text),
                    ErrorClassification.parseRetryAfterMs(
                        connection.getHeaderField("Retry-After"),
                        System.currentTimeMillis(),
                    ),
                )
            }
            JSONObject(text)
        } finally {
            connection.disconnect()
        }
    }

    private fun errorMessage(text: String): String = runCatching {
        val json = JSONObject(text)
        when (val error = json.opt("error")) {
            is JSONObject -> error.optString("message")
            else -> json.optString("message", json.optString("error"))
        }
    }.getOrDefault("").ifBlank { "Model list request failed" }.take(300)

    companion object {
        private const val MAX_PAGES = 5
        private const val PROBE_READ_TIMEOUT_MS = 15_000
        private const val PROBE_MAX_BODY_BYTES = 64 * 1024
    }
}
