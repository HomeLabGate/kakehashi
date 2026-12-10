package app.nagisumi.kakehashi.oauth

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import org.json.JSONObject

/** Pure OAuth helpers: PKCE, authorize URLs, callback and token parsing. */
object Pkce {
    private val random = SecureRandom()

    fun randomToken(bytes: Int = 32): String {
        val value = ByteArray(bytes)
        random.nextBytes(value)
        return base64Url(value)
    }

    fun verifier(): String = randomToken(32)

    fun challenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(verifier.toByteArray(StandardCharsets.US_ASCII))
        return base64Url(digest)
    }

    fun base64Url(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    fun encode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")

    fun buildUrl(base: String, params: List<Pair<String, String>>): String =
        base + "?" + params.joinToString("&") { (key, value) ->
            "${encode(key)}=${encode(value)}"
        }

    fun chatGptAuthorizeUrl(
        clientId: String,
        hostId: String,
        redirectUri: String,
        state: String,
        nonce: String,
        codeChallenge: String,
        agentNameHint: String? = null,
        idTokenHint: String? = null,
        loginHint: String? = null,
    ): String {
        val params = mutableListOf(
            "client_id" to clientId,
            "ext_agent_host_id" to hostId,
            "response_type" to "code",
            "redirect_uri" to redirectUri,
            "scope" to CHATGPT_SCOPES,
            "resource" to CHATGPT_RESOURCE,
            "state" to state,
            "nonce" to nonce,
            "code_challenge_method" to "S256",
            "code_challenge" to codeChallenge,
        )
        if (!agentNameHint.isNullOrBlank()) params.add(1, "agent_name_hint" to agentNameHint)
        if (!idTokenHint.isNullOrBlank()) params.add("id_token_hint" to idTokenHint)
        if (!loginHint.isNullOrBlank()) params.add("login_hint" to loginHint)
        return buildUrl(CHATGPT_AUTHORIZE, params)
    }

    fun openRouterAuthorizeUrl(
        callbackUrl: String,
        state: String,
        codeChallenge: String,
    ): String = buildUrl(
        OPENROUTER_AUTHORIZE,
        listOf(
            "callback_url" to callbackUrl,
            "code_challenge" to codeChallenge,
            "code_challenge_method" to "S256",
            "state" to state,
            "key_label" to "Kakehashi",
        ),
    )

    fun parseCallback(requestTarget: String): Map<String, String> {
        val query = runCatching { URI(requestTarget).rawQuery }.getOrNull()
            ?: requestTarget.substringAfter('?', "")
        if (query.isBlank()) return emptyMap()
        return query.split('&').filter { it.isNotBlank() }.associate { part ->
            val key = part.substringBefore('=')
            val value = part.substringAfter('=', "")
            decode(key) to decode(value)
        }
    }

    private fun decode(value: String): String = runCatching {
        URLDecoder.decode(value, StandardCharsets.UTF_8.name())
    }.getOrDefault(value)

    const val CHATGPT_AUTHORIZE = "https://auth.openai.com/api/accounts/authorize"
    const val CHATGPT_TOKEN = "https://auth.openai.com/api/accounts/oauth/token"
    const val CHATGPT_REVOKE = "https://auth.openai.com/api/accounts/oauth/revoke"
    const val CHATGPT_JWKS = "https://auth.openai.com/.well-known/jwks.json"
    const val CHATGPT_ISSUER = "https://auth.openai.com"
    const val CHATGPT_RESOURCE = "https://api.openai.com/v1"
    const val CHATGPT_SCOPES =
        "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct"
    const val DYNAMIC_CLIENT_ID = "dynamic_agent_client"
    const val OPENROUTER_AUTHORIZE = "https://openrouter.ai/auth"
    const val OPENROUTER_KEYS = "https://openrouter.ai/api/v1/auth/keys"
}

data class TokenBundle(
    val accessToken: String = "",
    val refreshToken: String = "",
    val idToken: String = "",
    val clientId: String = "",
    val expiresAtEpochSeconds: Long = 0,
    val scope: String = "",
    val accountLabel: String = "",
    val subject: String = "",
) {
    fun toJson(): String = JSONObject()
        .put("accessToken", accessToken)
        .put("refreshToken", refreshToken)
        .put("idToken", idToken)
        .put("clientId", clientId)
        .put("expiresAtEpochSeconds", expiresAtEpochSeconds)
        .put("scope", scope)
        .put("accountLabel", accountLabel)
        .put("subject", subject)
        .toString()

    companion object {
        fun fromJson(text: String): TokenBundle = runCatching {
            val json = JSONObject(text)
            TokenBundle(
                accessToken = json.optString("accessToken"),
                refreshToken = json.optString("refreshToken"),
                idToken = json.optString("idToken"),
                clientId = json.optString("clientId"),
                expiresAtEpochSeconds = json.optLong("expiresAtEpochSeconds"),
                scope = json.optString("scope"),
                accountLabel = json.optString("accountLabel"),
                subject = json.optString("subject"),
            )
        }.getOrDefault(TokenBundle())

        /** Parses a token endpoint response; never logs token values. */
        fun fromTokenResponse(
            json: JSONObject,
            clientId: String,
            nowEpochSeconds: Long,
            previous: TokenBundle = TokenBundle(),
        ): TokenBundle = TokenBundle(
            accessToken = json.optString("access_token", previous.accessToken),
            refreshToken = json.optString("refresh_token", previous.refreshToken),
            idToken = json.optString("id_token", previous.idToken),
            clientId = clientId,
            expiresAtEpochSeconds = nowEpochSeconds + json.optLong("expires_in", 3600),
            scope = json.optString("scope", previous.scope),
            accountLabel = previous.accountLabel,
            subject = previous.subject,
        )
    }
}
