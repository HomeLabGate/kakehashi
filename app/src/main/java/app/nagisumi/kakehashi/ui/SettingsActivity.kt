package app.nagisumi.kakehashi.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Toast
import app.nagisumi.kakehashi.data.Protocol
import app.nagisumi.kakehashi.data.ProviderConfig
import app.nagisumi.kakehashi.data.ProviderStore
import app.nagisumi.kakehashi.data.ProxyConfig
import app.nagisumi.kakehashi.data.RouteStrategy
import app.nagisumi.kakehashi.data.GatewaySettings
import app.nagisumi.kakehashi.data.LocalEndpointTokenStore
import app.nagisumi.kakehashi.data.RouteTarget
import app.nagisumi.kakehashi.data.RouteTimeouts
import app.nagisumi.kakehashi.data.UsageStore
import app.nagisumi.kakehashi.net.HealthCheckManager
import app.nagisumi.kakehashi.net.LocalEndpointManager
import app.nagisumi.kakehashi.net.ProviderHealth
import app.nagisumi.kakehashi.integration.ApprovedCallerStore
import app.nagisumi.kakehashi.integration.CallerIdentityResolver
import app.nagisumi.kakehashi.tools.WorkspaceTools

class SettingsActivity : Activity() {
    private lateinit var store: ProviderStore
    private lateinit var providers: LinearLayout
    private lateinit var approvedCallers: LinearLayout
    private lateinit var callerStore: ApprovedCallerStore
    private lateinit var strategy: Spinner
    private lateinit var proxyHost: android.widget.EditText
    private lateinit var proxyPort: android.widget.EditText
    private lateinit var strategyHint: android.widget.TextView
    private lateinit var singleBox: LinearLayout
    private lateinit var singleProvider: Spinner
    private lateinit var timeoutBox: LinearLayout
    private lateinit var connectTimeout: android.widget.EditText
    private lateinit var responseTimeout: android.widget.EditText
    private lateinit var cooldown: android.widget.EditText
    private lateinit var firstTokenTimeout: android.widget.EditText
    private lateinit var healthInterval: android.widget.EditText
    private lateinit var comboBox: LinearLayout
    private lateinit var usageBox: LinearLayout
    private lateinit var localEnabled: CheckBox
    private lateinit var localPort: android.widget.EditText
    private lateinit var localToken: android.widget.TextView
    private lateinit var localStatus: android.widget.TextView
    private var providerIds: List<String> = emptyList()
    private lateinit var stagingStatus: android.widget.TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = ProviderStore(this)
        callerStore = ApprovedCallerStore(this)
        val root = Ui.column(this).apply {
            setPadding(Ui.dp(this, 18), Ui.dp(this, 14), Ui.dp(this, 18), Ui.dp(this, 28))
        }
        root.addView(Ui.button(this, "‹ Back").apply { setOnClickListener { finish() } }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        root.addView(Ui.text(this, getString(app.nagisumi.kakehashi.R.string.gateway_settings), 28f, bold = true))
        root.addView(Ui.text(this, getString(app.nagisumi.kakehashi.R.string.settings_subtitle), 14f, Ui.muted).apply { setPadding(0, Ui.dp(this, 5), 0, Ui.dp(this, 18)) })

        root.addView(Ui.text(this, "Routing", 19f, bold = true))
        strategy = darkSpinner(STRATEGY_LABELS)
        root.addView(strategy, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        strategyHint = Ui.text(this, "", 12f, Ui.muted).apply { setPadding(0, Ui.dp(this, 6), 0, 0) }
        root.addView(strategyHint)
        singleBox = Ui.column(this)
        singleBox.addView(Ui.text(this, "Single provider (model is set in that provider's Edit screen)", 14f, Ui.muted).apply { setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 6)) })
        singleProvider = darkSpinner(emptyList())
        singleBox.addView(singleProvider, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(singleBox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        strategy.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) = updateStrategyUi()
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
        timeoutBox = Ui.column(this)
        timeoutBox.addView(Ui.text(this, "Failover limits (seconds)", 14f, Ui.muted).apply { setPadding(0, Ui.dp(this, 14), 0, 0) })
        connectTimeout = Ui.input(this, "Connect timeout, e.g. 10").apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER }
        responseTimeout = Ui.input(this, "Slow-response timeout, e.g. 60").apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER }
        cooldown = Ui.input(this, "Skip a failed provider for, e.g. 60").apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER }
        firstTokenTimeout = Ui.input(this, "First-token timeout, e.g. 30").apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER }
        healthInterval = Ui.input(this, "Health check every N minutes, 0 = off").apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER }
        listOf("Connect timeout" to connectTimeout, "First-token timeout (streaming: no token or thinking yet → next provider)" to firstTokenTimeout, "Slow-response timeout (no reply yet → next provider)" to responseTimeout, "Cooldown after a failure" to cooldown, "Background health check (minutes, 0 = off)" to healthInterval).forEach { (label, field) ->
            timeoutBox.addView(Ui.text(this, label, 12f, Ui.faint).apply { setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 2)) })
            timeoutBox.addView(field, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        root.addView(timeoutBox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(Ui.text(this, "Route combo", 19f, bold = true).apply { setPadding(0, Ui.dp(this, 24), 0, Ui.dp(this, 4)) })
        root.addView(Ui.text(this, "Ordered (provider, model) targets tried in failover modes, so one aggregator can fail over across its models. Empty = enabled providers in order, each with its configured model. Single mode uses the first target (a combo of one).", 12f, Ui.muted))
        comboBox = Ui.column(this)
        root.addView(comboBox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = Ui.dp(this@SettingsActivity, 8) })
        root.addView(Ui.text(this, "Optional HTTP(S) proxy", 14f, Ui.muted).apply { setPadding(0, Ui.dp(this, 14), 0, 0) })
        proxyHost = Ui.input(this, "Proxy host, e.g. 127.0.0.1")
        root.addView(proxyHost, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = Ui.dp(this@SettingsActivity, 6) })
        proxyPort = Ui.input(this, "Proxy port, e.g. 8080").apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER }
        root.addView(proxyPort, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = Ui.dp(this@SettingsActivity, 6) })
        root.addView(Ui.button(this, "Save routing and proxy", true).apply { setOnClickListener { saveGlobal() } }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = Ui.dp(this@SettingsActivity, 10) })

        root.addView(Ui.text(this, "Termux commands (optional)", 19f, bold = true).apply { setPadding(0, Ui.dp(this, 24), 0, Ui.dp(this, 8)) })
        root.addView(Ui.text(this, "run_command copies the workspace into a shared staging folder, runs the command in Termux there, and syncs changed files back. Pick a folder Termux can also read and write, for example Documents/Kakehashi; Kakehashi uses a kakehashi-workspace subfolder inside it and clears that subfolder before every run, so do not keep files there. Folders under Android/data will not work: since Android 11 Termux cannot read other apps' app-specific storage. Termux also needs allow-external-apps = true in ~/.termux/termux.properties, storage access (termux-setup-storage), and the 'Run commands in Termux environment' permission for Kakehashi. The staging folder only sets the working directory: an approved command can do anything Termux can.", 13f, Ui.muted))
        stagingStatus = Ui.text(this, "", 13f, Ui.teal).apply { setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 6)) }
        root.addView(stagingStatus)
        val stagingButtons = Ui.row(this)
        stagingButtons.addView(Ui.button(this, "Choose staging folder").apply {
            setOnClickListener { chooseStagingFolder() }
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        })
        stagingButtons.addView(Ui.button(this, "Clear").apply {
            setOnClickListener {
                WorkspaceTools(this@SettingsActivity).clearStagingFolder()
                refreshStagingStatus()
            }
        })
        root.addView(stagingButtons, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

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
        root.addView(Ui.text(this, "Usage", 19f, bold = true).apply { setPadding(0, Ui.dp(this, 24), 0, Ui.dp(this, 8)) })
        usageBox = Ui.column(this)
        root.addView(usageBox)
        root.addView(Ui.text(this, "Local OpenAI-compatible endpoint", 19f, bold = true).apply { setPadding(0, Ui.dp(this, 24), 0, Ui.dp(this, 4)) })
        root.addView(Ui.text(this, "Serves http://127.0.0.1:PORT/v1/chat/completions and /v1/models to other apps on this phone while Kakehashi is open. Loopback cannot verify which app is calling, so requests need the bearer token below — treat it like an API key, and regenerate it to revoke access. Provider keys never leave Kakehashi; only models in the route above are served, without tools.", 12f, Ui.muted))
        localEnabled = CheckBox(this).apply {
            text = "Enable local endpoint"
            setTextColor(Ui.ink)
            textSize = 16f
            buttonTintList = android.content.res.ColorStateList.valueOf(Ui.teal)
        }
        root.addView(localEnabled)
        localPort = Ui.input(this, "Port, e.g. 8765").apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER }
        root.addView(localPort, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = Ui.dp(this@SettingsActivity, 6) })
        localToken = Ui.text(this, "", 12f, Ui.muted).apply {
            setPadding(0, Ui.dp(this, 8), 0, 0)
            setTextIsSelectable(true)
        }
        root.addView(localToken)
        localStatus = Ui.text(this, "", 12f, Ui.muted).apply { setPadding(0, Ui.dp(this, 4), 0, 0) }
        root.addView(localStatus)
        val localButtons = Ui.row(this)
        localButtons.addView(Ui.button(this, "Save endpoint", true).apply {
            setOnClickListener { saveLocalEndpoint() }
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        })
        localButtons.addView(Ui.button(this, "Copy token").apply {
            setOnClickListener { copyLocalToken() }
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        })
        localButtons.addView(Ui.button(this, "Regenerate").apply {
            setOnClickListener { regenerateLocalToken() }
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        })
        root.addView(localButtons, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = Ui.dp(this@SettingsActivity, 8) })
        root.addView(Ui.text(this, "Paired apps", 19f, bold = true).apply { setPadding(0, Ui.dp(this, 24), 0, Ui.dp(this, 8)) })
        root.addView(Ui.text(this, "Apps you approved to use Kakehashi through the integration service. Revoking takes effect on their next request.", 13f, Ui.muted).apply { setPadding(0, 0, 0, Ui.dp(this, 10)) })
        approvedCallers = Ui.column(this)
        root.addView(approvedCallers)
        root.addView(Ui.text(this, "Local endpoints: for Ollama on an emulator host, use 10.0.2.2. On a physical phone, use the computer's LAN address and allow cleartext/local network access.", 12f, Ui.muted).apply { setPadding(0, Ui.dp(this, 16), 0, 0) })
        val scroll = ScrollView(this).apply { addView(root) }
        setContentView(scroll)
        Ui.applyInsets(this, scroll)
    }

    override fun onResume() {
        super.onResume()
        val settings = store.getSettings()
        strategy.setSelection(STRATEGIES.indexOf(settings.strategy).coerceAtLeast(0))
        providerIds = settings.providers.map { it.id }
        @Suppress("UNCHECKED_CAST")
        (singleProvider.adapter as ArrayAdapter<String>).apply {
            clear()
            addAll(settings.providers.map { "${it.name} · ${it.model.ifBlank { "no model" }}" })
            notifyDataSetChanged()
        }
        settings.singleProvider()?.let { chosen -> singleProvider.setSelection(providerIds.indexOf(chosen.id).coerceAtLeast(0)) }
        connectTimeout.setText((settings.timeouts.connectMs / 1000).toString())
        responseTimeout.setText((settings.timeouts.responseMs / 1000).toString())
        cooldown.setText((settings.timeouts.cooldownMs / 1000).toString())
        firstTokenTimeout.setText((settings.timeouts.firstTokenMs / 1000).toString())
        healthInterval.setText(settings.healthCheckMinutes.toString())
        updateStrategyUi()
        renderCombo(settings)
        renderUsage(settings)
        renderLocalEndpoint(settings)
        proxyHost.setText(settings.proxy.host)
        proxyPort.setText(if (settings.proxy.port == 0) "" else settings.proxy.port.toString())
        renderProviders(settings.providers)
        renderApprovedCallers()
        refreshStagingStatus()
    }

    private fun chooseStagingFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
        )
        startActivityForResult(intent, REQUEST_STAGING)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_STAGING || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val tools = WorkspaceTools(this)
        val problem = tools.stagingProblem(uri, checkGrant = false)
        if (problem != null) {
            Toast.makeText(this, problem, Toast.LENGTH_LONG).show()
            return
        }
        runCatching {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        tools.setStagingFolder(uri)
        refreshStagingStatus()
        Toast.makeText(this, "Staging folder saved", Toast.LENGTH_SHORT).show()
    }

    private fun refreshStagingStatus() {
        if (!::stagingStatus.isInitialized) return
        val tools = WorkspaceTools(this)
        val problem = tools.stagingProblem()
        stagingStatus.text = if (tools.stagingUri() == null) {
            "No staging folder selected; run_command is off."
        } else if (problem != null) {
            "${tools.stagingLabel()}: $problem"
        } else {
            "Staging folder: ${tools.stagingLabel()}"
        }
        stagingStatus.setTextColor(if (problem == null) Ui.teal else Ui.danger)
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
            healthLine(provider)?.let { (line, color) ->
                card.addView(Ui.text(this, line, 12f, color).apply { setPadding(0, 0, 0, Ui.dp(this, 8)) })
            }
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
        val chosen = STRATEGIES[strategy.selectedItemPosition.coerceIn(0, STRATEGIES.lastIndex)]
        val singleId = providerIds.getOrNull(singleProvider.selectedItemPosition).orEmpty()
        val timeouts = RouteTimeouts(
            connectMs = (connectTimeout.text.toString().toIntOrNull() ?: 10) * 1000,
            responseMs = (responseTimeout.text.toString().toIntOrNull() ?: 60) * 1000,
            cooldownMs = (cooldown.text.toString().toLongOrNull() ?: 60) * 1000,
            firstTokenMs = (firstTokenTimeout.text.toString().toIntOrNull() ?: 30) * 1000,
        )
        val healthMinutes = healthInterval.text.toString().toIntOrNull()
            ?: GatewaySettings.DEFAULT_HEALTH_CHECK_MINUTES
        store.saveRouting(chosen, singleId, timeouts, healthMinutes)
        store.saveProxy(ProxyConfig(host, port))
        HealthCheckManager.requestProbeSoon()
        Toast.makeText(this, "Routing saved", Toast.LENGTH_SHORT).show()
        onResume()
    }

    private fun updateStrategyUi() {
        val chosen = STRATEGIES[strategy.selectedItemPosition.coerceIn(0, STRATEGIES.lastIndex)]
        singleBox.visibility = if (chosen == RouteStrategy.SINGLE) View.VISIBLE else View.GONE
        timeoutBox.visibility = View.VISIBLE
        strategyHint.text = when (chosen) {
            RouteStrategy.SINGLE -> "Always uses one provider and its model. No cycling; errors are shown instead of switching. The connect and response timeouts still apply."
            RouteStrategy.FALLBACK -> "Tries enabled providers top to bottom. A provider that errors, times out or is slow is skipped and cools down."
            RouteStrategy.FASTEST -> "Tries the provider with the lowest measured response time first, then fails over like the priority chain."
            RouteStrategy.ROUND_ROBIN -> "Rotates the first provider on every request (spreads load), then fails over."
        }
    }

    private fun darkSpinner(items: List<String>) = Spinner(this).apply {
        background = Ui.roundedDp(this@SettingsActivity, Ui.surfaceHigh, 14, Ui.line)
        setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8))
        adapter = object : ArrayAdapter<String>(this@SettingsActivity, android.R.layout.simple_spinner_item, items.toMutableList()) {
            override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup) =
                (super.getView(position, convertView, parent) as android.widget.TextView).apply { setTextColor(Ui.ink) }
            override fun getDropDownView(position: Int, convertView: View?, parent: android.view.ViewGroup) =
                (super.getDropDownView(position, convertView, parent) as android.widget.TextView).apply {
                    setTextColor(Ui.ink)
                    setBackgroundColor(Ui.surfaceHigh)
                    setPadding(Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 14))
                }
        }
    }

    private fun healthLine(provider: ProviderConfig): Pair<String, Int>? {
        val targetKey = RouteTarget(provider.id, provider.model).key
        val stats = ProviderHealth.shared.snapshot(provider.id)
            ?: ProviderHealth.shared.snapshot(targetKey) ?: return null
        val targetStats = ProviderHealth.shared.snapshot(targetKey)
        val cooling = maxOf(
            ProviderHealth.shared.cooldownRemainingMs(provider.id),
            ProviderHealth.shared.cooldownRemainingMs(targetKey),
        )
        val lastError = targetStats?.lastError ?: stats.lastError
        val avg = stats.avgLatencyMs?.let { String.format(java.util.Locale.US, "%.1f s avg", it / 1000.0) }
        return when {
            cooling > 0 -> "✕ ${lastError ?: "failed"} · skipped for ${cooling / 1000 + 1} s" to Ui.danger
            lastError != null -> "✕ last try: $lastError" to Ui.danger
            else -> "↯ ${avg ?: "ok"} · ${stats.successes} ok / ${stats.failures} failed" to Ui.muted
        }
    }

    /**
     * Re-renders only the combo list after a combo edit. Deliberately not
     * onResume(): that reloads the routing mode and every other field from
     * the store, discarding choices the user has made but not saved yet
     * (adding a target used to reset an unsaved mode back to Single).
     */
    private fun refreshCombo() = renderCombo(store.getSettings())

    private fun renderCombo(settings: GatewaySettings) {
        comboBox.removeAllViews()
        val names = settings.providers.associate { it.id to it.name }
        if (settings.combo.isEmpty()) {
            comboBox.addView(Ui.text(this, "No combo set — failover uses enabled providers in order.", 12f, Ui.faint))
        }
        settings.combo.forEachIndexed { index, target ->
            // Full-width card per target: the label gets the whole row (model
            // ids from aggregators are long) and the controls sit below it,
            // instead of squeezing the label into what the buttons leave.
            val card = Ui.card(this)
            card.addView(
                Ui.text(this, "${index + 1}. ${names[target.providerId] ?: target.providerId} · ${target.model}", 14f),
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT),
            )
            val controls = Ui.row(this)
            controls.addView(Ui.button(this, "↑").apply {
                isEnabled = index > 0
                setOnClickListener { moveComboTarget(index, -1) }
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            })
            controls.addView(Ui.button(this, "↓").apply {
                isEnabled = index < settings.combo.lastIndex
                setOnClickListener { moveComboTarget(index, 1) }
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            })
            controls.addView(Ui.button(this, "✕").apply {
                setOnClickListener {
                    store.saveCombo(store.getSettings().combo.filterIndexed { i, _ -> i != index })
                    refreshCombo()
                }
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            })
            card.addView(
                controls,
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                    .apply { topMargin = Ui.dp(this@SettingsActivity, 8) },
            )
            comboBox.addView(
                card,
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                    .apply { bottomMargin = Ui.dp(this@SettingsActivity, 8) },
            )
        }
        val actions = Ui.row(this)
        actions.addView(Ui.button(this, "+ Add target").apply {
            setOnClickListener { showAddComboTarget() }
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        })
        actions.addView(Ui.button(this, "Use enabled providers").apply {
            setOnClickListener {
                val current = store.getSettings()
                store.saveCombo(
                    current.providers.filter { it.enabled && it.model.isNotBlank() }
                        .map { RouteTarget(it.id, it.model) },
                )
                refreshCombo()
            }
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        })
        if (settings.combo.isNotEmpty()) {
            actions.addView(Ui.button(this, "Clear").apply {
                setOnClickListener { store.saveCombo(emptyList()); refreshCombo() }
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            })
        }
        comboBox.addView(actions, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = Ui.dp(this@SettingsActivity, 8) })
    }

    private fun moveComboTarget(index: Int, delta: Int) {
        val combo = store.getSettings().combo.toMutableList()
        val target = index + delta
        if (index in combo.indices && target in combo.indices) {
            val item = combo.removeAt(index)
            combo.add(target, item)
            store.saveCombo(combo)
            refreshCombo()
        }
    }

    private fun showAddComboTarget() {
        val settings = store.getSettings()
        if (settings.combo.size >= GatewaySettings.MAX_COMBO_TARGETS) {
            Toast.makeText(this, "Combo is full (${GatewaySettings.MAX_COMBO_TARGETS} targets)", Toast.LENGTH_SHORT).show()
            return
        }
        val providerSpinner = darkSpinner(settings.providers.map { it.name })
        val modelInput = Ui.input(this, "Model", settings.providers.firstOrNull()?.model.orEmpty())
        providerSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                settings.providers.getOrNull(position)?.let { modelInput.setText(it.model) }
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
        val box = Ui.column(this).apply { setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), 0) }
        box.addView(providerSpinner, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        box.addView(modelInput, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = Ui.dp(this@SettingsActivity, 8) })
        box.addView(Ui.text(this, "Same provider with different models is fine — that is the point of a combo.", 12f, Ui.muted).apply { setPadding(0, Ui.dp(this, 8), 0, 0) })
        AlertDialog.Builder(this).setTitle("Add combo target").setView(box)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Add") { _, _ ->
                val provider = settings.providers.getOrNull(providerSpinner.selectedItemPosition)
                val model = modelInput.text.toString().trim()
                when {
                    provider == null || model.isBlank() ->
                        Toast.makeText(this, "Choose a provider and enter a model", Toast.LENGTH_SHORT).show()
                    RouteTarget(provider.id, model) in settings.combo ->
                        Toast.makeText(this, "That target is already in the combo", Toast.LENGTH_SHORT).show()
                    else -> {
                        store.saveCombo(settings.combo + RouteTarget(provider.id, model))
                        refreshCombo()
                    }
                }
            }.show()
    }

    private fun renderUsage(settings: GatewaySettings) {
        usageBox.removeAllViews()
        val names = settings.providers.associate { it.id to it.name }
        val stats = UsageStore.tracker(this).snapshot()
        if (stats.isEmpty()) {
            usageBox.addView(Ui.text(this, "No requests recorded yet.", 12f, Ui.faint))
            return
        }
        stats.take(MAX_USAGE_ROWS).forEach { entry ->
            val tokens = if (entry.totalTokens > 0) {
                " · ${entry.totalTokens} tok (${entry.promptTokens} in / ${entry.completionTokens} out)"
            } else {
                ""
            }
            val latency = listOfNotNull(
                entry.p50Ms?.let { "p50 ${formatSeconds(it)}" },
                entry.p95Ms?.let { "p95 ${formatSeconds(it)}" },
            ).joinToString(" · ").let { if (it.isEmpty()) "" else " · $it" }
            usageBox.addView(
                Ui.text(
                    this,
                    "${names[entry.providerId] ?: entry.providerId} · ${entry.model} — " +
                        "${entry.requests} req (${entry.successes} ok / ${entry.failures} failed)$tokens$latency",
                    12f,
                    Ui.muted,
                ).apply { setPadding(0, Ui.dp(this, 2), 0, Ui.dp(this, 2)) },
            )
        }
        if (stats.size > MAX_USAGE_ROWS) {
            usageBox.addView(Ui.text(this, "+ ${stats.size - MAX_USAGE_ROWS} more targets", 12f, Ui.faint))
        }
        usageBox.addView(Ui.button(this, "Clear usage").apply {
            setOnClickListener {
                UsageStore.tracker(this@SettingsActivity).clear()
                onResume()
            }
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = Ui.dp(this@SettingsActivity, 8) })
    }

    private fun formatSeconds(ms: Long): String =
        String.format(java.util.Locale.US, "%.1f s", ms / 1000.0)

    private fun renderLocalEndpoint(settings: GatewaySettings) {
        localEnabled.isChecked = settings.localEndpointEnabled
        localPort.setText(settings.localEndpointPort.toString())
        val token = LocalEndpointTokenStore(this).current()
        localToken.text = if (token.isBlank()) {
            "No token yet — saving with the endpoint on creates one."
        } else {
            "Bearer token: $token"
        }
        localStatus.text = when {
            LocalEndpointManager.lastError != null -> "✕ ${LocalEndpointManager.lastError}"
            LocalEndpointManager.isRunning ->
                "● Listening on http://127.0.0.1:${settings.localEndpointPort}/v1 (model: kakehashi/auto)"
            settings.localEndpointEnabled -> "○ Enabled but not listening (restart the app or save again)"
            else -> "○ Off"
        }
        localStatus.setTextColor(
            if (LocalEndpointManager.isRunning) Ui.teal else Ui.muted,
        )
    }

    private fun saveLocalEndpoint() {
        val port = localPort.text.toString().toIntOrNull()
        if (port == null || port !in 1024..65535) {
            Toast.makeText(this, "Enter a port between 1024 and 65535", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            if (localEnabled.isChecked) LocalEndpointTokenStore(this).getOrCreate()
            store.saveLocalEndpoint(localEnabled.isChecked, port)
            LocalEndpointManager.sync(this)
            Toast.makeText(this, "Local endpoint saved", Toast.LENGTH_SHORT).show()
            onResume()
        } catch (error: Exception) {
            Toast.makeText(this, error.message ?: "Could not save endpoint", Toast.LENGTH_LONG).show()
        }
    }

    private fun copyLocalToken() {
        val token = LocalEndpointTokenStore(this).current()
        if (token.isBlank()) {
            Toast.makeText(this, "No token yet", Toast.LENGTH_SHORT).show()
            return
        }
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Kakehashi local endpoint token", token))
        Toast.makeText(this, "Token copied", Toast.LENGTH_SHORT).show()
    }

    private fun regenerateLocalToken() {
        LocalEndpointTokenStore(this).regenerate()
        Toast.makeText(this, "New token created; the old one no longer works", Toast.LENGTH_LONG).show()
        onResume()
    }

    private fun addCustom(protocol: Protocol) {
        val provider = store.addCustomProvider(protocol)
        startActivity(Intent(this, ProviderEditActivity::class.java).putExtra(ProviderEditActivity.EXTRA_PROVIDER_ID, provider.id))
    }

    companion object {
        private const val REQUEST_STAGING = 41
        private const val MAX_USAGE_ROWS = 20
        private val STRATEGIES = listOf(RouteStrategy.SINGLE, RouteStrategy.FALLBACK, RouteStrategy.FASTEST, RouteStrategy.ROUND_ROBIN)
        private val STRATEGY_LABELS = listOf("Single provider (no cycling)", "Priority failover", "Fastest first + failover", "Round robin + failover")
    }
}
