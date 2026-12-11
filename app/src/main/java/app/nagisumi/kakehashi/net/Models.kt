package app.nagisumi.kakehashi.net

import app.nagisumi.kakehashi.data.ProviderConfig
import app.nagisumi.kakehashi.data.ProxyConfig
import app.nagisumi.kakehashi.data.RouteTimeouts
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import org.json.JSONObject

data class ToolCall(val id: String, val name: String, val argumentsJson: String)
data class GatewayMessage(
    val role: String,
    val content: String = "",
    val toolCalls: List<ToolCall> = emptyList(),
    val toolCallId: String? = null,
)
data class ToolDefinition(val name: String, val description: String, val parameters: JSONObject)
data class GatewayReply(
    val message: GatewayMessage,
    val providerId: String,
    val raw: JSONObject,
    /** Model that actually answered, as reported by the provider or the target. */
    val model: String = "",
)

/**
 * Receives a reply as it streams in. The first call to either method is the
 * "first token": before it the router may fail over to another provider,
 * after it the answer is committed to this provider and never switches
 * mid-answer. A tool-call delta counts even when no text is shown yet, so a
 * tool-only reply is not aborted while its arguments are still arriving.
 * Reasoning/thinking deltas are NOT a first token: nothing has been shown,
 * so failover stays possible, but each one is a sign of life that refreshes
 * the first-token deadline, so a model that is still thinking is not failed
 * over for being slow to start answering. Callbacks run on the transport
 * thread.
 */
interface StreamSink {
    fun onTextDelta(delta: String)
    fun onToolCallDelta() {}
    /** Reasoning/thinking arrived; not shown, only proof the model is alive. */
    fun onReasoningDelta() {}
    companion object {
        val NONE: StreamSink = object : StreamSink {
            override fun onTextDelta(delta: String) = Unit
        }
    }
}

/** The user pressed Stop. Never fails over and never counts against health. */
class StreamCancelledException : IOException("Cancelled by user")

/** No first token within [RouteTimeouts.firstTokenMs]; safe to fail over. */
class FirstTokenTimeoutException(val firstTokenMs: Int) :
    SocketTimeoutException("No first token within ${firstTokenMs}ms")

/**
 * Cancellation handle for one in-flight request. [cancel] disconnects the
 * HTTP connection from whatever thread the user pressed Stop on, which
 * unblocks the transport thread reading the stream.
 */
class CallCancellation {
    @Volatile var isCancelled: Boolean = false
        private set
    @Volatile private var connection: HttpURLConnection? = null

    fun cancel() {
        isCancelled = true
        connection?.disconnect()
    }

    /** Registers the live connection; disconnects it at once if already cancelled. */
    fun attach(connection: HttpURLConnection) {
        this.connection = connection
        if (isCancelled) connection.disconnect()
    }

    fun detach(connection: HttpURLConnection) {
        if (this.connection === connection) this.connection = null
    }

    fun throwIfCancelled() {
        if (isCancelled) throw StreamCancelledException()
    }
}

interface ChatTransport {
    /** Plain request/response. ChatGPT OAuth still streams internally. */
    fun send(
        config: ProviderConfig,
        messages: List<GatewayMessage>,
        tools: List<ToolDefinition>,
        proxy: ProxyConfig,
        timeouts: RouteTimeouts = RouteTimeouts(),
    ): GatewayReply

    /**
     * Streaming request when the provider has streaming on, otherwise the
     * plain path with the finished text delivered as one delta. The default
     * implementation (used by test fakes) wraps [send].
     */
    fun sendStreaming(
        config: ProviderConfig,
        messages: List<GatewayMessage>,
        tools: List<ToolDefinition>,
        proxy: ProxyConfig,
        timeouts: RouteTimeouts = RouteTimeouts(),
        sink: StreamSink = StreamSink.NONE,
        cancellation: CallCancellation = CallCancellation(),
    ): GatewayReply {
        cancellation.throwIfCancelled()
        val reply = send(config, messages, tools, proxy, timeouts)
        cancellation.throwIfCancelled()
        if (reply.message.content.isNotEmpty()) sink.onTextDelta(reply.message.content)
        return reply
    }
}
