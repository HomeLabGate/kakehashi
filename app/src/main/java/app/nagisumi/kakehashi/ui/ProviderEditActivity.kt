package app.nagisumi.kakehashi.ui

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import app.nagisumi.kakehashi.data.Protocol
import app.nagisumi.kakehashi.data.ProviderConfig
import app.nagisumi.kakehashi.data.AuthType
import app.nagisumi.kakehashi.data.ProviderStore
import app.nagisumi.kakehashi.oauth.OAuthManager
import app.nagisumi.kakehashi.net.ModelCatalog
import app.nagisumi.kakehashi.net.ModelGrouping
import app.nagisumi.kakehashi.net.ModelInfo
import app.nagisumi.kakehashi.net.ModelPickerRow
import java.util.concurrent.Executors

class ProviderEditActivity : Activity() {
    private lateinit var store: ProviderStore
    private lateinit var provider: ProviderConfig
    private lateinit var name: android.widget.EditText
    private lateinit var baseUrl: android.widget.EditText
    private lateinit var model: android.widget.EditText
    private lateinit var apiKey: android.widget.EditText
    private lateinit var rate: android.widget.EditText
    private lateinit var enabled: CheckBox
    private lateinit var streaming: CheckBox
    private lateinit var oauthStatus: android.widget.TextView
    private lateinit var modelStatus: android.widget.TextView
    private lateinit var catalog: ModelCatalog
    private var models: List<ModelInfo> = emptyList()
    private val oauthExecutor = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = ProviderStore(this)
        val id = intent.getStringExtra(EXTRA_PROVIDER_ID)
        val loaded = store.getSettings().providers.firstOrNull { it.id == id }
        if (loaded == null) { finish(); return }
        provider = loaded
        val root = Ui.column(this).apply { setPadding(Ui.dp(this, 18), Ui.dp(this, 14), Ui.dp(this, 18), Ui.dp(this, 28)) }
        root.addView(Ui.button(this, "‹ Back").apply { setOnClickListener { finish() } }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        root.addView(Ui.text(this, getString(app.nagisumi.kakehashi.R.string.edit_provider), 28f, bold = true))
        root.addView(Ui.text(this, "${provider.protocol.name} · ${if (provider.custom) "Custom endpoint" else "Preset"}", 13f, Ui.muted).apply { setPadding(0, Ui.dp(this, 5), 0, Ui.dp(this, 16)) })
        enabled = CheckBox(this).apply {
            setText(app.nagisumi.kakehashi.R.string.include_in_routing)
            isChecked = provider.enabled
            setTextColor(Ui.ink)
            textSize = 16f
            buttonTintList = android.content.res.ColorStateList.valueOf(Ui.teal)
        }
        oauthStatus = Ui.text(this, when {
            provider.connected && provider.accountLabel.isNotBlank() ->
                "● Connected · ${provider.accountLabel}"
            provider.connected -> "● Connected"
            provider.apiKey.isNotBlank() -> "● Key saved (encrypted on this device)"
            else -> "○ Not connected"
        }, 13f, if (provider.connected || provider.apiKey.isNotBlank()) Ui.teal else Ui.faint)
            .apply { setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 8)) }
        root.addView(oauthStatus)
        addOAuthButtons(root)
        root.addView(enabled)
        streaming = CheckBox(this).apply {
            val chatGpt = provider.authType == AuthType.CHATGPT_OAUTH
            text = if (chatGpt) {
                "Stream replies (always on for ChatGPT)"
            } else {
                "Stream replies (turn off if this provider cannot stream)"
            }
            isChecked = chatGpt || provider.streaming
            isEnabled = !chatGpt
            setTextColor(Ui.ink)
            textSize = 16f
            buttonTintList = android.content.res.ColorStateList.valueOf(Ui.teal)
        }
        root.addView(streaming)
        name = addField(root, "Display name", provider.name)
        baseUrl = addField(root, "Base URL", provider.baseUrl)
        model = addField(root, "Model", provider.model)
        addModelScan(root)
        apiKey = addField(root, "API key (stored encrypted)", provider.apiKey, true)
        rate = addField(root, "Rate limit (requests per minute)", provider.requestsPerMinute.toString()).apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER }
        root.addView(Ui.text(this, "The base URL excludes /chat/completions for OpenAI-compatible APIs and excludes /v1/messages for Anthropic-compatible APIs. Leave the key empty for local unauthenticated servers.", 12f, Ui.muted).apply { setPadding(0, Ui.dp(this, 12), 0, 0) })
        root.addView(Ui.button(this, "Save provider", true).apply { setOnClickListener { save() } }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = Ui.dp(this@ProviderEditActivity, 18) })
        if (provider.custom) {
            root.addView(Ui.button(this, "Delete custom provider").apply { setOnClickListener { confirmDelete() } }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = Ui.dp(this@ProviderEditActivity, 8) })
        }
        val scroll = ScrollView(this).apply { addView(root) }
        setContentView(scroll)
        Ui.applyInsets(this, scroll)
    }

    private fun addModelScan(root: LinearLayout) {
        catalog = ModelCatalog(this)
        modelStatus = Ui.text(this, "", 12f, Ui.muted).apply { setPadding(0, Ui.dp(this, 6), 0, 0) }
        val row = Ui.row(this)
        val scan = Ui.button(this, "Scan models").apply {
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        }
        val choose = Ui.button(this, "Choose model").apply {
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = Ui.dp(this@ProviderEditActivity, 8) }
            setOnClickListener { if (models.isEmpty()) scan.performClick() else showModelPicker() }
        }
        scan.setOnClickListener {
            scan.isEnabled = false
            modelStatus.setTextColor(Ui.muted)
            modelStatus.text = "Scanning…"
            val draft = provider.copy(
                baseUrl = baseUrl.text.toString().trim().trimEnd('/'),
                apiKey = apiKey.text.toString().trim(),
            )
            val settings = store.getSettings()
            val started = System.currentTimeMillis()
            oauthExecutor.execute {
                val result = runCatching { catalog.fetch(draft, settings.proxy, settings.timeouts) }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    scan.isEnabled = true
                    result.onSuccess { list ->
                        models = list
                        modelStatus.setTextColor(Ui.teal)
                        modelStatus.text = "${list.size} models found in ${System.currentTimeMillis() - started} ms"
                        showModelPicker()
                    }.onFailure { error ->
                        modelStatus.setTextColor(Ui.danger)
                        modelStatus.text = "Scan failed: ${error.message ?: error.javaClass.simpleName}"
                    }
                }
            }
        }
        row.addView(scan)
        row.addView(choose)
        root.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = Ui.dp(this@ProviderEditActivity, 8) })
        root.addView(modelStatus)
        catalog.cached(provider)?.let { cache ->
            models = cache.models
            val minutes = (System.currentTimeMillis() - cache.fetchedAt) / 60_000
            modelStatus.text = "${cache.models.size} models cached · scanned ${if (minutes < 1) "just now" else "$minutes min ago"}"
        }
    }

    /**
     * Grouped picker: favourites first, then prefix groups (openrouter/,
     * nvidia/, ...). Rows come from [ModelGrouping] in one pass and are shown
     * in a recycling ListView, so 6k+ aggregator ids never become 6k views.
     * Long-press a model to star/unstar it.
     */
    private fun showModelPicker() {
        val filter = Ui.input(this, "Filter models")
        var favourites = provider.favouriteModels.toSet()
        var rows: List<ModelPickerRow> = ModelGrouping.rows(models, favourites)
        val adapter = object : android.widget.BaseAdapter() {
            override fun getCount() = rows.size
            override fun getItem(position: Int) = rows[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getViewTypeCount() = 2
            override fun getItemViewType(position: Int) =
                if (rows[position] is ModelPickerRow.Header) 0 else 1
            override fun areAllItemsEnabled() = false
            override fun isEnabled(position: Int) = rows[position] is ModelPickerRow.Model
            override fun getView(position: Int, convertView: android.view.View?, parent: android.view.ViewGroup): android.view.View {
                val view = (convertView as? android.widget.TextView)
                    ?: android.widget.TextView(this@ProviderEditActivity)
                when (val row = rows[position]) {
                    is ModelPickerRow.Header -> {
                        view.text = "${row.title}  (${row.count})"
                        view.setTextColor(Ui.faint)
                        view.textSize = 12f
                        view.setTypeface(view.typeface, android.graphics.Typeface.BOLD)
                        view.setPadding(Ui.dp(view, 16), Ui.dp(view, 14), Ui.dp(view, 16), Ui.dp(view, 4))
                    }
                    is ModelPickerRow.Model -> {
                        view.text = (if (row.favourite) "★ " else "") + row.info.id
                        view.setTextColor(
                            if (row.info.id == model.text.toString().trim()) Ui.teal else Ui.ink,
                        )
                        view.textSize = 15f
                        view.setTypeface(view.typeface, android.graphics.Typeface.NORMAL)
                        view.setPadding(Ui.dp(view, 16), Ui.dp(view, 10), Ui.dp(view, 16), Ui.dp(view, 10))
                    }
                }
                return view
            }
        }
        fun refresh() {
            rows = ModelGrouping.rows(models, favourites, filter.text.toString())
            adapter.notifyDataSetChanged()
        }
        val list = android.widget.ListView(this).apply { this.adapter = adapter }
        val hint = Ui.text(this, "Long-press a model to star it as a favourite.", 12f, Ui.faint)
            .apply { setPadding(0, Ui.dp(this, 6), 0, 0) }
        val box = Ui.column(this).apply { setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), 0) }
        box.addView(filter, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        box.addView(hint)
        box.addView(list, LinearLayout.LayoutParams(MATCH_PARENT, Ui.dp(this, 380)))
        val dialog = AlertDialog.Builder(this).setTitle("Models (${models.size})").setView(box)
            .setNegativeButton("Cancel", null).create()
        filter.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) = refresh()
        })
        list.setOnItemClickListener { _, _, position, _ ->
            (rows.getOrNull(position) as? ModelPickerRow.Model)?.let {
                model.setText(it.info.id)
                modelStatus.setTextColor(Ui.muted)
                modelStatus.text = "Model selected. Tap Save provider to keep it."
                dialog.dismiss()
            }
        }
        list.setOnItemLongClickListener { _, _, position, _ ->
            val row = rows.getOrNull(position) as? ModelPickerRow.Model
                ?: return@setOnItemLongClickListener false
            val nowFavourite = store.toggleFavouriteModel(provider.id, row.info.id)
            favourites = if (nowFavourite) favourites + row.info.id else favourites - row.info.id
            provider = provider.copy(favouriteModels = favourites.toList())
            refresh()
            true
        }
        dialog.show()
    }

    private fun addOAuthButtons(root: LinearLayout) {
        val isChatGpt = provider.id == "chatgpt" ||
            provider.authType == AuthType.CHATGPT_OAUTH
        val isOpenRouter = provider.id == "openrouter" ||
            provider.authType == AuthType.OPENROUTER_OAUTH
        if (!isChatGpt && !isOpenRouter) return
        val manager = OAuthManager(this)
        root.addView(
            Ui.button(
                this,
                when {
                    isChatGpt && provider.connected -> "Reconnect ChatGPT"
                    isChatGpt -> "Sign in with ChatGPT"
                    provider.connected -> "Reconnect OpenRouter"
                    else -> "Connect OpenRouter"
                },
                primary = true,
            ).apply {
                setOnClickListener {
                    isEnabled = false
                    oauthStatus.text = "Opening browser…"
                    oauthExecutor.execute {
                        val result = runCatching {
                            val openBrowser: (String) -> Unit = { url ->
                                runOnUiThread {
                                    startActivity(
                                        android.content.Intent(
                                            android.content.Intent.ACTION_VIEW,
                                            android.net.Uri.parse(url),
                                        ),
                                    )
                                }
                            }
                            val onStatus: (String) -> Unit = { status ->
                                runOnUiThread { oauthStatus.text = status }
                            }
                            if (isChatGpt) {
                                manager.connectChatGpt(provider, openBrowser, onStatus)
                            } else {
                                manager.connectOpenRouter(provider, openBrowser, onStatus)
                            }
                        }
                        runOnUiThread {
                            isEnabled = true
                            result.onSuccess { updated ->
                                provider = updated
                                model.setText(updated.model)
                                enabled.isChecked = updated.enabled
                                oauthStatus.text =
                                    "● Connected · ${updated.accountLabel}"
                                oauthStatus.setTextColor(Ui.teal)
                                Toast.makeText(
                                    this@ProviderEditActivity,
                                    "Connected",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }.onFailure { error ->
                                oauthStatus.text =
                                    error.message ?: "Connection failed"
                                oauthStatus.setTextColor(Ui.danger)
                            }
                        }
                    }
                }
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                    .apply { bottomMargin = Ui.dp(this@ProviderEditActivity, 8) }
            },
        )
        if (provider.connected) {
            root.addView(Ui.button(this, "Disconnect").apply {
                setOnClickListener {
                    isEnabled = false
                    oauthExecutor.execute {
                        val revoked = runCatching {
                            if (isChatGpt) {
                                manager.disconnectChatGpt(provider)
                            } else {
                                manager.disconnectOpenRouter(provider)
                                true
                            }
                        }.getOrDefault(false)
                        runOnUiThread {
                            oauthStatus.text = if (revoked) {
                                "○ Disconnected"
                            } else {
                                "○ Disconnected locally; remote revocation " +
                                    "not confirmed"
                            }
                            oauthStatus.setTextColor(Ui.faint)
                            Toast.makeText(
                                this@ProviderEditActivity,
                                "Disconnected",
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                }
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                    .apply { bottomMargin = Ui.dp(this@ProviderEditActivity, 8) }
            })
        }
        root.addView(
            Ui.text(
                this,
                if (isChatGpt) {
                    "Uses your ChatGPT Plus/Pro plan usage. Sign-in opens the " +
                        "system browser; tokens stay encrypted on this device."
                } else {
                    "OpenRouter sign-in creates a user API key for Kakehashi; " +
                        "it stays encrypted on this device."
                },
                12f,
                Ui.muted,
            ).apply { setPadding(0, 0, 0, Ui.dp(this, 8)) },
        )
    }

    override fun onDestroy() {
        oauthExecutor.shutdown()
        super.onDestroy()
    }

    private fun addField(root: LinearLayout, label: String, value: String, password: Boolean = false): android.widget.EditText {
        root.addView(Ui.text(this, label, 13f, Ui.muted).apply { setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 4)) })
        val input = Ui.input(this, label, value, password)
        root.addView(input, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        return input
    }

    private fun save() {
        try {
            val updated = provider.copy(
                name = name.text.toString().trim(),
                baseUrl = baseUrl.text.toString().trim().trimEnd('/'),
                model = model.text.toString().trim(),
                apiKey = apiKey.text.toString().trim(),
                requestsPerMinute = rate.text.toString().toInt(),
                enabled = enabled.isChecked,
                streaming = streaming.isChecked,
            )
            store.saveProvider(updated)
            Toast.makeText(this, "Provider saved", Toast.LENGTH_SHORT).show()
            finish()
        } catch (error: Exception) {
            Toast.makeText(this, error.message ?: "Check the provider fields", Toast.LENGTH_LONG).show()
        }
    }

    private fun confirmDelete() {
        AlertDialog.Builder(this).setTitle("Delete custom provider?")
            .setMessage("This removes its settings and encrypted API key from this device.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ -> store.deleteProvider(provider.id); finish() }
            .show()
    }

    companion object { const val EXTRA_PROVIDER_ID = "provider_id" }
}
