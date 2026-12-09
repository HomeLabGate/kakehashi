package cloud.codex.gateway.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import cloud.codex.gateway.agent.AgentController
import cloud.codex.gateway.net.GatewayMessage

class MainActivity : Activity(), AgentController.Listener {
    private lateinit var agent: AgentController
    private lateinit var messages: LinearLayout
    private lateinit var scroller: ScrollView
    private lateinit var input: EditText
    private lateinit var send: android.widget.Button
    private lateinit var status: android.widget.TextView
    private lateinit var workspace: android.widget.Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        agent = AgentController(this, this)
        agent.transcript().forEach { message ->
            when (message.role) {
                "user", "assistant", "error" -> addMessage(message, "")
                "tool" -> addCard("Tool result", message.content.take(3000), Color.rgb(245, 247, 245))
            }
        }
        if (agent.transcript().isEmpty()) showWelcome()
        updateWorkspace()
    }

    private fun buildUi() {
        val root = Ui.column(this).apply {
            setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 10))
        }
        val header = Ui.row(this)
        val titles = Ui.column(this).apply { layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) }
        titles.addView(Ui.text(this, "Codex Cloud", 25f, bold = true))
        status = Ui.text(this, "Private, on-device AI gateway", 12f, Ui.muted)
        titles.addView(status)
        header.addView(titles)
        header.addView(Ui.button(this, "New").apply { setOnClickListener { newConversation() } })
        header.addView(Ui.button(this, "Settings").apply { setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) } })
        root.addView(header)

        workspace = Ui.button(this, "Choose workspace").apply {
            setOnClickListener { chooseWorkspace() }
        }
        root.addView(workspace, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = Ui.dp(this@MainActivity, 10) })

        scroller = ScrollView(this).apply {
            isFillViewport = true
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
        }
        messages = Ui.column(this).apply { setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 14)) }
        scroller.addView(messages)
        root.addView(scroller)

        val composer = Ui.row(this).apply {
            background = Ui.rounded(Color.WHITE, 14, Ui.line)
            setPadding(Ui.dp(this, 6), Ui.dp(this, 5), Ui.dp(this, 6), Ui.dp(this, 5))
        }
        input = EditText(this).apply {
            hint = "Ask, code, or use workspace tools…"
            maxLines = 4
            setTextColor(Ui.ink)
            setHintTextColor(Ui.muted)
            background = null
            setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 10), 0)
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        }
        composer.addView(input)
        send = Ui.button(this, "Send", true).apply { setOnClickListener { sendMessage() } }
        composer.addView(send)
        root.addView(composer, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        setContentView(root)
    }

    private fun showWelcome() {
        addCard("Your phone, your workspace", "Configure one or more AI providers in Settings, choose a workspace folder, then chat. The agent can list, read, write, append and delete workspace files, and fetch public web pages. Tool activity appears here.", Color.WHITE)
    }

    private fun sendMessage() {
        val text = input.text.toString().trim()
        if (text.isEmpty() || agent.isBusy()) return
        if (messages.childCount == 1 && agent.transcript().isEmpty()) messages.removeAllViews()
        input.text.clear()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0)
        agent.send(text)
    }

    private fun chooseWorkspace() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
        startActivityForResult(intent, REQUEST_WORKSPACE)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_WORKSPACE && resultCode == RESULT_OK) {
            data?.data?.let { uri ->
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                cloud.codex.gateway.tools.WorkspaceTools(this).setWorkspace(uri)
                updateWorkspace()
                Toast.makeText(this, "Workspace connected", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun updateWorkspace() {
        workspace.text = getString(cloud.codex.gateway.R.string.workspace_label, cloud.codex.gateway.tools.WorkspaceTools(this).workspaceLabel())
    }

    private fun newConversation() {
        if (agent.isBusy()) return
        agent.newConversation()
        messages.removeAllViews()
        showWelcome()
    }

    override fun onMessage(message: GatewayMessage, providerId: String) = addMessage(message, providerId)

    private fun addMessage(message: GatewayMessage, providerId: String) {
        val title = when (message.role) {
            "user" -> "You"
            "error" -> "Error"
            else -> "Assistant${if (providerId.isNotBlank()) " · $providerId" else ""}"
        }
        val color = when (message.role) {
            "user" -> Color.rgb(229, 244, 240)
            "error" -> Color.rgb(253, 235, 233)
            else -> Color.WHITE
        }
        addCard(title, message.content, color)
    }

    override fun onToolStarted(name: String, arguments: String) {
        addCard("Running tool · $name", arguments.take(700), Color.rgb(245, 247, 245))
    }

    override fun onToolActivity(name: String, arguments: String, result: String) {
        val details = "Arguments: ${arguments.take(700)}\n\nResult: ${result.take(2300)}"
        addCard("Tool · $name", details, Color.rgb(245, 247, 245))
    }

    private fun addCard(title: String, body: String, color: Int) {
        val card = Ui.column(this).apply {
            background = Ui.rounded(color, 12, Ui.line)
            setPadding(Ui.dp(this, 14), Ui.dp(this, 11), Ui.dp(this, 14), Ui.dp(this, 11))
        }
        card.addView(Ui.text(this, title, 12f, if (title == "Error") Color.rgb(155, 35, 35) else Ui.accent, true))
        card.addView(Ui.text(this, body, 15f).apply {
            setTextIsSelectable(true)
            setPadding(0, Ui.dp(this, 5), 0, 0)
        })
        messages.addView(card, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = Ui.dp(this@MainActivity, 9) })
        scroller.post { scroller.fullScroll(View.FOCUS_DOWN) }
    }

    override fun onBusyChanged(busy: Boolean) {
        send.isEnabled = !busy
        send.text = if (busy) "Working…" else "Send"
    }

    override fun onStatus(status: String) { this.status.text = status }
    override fun onResume() { super.onResume(); if (::workspace.isInitialized) updateWorkspace() }
    override fun onDestroy() { if (::agent.isInitialized) agent.shutdown(); super.onDestroy() }

    companion object { private const val REQUEST_WORKSPACE = 42 }
}
