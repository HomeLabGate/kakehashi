package app.nagisumi.kakehashi.integration

/**
 * Wire contract for companion apps such as Nagisumi. The same values are
 * mirrored in Nagisumi's `:core:contracts` module; both sides pin them with
 * tests so the contract cannot drift silently. See
 * docs/NAGISUMI_INTEGRATION.md for the full protocol.
 */
object KakehashiContract {
    const val PACKAGE_NAME = "app.nagisumi.kakehashi"
    const val SERVICE_ACTION = "app.nagisumi.kakehashi.action.INTEGRATION"
    const val PAIR_ACTION = "app.nagisumi.kakehashi.action.PAIR"
    const val PROTOCOL_VERSION = 1

    /** Messenger message types. */
    const val MSG_REQUEST = 1
    const val MSG_RESPONSE = 2
    const val MSG_CANCEL = 3

    /** Bundle key holding the JSON payload string. */
    const val KEY_PAYLOAD = "payload"

    /** Pairing intent extra: requested capability wire names (StringArrayList). */
    const val EXTRA_CAPABILITIES = "app.nagisumi.kakehashi.extra.CAPABILITIES"

    const val MAX_CHAT_INPUT_CHARS = 32_000
    const val MAX_REWRITE_INPUT_CHARS = 8_000
    const val MAX_IN_FLIGHT_PER_CALLER = 1
}

/**
 * The only capabilities an external caller can ever be granted in protocol
 * v1. Workspace and web tools are deliberately absent: tool use stays an
 * in-app, user-visible activity.
 */
enum class IntegrationCapability(val wireName: String) {
    STATUS("status"),
    CHAT("chat"),
    REWRITE("rewrite"),
    ;

    companion object {
        fun fromWireName(value: String): IntegrationCapability? =
            entries.firstOrNull { it.wireName == value }
    }
}

/** Typed error codes returned to callers; never raw provider messages. */
enum class IntegrationError(val wireName: String) {
    PAIRING_REQUIRED("PAIRING_REQUIRED"),
    CAPABILITY_DENIED("CAPABILITY_DENIED"),
    UNSUPPORTED_PROTOCOL("UNSUPPORTED_PROTOCOL"),
    INVALID_REQUEST("INVALID_REQUEST"),
    TOO_LARGE("TOO_LARGE"),
    RATE_LIMITED("RATE_LIMITED"),
    NO_PROVIDER("NO_PROVIDER"),
    PROVIDER_ERROR("PROVIDER_ERROR"),
    TIMEOUT("TIMEOUT"),
    CANCELLED("CANCELLED"),

    /** Capability is granted but not wired to a provider yet (Phase 1a). */
    NOT_IMPLEMENTED("NOT_IMPLEMENTED"),
}

/** Rewrite styles, named to match Nagisumi's RewriteStyle enum. */
enum class IntegrationRewriteStyle(val wireName: String) {
    FIX("FIX"),
    SHORTER("SHORTER"),
    FORMAL("FORMAL"),
    FRIENDLY("FRIENDLY"),
    LIST("LIST"),
    CUSTOM("CUSTOM"),
    ;

    companion object {
        fun fromWireName(value: String): IntegrationRewriteStyle? =
            entries.firstOrNull { it.wireName == value }
    }
}
