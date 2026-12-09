package cloud.codex.gateway.net

import cloud.codex.gateway.data.Protocol
import cloud.codex.gateway.data.ProviderConfig
import cloud.codex.gateway.data.ProxyConfig
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import org.json.JSONObject

class HttpChatTransport : ChatTransport {
    override fun send(
        config: ProviderConfig,
        messages: List<GatewayMessage>,
        tools: List<ToolDefinition>,
        proxy: ProxyConfig,
    ): GatewayReply {
        val path = if (config.protocol == Protocol.OPENAI) "/chat/completions" else "/v1/messages"
        val body = if (config.protocol == Protocol.OPENAI) {
            OpenAiCodec.request(config, messages, tools)
        } else {
            AnthropicCodec.request(config, messages, tools)
        }
        val connection = open(URL(config.baseUrl.trimEnd('/') + path), proxy)
        return try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 25_000
            connection.readTimeout = 120_000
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
            if (status !in 200..299) throw IOException("HTTP $status: ${errorMessage(responseText)}")
            val raw = JSONObject(responseText)
            if (config.protocol == Protocol.OPENAI) OpenAiCodec.parse(config.id, raw) else AnthropicCodec.parse(config.id, raw)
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
