package app.nagisumi.kakehashi.integration

/**
 * A caller the user approved in Kakehashi's pairing screen. Approval is
 * bound to the package and its signing-certificate SHA-256 fingerprint, so
 * another app reusing the package name cannot inherit the grant. Debug and
 * release builds have different certificates and pair separately.
 */
data class ApprovedCaller(
    val packageName: String,
    val certSha256: String,
    val capabilities: Set<IntegrationCapability>,
)

/** The parts of an integration request the policy needs to judge it. */
data class IntegrationRequest(
    val protocolVersion: Int,
    val requestId: String,
    val capability: IntegrationCapability,
    val inputText: String = "",
    val rewriteStyle: IntegrationRewriteStyle? = null,
)

enum class PolicyDecision {
    ALLOW,
    PAIRING_REQUIRED,
    CAPABILITY_DENIED,
    UNSUPPORTED_PROTOCOL,
    INVALID_REQUEST,
    TOO_LARGE,
}

/**
 * Pure caller policy for the integration service. The service supplies the
 * calling package and certificate from the Binder calling UID; this object
 * decides, without Android types, so it is unit-testable on the JVM.
 */
object IntegrationPolicy {
    private val uuidPattern = Regex(
        "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-" +
            "[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$",
    )
    private val certPattern = Regex("^[0-9a-f]{64}$")

    /** Lowercase hex without separators, or null if not a SHA-256 digest. */
    fun normalizeCertSha256(value: String): String? {
        val normalized = value.replace(":", "").replace(" ", "").lowercase()
        return normalized.takeIf { certPattern.matches(it) }
    }

    fun evaluate(
        callerPackage: String?,
        callerCertSha256: String?,
        approvedCallers: Collection<ApprovedCaller>,
        request: IntegrationRequest,
    ): PolicyDecision {
        if (request.protocolVersion != KakehashiContract.PROTOCOL_VERSION) {
            return PolicyDecision.UNSUPPORTED_PROTOCOL
        }
        if (!uuidPattern.matches(request.requestId)) {
            return PolicyDecision.INVALID_REQUEST
        }
        val cert = callerCertSha256?.let(::normalizeCertSha256)
        val approved = approvedCallers.firstOrNull { caller ->
            caller.packageName == callerPackage &&
                cert != null &&
                normalizeCertSha256(caller.certSha256) == cert
        } ?: return PolicyDecision.PAIRING_REQUIRED
        if (request.capability !in approved.capabilities) {
            return PolicyDecision.CAPABILITY_DENIED
        }
        return validateInput(request)
    }

    private fun validateInput(request: IntegrationRequest): PolicyDecision =
        when (request.capability) {
            IntegrationCapability.STATUS -> PolicyDecision.ALLOW
            IntegrationCapability.CHAT -> when {
                request.inputText.isBlank() -> PolicyDecision.INVALID_REQUEST
                request.inputText.length > KakehashiContract.MAX_CHAT_INPUT_CHARS ->
                    PolicyDecision.TOO_LARGE
                else -> PolicyDecision.ALLOW
            }
            IntegrationCapability.REWRITE -> when {
                request.inputText.isBlank() -> PolicyDecision.INVALID_REQUEST
                request.rewriteStyle == null -> PolicyDecision.INVALID_REQUEST
                request.inputText.length > KakehashiContract.MAX_REWRITE_INPUT_CHARS ->
                    PolicyDecision.TOO_LARGE
                else -> PolicyDecision.ALLOW
            }
        }
}
