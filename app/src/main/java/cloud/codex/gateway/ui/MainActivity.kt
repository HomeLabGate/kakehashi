package cloud.codex.gateway.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.graphics.Typeface
import android.speech.RecognizerIntent
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import cloud.codex.gateway.R
import cloud.codex.gateway.agent.AgentController
import cloud.codex.gateway.data.ProviderStore
import cloud.codex.gateway.net.GatewayMessage
import cloud.codex.gateway.tools.WorkspaceTools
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
    private lateinit var chatTab: Button
    private lateinit var activityTab: Button
    private lateinit var workspace: Button
    private var routeCaption = ""
    private lateinit var composer: LinearLayout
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
        refreshContext()
    }

    private fun buildUi() {
        val root = Ui.column(this).apply {
            setPadding(Ui.dp(this, 18), Ui.dp(this, 10), Ui.dp(this, 18), Ui.dp(this, 10))
        }
        val header = Ui.row(this)
        val menu = chromeButton("☰", R.string.workspace_menu)
        menu.setOnClickListener { showWorkspaceMenu(menu) }
        header.addView(menu, LinearLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 48)))
        val titles = Ui.column(this).apply { gravity = Gravity.CENTER }
        titles.addView(Ui.text(this, getString(R.string.app_name), 23f).apply {
            gravity = Gravity.CENTER
            typeface = Typeface.create("serif", Typeface.NORMAL)
        })
        status = Ui.text(this, getString(R.string.tagline), 12f, Ui.muted).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        titles.addView(status, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        header.addView(titles, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val more = chromeButton("⋯", R.string.chat_menu)
        more.setOnClickListener {
            PopupMenu(this, more).apply {
                this.menu.add(getString(R.string.new_chat_accessibility)).setOnMenuItemClickListener {
                    confirmNewConversation()
                    true
                }
                this.menu.add(getString(R.string.settings)).setOnMenuItemClickListener {
                    openSettings()
                    true
                }
                show()
            }
        }
        header.addView(more, LinearLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 48)))
        root.addView(header)

        val switcher = Ui.row(this).apply {
            background = Ui.roundedDp(this@MainActivity, Ui.surface, 20, Ui.line)
            val inset = Ui.dp(this, 4)
            setPadding(inset, inset, inset, inset)
        }
        chatTab = Ui.button(this, getString(R.string.chat_tab)).apply {
            setOnClickListener { selectPane(showActivity = false) }
        }
        activityTab = Ui.button(this, getString(R.string.activity_tab)).apply {
            setOnClickListener { selectPane(showActivity = true) }
        }
        switcher.addView(chatTab, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        switcher.addView(activityTab, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        scroller = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
        }
        messages = Ui.column(this).apply {
            setPadding(0, Ui.dp(this, 20), 0, Ui.dp(this, 12))
        }
        scroller.addView(messages)
        root.addView(scroller)
        tasksList = Ui.column(this).apply {
            setPadding(0, Ui.dp(this, 20), 0, Ui.dp(this, 12))
        }
        tasksScroller = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
            addView(tasksList)
        }
        root.addView(tasksScroller)
        resetActivity()

        composer = Ui.row(this).apply {
            background = Ui.roundedDp(this@MainActivity, Ui.surfaceHigh, 24, Ui.line)
            setPadding(Ui.dp(this, 5), Ui.dp(this, 4), Ui.dp(this, 5), Ui.dp(this, 4))
            gravity = Gravity.BOTTOM
        }
        workspace = chromeButton("+", R.string.choose_workspace).apply {
            setOnClickListener { chooseWorkspace() }
        }
        composer.addView(workspace, LinearLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 48)))
        input = EditText(this).apply {
            hint = getString(R.string.composer_hint)
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 1
            maxLines = 5
            minimumHeight = Ui.dp(this, 48)
            textSize = 16f
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setTextColor(Ui.ink)
            setHintTextColor(Ui.muted)
            background = null
            setPadding(Ui.dp(this, 8), Ui.dp(this, 9), Ui.dp(this, 8), Ui.dp(this, 9))
        }
        composer.addView(input, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        composer.addView(Ui.button(this, getString(R.string.voice)).apply {
            setOnClickListener { startVoiceInput() }
        }, actionParams())
        send = Ui.button(this, getString(R.string.send), primary = true).apply {
            setOnClickListener {
                if (agent.isBusy()) agent.requestStop() else sendMessage()
            }
        }
        composer.addView(send, actionParams())
        root.addView(composer, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(switcher, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@MainActivity, 8)
        })
        selectPane(showActivity = false)
        root.isFocusableInTouchMode = true
        root.requestFocus()
        setContentView(root)
        Ui.applyInsets(this, root) { keyboardVisible ->
            switcher.visibility = if (keyboardVisible) View.GONE else View.VISIBLE
        }
    }

    private fun chromeButton(glyph: String, label: Int) = Ui.button(this, glyph).apply {
        contentDescription = getString(label)
        tooltipText = getString(label)
        textSize = 21f
        gravity = Gravity.CENTER
        setPadding(0, 0, 0, 0)
    }

    private fun showWorkspaceMenu(anchor: View) {
        PopupMenu(this, anchor).apply {
            val workspaceText = if (agent.workspaceConnected()) {
                getString(R.string.change_workspace, agent.workspaceLabel())
            } else {
                getString(R.string.choose_workspace)
            }
            menu.add(workspaceText).setOnMenuItemClickListener {
                chooseWorkspace()
                true
            }
            menu.add(routeCaption).setOnMenuItemClickListener {
                openSettings()
                true
            }
            show()
        }
    }

    private fun actionParams() = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
        marginStart = Ui.dp(this@MainActivity, 6)
    }

    private fun openSettings() {
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    private fun selectPane(showActivity: Boolean) {
        tasksScroller.visibility = if (showActivity) View.VISIBLE else View.GONE
        scroller.visibility = if (showActivity) View.GONE else View.VISIBLE
        composer.visibility = if (showActivity) View.GONE else View.VISIBLE
        if (showActivity) {
            input.clearFocus()
            getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(input.windowToken, 0)
        }
        setTab(chatTab, selected = !showActivity)
        setTab(activityTab, selected = showActivity)
    }

    private fun setTab(tab: Button, selected: Boolean) {
        tab.isSelected = selected
        tab.setTextColor(if (selected) Ui.ink else Ui.muted)
        tab.background = Ui.actionBackground(
            this,
            if (selected) Ui.surfaceHigh else Ui.surface,
            if (selected) Ui.line else null,
        )
    }

    private fun refreshContext() {
        if (!::agent.isInitialized) return
        val settings = ProviderStore(this).getSettings()
        val provider = settings.providers.firstOrNull { it.enabled }
        routeCaption = when {
            provider == null -> getString(R.string.provider_setup_action)
            settings.strategy == cloud.codex.gateway.data.RouteStrategy.ROUND_ROBIN ->
                getString(R.string.provider_round_robin)
            else -> getString(R.string.provider_first_in_route, provider.name)
        }
        val connected = agent.workspaceConnected()
        workspace.contentDescription = if (connected) {
            getString(R.string.change_workspace, agent.workspaceLabel())
        } else {
            getString(R.string.choose_workspace)
        }
        workspace.tooltipText = workspace.contentDescription
    }

    private fun resetActivity() {
        tasksList.removeAllViews()
        tasksList.addView(Ui.text(this, getString(R.string.activity_tab), 28f).apply {
            typeface = Typeface.create("serif", Typeface.NORMAL)
            if (android.os.Build.VERSION.SDK_INT >= 28) setAccessibilityHeading(true)
        })
        tasksList.addView(Ui.text(this, getString(R.string.activity_caption), 14f, Ui.muted).apply {
            setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 18))
        })
        val empty = Ui.card(this).apply {
            tag = "empty_activity"
            addView(Ui.text(this@MainActivity, getString(R.string.tasks_empty), 14f, Ui.muted))
        }
        tasksList.addView(empty, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun confirmNewConversation() {
        if (agent.isBusy()) return
        if (agent.transcript().isEmpty()) {
            newConversation()
            return
        }
        android.app.AlertDialog.Builder(this)
            .setTitle(R.string.new_chat_accessibility)
            .setMessage(R.string.new_chat_warning)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.new_chat) { _, _ -> newConversation() }
            .show()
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
        val panel = Ui.column(this).apply {
            setPadding(Ui.dp(this, 4), Ui.dp(this, 12), Ui.dp(this, 4), Ui.dp(this, 8))
        }
        panel.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_bridge_mark)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(Ui.dp(this, 56), Ui.dp(this, 56)))
        panel.addView(Ui.text(this, getString(R.string.empty_title), 33f).apply {
            typeface = Typeface.create("serif", Typeface.NORMAL)
            setPadding(0, Ui.dp(this, 10), 0, 0)
            if (android.os.Build.VERSION.SDK_INT >= 28) setAccessibilityHeading(true)
        })
        panel.addView(Ui.text(this, getString(R.string.empty_body), 15f, Ui.muted).apply {
            setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 16))
        })
        if (!hasProvider) {
            panel.addView(Ui.button(this, getString(R.string.provider_setup_action)).apply {
                setOnClickListener { openSettings() }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        } else if (agent.workspaceConnected()) {
            val examples = listOf(R.string.suggest_list, R.string.suggest_summarize)
            examples.forEach { label ->
                panel.addView(Ui.button(this, getString(label)).apply {
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    setOnClickListener {
                        input.setText(getString(label))
                        input.setSelection(input.length())
                        input.requestFocus()
                    }
                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    bottomMargin = Ui.dp(this@MainActivity, 8)
                })
            }
        }
        emptyState = panel
        messages.addView(panel, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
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
                refreshContext()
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
        resetActivity()
        selectPane(showActivity = false)
        input.text.clear()
        showEmptyState()
        refreshContext()
    }

    override fun onMessage(message: GatewayMessage, providerId: String) =
        addMessage(message, providerId)

    private fun addMessage(message: GatewayMessage, providerId: String) {
        if (message.content.isBlank()) return
        val isUser = message.role == "user"
        val isError = message.role == "error"
        val bubble = Ui.column(this).apply {
            if (isUser || isError) {
                background = Ui.roundedDp(
                    this@MainActivity,
                    Ui.surfaceHigh,
                    18,
                    if (isError) Ui.danger else Ui.line,
                )
            }
            val horizontal = Ui.dp(this, if (isUser || isError) 14 else 4)
            setPadding(horizontal, Ui.dp(this, 10), horizontal, Ui.dp(this, 10))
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
                    if (isError) Ui.danger else Ui.muted,
                    bold = true,
                ),
            )
        }
        bubble.addView(
            Ui.text(
                this,
                message.content,
                16f,
                Ui.ink,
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
            LinearLayout.LayoutParams(if (isUser) WRAP_CONTENT else MATCH_PARENT, WRAP_CONTENT)
                .apply { if (isUser) marginStart = Ui.dp(this@MainActivity, 52) },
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
            selectPane(showActivity = false)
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
        tasksList.findViewWithTag<View>("empty_activity")?.let { tasksList.removeView(it) }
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
        scroller.post { scroller.scrollTo(0, messages.height) }
    }

    override fun onBusyChanged(busy: Boolean) {
        send.text = getString(if (busy) R.string.stop else R.string.send)
        if (!busy) refreshContext()
    }

    override fun onStatus(status: String) {
        this.status.text = status
    }

    override fun onResume() {
        super.onResume()
        refreshContext()
        if (::agent.isInitialized && agent.transcript().isEmpty() && emptyState != null) {
            emptyState?.let { messages.removeView(it) }
            showEmptyState()
        }
    }

    override fun onDestroy() {
        if (::agent.isInitialized) agent.shutdown()
        super.onDestroy()
    }

    companion object { private const val REQUEST_WORKSPACE = 42
        private const val REQUEST_VOICE = 43 }
}
