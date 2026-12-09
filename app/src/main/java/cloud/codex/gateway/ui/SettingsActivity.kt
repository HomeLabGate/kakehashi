package cloud.codex.gateway.ui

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
import cloud.codex.gateway.data.Protocol
import cloud.codex.gateway.data.ProviderConfig
import cloud.codex.gateway.data.ProviderStore
import cloud.codex.gateway.data.ProxyConfig
import cloud.codex.gateway.data.RouteStrategy
import cloud.codex.gateway.integration.ApprovedCallerStore
import cloud.codex.gateway.integration.CallerIdentityResolver

class SettingsActivity : Activity() {
    private lateinit var store: ProviderStore
    private lateinit var providers: LinearLayout
    private lateinit var approvedCallers: LinearLayout
    private lateinit var callerStore: ApprovedCallerStore
    private lateinit var strategy: Spinner
    private lateinit var proxyHost: android.widget.EditText
    private lateinit var proxyPort: android.widget.EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = ProviderStore(this)
        callerStore = ApprovedCallerStore(this)
        val root = Ui.column(this).apply {
            setPadding(Ui.dp(this, 18), Ui.dp(this, 14), Ui.dp(this, 18), Ui.dp(this, 28))
        }
        root.addView(Ui.button(this, "‹ Back").apply { setOnClickListener { finish() } }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        root.addView(Ui.text(this, "Gateway settings", 27f, bold = true))
        root.addView(Ui.text(this, "Providers are tried in the order shown. API keys stay encrypted on this device.", 14f, Ui.muted).apply { setPadding(0, Ui.dp(this, 5), 0, Ui.dp(this, 18)) })

        root.addView(Ui.text(this, "Routing", 19f, bold = true))
        strategy = Spinner(this).apply {
            adapter = ArrayAdapter(this@SettingsActivity, android.R.layout.simple_spinner_dropdown_item, listOf("Fallback chain", "Round robin + failover"))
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
        root.addView(Ui.text(this, "Paired apps", 19f, bold = true).apply { setPadding(0, Ui.dp(this, 24), 0, Ui.dp(this, 8)) })
        root.addView(Ui.text(this, "Apps you approved to use Kakehashi through the integration service. Revoking takes effect on their next request.", 13f, Ui.muted).apply { setPadding(0, 0, 0, Ui.dp(this, 10)) })
        approvedCallers = Ui.column(this)
        root.addView(approvedCallers)
        root.addView(Ui.text(this, "Local endpoints: for Ollama on an emulator host, use 10.0.2.2. On a physical phone, use the computer's LAN address and allow cleartext/local network access.", 12f, Ui.muted).apply { setPadding(0, Ui.dp(this, 16), 0, 0) })
        val scroll = ScrollView(this).apply { addView(root) }
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        val settings = store.getSettings()
        strategy.setSelection(if (settings.strategy == RouteStrategy.FALLBACK) 0 else 1)
        proxyHost.setText(settings.proxy.host)
        proxyPort.setText(if (settings.proxy.port == 0) "" else settings.proxy.port.toString())
        renderProviders(settings.providers)
        renderApprovedCallers()
    }

    private fun renderProviders(items: List<ProviderConfig>) {
        providers.removeAllViews()
        items.forEachIndexed { index, provider ->
            val card = Ui.card(this)
            card.addView(Ui.text(this, provider.name, 17f, bold = true))
            card.addView(Ui.text(this, "${if (provider.enabled) "Enabled" else "Disabled"} · ${provider.protocol.name} · ${provider.model.ifBlank { "No model" }}", 12f, Ui.muted).apply { setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 8)) })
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

    private fun renderApprovedCallers() {
        approvedCallers.removeAllViews()
        val records = callerStore.records()
        if (records.isEmpty()) {
            approvedCallers.addView(Ui.text(this, "No paired apps yet.", 14f, Ui.muted))
            return
        }
        records.forEach { record ->
            val card = Ui.card(this)
            card.addView(Ui.text(this, record.caller.packageName, 16f, bold = true))
            val capabilities = record.caller.capabilities
                .sortedBy { it.wireName }
                .joinToString(", ") { it.wireName }
            card.addView(Ui.text(this, capabilities, 13f, Ui.muted).apply { setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 4)) })
            card.addView(Ui.text(this, CallerIdentityResolver.formatFingerprint(record.caller.certSha256), 11f, Ui.muted).apply { setPadding(0, 0, 0, Ui.dp(this, 8)) })
            card.addView(Ui.button(this, "Revoke").apply {
                setOnClickListener {
                    callerStore.revoke(record.caller.packageName, record.caller.certSha256)
                    Toast.makeText(this@SettingsActivity, "Revoked ${record.caller.packageName}", Toast.LENGTH_SHORT).show()
                    renderApprovedCallers()
                }
            })
            approvedCallers.addView(card, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = Ui.dp(this@SettingsActivity, 10) })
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
