package cloud.codex.gateway.net

import android.content.Context
import cloud.codex.gateway.data.AuthType
import cloud.codex.gateway.data.Protocol
import cloud.codex.gateway.oauth.OAuthManager
import cloud.codex.gateway.data.ProviderConfig
import cloud.codex.gateway.data.ProxyConfig
import cloud.codex.gateway.data.RouteTimeouts
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import org.json.JSONObject

class HttpChatTransport(context: Context? = null) : ChatTransport {
    private val oauth = context?.let { OAuthManager(it) }
    override fun send(
        config: ProviderConfig,
        messages: List<GatewayMessage>,
        tools: List<ToolDefinition>,
        proxy: ProxyConfig,
        timeouts: RouteTimeouts,
    ): GatewayReply {
        if (config.authType == AuthType.CHATGPT_OAUTH) {
            return sendResponses(config, messages, tools, timeouts)
        }
        val path = if (config.protocol == Protocol.OPENAI) "/chat/completions" else "/v1/messages"
        val body = if (config.protocol == Protocol.OPENAI) {
            OpenAiCodec.request(config, messages, tools)
        } else {
            AnthropicCodec.request(config, messages, tools)
        }
        val connection = open(URL(config.baseUrl.trimEnd('/') + path), proxy)
        return try {
            connection.requestMethod = "POST"
            connection.connectTimeout = timeouts.connectMs
            // Non-streaming: the first byte arrives when the reply is ready, so this
            // is the "slow provider" threshold the router fails over on.
            connection.readTimeout = timeouts.responseMs
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("Accept", "application/json")
            if (config.protocol == Protocol.ANTHROPIC) {
                connection.setRequestProperty("anthropic-version", "2023-06-01")
                if (config.apiKey.isNotBlank()) connection.setRequestProperty("x-api-key", config.apiKey)
            } else if (config.apiKey.isNotBlank()) {
                connection.setRequestProperty("Authorization", "Bearer ${config.apiKey}")
            }
            connection.doOutput = true
            connection.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(body.toString()) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val responseText = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                throw ProviderHttpException(
                    status,
                    errorMessage(responseText),
                    ErrorClassification.parseRetryAfterMs(
                        connection.getHeaderField("Retry-After"),
                        System.currentTimeMillis(),
                    ),
                )
            }
            val raw = JSONObject(responseText)
            if (config.protocol == Protocol.OPENAI) OpenAiCodec.parse(config.id, raw) else AnthropicCodec.parse(config.id, raw)
        } finally {
            connection.disconnect()
        }
    }

    private fun sendResponses(
        config: ProviderConfig,
        messages: List<GatewayMessage>,
        tools: List<ToolDefinition>,
        timeouts: RouteTimeouts,
    ): GatewayReply {
        require(config.model.isNotBlank()) {
            "Choose a ChatGPT model in Settings after connecting"
        }
        val manager = oauth ?: throw IOException("ChatGPT OAuth unavailable")
        val accessToken = manager.validAccessToken(config)
        val connection = open(URL("https://api.openai.com/v1/responses"), ProxyConfig())
        return try {
            connection.requestMethod = "POST"
            connection.connectTimeout = timeouts.connectMs
            // Streaming: a gap longer than this between events counts as slow.
            connection.readTimeout = timeouts.responseMs
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("Accept", "text/event-stream")
            connection.setRequestProperty("Authorization", "Bearer $accessToken")
            connection.doOutput = true
            connection.outputStream.bufferedWriter(Charsets.UTF_8).use {
                it.write(ResponsesCodec.request(config, messages, tools).toString())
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
            connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                ResponsesCodec.parseStream(config.id, reader.lineSequence())
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun open(url: URL, proxy: ProxyConfig): HttpURLConnection {
        val connection = if (proxy.enabled) {
            url.openConnection(Proxy(Proxy.Type.HTTP, InetSocketAddress(proxy.host, proxy.port)))
        } else {
            url.openConnection()
        }
        return connection as HttpURLConnection
    }

    private fun errorMessage(response: String): String {
        val parsed = runCatching {
            val json = JSONObject(response)
            val error = json.opt("error")
            when (error) {
                is JSONObject -> error.optString("message")
                else -> json.optString("message", json.optString("error"))
            }
        }.getOrDefault("")
        return (parsed.ifBlank { "Provider request failed" }).take(500)
    }
}
