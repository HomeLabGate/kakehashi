package app.nagisumi.kakehashi.integration

import app.nagisumi.kakehashi.data.GatewaySettings
import app.nagisumi.kakehashi.data.ProviderConfig
import app.nagisumi.kakehashi.data.RouteStrategy
import app.nagisumi.kakehashi.data.RouteTarget
import app.nagisumi.kakehashi.net.GatewayMessage
import app.nagisumi.kakehashi.net.GatewayReply
import app.nagisumi.kakehashi.net.RateLimiter
import app.nagisumi.kakehashi.net.UsageParser
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * Optional local OpenAI-compatible endpoint for other apps on the phone:
 * `POST /v1/chat/completions` and `GET /v1/models` on 127.0.0.1.
 *
 * Authentication, honestly: loopback HTTP carries no Android identity — the
 * Binder calling-UID / package / signing-certificate check that
 * [IntegrationPolicy] uses for the Messenger protocol cannot be verified for
 * a TCP connection. So this endpoint does not pretend to know which app is
 * calling. Instead it requires a bearer token that only exists because the
 * user turned the endpoint on in Settings and copied the token into the
 * paired app; the token is generated on device, stored encrypted, compared
 * in constant time, and regenerating it revokes the old one. Any app that
 * obtains the token can use the endpoint until it is regenerated or the
 * endpoint is switched off — treat it like an API key. The endpoint is off
 * by default, binds loopback only, never exposes provider keys, offers no
 * tools, and only serves models already in the configured route.
 * See docs/LOCAL_ENDPOINT.md.
 */
