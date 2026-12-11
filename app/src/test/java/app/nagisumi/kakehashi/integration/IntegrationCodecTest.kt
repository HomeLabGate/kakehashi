package app.nagisumi.kakehashi.integration

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IntegrationCodecTest {
    private val requestId = "123e4567-e89b-12d3-a456-426614174000"

    @Test
    fun parsesStatusRequest() {
        val parsed = IntegrationCodec.parseRequest(
            """{"protocolVersion":1,"requestId":"$requestId","capability":"status"}""",
        )
        assertNull(parsed.error)
        assertEquals(IntegrationCapability.STATUS, parsed.request?.capability)
        assertEquals(requestId, parsed.requestId)
    }

    @Test
    fun parsesRewriteRequest() {
        val parsed = IntegrationCodec.parseRequest(
            """{"protocolVersion":1,"requestId":"$requestId",""" +
                """"capability":"rewrite","text":"hi","style":"FIX"}""",
        )
        assertNull(parsed.error)
        assertEquals("hi", parsed.request?.inputText)
        assertEquals(IntegrationRewriteStyle.FIX, parsed.request?.rewriteStyle)
    }

    @Test
    fun rejectsUnknownCapabilityAndBadJson() {
        val tools = IntegrationCodec.parseRequest(
            """{"protocolVersion":1,"requestId":"$requestId","capability":"tools"}""",
        )
        assertEquals(IntegrationError.INVALID_REQUEST, tools.error)
        assertEquals(requestId, tools.requestId)
        assertEquals(
            IntegrationError.INVALID_REQUEST,
            IntegrationCodec.parseRequest("not json").error,
        )
        assertEquals(
            IntegrationError.INVALID_REQUEST,
            IntegrationCodec.parseRequest(null).error,
        )
    }

    @Test
    fun rejectsUnknownRewriteStyle() {
        val parsed = IntegrationCodec.parseRequest(
            """{"protocolVersion":1,"requestId":"$requestId",""" +
                """"capability":"rewrite","text":"hi","style":"POETIC"}""",
        )
        assertEquals(IntegrationError.INVALID_REQUEST, parsed.error)
    }

    @Test
    fun encodesTypedError() {
        val json = JSONObject(
            IntegrationCodec.encodeError(
                requestId,
                IntegrationError.PAIRING_REQUIRED,
            ),
        )
        assertEquals(1, json.getInt("protocolVersion"))
        assertEquals(requestId, json.getString("requestId"))
        assertEquals(false, json.getBoolean("ok"))
        assertEquals("PAIRING_REQUIRED", json.getString("error"))
    }

    @Test
    fun encodesStatusWithoutProviderDetails() {
        val payload = IntegrationCodec.encodeStatus(
            requestId = requestId,
            paired = true,
            capabilities = setOf(
                IntegrationCapability.STATUS,
                IntegrationCapability.CHAT,
            ),
            providerConfigured = true,
        )
        val json = JSONObject(payload)
        assertTrue(json.getBoolean("ok"))
        assertTrue(json.getBoolean("paired"))
        assertTrue(json.getBoolean("providerConfigured"))
        assertEquals(2, json.getJSONArray("capabilities").length())
        assertTrue(!payload.contains("apiKey"))
        assertTrue(!payload.contains("baseUrl"))
    }

    @Test
    fun mapsPolicyDecisionsToErrors() {
        assertNull(IntegrationCodec.errorFor(PolicyDecision.ALLOW))
        assertEquals(
            IntegrationError.CAPABILITY_DENIED,
            IntegrationCodec.errorFor(PolicyDecision.CAPABILITY_DENIED),
        )
        assertEquals(
            IntegrationError.TOO_LARGE,
            IntegrationCodec.errorFor(PolicyDecision.TOO_LARGE),
        )
    }
}
