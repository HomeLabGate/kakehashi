package app.nagisumi.kakehashi.oauth

import android.content.Context
import app.nagisumi.kakehashi.data.AuthType
import app.nagisumi.kakehashi.data.ProviderConfig
import app.nagisumi.kakehashi.data.ProviderStore
import app.nagisumi.kakehashi.data.SecretStore
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import org.json.JSONObject

/**
 * Sign in with ChatGPT (open-source/local flow) and OpenRouter OAuth PKCE.
 * Tokens and returned keys live only in the Keystore-encrypted SecretStore.
 * Anthropic subscription OAuth is intentionally not implemented: Anthropic
 * does not permit it in third-party tools.
 */
class OAuthManager(context: Context) {
    private val appContext = context.applicationContext
    private val secrets = SecretStore(appContext)
    private val providerStore = ProviderStore(appContext)
    private val preferences =
        appContext.getSharedPreferences("oauth_state", Context.MODE_PRIVATE)

    @Volatile private var activeServer: LoopbackCallbackServer? = null

    fun cancelActive() {
        activeServer?.cancel()
    }

    private fun hostId(): String {
        preferences.getString(KEY_HOST_ID, null)?.let { return it }
        val created = "urn:uuid:${UUID.randomUUID()}"
        preferences.edit().putString(KEY_HOST_ID, created).apply()
        return created
    }

    private fun bundle(providerId: String): TokenBundle =
        TokenBundle.fromJson(secrets.get(providerId))

    private fun saveBundle(providerId: String, bundle: TokenBundle) {
        secrets.put(providerId, bundle.toJson())
    }

    /**
     * Runs the full ChatGPT sign-in. Blocking: call off the main thread.
     * [openBrowser] must open the system browser (never a WebView).
     */
    fun connectChatGpt(
        provider: ProviderConfig,
        openBrowser: (String) -> Unit,
        onStatus: (String) -> Unit = {},
    ): ProviderConfig {
        val previous = bundle(provider.id)
        val savedClientId = previous.clientId
        val registering = savedClientId.isBlank()
        val verifier = Pkce.verifier()
        val state = Pkce.randomToken()
        val nonce = Pkce.randomToken()
        val server = LoopbackCallbackServer()
        activeServer = server
        try {
            val url = Pkce.chatGptAuthorizeUrl(
                clientId = if (registering) Pkce.DYNAMIC_CLIENT_ID else savedClientId,
                hostId = hostId(),
                redirectUri = server.redirectUri,
                state = state,
                nonce = nonce,
                codeChallenge = Pkce.challenge(verifier),
                agentNameHint = if (registering) "Kakehashi" else null,
                idTokenHint = previous.idToken.ifBlank { null },
                loginHint = previous.accountLabel.takeIf { it.contains('@') },
            )
            onStatus("Waiting for browser sign-in…")
            openBrowser(url)
            val params = server.awaitCallback()
            require(params["state"] == state) { "OAuth state mismatch" }
            params["error"]?.takeIf { it.isNotBlank() }?.let { error ->
                throw IllegalStateException("Sign-in failed: $error")
            }
            val code = params["code"]?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("Sign-in returned no code")
            val issuedClientId = params["client_id"].orEmpty()
            val clientId = when {
                registering -> issuedClientId.takeIf { it.isNotBlank() }
                    ?: throw IllegalStateException(
                        "Registration returned no client id",
                    )
                issuedClientId.isNotBlank() && issuedClientId != savedClientId ->
                    throw IllegalStateException("Sign-in returned a different client id")
                else -> savedClientId
            }
            onStatus("Exchanging code…")
            val tokenJson = postForm(
                Pkce.CHATGPT_TOKEN,
                listOf(
                    "grant_type" to "authorization_code",
                    "client_id" to clientId,
                    "code" to code,
                    "code_verifier" to verifier,
                    "redirect_uri" to server.redirectUri,
                    "resource" to Pkce.CHATGPT_RESOURCE,
                ),
            )
            var tokens = TokenBundle.fromTokenResponse(
                tokenJson,
                clientId,
                nowSeconds(),
                previous,
            )
            require(tokens.accessToken.isNotBlank()) { "No access token returned" }
            require("chatgpt.tokens.use.direct" in tokens.scope.split(' ')) {
                "ChatGPT plan usage was not granted for this account"
            }
            if (tokens.idToken.isNotBlank()) {
                onStatus("Verifying identity…")
                val claims = IdTokenValidator.validate(
                    tokens.idToken,
                    getText(Pkce.CHATGPT_JWKS),
                    clientId,
                    nonce,
                    nowSeconds(),
                )
                if (previous.subject.isNotBlank() && previous.subject != claims.subject) {
                    throw IllegalStateException("Signed in with a different account")
                }
                tokens = tokens.copy(
                    subject = claims.subject,
                    accountLabel = if (claims.emailVerified && claims.email.isNotBlank()) {
                        claims.email
                    } else {
                        "ChatGPT account"
                    },
                )
            }
            saveBundle(provider.id, tokens)
            val model = provider.model.ifBlank {
                runCatching { fetchFirstModelSlug(tokens.accessToken) }
                    .getOrDefault("")
            }
            val updated = provider.copy(
                authType = AuthType.CHATGPT_OAUTH,
                accountLabel = tokens.accountLabel,
                model = model,
                enabled = true,
                connected = true,
            )
            providerStore.saveProvider(updated)
            return updated
        } finally {
            activeServer = null
        }
    }

