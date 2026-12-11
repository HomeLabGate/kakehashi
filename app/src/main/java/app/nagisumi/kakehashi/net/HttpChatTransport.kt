package app.nagisumi.kakehashi.net

import android.content.Context
import app.nagisumi.kakehashi.data.AuthType
import app.nagisumi.kakehashi.data.Protocol
import app.nagisumi.kakehashi.oauth.OAuthManager
import app.nagisumi.kakehashi.data.ProviderConfig
import app.nagisumi.kakehashi.data.ProxyConfig
import app.nagisumi.kakehashi.data.RouteTimeouts
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import org.json.JSONObject

class HttpChatTransport(context: Context? = null) : ChatTransport {
    private val oauth = context?.let { OAuthManager(it) }

    /** Plain request/response, whatever the provider's streaming toggle says. */
    override fun send(
        config: ProviderConfig,
        messages: List<GatewayMessage>,
        tools: List<ToolDefinition>,
        proxy: ProxyConfig,
        timeouts: RouteTimeouts,
    ): GatewayReply = sendInternal(config, messages, tools, proxy, timeouts, null, CallCancellation())

    override fun sendStreaming(
        config: ProviderConfig,
        messages: List<GatewayMessage>,
        tools: List<ToolDefinition>,
        proxy: ProxyConfig,
        timeouts: RouteTimeouts,
        sink: StreamSink,
        cancellation: CallCancellation,
    ): GatewayReply {
        // ChatGPT OAuth always streams (the Responses codec requires it), so
        // the per-provider toggle only gates the two API-key protocols. With
        // streaming off the finished text is delivered as a single delta.
        val reply = sendInternal(config, messages, tools, proxy, timeouts, sink, cancellation)
        if (config.authType != AuthType.CHATGPT_OAUTH && !config.streaming &&
            reply.message.content.isNotEmpty()
        ) {
            sink.onTextDelta(reply.message.content)
        }
        return reply
    }

