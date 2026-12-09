package app.nagisumi.kakehashi.oauth

import java.math.BigInteger
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

data class IdTokenClaims(
    val subject: String,
    val email: String,
    val emailVerified: Boolean,
)

/**
 * Validates a ChatGPT ID token: RS256 signature against the published JWKS
 * (platform crypto only), issuer, audience (issued client id), expiry, and
 * nonce. Throws IllegalStateException with a safe message on any failure.
 */
object IdTokenValidator {
    fun validate(
        idToken: String,
        jwksJson: String,
        expectedAudience: String,
        expectedNonce: String?,
        nowEpochSeconds: Long,
    ): IdTokenClaims {
        val parts = idToken.split('.')
        require(parts.size == 3) { "Malformed ID token" }
        val header = JSONObject(String(decode(parts[0]), Charsets.UTF_8))
        require(header.optString("alg") == "RS256") { "Unexpected ID token algorithm" }
        val kid = header.optString("kid")
        val keys = JSONObject(jwksJson).optJSONArray("keys") ?: JSONArray()
        var verified = false
        for (index in 0 until keys.length()) {
            val key = keys.optJSONObject(index) ?: continue
            if (kid.isNotBlank() && key.optString("kid") != kid) continue
            if (key.optString("kty") != "RSA") continue
            val modulus = BigInteger(1, decode(key.getString("n")))
            val exponent = BigInteger(1, decode(key.getString("e")))
            val publicKey = KeyFactory.getInstance("RSA")
                .generatePublic(RSAPublicKeySpec(modulus, exponent))
            val signature = Signature.getInstance("SHA256withRSA")
            signature.initVerify(publicKey)
            signature.update("${parts[0]}.${parts[1]}".toByteArray(Charsets.US_ASCII))
            if (signature.verify(decode(parts[2]))) {
                verified = true
                break
            }
        }
        require(verified) { "ID token signature verification failed" }

        val claims = JSONObject(String(decode(parts[1]), Charsets.UTF_8))
        require(claims.optString("iss") == Pkce.CHATGPT_ISSUER) { "Unexpected ID token issuer" }
        val audiences = when (val aud = claims.opt("aud")) {
            is JSONArray -> (0 until aud.length()).map { aud.optString(it) }
            is String -> listOf(aud)
            else -> emptyList()
        }
        require(expectedAudience in audiences) { "ID token audience mismatch" }
        require(claims.optLong("exp") > nowEpochSeconds - 5) { "ID token expired" }
        if (!expectedNonce.isNullOrBlank()) {
            require(claims.optString("nonce") == expectedNonce) { "ID token nonce mismatch" }
        }
        val subject = claims.optString("sub")
        require(subject.isNotBlank()) { "ID token has no subject" }
        return IdTokenClaims(
            subject = subject,
            email = claims.optString("email"),
            emailVerified = claims.optBoolean("email_verified", false),
        )
    }

    private fun decode(value: String): ByteArray =
        Base64.getUrlDecoder().decode(value)
}
