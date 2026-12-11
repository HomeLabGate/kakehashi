package app.nagisumi.kakehashi.integration

import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure JSON codec for protocol v1 payloads. Parsing never throws: a bad
 * payload becomes a typed error the service can return to the caller.
 */
object IntegrationCodec {
    data class ParsedRequest(
        val request: IntegrationRequest?,
        val requestId: String,
        val error: IntegrationError?,
    )

    fun parseRequest(payload: String?): ParsedRequest {
        if (payload.isNullOrBlank()) {
            return ParsedRequest(null, "", IntegrationError.INVALID_REQUEST)
        }
        val json = try {
            JSONObject(payload)
        } catch (error: Exception) {
            return ParsedRequest(null, "", IntegrationError.INVALID_REQUEST)
        }
        val requestId = json.optString("requestId")
        val capability = IntegrationCapability.fromWireName(
            json.optString("capability"),
        ) ?: return ParsedRequest(null, requestId, IntegrationError.INVALID_REQUEST)
        val style = json.optString("style")
            .takeIf { it.isNotBlank() }
            ?.let { IntegrationRewriteStyle.fromWireName(it) }
        if (capability == IntegrationCapability.REWRITE &&
            json.optString("style").isNotBlank() && style == null
        ) {
            return ParsedRequest(null, requestId, IntegrationError.INVALID_REQUEST)
        }
        return ParsedRequest(
            request = IntegrationRequest(
                protocolVersion = json.optInt("protocolVersion", -1),
                requestId = requestId,
                capability = capability,
                inputText = json.optString("text"),
                rewriteStyle = style,
            ),
            requestId = requestId,
            error = null,
        )
    }

    fun encodeError(requestId: String, error: IntegrationError): String =
        JSONObject()
            .put("protocolVersion", KakehashiContract.PROTOCOL_VERSION)
            .put("requestId", requestId)
            .put("ok", false)
            .put("error", error.wireName)
            .toString()

    fun encodeStatus(
        requestId: String,
        paired: Boolean,
        capabilities: Set<IntegrationCapability>,
        providerConfigured: Boolean,
    ): String {
        val names = JSONArray()
        capabilities.sortedBy { it.wireName }.forEach { names.put(it.wireName) }
        return JSONObject()
            .put("protocolVersion", KakehashiContract.PROTOCOL_VERSION)
            .put("requestId", requestId)
            .put("ok", true)
            .put("paired", paired)
            .put("capabilities", names)
            .put("providerConfigured", providerConfigured)
            .toString()
    }

    /** Maps a policy decision to its wire error; ALLOW has no error. */
    fun errorFor(decision: PolicyDecision): IntegrationError? = when (decision) {
        PolicyDecision.ALLOW -> null
        PolicyDecision.PAIRING_REQUIRED -> IntegrationError.PAIRING_REQUIRED
        PolicyDecision.CAPABILITY_DENIED -> IntegrationError.CAPABILITY_DENIED
        PolicyDecision.UNSUPPORTED_PROTOCOL -> IntegrationError.UNSUPPORTED_PROTOCOL
        PolicyDecision.INVALID_REQUEST -> IntegrationError.INVALID_REQUEST
        PolicyDecision.TOO_LARGE -> IntegrationError.TOO_LARGE
    }
}
