package app.nagisumi.kakehashi.integration

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.security.MessageDigest

/** One package identity behind a calling UID, with its signing fingerprint. */
data class CallerIdentity(
    val packageName: String,
    val certSha256: String?,
)

/**
 * Resolves caller identity from Android, never from request payloads: the
 * service passes Message.sendingUid, the pairing screen passes
 * Activity.getCallingPackage().
 */
object CallerIdentityResolver {
    fun forUid(context: Context, uid: Int): List<CallerIdentity> {
        val packages = context.packageManager.getPackagesForUid(uid)
            ?: return emptyList()
        return packages.map { packageName ->
            CallerIdentity(packageName, certSha256(context, packageName))
        }
    }

    fun certSha256(context: Context, packageName: String): String? = try {
        val signatureBytes: ByteArray? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = context.packageManager.getPackageInfo(
                    packageName,
                    PackageManager.GET_SIGNING_CERTIFICATES,
                )
                info.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
            } else {
                @Suppress("DEPRECATION")
                val info = context.packageManager.getPackageInfo(
                    packageName,
                    PackageManager.GET_SIGNATURES,
                )
                @Suppress("DEPRECATION")
                info.signatures?.firstOrNull()?.toByteArray()
            }
        signatureBytes?.let { bytes ->
            MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { byte -> "%02x".format(byte) }
        }
    } catch (error: Exception) {
        null
    }

    /** Human-readable fingerprint: uppercase hex in colon-separated pairs. */
    fun formatFingerprint(certSha256: String): String =
        certSha256.uppercase().chunked(2).joinToString(":")
}