    private fun sendInternal(
        config: ProviderConfig,
        messages: List<GatewayMessage>,
        tools: List<ToolDefinition>,
        proxy: ProxyConfig,
        timeouts: RouteTimeouts,
        sink: StreamSink?,
        cancellation: CallCancellation,
    ): GatewayReply {
        if (config.authType == AuthType.CHATGPT_OAUTH) {
            return sendResponses(config, messages, tools, timeouts, sink, cancellation)
        }
        val streaming = sink != null && config.streaming
        val path = if (config.protocol == Protocol.OPENAI) "/chat/completions" else "/v1/messages"
        val body = if (config.protocol == Protocol.OPENAI) {
            OpenAiCodec.request(config, messages, tools, stream = streaming)
        } else {
            AnthropicCodec.request(config, messages, tools, stream = streaming)
        }
        val connection = open(URL(config.baseUrl.trimEnd('/') + path), proxy)
        val guard = StreamGuard(connection, timeouts, cancellation, active = streaming)
        return try {
            cancellation.attach(connection)
            connection.requestMethod = "POST"
            connection.connectTimeout = timeouts.connectMs
            // Streaming: gap limit between events once tokens are flowing;
            // the first token has its own, shorter deadline (see StreamGuard).
            // Non-streaming: the first byte arrives when the reply is ready,
            // so this is the "slow provider" threshold the router fails over on.
            connection.readTimeout = timeouts.responseMs
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty(
                "Accept",
                if (streaming) "text/event-stream" else "application/json",
            )
            if (config.protocol == Protocol.ANTHROPIC) {
                connection.setRequestProperty("anthropic-version", "2023-06-01")
                if (config.apiKey.isNotBlank()) connection.setRequestProperty("x-api-key", config.apiKey)
            } else if (config.apiKey.isNotBlank()) {
                connection.setRequestProperty("Authorization", "Bearer ${config.apiKey}")
            }
            connection.doOutput = true
            cancellation.throwIfCancelled()
            guard.start()
            connection.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(body.toString()) }
            val status = connection.responseCode
            if (status !in 200..299) {
                val responseText = connection.errorStream?.bufferedReader(Charsets.UTF_8)
                    ?.use { it.readText() }.orEmpty()
                throw ProviderHttpException(
                    status,
                    errorMessage(responseText),
                    ErrorClassification.parseRetryAfterMs(
                        connection.getHeaderField("Retry-After"),
                        System.currentTimeMillis(),
                    ),
                )
            }
            if (streaming) {
                connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    val lines = generateSequence { reader.readLine() }
                    if (config.protocol == Protocol.OPENAI) {
                        OpenAiCodec.parseStream(config.id, lines, guard.sink(sink!!))
                    } else {
                        AnthropicCodec.parseStream(config.id, lines, guard.sink(sink!!))
                    }
                }
            } else {
                val responseText = connection.inputStream.bufferedReader(Charsets.UTF_8)
                    .use { it.readText() }
                val raw = JSONObject(responseText)
                if (config.protocol == Protocol.OPENAI) {
                    OpenAiCodec.parse(config.id, raw)
                } else {
                    AnthropicCodec.parse(config.id, raw)
                }
            }.also { guard.checkFinished() }
        } catch (error: Exception) {
            throw guard.translate(error)
        } finally {
            guard.stop()
            cancellation.detach(connection)
            connection.disconnect()
        }
    }

    private fun sendResponses(
        config: ProviderConfig,
        messages: List<GatewayMessage>,
        tools: List<ToolDefinition>,
        timeouts: RouteTimeouts,
        sink: StreamSink?,
        cancellation: CallCancellation,
    ): GatewayReply {
        require(config.model.isNotBlank()) {
            "Choose a ChatGPT model in Settings after connecting"
        }
        val manager = oauth ?: throw IOException("ChatGPT OAuth unavailable")
        val accessToken = manager.validAccessToken(config)
        val connection = open(URL("https://api.openai.com/v1/responses"), ProxyConfig())
        // This path always streams, so the first-token deadline always applies.
        val guard = StreamGuard(connection, timeouts, cancellation, active = true)
        return try {
            cancellation.attach(connection)
            connection.requestMethod = "POST"
            connection.connectTimeout = timeouts.connectMs
            // Streaming: a gap longer than this between events counts as slow.
            connection.readTimeout = timeouts.responseMs
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("Accept", "text/event-stream")
            connection.setRequestProperty("Authorization", "Bearer $accessToken")
            connection.doOutput = true
            cancellation.throwIfCancelled()
            guard.start()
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
                ResponsesCodec.parseStream(
                    config.id,
                    reader.lineSequence(),
                    guard.sink(sink ?: StreamSink.NONE),
                )
            }.also { guard.checkFinished() }
        } catch (error: Exception) {
            throw guard.translate(error)
        } finally {
            guard.stop()
            cancellation.detach(connection)
            connection.disconnect()
        }
    }

    /**
     * Enforces the first-token deadline and user cancellation for one call.
     * A watchdog thread disconnects the connection if no token has arrived
     * within [RouteTimeouts.firstTokenMs] of the request being sent; that
     * unblocks whichever read (headers or stream) is waiting, and
     * [translate] turns the resulting I/O error into a
     * [FirstTokenTimeoutException] the router can fail over on. Reasoning /
     * thinking deltas refresh that deadline (inactivity-based): a model
     * that keeps thinking is not failed over, but if it then goes silent
     * for a full window before showing anything, failover still happens.
     * After the first token the watchdog stands down: only the read timeout
     * and Stop can end the stream, and the router never switches mid-answer.
     */
    private class StreamGuard(
        private val connection: HttpURLConnection,
        private val timeouts: RouteTimeouts,
        private val cancellation: CallCancellation,
        private val active: Boolean,
    ) {
        private val firstTokenSeen = AtomicBoolean(false)
        private val lastSignOfLifeNanos = AtomicLong(System.nanoTime())
        private val timedOut = AtomicBoolean(false)
        private val done = AtomicBoolean(false)
        private val firstTokenMs = minOf(timeouts.firstTokenMs, timeouts.responseMs)
            .coerceAtLeast(1)

        fun start() {
            if (!active) return
            lastSignOfLifeNanos.set(System.nanoTime())
            thread(isDaemon = true, name = "kakehashi-first-token") {
                while (!done.get() && !firstTokenSeen.get() && !cancellation.isCancelled) {
                    val silentMs =
                        (System.nanoTime() - lastSignOfLifeNanos.get()) / 1_000_000
                    val remainingMs = firstTokenMs - silentMs
                    if (remainingMs <= 0) {
                        timedOut.set(true)
                        connection.disconnect()
                        return@thread
                    }
                    try {
                        // Wake at the current deadline; a reasoning delta in
                        // the meantime moves it, and the loop recomputes.
                        Thread.sleep(remainingMs)
                    } catch (_: InterruptedException) {
                        return@thread
                    }
                }
            }
        }

        /** Wraps [sink] so the first delivered delta stands the watchdog down. */
        fun sink(sink: StreamSink): StreamSink = object : StreamSink {
            override fun onTextDelta(delta: String) {
                firstTokenSeen.set(true)
                sink.onTextDelta(delta)
            }
            override fun onToolCallDelta() {
                firstTokenSeen.set(true)
                sink.onToolCallDelta()
            }
            override fun onReasoningDelta() {
                // Sign of life only: refresh the deadline, do not commit to
                // this provider (nothing has been shown yet).
                lastSignOfLifeNanos.set(System.nanoTime())
                sink.onReasoningDelta()
            }
        }

        fun stop() = done.set(true)

        /** A disconnect can also end a stream cleanly; do not accept that. */
        fun checkFinished() {
            cancellation.throwIfCancelled()
            if (timedOut.get() && !firstTokenSeen.get()) {
                throw FirstTokenTimeoutException(firstTokenMs)
            }
        }

        fun translate(error: Exception): Exception = when {
            error is StreamCancelledException || cancellation.isCancelled ->
                StreamCancelledException()
            error is FirstTokenTimeoutException -> error
            timedOut.get() && !firstTokenSeen.get() ->
                FirstTokenTimeoutException(firstTokenMs)
            else -> error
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