    /** Returns a valid access token, refreshing (with rotation) if needed. */
    @Synchronized
    fun validAccessToken(provider: ProviderConfig): String {
        var tokens = bundle(provider.id)
        require(tokens.accessToken.isNotBlank()) {
            "ChatGPT is not connected. Open Settings and connect it."
        }
        if (tokens.expiresAtEpochSeconds > nowSeconds() + 60) {
            return tokens.accessToken
        }
        require(tokens.refreshToken.isNotBlank() && tokens.clientId.isNotBlank()) {
            "ChatGPT session expired. Connect again in Settings."
        }
        val json = postForm(
            Pkce.CHATGPT_TOKEN,
            listOf(
                "grant_type" to "refresh_token",
                "client_id" to tokens.clientId,
                "refresh_token" to tokens.refreshToken,
                "resource" to Pkce.CHATGPT_RESOURCE,
            ),
        )
        tokens = TokenBundle.fromTokenResponse(json, tokens.clientId, nowSeconds(), tokens)
        saveBundle(provider.id, tokens)
        return tokens.accessToken
    }

    /** Attempts revocation, then clears local tokens; keeps client mapping. */
    fun disconnectChatGpt(provider: ProviderConfig): Boolean {
        val tokens = bundle(provider.id)
        var revoked = true
        if (tokens.refreshToken.isNotBlank() && tokens.clientId.isNotBlank()) {
            revoked = runCatching {
                postForm(
                    Pkce.CHATGPT_REVOKE,
                    listOf(
                        "token" to tokens.refreshToken,
                        "token_type_hint" to "refresh_token",
                        "client_id" to tokens.clientId,
                    ),
                    allowEmptyResponse = true,
                )
                true
            }.getOrDefault(false)
        }
        saveBundle(
            provider.id,
            TokenBundle(
                idToken = tokens.idToken,
                clientId = tokens.clientId,
                accountLabel = tokens.accountLabel,
                subject = tokens.subject,
            ),
        )
        providerStore.saveProvider(
            provider.copy(enabled = false, connected = false),
        )
        return revoked
    }

