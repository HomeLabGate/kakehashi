package app.nagisumi.kakehashi.tools

import android.content.Context
import app.nagisumi.kakehashi.data.ProxyConfig
import app.nagisumi.kakehashi.net.ToolDefinition
import org.json.JSONObject

/**
 * The tool registry the agent loop sees: workspace tools (only when a
 * SAF workspace is connected) plus web fetch. Approval policy and the
 * approval-card preview also live here, delegating to [WorkspaceTools].
 */
class AgentTools(context: Context) {
    val workspace = WorkspaceTools(context)
    private val web = WebFetchTool()

    fun definitions(): List<ToolDefinition> =
        (if (workspace.isConnected()) workspace.definitions() else emptyList()) +
            listOf(web.definition())

    /** True for tools that write or run code; approval is per call. */
    fun requiresApproval(name: String): Boolean = ToolPolicy.requiresApproval(name)

    /** Diff/command summary for the approval card, or null. */
    fun approvalPreview(name: String, arguments: String): String? {
        val args = try {
            if (arguments.isBlank()) JSONObject() else JSONObject(arguments)
        } catch (error: Exception) {
            return "Tool arguments were not valid JSON"
        }
        return if (name == "web_fetch") null else workspace.approvalPreview(name, args)
    }

    fun execute(name: String, arguments: String, proxy: ProxyConfig): String {
        val args = try {
            if (arguments.isBlank()) JSONObject() else JSONObject(arguments)
        } catch (error: Exception) {
            return JSONObject().put("success", false).put("error", "Tool arguments were not valid JSON").toString()
        }
        return if (name == "web_fetch") web.execute(args, proxy) else workspace.execute(name, args)
    }
}
