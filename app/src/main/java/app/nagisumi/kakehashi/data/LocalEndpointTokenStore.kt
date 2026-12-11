package app.nagisumi.kakehashi.data

import android.content.Context
import android.util.Base64
import app.nagisumi.kakehashi.integration.LocalEndpointAuth
import java.security.SecureRandom

/**
 * The local endpoint's bearer token. Generated on device, kept in the same
 * Keystore-encrypted store as provider keys, shown only in Settings so the
 * user can copy it into the paired app. Regenerating revokes the old token.
 * It is not tied to a package/certificate identity because loopback HTTP
 * cannot verify one; see LocalGatewayHandler and docs/LOCAL_ENDPOINT.md.
 */
class LocalEndpointTokenStore(context: Context) {
    private val secrets = SecretStore(context)

    fun current(): String = secrets.get(KEY)

    /** Returns the existing token, creating one on first use. */
    @Synchronized
    fun getOrCreate(): String = current().ifBlank { regenerate() }

    @Synchronized
    fun regenerate(): String {
        val bytes = ByteArray(TOKEN_BYTES)
        SecureRandom().nextBytes(bytes)
        val token = PREFIX + Base64.encodeToString(
            bytes,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
        )
        secrets.put(KEY, token)
        return token
    }

    fun matches(presented: String?): Boolean = LocalEndpointAuth.matches(presented, current())

    companion object {
        private const val KEY = "local_endpoint_token"
        private const val PREFIX = "kh_"
        private const val TOKEN_BYTES = 32
    }
}
