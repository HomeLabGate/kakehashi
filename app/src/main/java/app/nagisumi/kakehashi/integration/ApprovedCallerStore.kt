package app.nagisumi.kakehashi.integration

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** An approved caller plus pairing metadata shown in settings. */
data class ApprovedCallerRecord(
    val caller: ApprovedCaller,
    val approvedAtMillis: Long,
    val lastUsedAtMillis: Long = 0L,
)

/** Pure JSON codec for approved callers; unit-testable without Android. */
object ApprovedCallerCodec {
    fun encode(records: List<ApprovedCallerRecord>): String {
        val array = JSONArray()
        records.forEach { record ->
            val capabilities = JSONArray()
            record.caller.capabilities
                .sortedBy { it.wireName }
                .forEach { capabilities.put(it.wireName) }
            array.put(
                JSONObject()
                    .put("packageName", record.caller.packageName)
                    .put("certSha256", record.caller.certSha256)
                    .put("capabilities", capabilities)
                    .put("approvedAtMillis", record.approvedAtMillis)
                    .put("lastUsedAtMillis", record.lastUsedAtMillis),
            )
        }
        return array.toString()
    }

    fun decode(serialized: String?): List<ApprovedCallerRecord> {
        if (serialized.isNullOrBlank()) return emptyList()
        return try {
            val array = JSONArray(serialized)
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.getJSONObject(index)
                    val packageName = item.optString("packageName")
                    val cert = IntegrationPolicy.normalizeCertSha256(
                        item.optString("certSha256"),
                    )
                    if (packageName.isBlank() || cert == null) continue
                    val capabilityArray = item.optJSONArray("capabilities")
                    val capabilities = buildSet {
                        if (capabilityArray != null) {
                            for (i in 0 until capabilityArray.length()) {
                                IntegrationCapability
                                    .fromWireName(capabilityArray.optString(i))
                                    ?.let(::add)
                            }
                        }
                    }
                    if (capabilities.isEmpty()) continue
                    add(
                        ApprovedCallerRecord(
                            caller = ApprovedCaller(packageName, cert, capabilities),
                            approvedAtMillis = item.optLong("approvedAtMillis"),
                            lastUsedAtMillis = item.optLong("lastUsedAtMillis"),
                        ),
                    )
                }
            }
        } catch (error: Exception) {
            emptyList()
        }
    }
}

/**
 * Revocable approved-caller store. Approvals live in app-private
 * preferences; they contain no secrets, only package names, certificate
 * fingerprints, and granted capabilities.
 */
class ApprovedCallerStore(context: Context) {
    private val preferences =
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun records(): List<ApprovedCallerRecord> =
        ApprovedCallerCodec.decode(preferences.getString(KEY_CALLERS, null))

    @Synchronized
    fun approvedCallers(): List<ApprovedCaller> = records().map { it.caller }

    @Synchronized
    fun find(packageName: String, certSha256: String): ApprovedCallerRecord? {
        val cert = IntegrationPolicy.normalizeCertSha256(certSha256) ?: return null
        return records().firstOrNull {
            it.caller.packageName == packageName && it.caller.certSha256 == cert
        }
    }

    /** Approves or replaces the grant for one package + certificate. */
    @Synchronized
    fun approve(
        packageName: String,
        certSha256: String,
        capabilities: Set<IntegrationCapability>,
        nowMillis: Long = System.currentTimeMillis(),
    ): ApprovedCallerRecord? {
        val cert = IntegrationPolicy.normalizeCertSha256(certSha256) ?: return null
        if (packageName.isBlank() || capabilities.isEmpty()) return null
        val existing = find(packageName, cert)
        val record = ApprovedCallerRecord(
            caller = ApprovedCaller(packageName, cert, capabilities),
            approvedAtMillis = existing?.approvedAtMillis ?: nowMillis,
            lastUsedAtMillis = existing?.lastUsedAtMillis ?: 0L,
        )
        write(records().filterNot {
            it.caller.packageName == packageName && it.caller.certSha256 == cert
        } + record)
        return record
    }

    @Synchronized
    fun revoke(packageName: String, certSha256: String) {
        val cert = IntegrationPolicy.normalizeCertSha256(certSha256) ?: return
        write(records().filterNot {
            it.caller.packageName == packageName && it.caller.certSha256 == cert
        })
    }

    @Synchronized
    fun touch(
        packageName: String,
        certSha256: String,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        val cert = IntegrationPolicy.normalizeCertSha256(certSha256) ?: return
        write(records().map { record ->
            if (record.caller.packageName == packageName &&
                record.caller.certSha256 == cert
            ) {
                record.copy(lastUsedAtMillis = nowMillis)
            } else {
                record
            }
        })
    }

    private fun write(records: List<ApprovedCallerRecord>) {
        preferences.edit()
            .putString(KEY_CALLERS, ApprovedCallerCodec.encode(records))
            .apply()
    }

    companion object {
        private const val PREFERENCES_NAME = "integration_callers"
        private const val KEY_CALLERS = "approved_callers"
    }
}
