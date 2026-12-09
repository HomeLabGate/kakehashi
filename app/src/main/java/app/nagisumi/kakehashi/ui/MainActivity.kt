package app.nagisumi.kakehashi.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import app.nagisumi.kakehashi.R
import app.nagisumi.kakehashi.agent.AgentController
import app.nagisumi.kakehashi.data.ProviderStore
import app.nagisumi.kakehashi.net.GatewayMessage
import app.nagisumi.kakehashi.tools.WorkspaceTools
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : Activity(), AgentController.Listener {
    private lateinit var agent: AgentController
    private lateinit var messages: LinearLayout
    private lateinit var scroller: ScrollView
    private lateinit var input: EditText
    private lateinit var send: android.widget.Button
    private lateinit var status: TextView
    private lateinit var chips: LinearLayout
    private var emptyState: View? = null
    private val runningTools = mutableMapOf<String, TextView>()
    private lateinit var tasksScroller: ScrollView
    private lateinit var tasksList: LinearLayout
    private val activityRows = mutableMapOf<String, TextView>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        agent = AgentController(this, this)
        agent.transcript().forEach { message ->
            when (message.role) {
                "user", "assistant", "error" -> addMessage(message, "")
                "tool" -> addToolCard(
                    getString(R.string.tool_done, "tool"),
                    message.content,
                    failed = false,
                )
            }
        }
        if (agent.transcript().isEmpty()) showEmptyState()
        refreshChips()
    }

    private fun buildUi() {
        val root = Ui.column(this).apply {
            setPadding(Ui.dp(this, 20), Ui.dp(this, 14), Ui.dp(this, 20), Ui.dp(this, 12))
        }
        val header = Ui.row(this)
        val titles = Ui.column(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        }
        titles.addView(Ui.text(this, getString(R.string.app_name), 28f, bold = true))
        status = Ui.text(this, getString(R.string.tagline), 13f, Ui.muted)
        titles.addView(status)
        header.addView(titles)
        header.addView(Ui.button(this, getString(R.string.tasks)).apply {
            setOnClickListener { toggleTasks() }
        })
        header.addView(Ui.button(this, getString(R.string.new_chat)).apply {
            layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                leftMargin = Ui.dp(this@MainActivity, 8)
            }
            setOnClickListener { newConversation() }
        })
        header.addView(Ui.button(this, getString(R.string.settings)).apply {
            setOnClickListener {
                startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
            }
            layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                leftMargin = Ui.dp(this@MainActivity, 8)
            }
        })
        root.addView(header)

        chips = Ui.column(this).apply {
            setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 4))
        }
        root.addView(chips, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        scroller = ScrollView(this).apply {
            isFillViewport = true
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
        }
        messages = Ui.column(this).apply {
            setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 14))
        }
        scroller.addView(messages)
        root.addView(scroller)
        tasksList = Ui.column(this).apply {
            setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 14))
            addView(Ui.text(this@MainActivity, getString(R.string.tasks_empty), 14f, Ui.muted))
        }
        tasksScroller = ScrollView(this).apply {
            isFillViewport = true
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
            addView(tasksList)
        }
        root.addView(tasksScroller)

        val composer = Ui.row(this).apply {
            background = Ui.roundedDp(this@MainActivity, Ui.surface, 24, Ui.line)
            setPadding(Ui.dp(this, 8), Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6))
            gravity = Gravity.BOTTOM
        }
        input = EditText(this).apply {
            hint = getString(R.string.composer_hint)
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 1
            maxLines = 5
            textSize = 16f
            setTextColor(Ui.ink)
            setHintTextColor(Ui.faint)
            background = null
            setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10))
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        }
        composer.addView(input)
        send = Ui.button(this, getString(R.string.send), primary = true).apply {
            setOnClickListener {
                if (agent.isBusy()) agent.requestStop() else sendMessage()
            }
        }
        composer.addView(Ui.button(this, getString(R.string.voice)).apply {
            setOnClickListener { startVoiceInput() }
        })
        composer.addView(send)
        root.addView(composer, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        setContentView(root)
        Ui.applyInsets(this, root)
    }

    private fun channelRow(label: String, active: Boolean, action: () -> Unit): View {
        val row = Ui.row(this).apply {
            background = Ui.roundedDp(this@MainActivity, Ui.surface, 14, Ui.line)
            setPadding(Ui.dp(this, 12), Ui.dp(this, 9), Ui.dp(this, 12), Ui.dp(this, 9))
            setOnClickListener { action() }
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                bottomMargin = Ui.dp(this@MainActivity, 6)
            }
        }
        row.addView(Ui.text(this, "●", 12f, if (active) Ui.teal else Ui.faint))
        row.addView(
            Ui.text(this, label, 14f, if (active) Ui.ink else Ui.muted, bold = active)
                .apply { setPadding(Ui.dp(this, 10), 0, 0, 0) },
        )
        return row
    }

    private fun refreshChips() {
        if (!::chips.isInitialized || !::agent.isInitialized) return
        chips.removeAllViews()
        val settings = ProviderStore(this).getSettings()
        val provider = settings.providers.firstOrNull { it.enabled }
        chips.addView(channelRow(getString(R.string.chat_channel), active = true) {
            tasksScroller.visibility = View.GONE
            scroller.visibility = View.VISIBLE
        })
        chips.addView(
            channelRow(
                getString(
                    R.string.workspace_channel,
                    if (agent.workspaceConnected()) {
                        agent.workspaceLabel()
                    } else {
                        getString(R.string.choose_workspace)
                    },
                ),
                active = agent.workspaceConnected(),
            ) { chooseWorkspace() },
        )
        chips.addView(
            channelRow(
                getString(
                    R.string.provider_channel,
                    provider?.let { "${it.name} · ${it.model}" }
                        ?: getString(R.string.provider_none),
                ),
                active = provider != null,
            ) {
                startActivity(Intent(this, SettingsActivity::class.java))
            },
        )
    }

    private fun toggleTasks() {
        val showTasks = tasksScroller.visibility != View.VISIBLE
        tasksScroller.visibility = if (showTasks) View.VISIBLE else View.GONE
        scroller.visibility = if (showTasks) View.GONE else View.VISIBLE
    }

    private fun startVoiceInput() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
            )
            putExtra(RecognizerIntent.EXTRA_PROMPT, getString(R.string.composer_hint))
        }
        runCatching { startActivityForResult(intent, REQUEST_VOICE) }
            .onFailure {
                Toast.makeText(this, "Voice input unavailable", Toast.LENGTH_SHORT).show()
            }
    }

    private fun showEmptyState() {
        val settings = ProviderStore(this).getSettings()
        val hasProvider = settings.providers.any { it.enabled }
        val card = Ui.card(this)
        card.addView(Ui.text(this, getString(R.string.empty_title), 20f, bold = true))
        card.addView(
            Ui.text(this, getString(R.string.empty_body), 14f, Ui.muted).apply {
                setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 14))
            },
        )
        card.addView(
            Ui.text(
                this,
                getString(
                    if (hasProvider) {
                        R.string.setup_provider_done
                    } else {
                        R.string.setup_provider_todo
                    },
                ),
                14f,
                if (hasProvider) Ui.teal else Ui.muted,
            ),
        )
        val workspaceDone = ::agent.isInitialized && agent.workspaceConnected()
        card.addView(
            Ui.text(
                this,
                getString(
                    if (workspaceDone) {
                        R.string.setup_workspace_done
                    } else {
                        R.string.setup_workspace_todo
                    },
                ),
                14f,
                if (workspaceDone) Ui.teal else Ui.muted,
            ).apply { setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 16)) },
        )
        listOf(
            R.string.suggest_list,
            R.string.suggest_summarize,
            R.string.suggest_note,
        ).forEach { res ->
            card.addView(
                Ui.button(this, getString(res)).apply {
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    setOnClickListener {
                        input.setText(getString(res))
                        sendMessage()
                    }
                    layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                        .apply { bottomMargin = Ui.dp(this@MainActivity, 8) }
                },
            )
        }
        emptyState = card
        messages.addView(
            card,
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT),
        )
    }

    private fun sendMessage() {
        val text = input.text.toString().trim()
        if (text.isEmpty() || agent.isBusy()) return
        emptyState?.let { messages.removeView(it) }
        emptyState = null
        input.text.clear()
        agent.send(text)
    }

    private fun chooseWorkspace() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
        )
        startActivityForResult(intent, REQUEST_WORKSPACE)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_VOICE && resultCode == RESULT_OK) {
            val spoken = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
            if (!spoken.isNullOrBlank()) {
                input.setText(spoken)
                input.setSelection(spoken.length)
            }
        }
        if (requestCode == REQUEST_WORKSPACE && resultCode == RESULT_OK) {
            data?.data?.let { uri ->
                runCatching {
                    contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                }
                WorkspaceTools(this).setWorkspace(uri)
                refreshChips()
                if (agent.transcript().isEmpty()) {
                    messages.removeAllViews()
                    showEmptyState()
                }
                Toast.makeText(
                    this,
                    getString(R.string.workspace_connected),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    private fun newConversation() {
        if (agent.isBusy()) return
        agent.newConversation()
        messages.removeAllViews()
        runningTools.clear()
        activityRows.clear()
        tasksList.removeAllViews()
        showEmptyState()
        refreshChips()
    }

    override fun onMessage(message: GatewayMessage, providerId: String) =
        addMessage(message, providerId)

    private fun addMessage(message: GatewayMessage, providerId: String) {
        if (message.content.isBlank()) return
        val isUser = message.role == "user"
        val isError = message.role == "error"
        val bubble = Ui.column(this).apply {
            background = Ui.roundedDp(
                this@MainActivity,
                when {
                    isUser -> Ui.accent
                    isError -> Ui.surfaceHigh
                    else -> Ui.surface
                },
                20,
                if (isError) Ui.danger else Ui.line,
            )
            setPadding(Ui.dp(this, 14), Ui.dp(this, 11), Ui.dp(this, 14), Ui.dp(this, 11))
        }
        if (!isUser) {
            bubble.addView(
                Ui.text(
                    this,
                    when {
                        isError -> getString(R.string.error_title)
                        providerId.isNotBlank() -> providerId
                        else -> getString(R.string.assistant)
                    },
                    11f,
                    if (isError) Ui.danger else Ui.teal,
                    bold = true,
                ),
            )
        }
        bubble.addView(
            Ui.text(
                this,
                message.content,
                15f,
                if (isUser) Ui.onAccent else Ui.ink,
            ).apply {
                setTextIsSelectable(true)
                if (!isUser) setPadding(0, Ui.dp(this, 4), 0, 0)
            },
        )
        val row = Ui.row(this).apply {
            gravity = if (isUser) Gravity.END else Gravity.START
        }
        row.addView(
            bubble,
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                // Cap bubble width at roughly 85% of the screen.
                width = (resources.displayMetrics.widthPixels * 0.82f).toInt()
                    .coerceAtMost(Ui.dp(this@MainActivity, 560))
            },
        )
        messages.addView(
            row,
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                bottomMargin = Ui.dp(this@MainActivity, 10)
            },
        )
        scrollToBottom()
    }

    override fun onToolApproval(name: String, arguments: String): Boolean {
        val latch = CountDownLatch(1)
        val approved = AtomicBoolean(false)
        runOnUiThread {
            val card = Ui.card(this)
            card.addView(
                Ui.text(
                    this,
                    getString(R.string.approval_title, name),
                    15f,
                    Ui.ink,
                    bold = true,
                ),
            )
            card.addView(
                Ui.text(this, getString(R.string.approval_body), 13f, Ui.muted)
                    .apply { setPadding(0, Ui.dp(this, 6), 0, 0) },
            )
            card.addView(
                Ui.text(this, arguments.take(700), 12f, Ui.muted).apply {
                    setTextIsSelectable(true)
                    setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 12))
                },
            )
            val buttons = Ui.row(this)
            buttons.addView(Ui.button(this, getString(R.string.approve), primary = true)
                .apply {
                    setOnClickListener {
                        approved.set(true)
                        isEnabled = false
                        latch.countDown()
                    }
                    layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                })
            buttons.addView(Ui.button(this, getString(R.string.deny)).apply {
                setOnClickListener {
                    approved.set(false)
                    isEnabled = false
                    latch.countDown()
                }
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    leftMargin = Ui.dp(this@MainActivity, 8)
                }
            })
            card.addView(buttons)
            messages.addView(
                card,
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    bottomMargin = Ui.dp(this@MainActivity, 10)
                },
            )
            scrollToBottom()
        }
        latch.await(120, TimeUnit.SECONDS)
        return approved.get()
    }

    private fun recordActivity(name: String, statusRes: Int, color: Int) {
        if (tasksList.childCount == 1 && activityRows.isEmpty()) {
            tasksList.removeAllViews()
        }
        val row = activityRows[name] ?: Ui.text(this, "", 14f, color).apply {
            background = Ui.roundedDp(this@MainActivity, Ui.surface, 14, Ui.line)
            setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                bottomMargin = Ui.dp(this@MainActivity, 8)
            }
            tasksList.addView(this)
            activityRows[name] = this
        }
        row.text = getString(statusRes, name)
        row.setTextColor(color)
    }

    override fun onToolStarted(name: String, arguments: String) {
        recordActivity(name, R.string.activity_running, Ui.teal)
        val label = addToolCard(
            getString(R.string.tool_running, name),
            arguments,
            failed = false,
        )
        runningTools[name] = label
    }

    override fun onToolActivity(name: String, arguments: String, result: String) {
        val failed = runCatching {
            JSONObject(result).optBoolean("success", true).not()
        }.getOrDefault(false)
        recordActivity(
            name,
            if (failed) R.string.activity_failed else R.string.activity_done,
            if (failed) Ui.danger else Ui.teal,
        )
        val existing = runningTools.remove(name)
        if (existing != null) {
            existing.text = getString(
                if (failed) R.string.tool_failed else R.string.tool_done,
                name,
            )
            existing.setTextColor(if (failed) Ui.danger else Ui.teal)
            (existing.parent as? LinearLayout)?.let { card ->
                card.setOnClickListener { toggleDetails(card, arguments, result) }
            }
            scrollToBottom()
        } else {
            addToolCard(
                getString(if (failed) R.string.tool_failed else R.string.tool_done, name),
                "Arguments: $arguments\n\nResult: $result",
                failed,
            )
        }
    }

    private fun addToolCard(title: String, details: String, failed: Boolean): TextView {
        val card = Ui.column(this).apply {
            background = Ui.roundedDp(this@MainActivity, Ui.surface, 14, Ui.line)
            setPadding(Ui.dp(this, 12), Ui.dp(this, 9), Ui.dp(this, 12), Ui.dp(this, 9))
        }
        val label = Ui.text(
            this,
            title,
            12f,
            if (failed) Ui.danger else Ui.teal,
            bold = true,
        )
        card.addView(label)
        card.addView(
            Ui.text(this, getString(R.string.tool_details_hint), 11f, Ui.faint),
        )
        card.setOnClickListener { toggleDetails(card, "", details) }
        messages.addView(
            card,
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                bottomMargin = Ui.dp(this@MainActivity, 10)
            },
        )
        scrollToBottom()
        return label
    }

    private fun toggleDetails(card: LinearLayout, arguments: String, result: String) {
        val existing = card.findViewWithTag<View>("details")
        if (existing != null) {
            card.removeView(existing)
            return
        }
        val body = if (arguments.isBlank()) {
            result
        } else {
            "Arguments: $arguments\n\nResult: $result"
        }
        card.addView(
            Ui.text(this, body.take(4000), 12f, Ui.muted).apply {
                tag = "details"
                setTextIsSelectable(true)
                setPadding(0, Ui.dp(this, 8), 0, 0)
            },
        )
        scrollToBottom()
    }

    private fun scrollToBottom() {
        scroller.post { scroller.fullScroll(View.FOCUS_DOWN) }
    }

    override fun onBusyChanged(busy: Boolean) {
        send.text = getString(if (busy) R.string.stop else R.string.send)
        if (!busy) refreshChips()
    }

    override fun onStatus(status: String) {
        this.status.text = status
    }

    override fun onResume() {
        super.onResume()
        refreshChips()
    }

    override fun onDestroy() {
        if (::agent.isInitialized) agent.shutdown()
        super.onDestroy()
    }

    companion object { private const val REQUEST_WORKSPACE = 42
        private const val REQUEST_VOICE = 43 }
}
