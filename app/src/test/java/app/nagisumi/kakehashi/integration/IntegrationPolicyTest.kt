package app.nagisumi.kakehashi.integration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IntegrationPolicyTest {
    private val cert = "a".repeat(64)
    private val approved = listOf(
        ApprovedCaller(
            packageName = "app.nagisumi.home",
            certSha256 = cert,
            capabilities = setOf(
                IntegrationCapability.STATUS,
                IntegrationCapability.REWRITE,
            ),
        ),
    )
    private val requestId = "123e4567-e89b-12d3-a456-426614174000"

    private fun request(
        capability: IntegrationCapability = IntegrationCapability.STATUS,
        inputText: String = "",
        style: IntegrationRewriteStyle? = null,
        protocolVersion: Int = KakehashiContract.PROTOCOL_VERSION,
        id: String = requestId,
    ) = IntegrationRequest(protocolVersion, id, capability, inputText, style)

    @Test fun `approved caller may use granted capability`() {
        assertEquals(
            PolicyDecision.ALLOW,
            IntegrationPolicy.evaluate("app.nagisumi.home", cert, approved, request()),
        )
    }

    @Test fun `unknown package must pair`() {
        assertEquals(
            PolicyDecision.PAIRING_REQUIRED,
            IntegrationPolicy.evaluate("com.example.other", cert, approved, request()),
        )
    }

    @Test fun `same package with different certificate must pair`() {
        assertEquals(
            PolicyDecision.PAIRING_REQUIRED,
            IntegrationPolicy.evaluate(
                "app.nagisumi.home",
                "b".repeat(64),
                approved,
                request(),
            ),
        )
    }

    @Test fun `ungranted capability is denied`() {
        assertEquals(
            PolicyDecision.CAPABILITY_DENIED,
            IntegrationPolicy.evaluate(
                "app.nagisumi.home",
                cert,
                approved,
                request(IntegrationCapability.CHAT, inputText = "hello"),
            ),
        )
    }

    @Test fun `unknown protocol version is rejected`() {
        assertEquals(
            PolicyDecision.UNSUPPORTED_PROTOCOL,
            IntegrationPolicy.evaluate(
                "app.nagisumi.home",
                cert,
                approved,
                request(protocolVersion = 99),
            ),
        )
    }

    @Test fun `request id must be a uuid`() {
        assertEquals(
            PolicyDecision.INVALID_REQUEST,
            IntegrationPolicy.evaluate(
                "app.nagisumi.home",
                cert,
                approved,
                request(id = "not-a-uuid"),
            ),
        )
    }

    @Test fun `rewrite requires text and style within limits`() {
        val base = "app.nagisumi.home"
        assertEquals(
            PolicyDecision.INVALID_REQUEST,
            IntegrationPolicy.evaluate(
                base,
                cert,
                approved,
                request(IntegrationCapability.REWRITE, inputText = "hi"),
            ),
        )
        assertEquals(
            PolicyDecision.TOO_LARGE,
            IntegrationPolicy.evaluate(
                base,
                cert,
                approved,
                request(
                    IntegrationCapability.REWRITE,
                    inputText = "x".repeat(KakehashiContract.MAX_REWRITE_INPUT_CHARS + 1),
                    style = IntegrationRewriteStyle.FIX,
                ),
            ),
        )
        assertEquals(
            PolicyDecision.ALLOW,
            IntegrationPolicy.evaluate(
                base,
                cert,
                approved,
                request(
                    IntegrationCapability.REWRITE,
                    inputText = "hi",
                    style = IntegrationRewriteStyle.FIX,
                ),
            ),
        )
    }

    @Test fun `certificate fingerprints normalize separators and case`() {
        val colonized = cert.chunked(2).joinToString(":").uppercase()
        assertEquals(cert, IntegrationPolicy.normalizeCertSha256(colonized))
        assertNull(IntegrationPolicy.normalizeCertSha256("not-a-cert"))
        assertEquals(
            PolicyDecision.ALLOW,
            IntegrationPolicy.evaluate("app.nagisumi.home", colonized, approved, request()),
        )
    }

    @Test fun `tools are not an external capability`() {
        assertNull(IntegrationCapability.fromWireName("tools"))
        assertNull(IntegrationCapability.fromWireName("workspace"))
        assertEquals(
            IntegrationCapability.CHAT,
            IntegrationCapability.fromWireName("chat"),
        )
    }

    @Test fun `contract values are pinned`() {
        assertEquals("app.nagisumi.kakehashi", KakehashiContract.PACKAGE_NAME)
        assertEquals(
            "app.nagisumi.kakehashi.action.INTEGRATION",
            KakehashiContract.SERVICE_ACTION,
        )
        assertEquals("app.nagisumi.kakehashi.action.PAIR", KakehashiContract.PAIR_ACTION)
        assertEquals(1, KakehashiContract.PROTOCOL_VERSION)
        assertEquals(32_000, KakehashiContract.MAX_CHAT_INPUT_CHARS)
        assertEquals(8_000, KakehashiContract.MAX_REWRITE_INPUT_CHARS)
    }
}
