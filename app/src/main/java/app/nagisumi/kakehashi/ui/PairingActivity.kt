package app.nagisumi.kakehashi.ui

import android.app.Activity
import android.os.Bundle
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import app.nagisumi.kakehashi.integration.ApprovedCallerStore
import app.nagisumi.kakehashi.integration.CallerIdentityResolver
import app.nagisumi.kakehashi.integration.IntegrationCapability
import app.nagisumi.kakehashi.integration.KakehashiContract

/**
 * Pairing screen for companion apps. The requesting package comes only from
 * getCallingPackage(), which Android sets when the caller used
 * startActivityForResult; intent extras are never trusted for identity.
 * Requested capabilities come from an extra, but they are shown to the user
 * and only what is shown can be granted.
 */
class PairingActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = Ui.column(this).apply {
            setPadding(Ui.dp(this, 18), Ui.dp(this, 14), Ui.dp(this, 18), Ui.dp(this, 28))
        }
        root.addView(Ui.text(this, "Pair an app", 27f, bold = true))

        val callingPackage = callingPackage
        val cert = callingPackage?.let {
            CallerIdentityResolver.certSha256(this, it)
        }
        if (callingPackage.isNullOrBlank() || cert == null) {
            root.addView(
                Ui.text(
                    this,
                    "Kakehashi could not identify the requesting app, so " +
                        "pairing is unavailable. Open pairing from the app " +
                        "that wants access.",
                    15f,
                    Ui.muted,
                ).apply { setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 18)) },
            )
            root.addView(
                Ui.button(this, "Close").apply {
                    setOnClickListener {
                        setResult(RESULT_CANCELED)
                        finish()
                    }
                },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT),
            )
            val scroll = ScrollView(this).apply { addView(root) }
            setContentView(scroll)
            Ui.applyInsets(this, scroll)
            return
        }

        val requested = requestedCapabilities()
        val store = ApprovedCallerStore(this)
        val existing = store.find(callingPackage, cert)

        root.addView(
            Ui.text(
                this,
                "This app is asking to use Kakehashi. Approving lets it " +
                    "spend your provider quota for the capabilities below. " +
                    "API keys never leave Kakehashi, and you can revoke " +
                    "access in Settings at any time.",
                15f,
                Ui.muted,
            ).apply { setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 18)) },
        )
        val card = Ui.card(this)
        card.addView(Ui.text(this, callingPackage, 17f, bold = true))
        card.addView(
            Ui.text(
                this,
                "Signing certificate SHA-256:\n" +
                    CallerIdentityResolver.formatFingerprint(cert),
                12f,
                Ui.muted,
            ).apply { setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 10)) },
        )
        card.addView(Ui.text(this, "Requested capabilities", 15f, bold = true))
        requested.sortedBy { it.wireName }.forEach { capability ->
            card.addView(
                Ui.text(this, "• ${capability.wireName}", 15f)
                    .apply { setPadding(0, Ui.dp(this, 4), 0, 0) },
            )
        }
        if (existing != null) {
            card.addView(
                Ui.text(
                    this,
                    "Already paired. Approving replaces its capabilities " +
                        "with the list above.",
                    13f,
                    Ui.muted,
                ).apply { setPadding(0, Ui.dp(this, 10), 0, 0) },
            )
        }
        root.addView(card)

        root.addView(
            Ui.button(this, "Approve", true).apply {
                setOnClickListener {
                    val record = store.approve(callingPackage, cert, requested)
                    if (record == null) {
                        Toast.makeText(
                            this@PairingActivity,
                            "Pairing failed",
                            Toast.LENGTH_SHORT,
                        ).show()
                        setResult(RESULT_CANCELED)
                    } else {
                        Toast.makeText(
                            this@PairingActivity,
                            "Paired $callingPackage",
                            Toast.LENGTH_SHORT,
                        ).show()
                        setResult(RESULT_OK)
                    }
                    finish()
                }
            },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                .apply { topMargin = Ui.dp(this@PairingActivity, 18) },
        )
        root.addView(
            Ui.button(this, "Deny").apply {
                setOnClickListener {
                    setResult(RESULT_CANCELED)
                    finish()
                }
            },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                .apply { topMargin = Ui.dp(this@PairingActivity, 10) },
        )
        val scroll = ScrollView(this).apply { addView(root) }
        setContentView(scroll)
        Ui.applyInsets(this, scroll)
    }

    private fun requestedCapabilities(): Set<IntegrationCapability> {
        val names = intent?.getStringArrayListExtra(
            KakehashiContract.EXTRA_CAPABILITIES,
        )
        val parsed = names
            ?.mapNotNull { IntegrationCapability.fromWireName(it) }
            ?.toSet()
            .orEmpty()
        // No explicit request means the least privilege: status only.
        return parsed.ifEmpty { setOf(IntegrationCapability.STATUS) }
    }
}
