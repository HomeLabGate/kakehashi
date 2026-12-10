package app.nagisumi.kakehashi.agent

import android.content.Context
import app.nagisumi.kakehashi.net.GatewayMessage
import app.nagisumi.kakehashi.net.ToolCall
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

class ConversationStore(context: Context) {
    private val file = File(context.filesDir, "conversation.json")

    @Synchronized
    fun load(): List<GatewayMessage> {
        if (!file.exists()) return emptyList()
        return runCatching {
            val array = JSONArray(file.readText())
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.getJSONObject(index)
                    val calls = mutableListOf<ToolCall>()
                    item.optJSONArray("toolCalls")?.let { tools ->
                        for (toolIndex in 0 until tools.length()) {
                            val call = tools.getJSONObject(toolIndex)
                            calls.add(ToolCall(call.getString("id"), call.getString("name"), call.getString("argumentsJson")))
                        }
                    }
                    val role=item.optString("role"); if (role in setOf("user","assistant","tool")) add(GatewayMessage(role, item.optString("content"), calls, item.optString("toolCallId").ifBlank { null }))
                }
            }
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun save(messages: List<GatewayMessage>) {
        val array = JSONArray()
        messages.filter { it.role in setOf("user","assistant","tool") }.takeLast(MAX_MESSAGES).forEach { message ->
            val item = JSONObject().put("role", message.role).put("content", message.content)
                .put("toolCallId", message.toolCallId ?: "").put("toolCalls", JSONArray())
            message.toolCalls.forEach { call ->
                item.getJSONArray("toolCalls").put(JSONObject().put("id", call.id).put("name", call.name).put("argumentsJson", call.argumentsJson))
            }
            array.put(item)
        }
        val temporary = File(file.parentFile, "conversation.tmp")
        temporary.writeText(array.toString())
        if (!temporary.renameTo(file)) {
            file.writeText(array.toString())
            temporary.delete()
        }
    }

    @Synchronized fun clear() { file.delete() }
    companion object { private const val MAX_MESSAGES = 100 }
}