    /** OpenRouter OAuth PKCE; stores the returned user key as the provider key. */
    fun connectOpenRouter(
        provider: ProviderConfig,
        openBrowser: (String) -> Unit,
        onStatus: (String) -> Unit = {},
    ): ProviderConfig {
        val verifier = Pkce.verifier()
        val state = Pkce.randomToken()
        val server = LoopbackCallbackServer(path = "/callback")
        activeServer = server
        try {
            // OpenRouter documents localhost callbacks; 127.0.0.1 is the same
            // loopback interface the listener binds.
            val callbackUrl = server.redirectUri
            onStatus("Waiting for browser sign-in…")
            openBrowser(
                Pkce.openRouterAuthorizeUrl(callbackUrl, state, Pkce.challenge(verifier)),
            )
            val params = server.awaitCallback()
            if (params["state"] != null) {
                require(params["state"] == state) { "OAuth state mismatch" }
            }
            params["error"]?.takeIf { it.isNotBlank() }?.let { error ->
                throw IllegalStateException("OpenRouter sign-in failed: $error")
            }
            val code = params["code"]?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("OpenRouter returned no code")
            onStatus("Exchanging code…")
            val json = postJson(
                Pkce.OPENROUTER_KEYS,
                JSONObject()
                    .put("code", code)
                    .put("code_verifier", verifier)
                    .put("code_challenge_method", "S256"),
            )
            val key = json.optString("key")
            require(key.isNotBlank()) { "OpenRouter returned no API key" }
            val updated = provider.copy(
                authType = AuthType.OPENROUTER_OAUTH,
                apiKey = key,
                accountLabel = "OpenRouter",
                enabled = true,
                connected = true,
            )
            providerStore.saveProvider(updated)
            return updated
        } finally {
            activeServer = null
        }
    }

    fun disconnectOpenRouter(provider: ProviderConfig) {
        providerStore.saveProvider(
            provider.copy(
                authType = AuthType.API_KEY,
                apiKey = "",
                accountLabel = "",
                connected = false,
            ),
        )
    }

    private fun fetchFirstModelSlug(accessToken: String): String {
        val connection = open("https://api.openai.com/v1/models")
        connection.setRequestProperty("Authorization", "Bearer $accessToken")
        val text = readResponse(connection)
        val models = JSONObject(text).optJSONArray("models") ?: return ""
        for (index in 0 until models.length()) {
            val model = models.optJSONObject(index) ?: continue
            if (model.optString("visibility") == "list") {
                return model.optString("slug")
            }
        }
        return ""
    }

    private fun nowSeconds(): Long = System.currentTimeMillis() / 1000

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 25_000
            readTimeout = 60_000
            instanceFollowRedirects = false
        }

    private fun readResponse(connection: HttpURLConnection): String {
        val status = connection.responseCode
        val stream = if (status in 200..299) {
            connection.inputStream
        } else {
            connection.errorStream
        }
        val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        if (status !in 200..299) {
            val message = runCatching {
                JSONObject(text).optJSONObject("error")?.optString("message")
                    ?: JSONObject(text).optString("error_description")
            }.getOrNull()
            throw IOException(
                "HTTP $status" + (message?.takeIf { it.isNotBlank() }
                    ?.let { ": ${it.take(300)}" } ?: ""),
            )
        }
        return text
    }

    private fun postForm(
        url: String,
        fields: List<Pair<String, String>>,
        allowEmptyResponse: Boolean = false,
    ): JSONObject {
        val connection = open(url)
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty(
            "Content-Type",
            "application/x-www-form-urlencoded",
        )
        val body = fields.joinToString("&") { (key, value) ->
            "${Pkce.encode(key)}=${Pkce.encode(value)}"
        }
        connection.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(body) }
        val text = readResponse(connection)
        if (text.isBlank() && allowEmptyResponse) return JSONObject()
        return JSONObject(text)
    }

    private fun postJson(url: String, body: JSONObject): JSONObject {
        val connection = open(url)
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json")
        connection.outputStream.bufferedWriter(Charsets.UTF_8).use {
            it.write(body.toString())
        }
        return JSONObject(readResponse(connection))
    }

    private fun getText(url: String): String = readResponse(open(url))

    companion object {
        private const val KEY_HOST_ID = "ext_agent_host_id"
    }
}