class LocalGatewayHandler(
    private val settings: () -> GatewaySettings,
    private val chat: (GatewaySettings, List<GatewayMessage>) -> GatewayReply,
    private val tokenMatches: (String?) -> Boolean,
    private val rateLimiter: RateLimiter = RateLimiter(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val newId: () -> String = { "chatcmpl-${UUID.randomUUID()}" },
) {
    data class Response(val status: Int, val body: JSONObject)

    fun handle(method: String, path: String, headers: Map<String, String>, body: String): Response {
        val route = path.substringBefore('?').trimEnd('/').ifEmpty { "/" }
        if (route != "/v1/chat/completions" && route != "/v1/models") {
            return error(404, "Unknown endpoint", "invalid_request_error", "not_found")
        }
        val expectedMethod = if (route == "/v1/models") "GET" else "POST"
        if (!method.equals(expectedMethod, ignoreCase = true)) {
            return error(405, "Method not allowed", "invalid_request_error", "method_not_allowed")
        }
        val presented = headers.entries
            .firstOrNull { it.key.equals("Authorization", ignoreCase = true) }
            ?.value?.trim()
            ?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }
            ?.substring(7)?.trim()
        if (!tokenMatches(presented)) {
            return error(401, "Missing or invalid bearer token", "authentication_error", "invalid_api_key")
        }
        if (!rateLimiter.tryAcquire(RATE_LIMIT_KEY, REQUESTS_PER_MINUTE)) {
            return error(429, "Rate limit reached", "rate_limit_error", "rate_limit_exceeded")
        }
        val current = settings()
        return if (route == "/v1/models") models(current) else completions(current, body)
    }

    private fun usableTargets(settings: GatewaySettings): List<ProviderConfig> {
        val targets = if (settings.strategy == RouteStrategy.SINGLE) {
            listOfNotNull(settings.singleProvider())
        } else {
            settings.routeTargets()
        }
        return targets.distinctBy { it.id to it.model }
    }

    private fun modelId(provider: ProviderConfig) = "${provider.id}/${provider.model}"

    private fun models(settings: GatewaySettings): Response {
        val data = JSONArray()
        data.put(modelObject(AUTO_MODEL))
        usableTargets(settings).forEach { data.put(modelObject(modelId(it))) }
        return Response(200, JSONObject().put("object", "list").put("data", data))
    }

    private fun modelObject(id: String) = JSONObject()
        .put("id", id)
        .put("object", "model")
        .put("created", clock() / 1000)
        .put("owned_by", "kakehashi")

    private fun completions(settings: GatewaySettings, body: String): Response {
        val request = runCatching { JSONObject(body) }.getOrNull()
            ?: return error(400, "Request body must be a JSON object", "invalid_request_error", "invalid_json")
        if (request.optBoolean("stream")) {
            return error(400, "Streaming is not supported by this endpoint", "invalid_request_error", "stream_unsupported")
        }
        val tools = request.optJSONArray("tools")
        if ((tools != null && tools.length() > 0) || request.has("functions")) {
            // Same rule as the pairing protocol: external callers get no tools.
            return error(400, "Tools are not available through this endpoint", "invalid_request_error", "tools_unsupported")
        }
        val messages = parseMessages(request)
            ?: return error(400, "messages must be a non-empty array of system/user/assistant text messages", "invalid_request_error", "invalid_messages")
        val requestedModel = request.optString("model").trim()
        val effective = when {
            requestedModel.isEmpty() || requestedModel == AUTO_MODEL -> settings
            else -> {
                val target = usableTargets(settings)
                    .firstOrNull { modelId(it) == requestedModel }
                    ?: return error(
                        404,
                        "Model is not in the configured route; see GET /v1/models",
                        "invalid_request_error",
                        "model_not_found",
                    )
                // A named model is a combo of one.
                settings.copy(
                    strategy = RouteStrategy.SINGLE,
                    combo = listOf(RouteTarget(target.id, target.model)),
                )
            }
        }
        val reply = try {
            chat(effective, messages)
        } catch (error: Exception) {
            // Never forward raw provider errors (they can carry account detail).
            return error(502, "The configured route could not answer", "api_error", "provider_error")
        }
        val message = JSONObject()
            .put("role", "assistant")
            .put("content", reply.message.content)
        val choice = JSONObject()
            .put("index", 0)
            .put("message", message)
            .put("finish_reason", "stop")
        val response = JSONObject()
            .put("id", newId())
            .put("object", "chat.completion")
            .put("created", clock() / 1000)
            .put("model", "${reply.providerId}/${reply.model.ifBlank { "unknown" }}")
            .put("choices", JSONArray().put(choice))
        UsageParser.parse(reply.raw)?.let { usage ->
            response.put(
                "usage",
                JSONObject()
                    .put("prompt_tokens", usage.promptTokens ?: 0)
                    .put("completion_tokens", usage.completionTokens ?: 0)
                    .put("total_tokens", usage.totalTokens ?: 0),
            )
        }
        return Response(200, response)
    }

    private fun parseMessages(request: JSONObject): List<GatewayMessage>? {
        val array = request.optJSONArray("messages") ?: return null
        if (array.length() == 0 || array.length() > MAX_MESSAGES) return null
        val messages = mutableListOf<GatewayMessage>()
        var totalChars = 0
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: return null
            val role = item.optString("role")
            if (role !in setOf("system", "user", "assistant")) return null
            val content = when (val value = item.opt("content")) {
                is String -> value
                is JSONArray -> buildString {
                    for (j in 0 until value.length()) {
                        val part = value.optJSONObject(j) ?: return null
                        if (part.optString("type") != "text") return null
                        append(part.optString("text"))
                    }
                }
                else -> return null
            }
            totalChars += content.length
            if (totalChars > MAX_TOTAL_CHARS) return null
            messages.add(GatewayMessage(role, content))
        }
        if (messages.none { it.role == "user" }) return null
        return messages
    }

    private fun error(status: Int, message: String, type: String, code: String) = Response(
        status,
        JSONObject().put(
            "error",
            JSONObject().put("message", message).put("type", type).put("code", code),
        ),
    )

    companion object {
        const val AUTO_MODEL = "kakehashi/auto"
        const val REQUESTS_PER_MINUTE = 60
        private const val RATE_LIMIT_KEY = "local-endpoint"
        private const val MAX_MESSAGES = 100
        private const val MAX_TOTAL_CHARS = 100_000
    }
}

/** Constant-time bearer-token comparison over SHA-256 digests. */
object LocalEndpointAuth {
    fun matches(presented: String?, expected: String?): Boolean {
        if (presented.isNullOrEmpty() || expected.isNullOrEmpty()) return false
        val digest = MessageDigest.getInstance("SHA-256")
        val presentedHash = digest.digest(presented.toByteArray(Charsets.UTF_8))
        val expectedHash = digest.digest(expected.toByteArray(Charsets.UTF_8))
        return MessageDigest.isEqual(presentedHash, expectedHash)
    }
}
