package app.nagisumi.kakehashi.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.graphics.Typeface
import android.content.res.ColorStateList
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
import android.widget.ImageButton
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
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
    private lateinit var chatTab: ImageButton
    private lateinit var activityTab: ImageButton
    private lateinit var screen: FrameLayout
    private lateinit var content: LinearLayout
    private var drawer: FrameLayout? = null
    private var drawerBack: Any? = null
    private lateinit var menuButton: ImageButton
    private lateinit var workspace: Button
    private var routeCaption = ""
    private lateinit var composer: LinearLayout
    private var emptyState: View? = null
    private val runningTools = mutableMapOf<String, TextView>()
    private lateinit var tasksScroller: ScrollView
    private lateinit var tasksList: LinearLayout
    private lateinit var activitySearch: EditText
    private lateinit var filterRow: LinearLayout
    private lateinit var runRows: LinearLayout
    private val toolRuns = mutableMapOf<String, ToolRun>()
    private var runFilter = ToolRunFilter.ALL
    // In-flight streamed reply: one bubble updated in place, coalesced so a
    // fast token stream does not relayout on every token.
    private var streamingBody: TextView? = null
    private var streamingPendingText: String? = null
    private var streamingUpdateScheduled = false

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
        menuButton = iconButton(R.drawable.ic_chat_menu, R.string.workspace_menu)
        menuButton.setOnClickListener { showWorkspaceDrawer() }
        header.addView(menuButton, LinearLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 48)))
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
        val more = iconButton(R.drawable.ic_chat_more, R.string.chat_menu)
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
            background = Ui.roundedDp(this@MainActivity, Ui.surface, 32, Ui.line)
            val inset = Ui.dp(this, 4)
            setPadding(inset, inset, inset, inset)
        }
        chatTab = iconButton(R.drawable.ic_chat_bubble, R.string.chat_tab).apply {
            setOnClickListener { selectPane(showActivity = false) }
        }
        activityTab = iconButton(R.drawable.ic_chat_activity, R.string.activity_tab).apply {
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
        composer.addView(iconButton(R.drawable.ic_chat_mic, R.string.voice).apply {
            setOnClickListener { startVoiceInput() }
        }, LinearLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 48)))
        send = Ui.button(this, getString(R.string.send), primary = true).apply {
            setOnClickListener {
                if (agent.isBusy()) agent.requestStop() else sendMessage()
            }
        }
        composer.addView(send, actionParams())
        root.addView(composer, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(switcher, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@MainActivity, 10)
        })
        selectPane(showActivity = false)
        root.isFocusableInTouchMode = true
        root.requestFocus()
        content = root
        screen = FrameLayout(this).apply {
            addView(content, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        setContentView(screen)
        Ui.applyInsets(this, screen) { keyboardVisible ->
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

    private fun iconButton(icon: Int, label: Int) = ImageButton(this).apply {
        background = Ui.actionBackground(this@MainActivity, Ui.surface, Ui.line, radiusDp = 24)
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(Ui.ink)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        val p = Ui.dp(this, 12)
        setPadding(p, p, p, p)
        minimumHeight = Ui.dp(this, 48)
        setContentDescription(getString(label))
        tooltipText = getString(label)
        isFocusable = true
    }

    private fun showWorkspaceDrawer() {
        if (drawer != null) return
        currentFocus?.let { focused ->
            getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(focused.windowToken, 0)
        }
        content.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        val overlay = FrameLayout(this)
        val scrim = View(this).apply {
            setBackgroundColor(0x8C000000.toInt())
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setOnClickListener { closeDrawer() }
        }
        overlay.addView(scrim, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val panel = Ui.column(this).apply {
            setBackgroundColor(Ui.surface)
            isClickable = true
            setPadding(Ui.dp(this, 18), Ui.dp(this, 14), Ui.dp(this, 18), Ui.dp(this, 20))
        }
        val heading = Ui.row(this)
        heading.addView(
            Ui.text(this, getString(R.string.app_name), 23f, bold = true),
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
        )
        val close = iconButton(R.drawable.ic_chat_close, R.string.close_drawer)
        close.setOnClickListener { closeDrawer() }
        heading.addView(close, LinearLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 48)))
        panel.addView(heading)
        val list = Ui.column(this)
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(Ui.surface)
            overScrollMode = View.OVER_SCROLL_NEVER
            isClickable = true
            addView(list, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        fun item(title: Int, subtitle: String? = null, action: () -> Unit) {
            val card = Ui.column(this).apply {
                background = Ui.actionBackground(this@MainActivity, Ui.surfaceHigh, Ui.line)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                isFocusable = true
                minimumHeight = Ui.dp(this, 48)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 10))
                val titleText = getString(title)
                contentDescription = listOfNotNull(titleText, subtitle).joinToString(". ")
                addView(Ui.text(this@MainActivity, titleText, 15f, bold = true).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                })
                if (subtitle != null) addView(Ui.text(this@MainActivity, subtitle, 13f, Ui.muted).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                })
                setOnClickListener {
                    closeDrawer()
                    action()
                }
            }
            list.addView(card, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = Ui.dp(this@MainActivity, 8)
            })
        }
        item(R.string.chat_tab) { selectPane(showActivity = false) }
        item(R.string.activity_tab) { selectPane(showActivity = true) }
        item(R.string.prompt_starters, getString(R.string.starter_drawer_hint)) { showPromptStarters() }
        item(R.string.workspace_title, if (agent.workspaceConnected()) {
            agent.workspaceLabel()
        } else getString(R.string.workspace_none)) { chooseWorkspace() }
        item(R.string.gateway_settings, routeCaption) { openSettings() }
        panel.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        val available = screen.width - screen.paddingLeft - screen.paddingRight
        val width = (available * 0.87f).toInt().coerceIn(1, Ui.dp(this, 350))
        overlay.addView(panel, FrameLayout.LayoutParams(width, MATCH_PARENT, Gravity.START))
        screen.addView(overlay, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        drawer = overlay
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            val callback = android.window.OnBackInvokedCallback { closeDrawer() }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback,
            )
            drawerBack = callback
        }
        close.requestFocus()
    }

    private fun closeDrawer(restoreFocus: Boolean = true) {
        val overlay = drawer ?: return
        screen.removeView(overlay)
        drawer = null
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            (drawerBack as? android.window.OnBackInvokedCallback)?.let {
                onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it)
            }
        }
        drawerBack = null
        content.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        if (restoreFocus) menuButton.requestFocus()
    }

    @Deprecated("Used for Back on Android 8 through 12L")
    override fun onBackPressed() {
        if (drawer != null) closeDrawer() else super.onBackPressed()
    }

    private fun showPromptStarters() {
        val labels = intArrayOf(R.string.suggest_list, R.string.suggest_summarize, R.string.starter_outline)
        val prompts = labels.map { getString(it) }.toTypedArray()
        android.app.AlertDialog.Builder(this)
            .setTitle(R.string.prompt_starters)
            .setItems(prompts) { _, which ->
                if (which in 0..1 && !agent.workspaceConnected()) {
                    Toast.makeText(this, R.string.starter_needs_workspace, Toast.LENGTH_SHORT).show()
                    return@setItems
                }
                selectPane(showActivity = false)
                val current = input.text.toString()
                input.setText(if (current.isBlank()) prompts[which] else "$current\n\n${prompts[which]}")
                input.setSelection(input.length())
                input.requestFocus()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun actionParams() = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
        marginStart = Ui.dp(this@MainActivity, 6)
    }

    private fun openSettings() {
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    private fun selectPane(showActivity: Boolean) {
        val previousField = if (showActivity) input else activitySearch
        if (previousField.hasFocus()) {
            previousField.clearFocus()
            getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(previousField.windowToken, 0)
        }
        tasksScroller.visibility = if (showActivity) View.VISIBLE else View.GONE
        scroller.visibility = if (showActivity) View.GONE else View.VISIBLE
        composer.visibility = if (showActivity) View.GONE else View.VISIBLE
        setTab(chatTab, selected = !showActivity)
        setTab(activityTab, selected = showActivity)
    }

    private fun setTab(tab: ImageButton, selected: Boolean) {
        tab.isSelected = selected
        tab.imageTintList = ColorStateList.valueOf(if (selected) Ui.ink else Ui.muted)
        tab.background = Ui.actionBackground(
            this, if (selected) Ui.surfaceHigh else Ui.surface,
            if (selected) Ui.muted else null, radiusDp = 27,
        )
    }

    private fun refreshContext() {
        if (!::agent.isInitialized) return
        val settings = ProviderStore(this).getSettings()
        val provider = settings.providers.firstOrNull { it.enabled }
        val single = settings.singleProvider()
        routeCaption = when {
            settings.strategy == app.nagisumi.kakehashi.data.RouteStrategy.SINGLE && single != null ->
                getString(R.string.provider_single, single.name, single.model.ifBlank { "?" })
            provider == null -> getString(R.string.provider_setup_action)
            settings.strategy == app.nagisumi.kakehashi.data.RouteStrategy.ROUND_ROBIN ->
                getString(R.string.provider_round_robin)
            settings.strategy == app.nagisumi.kakehashi.data.RouteStrategy.FASTEST ->
                getString(R.string.provider_fastest)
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
        runFilter = ToolRunFilter.ALL
        tasksList.removeAllViews()
        tasksList.addView(Ui.text(this, getString(R.string.activity_tab), 28f).apply {
            typeface = Typeface.create("serif", Typeface.NORMAL)
            if (android.os.Build.VERSION.SDK_INT >= 28) setAccessibilityHeading(true)
        })
        tasksList.addView(Ui.text(this, getString(R.string.activity_caption), 14f, Ui.muted).apply {
            setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 14))
        })
        activitySearch = Ui.input(this, getString(R.string.search_activity)).apply {
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    if (::runRows.isInitialized) renderActivityRows()
                }
                override fun afterTextChanged(s: android.text.Editable?) = Unit
            })
        }
        tasksList.addView(activitySearch, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        filterRow = Ui.row(this)
        tasksList.addView(filterRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@MainActivity, 8)
            bottomMargin = Ui.dp(this@MainActivity, 10)
        })
        runRows = Ui.column(this)
        tasksList.addView(runRows, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        renderActivityFilters()
        renderActivityRows()
    }

    private fun renderActivityFilters() {
        filterRow.removeAllViews()
        val filters = listOf(
            ToolRunFilter.ALL to R.string.activity_filter_all,
            ToolRunFilter.RUNNING to R.string.activity_filter_running,
            ToolRunFilter.FAILED to R.string.activity_filter_failed,
        )
        filters.forEachIndexed { i, (filter, label) ->
            filterRow.addView(Ui.button(this, getString(label), primary = runFilter == filter).apply {
                isSelected = runFilter == filter
                setOnClickListener {
                    runFilter = filter
                    renderActivityFilters()
                    filterRow.getChildAt(i).requestFocus()
                    renderActivityRows()
                }
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                if (i != 0) marginStart = Ui.dp(this@MainActivity, 6)
            })
        }
    }

    private fun renderActivityRows() {
        runRows.removeAllViews()
        val runs = visibleToolRuns(toolRuns.values, activitySearch.text.toString(), runFilter)
        if (runs.isEmpty()) {
            val empty = if (toolRuns.isEmpty()) R.string.tasks_empty else R.string.activity_no_matches
            runRows.addView(Ui.text(this, getString(empty), 14f, Ui.muted).apply {
                setPadding(Ui.dp(this, 4), Ui.dp(this, 10), 0, 0)
            })
            return
        }
        for (run in runs) {
            val (label, color) = when (run.state) {
                ToolRunState.RUNNING -> R.string.activity_state_running to Ui.teal
                ToolRunState.DONE -> R.string.activity_state_done to Ui.muted
                ToolRunState.FAILED -> R.string.activity_state_failed to Ui.danger
            }
            val row = Ui.card(this).apply {
                addView(Ui.text(this@MainActivity, run.name, 15f, bold = true))
                addView(Ui.text(this@MainActivity, getString(label), 13f, color))
            }
            runRows.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                bottomMargin = Ui.dp(this@MainActivity, 6)
            })
        }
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
        val hasProvider = settings.hasRoute()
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
        streamingBody = null
        streamingPendingText = null
        runningTools.clear()
        toolRuns.clear()
        resetActivity()
        selectPane(showActivity = false)
        input.text.clear()
        showEmptyState()
        refreshContext()
    }

    override fun onMessage(message: GatewayMessage, providerId: String) {
        addMessage(message, providerId)
    }

    override fun onStreamDelta(providerId: String, cumulativeText: String) {
        if (streamingBody == null) {
            streamingBody = addMessage(GatewayMessage("assistant", cumulativeText), providerId)
            streamingPendingText = null
            return
        }
        streamingPendingText = cumulativeText
        if (!streamingUpdateScheduled) {
            streamingUpdateScheduled = true
            messages.postDelayed({
                streamingUpdateScheduled = false
                applyPendingStreamText()
            }, STREAM_UPDATE_MS)
        }
    }

    override fun onStreamFinished(message: GatewayMessage, providerId: String) {
        val body = streamingBody
        streamingBody = null
        streamingPendingText = null
        if (body == null) {
            addMessage(message, providerId)
        } else if (message.content.isBlank()) {
            (body.parent?.parent as? View)?.let { messages.removeView(it) }
        } else {
            body.text = message.content
            scrollToBottom()
        }
    }

    override fun onStreamAborted(providerId: String, partialText: String) {
        // Keep the partial answer on screen exactly as it was shown.
        applyPendingStreamText()
        streamingBody = null
        streamingPendingText = null
    }

    private fun applyPendingStreamText() {
        val pending = streamingPendingText ?: return
        streamingPendingText = null
        streamingBody?.let {
            it.text = pending
            scrollToBottom()
        }
    }

    /** Adds a message bubble and returns its body view, for streaming updates. */
    private fun addMessage(message: GatewayMessage, providerId: String): TextView? {
        if (message.content.isBlank()) return null
        val isUser = message.role == "user"
        val isError = message.role == "error"
        val bubble = Ui.column(this).apply {
            background = Ui.roundedDp(
                this@MainActivity,
                if (isUser) Ui.outgoing else Ui.surfaceHigh,
                21,
                if (isError) Ui.danger else null,
            )
            val horizontal = Ui.dp(this, 14)
            setPadding(horizontal, Ui.dp(this, 10), horizontal, Ui.dp(this, 10))
        }
        if (!isUser) {
            bubble.addView(
                Ui.text(
                    this,
                    when {
                        isError -> getString(R.string.error_title)
                        providerId.isNotBlank() -> providerLabel(providerId)
                        else -> getString(R.string.assistant)
                    },
                    11f,
                    if (isError) Ui.danger else Ui.muted,
                    bold = true,
                ),
            )
        }
        val body = Ui.text(
            this,
            message.content,
            16f,
            Ui.ink,
        ).apply {
            setTextIsSelectable(true)
            if (!isUser) setPadding(0, Ui.dp(this, 4), 0, 0)
        }
        bubble.addView(body)
        val row = Ui.row(this).apply {
            gravity = if (isUser) Gravity.END else Gravity.START
        }
        row.addView(
            bubble,
            LinearLayout.LayoutParams(if (isUser) WRAP_CONTENT else MATCH_PARENT, WRAP_CONTENT)
                .apply {
                    if (isUser) marginStart = Ui.dp(this@MainActivity, 48)
                    else marginEnd = Ui.dp(this@MainActivity, 36)
                },
        )
        messages.addView(
            row,
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                bottomMargin = Ui.dp(this@MainActivity, 10)
            },
        )
        scrollToBottom()
        return body
    }

    override fun onToolApproval(name: String, arguments: String, detail: String): Boolean {
        val latch = CountDownLatch(1)
        val approved = AtomicBoolean(false)
        runOnUiThread {
            closeDrawer(restoreFocus = false)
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
                Ui.text(
                    this,
                    detail.ifBlank { arguments.take(700) }.take(4_500),
                    12f,
                    Ui.muted,
                ).apply {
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

    private fun recordActivity(name: String, state: ToolRunState) {
        toolRuns.remove(name)
        toolRuns[name] = ToolRun(name, state)
        renderActivityRows()
    }

    override fun onToolStarted(name: String, arguments: String) {
        recordActivity(name, ToolRunState.RUNNING)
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
        recordActivity(name, if (failed) ToolRunState.FAILED else ToolRunState.DONE)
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
        closeDrawer(restoreFocus = false)
        if (::agent.isInitialized) agent.shutdown()
        super.onDestroy()
    }

    companion object { private const val REQUEST_WORKSPACE = 42
        private const val REQUEST_VOICE = 43
        private const val STREAM_UPDATE_MS = 50L }

    /** Shows "Name · model" instead of the internal id (custom ids are UUIDs). */
    private fun providerLabel(id: String): String =
        ProviderStore(this).getSettings().providers.firstOrNull { it.id == id }
            ?.let { "${it.name} · ${it.model}" } ?: id
}
