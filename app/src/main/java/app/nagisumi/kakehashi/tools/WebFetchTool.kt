package app.nagisumi.kakehashi.tools

import app.nagisumi.kakehashi.data.ProxyConfig
import app.nagisumi.kakehashi.net.ToolDefinition
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import org.json.JSONObject

class WebFetchTool {
    fun definition() = ToolDefinition(
        "web_fetch",
        "Fetch a public HTTP(S) web page or text resource. Returns readable text, limited to 512 KiB.",
        JSONObject().put("type", "object")
            .put("properties", JSONObject().put("url", JSONObject().put("type", "string").put("description", "Complete http:// or https:// URL")))
            .put("required", org.json.JSONArray().put("url")).put("additionalProperties", false),
    )

    fun execute(args: JSONObject, proxy: ProxyConfig): String = try {
        val url = URL(args.getString("url"))
        require(url.protocol == "http" || url.protocol == "https") { "Only HTTP(S) URLs are allowed" }
        val connection = (if (proxy.enabled) url.openConnection(Proxy(Proxy.Type.HTTP, InetSocketAddress(proxy.host, proxy.port))) else url.openConnection()) as HttpURLConnection
        try {
            connection.instanceFollowRedirects = true
            connection.connectTimeout = 20_000
            connection.readTimeout = 30_000
            connection.setRequestProperty("User-Agent", "Kakehashi-Android/1.0")
            connection.setRequestProperty("Accept", "text/html,text/plain,application/json;q=0.9,*/*;q=0.5")
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val bytes = readLimited(stream, MAX_BYTES)
            if (status !in 200..299) throw IllegalStateException("Web fetch returned HTTP $status")
            require(connection.url.protocol in listOf("http", "https")) { "Redirected to a disallowed protocol" }
            val raw = String(bytes, connection.contentEncoding?.let { runCatching { charset(it) }.getOrNull() } ?: Charsets.UTF_8)
            val type = connection.contentType.orEmpty()
            val text = if (type.contains("html", true)) htmlToText(raw) else raw
            JSONObject().put("success", true).put("url", connection.url.toString()).put("status", status)
                .put("contentType", type).put("content", text).put("truncated", bytes.size > MAX_BYTES).toString()
        } finally {
            connection.disconnect()
        }
    } catch (error: Exception) {
        JSONObject().put("success", false).put("error", error.message ?: "Web fetch failed").toString()
    }

    private fun readLimited(stream: java.io.InputStream?, limit: Int): ByteArray {
        if (stream == null) return ByteArray(0)
        stream.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (output.size() <= limit) {
                val count = input.read(buffer)
                if (count < 0) break
                output.write(buffer, 0, count)
            }
            return output.toByteArray()
        }
    }

    private fun htmlToText(html: String): String = html
        .replace(Regex("<(script|style|noscript)[^>]*>.*?</\\1>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
        .replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), " ")
        .replace(Regex("</(p|div|section|article|h[1-6]|li|tr)>", RegexOption.IGNORE_CASE), "\n")
        .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
        .replace(Regex("<[^>]+>"), " ")
        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">")
        .lines().joinToString("\n") { it.replace(Regex("[ \\t]+"), " ").trim() }
        .replace(Regex("\\n{3,}"), "\n\n").trim()

    companion object { private const val MAX_BYTES = 512 * 1024 }
}
