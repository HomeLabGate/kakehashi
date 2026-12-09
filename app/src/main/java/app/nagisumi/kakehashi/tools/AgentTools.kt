package app.nagisumi.kakehashi.tools

import android.content.Context
import app.nagisumi.kakehashi.data.ProxyConfig
import app.nagisumi.kakehashi.net.ToolDefinition
import org.json.JSONObject

class AgentTools(context: Context) {
    val workspace = WorkspaceTools(context)
    private val web = WebFetchTool()

    fun definitions(): List<ToolDefinition> =
        (if (workspace.isConnected()) workspace.definitions() else emptyList()) +
            listOf(web.definition())

    fun execute(name: String, arguments: String, proxy: ProxyConfig): String {
        val args = try {
            if (arguments.isBlank()) JSONObject() else JSONObject(arguments)
        } catch (error: Exception) {
            return JSONObject().put("success", false).put("error", "Tool arguments were not valid JSON").toString()
        }
        return if (name == "web_fetch") web.execute(args, proxy) else workspace.execute(name, args)
    }
}
