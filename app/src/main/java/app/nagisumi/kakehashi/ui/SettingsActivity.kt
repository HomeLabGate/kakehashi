package app.nagisumi.kakehashi.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Toast
import app.nagisumi.kakehashi.data.Protocol
import app.nagisumi.kakehashi.data.ProviderConfig
import app.nagisumi.kakehashi.data.ProviderStore
import app.nagisumi.kakehashi.data.ProxyConfig
import app.nagisumi.kakehashi.data.RouteStrategy

class SettingsActivity : Activity() {
    private lateinit var store: ProviderStore
    private lateinit var providers: LinearLayout
    private lateinit var strategy: Spinner
    private lateinit var proxyHost: android.widget.EditText
    private lateinit var proxyPort: android.widget.EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = ProviderStore(this)
        val root = Ui.column(this).apply {
            setPadding(Ui.dp(this, 18), Ui.dp(this, 14), Ui.dp(this, 18), Ui.dp(this, 28))
        }
        root.addView(Ui.button(this, "‹ Back").apply { setOnClickListener { finish() } }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        root.addView(Ui.text(this, getString(app.nagisumi.kakehashi.R.string.gateway_settings), 28f, bold = true))
        root.addView(Ui.text(this, getString(app.nagisumi.kakehashi.R.string.settings_subtitle), 14f, Ui.muted).apply { setPadding(0, Ui.dp(this, 5), 0, Ui.dp(this, 18)) })

        root.addView(Ui.text(this, "Routing", 19f, bold = true))
        strategy = Spinner(this).apply {
            background = Ui.roundedDp(this@SettingsActivity, Ui.surfaceHigh, 14, Ui.line)
            setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8))
            adapter = object : ArrayAdapter<String>(
                this@SettingsActivity,
                android.R.layout.simple_spinner_item,
                listOf("Fallback chain", "Round robin + failover"),
            ) {
                override fun getView(position: Int, convertView: android.view.View?, parent: android.view.ViewGroup) =
                    (super.getView(position, convertView, parent) as android.widget.TextView).apply {
                        setTextColor(Ui.ink)
                    }
                override fun getDropDownView(position: Int, convertView: android.view.View?, parent: android.view.ViewGroup) =
                    (super.getDropDownView(position, convertView, parent) as android.widget.TextView).apply {
                        setTextColor(Ui.ink)
                        setBackgroundColor(Ui.surfaceHigh)
                        setPadding(Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 14))
                    }
            }
        }
        root.addView(strategy, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(Ui.text(this, "Optional HTTP(S) proxy", 14f, Ui.muted).apply { setPadding(0, Ui.dp(this, 14), 0, 0) })
        proxyHost = Ui.input(this, "Proxy host, e.g. 127.0.0.1")
        root.addView(proxyHost, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = Ui.dp(this@SettingsActivity, 6) })
        proxyPort = Ui.input(this, "Proxy port, e.g. 8080").apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER }
        root.addView(proxyPort, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = Ui.dp(this@SettingsActivity, 6) })
        root.addView(Ui.button(this, "Save routing and proxy", true).apply { setOnClickListener { saveGlobal() } }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = Ui.dp(this@SettingsActivity, 10) })

        root.addView(Ui.text(this, "Providers", 19f, bold = true).apply { setPadding(0, Ui.dp(this, 24), 0, Ui.dp(this, 8)) })
        providers = Ui.column(this)
        root.addView(providers)
        val add = Ui.row(this)
        add.addView(Ui.button(this, "+ OpenAI-compatible").apply {
            setOnClickListener { addCustom(Protocol.OPENAI) }
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        })
        add.addView(Ui.button(this, "+ Anthropic-compatible").apply {
            setOnClickListener { addCustom(Protocol.ANTHROPIC) }
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        })
        root.addView(add, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = Ui.dp(this@SettingsActivity, 12) })
        root.addView(Ui.text(this, "Local endpoints: for Ollama on an emulator host, use 10.0.2.2. On a physical phone, use the computer's LAN address and allow cleartext/local network access.", 12f, Ui.muted).apply { setPadding(0, Ui.dp(this, 16), 0, 0) })
        val scroll = ScrollView(this).apply { addView(root) }
        setContentView(scroll)
        Ui.applyInsets(this, scroll)
    }

    override fun onResume() {
        super.onResume()
        val settings = store.getSettings()
        strategy.setSelection(if (settings.strategy == RouteStrategy.FALLBACK) 0 else 1)
        proxyHost.setText(settings.proxy.host)
        proxyPort.setText(if (settings.proxy.port == 0) "" else settings.proxy.port.toString())
        renderProviders(settings.providers)
    }

    private fun renderProviders(items: List<ProviderConfig>) {
        providers.removeAllViews()
        items.forEachIndexed { index, provider ->
            val card = Ui.card(this)
            card.addView(Ui.text(this, provider.name, 17f, bold = true))
            card.addView(Ui.text(this, "${if (provider.enabled) "Enabled" else "Disabled"} · ${provider.protocol.name} · ${provider.model.ifBlank { "No model" }}", 12f, if (provider.enabled) Ui.teal else Ui.muted).apply { setPadding(0, Ui.dp(this, 4), 0, 0) })
            card.addView(Ui.text(this, when {
                provider.connected && provider.accountLabel.isNotBlank() -> "● Connected · ${provider.accountLabel}"
                provider.connected -> "● Connected"
                provider.apiKey.isNotBlank() -> "● Key saved"
                else -> "○ No key"
            }, 12f, if (provider.connected || provider.apiKey.isNotBlank()) Ui.teal else Ui.faint).apply { setPadding(0, Ui.dp(this, 2), 0, Ui.dp(this, 8)) })
            val buttons = Ui.row(this)
            buttons.addView(Ui.button(this, "↑").apply { isEnabled = index > 0; setOnClickListener { store.moveProvider(provider.id, true); onResume() } })
            buttons.addView(Ui.button(this, "↓").apply { isEnabled = index < items.lastIndex; setOnClickListener { store.moveProvider(provider.id, false); onResume() } })
            buttons.addView(Ui.button(this, "Edit").apply {
                setOnClickListener { startActivity(Intent(this@SettingsActivity, ProviderEditActivity::class.java).putExtra(ProviderEditActivity.EXTRA_PROVIDER_ID, provider.id)) }
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            })
            card.addView(buttons)
            providers.addView(card, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = Ui.dp(this@SettingsActivity, 10) })
        }
    }

    private fun saveGlobal() {
        val port = proxyPort.text.toString().toIntOrNull() ?: 0
        val host = proxyHost.text.toString().trim()
        if (host.isNotEmpty() && port !in 1..65535) {
            Toast.makeText(this, "Enter a valid proxy port", Toast.LENGTH_SHORT).show()
            return
        }
        store.saveStrategy(if (strategy.selectedItemPosition == 0) RouteStrategy.FALLBACK else RouteStrategy.ROUND_ROBIN)
        store.saveProxy(ProxyConfig(host, port))
        Toast.makeText(this, "Routing saved", Toast.LENGTH_SHORT).show()
    }

    private fun addCustom(protocol: Protocol) {
        val provider = store.addCustomProvider(protocol)
        startActivity(Intent(this, ProviderEditActivity::class.java).putExtra(ProviderEditActivity.EXTRA_PROVIDER_ID, provider.id))
    }
}
