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
    private lateinit var oauthStatus: android.widget.TextView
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
        name = addField(root, "Display name", provider.name)
        baseUrl = addField(root, "Base URL", provider.baseUrl)
        model = addField(root, "Model", provider.model)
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
