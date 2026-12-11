package app.nagisumi.kakehashi.integration

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import app.nagisumi.kakehashi.data.ProviderStore

/**
 * Exported bound service for companion apps (protocol v1, Phase 1a).
 *
 * Only `status` is implemented. Chat and rewrite pass the same pairing and
 * policy checks, then return NOT_IMPLEMENTED until Phase 2 wires them to
 * the gateway router with tools disabled. Caller identity comes from
 * Message.sendingUid; nothing in the payload is trusted for identity.
 */
class IntegrationService : Service() {
    private lateinit var callerStore: ApprovedCallerStore
    private lateinit var messenger: Messenger

    override fun onCreate() {
        super.onCreate()
        callerStore = ApprovedCallerStore(this)
        messenger = Messenger(Handler(Looper.getMainLooper()) { message ->
            handle(message)
            true
        })
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    private fun handle(message: Message) {
        if (message.what != KakehashiContract.MSG_REQUEST) {
            // Cancel has nothing to cancel yet: status is synchronous and
            // chat/rewrite are not wired. Unknown types are ignored.
            return
        }
        val payload = message.data?.getString(KakehashiContract.KEY_PAYLOAD)
        val parsed = IntegrationCodec.parseRequest(payload)
        val response = when {
            parsed.error != null || parsed.request == null ->
                IntegrationCodec.encodeError(
                    parsed.requestId,
                    parsed.error ?: IntegrationError.INVALID_REQUEST,
                )
            else -> respond(message.sendingUid, parsed.request)
        }
        reply(message.replyTo, response)
    }

    private fun respond(sendingUid: Int, request: IntegrationRequest): String {
        val approved = callerStore.approvedCallers()
        val identities = CallerIdentityResolver.forUid(this, sendingUid)
        var bestDecision = PolicyDecision.PAIRING_REQUIRED
        var bestIdentity: CallerIdentity? = null
        for (identity in identities) {
            val decision = IntegrationPolicy.evaluate(
                callerPackage = identity.packageName,
                callerCertSha256 = identity.certSha256,
                approvedCallers = approved,
                request = request,
            )
            if (decision == PolicyDecision.ALLOW) {
                bestDecision = decision
                bestIdentity = identity
                break
            }
            // Prefer a specific denial over a generic pairing response when
            // one package behind the UID is known but not granted.
            if (bestDecision == PolicyDecision.PAIRING_REQUIRED &&
                decision != PolicyDecision.PAIRING_REQUIRED
            ) {
                bestDecision = decision
                bestIdentity = identity
            }
        }
        val error = IntegrationCodec.errorFor(bestDecision)
        if (error != null) {
            return IntegrationCodec.encodeError(request.requestId, error)
        }
        val identity = bestIdentity
            ?: return IntegrationCodec.encodeError(
                request.requestId,
                IntegrationError.PAIRING_REQUIRED,
            )
        val cert = identity.certSha256
            ?: return IntegrationCodec.encodeError(
                request.requestId,
                IntegrationError.PAIRING_REQUIRED,
            )
        callerStore.touch(identity.packageName, cert)
        return when (request.capability) {
            IntegrationCapability.STATUS -> {
                val record = callerStore.find(identity.packageName, cert)
                IntegrationCodec.encodeStatus(
                    requestId = request.requestId,
                    paired = record != null,
                    capabilities = record?.caller?.capabilities ?: emptySet(),
                    providerConfigured = providerConfigured(),
                )
            }
            IntegrationCapability.CHAT,
            IntegrationCapability.REWRITE,
            -> IntegrationCodec.encodeError(
                request.requestId,
                IntegrationError.NOT_IMPLEMENTED,
            )
        }
    }

    /** Whether any enabled provider looks usable; names and keys stay here. */
    private fun providerConfigured(): Boolean =
        ProviderStore(this).getSettings().providers.any { provider ->
            provider.enabled &&
                provider.model.isNotBlank() &&
                (provider.baseUrl.startsWith("https://") ||
                    provider.baseUrl.startsWith("http://"))
        }

    private fun reply(replyTo: Messenger?, payload: String) {
        if (replyTo == null) return
        val response = Message.obtain(null, KakehashiContract.MSG_RESPONSE)
        response.data = Bundle().apply {
            putString(KakehashiContract.KEY_PAYLOAD, payload)
        }
        try {
            replyTo.send(response)
        } catch (error: RemoteException) {
            // Caller went away; there is nobody left to inform.
        }
    }
}
