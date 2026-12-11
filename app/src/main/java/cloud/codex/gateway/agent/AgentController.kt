package cloud.codex.gateway.agent

import android.content.Context
import android.os.Handler
import android.os.Looper
import cloud.codex.gateway.data.ProviderStore
import cloud.codex.gateway.net.GatewayMessage
import cloud.codex.gateway.net.GatewayRouter
import cloud.codex.gateway.net.HttpChatTransport
import cloud.codex.gateway.tools.AgentTools
import java.util.concurrent.Executors

class AgentController(context: Context, private val listener: Listener) {
    interface Listener {
        fun onMessage(message: GatewayMessage, providerId: String = "")
        fun onToolStarted(name: String, arguments: String) {}
        /**
         * Called on the agent thread before any tool that writes or runs
         * a command; block for UI. [detail] is a diff/command preview.
         */
        fun onToolApproval(name: String, arguments: String, detail: String = ""): Boolean = true
        fun onToolActivity(name: String, arguments: String, result: String)
        fun onBusyChanged(busy: Boolean)
        fun onStatus(status: String)
    }

    private val providerStore = ProviderStore(context)
    private val tools = AgentTools(context)
    private val router = GatewayRouter(HttpChatTransport(context))
    private val store = ConversationStore(context)
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val transcript = TranscriptSanitizer.sanitize(store.load()).toMutableList()
    @Volatile private var busy = false
    @Volatile private var stopRequested = false

    fun transcript(): List<GatewayMessage> = synchronized(transcript) { transcript.toList() }
    fun isBusy(): Boolean = busy
    fun workspaceLabel(): String = tools.workspace.workspaceLabel()
    fun workspaceConnected(): Boolean = tools.workspace.isConnected()

    fun send(text: String) {
        if (text.isBlank() || busy) return
        busy = true
        stopRequested = false
        emit { onBusyChanged(true) }
        val user = GatewayMessage("user", text.trim())
        synchronized(transcript) { transcript.add(user) }
        emit { onMessage(user) }
        executor.execute { runAgentLoop() }
    }

    /** Stops between provider/tool rounds; an in-flight HTTP call finishes first. */
    fun requestStop() {
        if (busy) {
            stopRequested = true
            emit { onStatus("Stopping after the current step…") }
        }
    }

    private fun runAgentLoop() {
        try {
            for (turn in 0 until MAX_TURNS) {
                if (stopRequested) {
                    persist()
                    emit { onStatus("Stopped") }
                    return
                }
                val settings = providerStore.getSettings()
                // Fresh system prompt every request, never persisted, so a
                // newly chosen workspace is visible to the model immediately.
                val messages = listOf(
                    GatewayMessage(
                        "system",
                        SystemPrompt.build(workspaceLabel(), workspaceConnected()),
                    ),
                ) + TranscriptSanitizer.sanitize(transcript())
                emit { onStatus("Contacting provider…") }
                val reply = router.send(
                    settings,
                    messages,
                    tools.definitions(),
                    onAttempt = { provider ->
                        emit { onStatus("Trying ${provider.name} · ${provider.model}") }
                    },
                    onFailover = { provider, reason ->
                        emit { onStatus("${provider.name}: $reason · switching provider") }
                    },
                )
                synchronized(transcript) { transcript.add(reply.message) }
                if (reply.message.content.isNotBlank()) {
                    emit { onMessage(reply.message, reply.providerId) }
                }
                if (reply.message.toolCalls.isEmpty()) {
                    persist()
                    emit { onStatus("Ready") }
                    return
                }
                for (call in reply.message.toolCalls) {
                    emit {
                        onStatus("Running ${call.name}")
                        onToolStarted(call.name, call.argumentsJson)
                    }
                    val needsApproval = tools.requiresApproval(call.name)
                    val approved = !needsApproval || listener.onToolApproval(
                        call.name,
                        call.argumentsJson,
                        tools.approvalPreview(call.name, call.argumentsJson) ?: "",
                    )
                    val result = when {
                        stopRequested ->
                            """{"success":false,"error":"Cancelled by user"}"""
                        !approved ->
                            """{"success":false,"error":"User denied this action"}"""
                        else ->
                            tools.execute(call.name, call.argumentsJson, settings.proxy)
                    }
                    val toolMessage = GatewayMessage("tool", result, toolCallId = call.id)
                    synchronized(transcript) { transcript.add(toolMessage) }
                    emit { onToolActivity(call.name, call.argumentsJson, result) }
                }
                persist()
            }
            val warning = GatewayMessage(
                "assistant",
                "I stopped after $MAX_TURNS tool rounds to avoid an unattended loop. " +
                    "Send a message to continue.",
            )
            synchronized(transcript) { transcript.add(warning) }
            persist()
            emit { onMessage(warning); onStatus("Stopped at the tool-round limit") }
        } catch (error: Exception) {
            persist()
            emit {
                onStatus("Request failed")
                onMessage(GatewayMessage("error", error.message ?: "Unexpected error"))
            }
        } finally {
            busy = false
            stopRequested = false
            emit { onBusyChanged(false) }
        }
    }

    fun newConversation() {
        if (busy) return
        synchronized(transcript) { transcript.clear() }
        store.clear()
        emit { onStatus("New conversation") }
    }

    fun shutdown() = executor.shutdown()
    private fun persist() = store.save(TranscriptSanitizer.sanitize(transcript()))
    private fun emit(block: Listener.() -> Unit) = main.post { listener.block() }

    companion object {
        private const val MAX_TURNS = 10
    }
}
