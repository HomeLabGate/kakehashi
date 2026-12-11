package app.nagisumi.kakehashi.integration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ApprovedCallerCodecTest {
    private val cert = "a".repeat(64)

    @Test
    fun roundTripsRecords() {
        val records = listOf(
            ApprovedCallerRecord(
                caller = ApprovedCaller(
                    packageName = "app.nagisumi.home",
                    certSha256 = cert,
                    capabilities = setOf(
                        IntegrationCapability.STATUS,
                        IntegrationCapability.REWRITE,
                    ),
                ),
                approvedAtMillis = 100L,
                lastUsedAtMillis = 200L,
            ),
        )
        assertEquals(records, ApprovedCallerCodec.decode(
            ApprovedCallerCodec.encode(records),
        ))
    }

    @Test
    fun dropsUnknownCapabilitiesAndBadCertificates() {
        val serialized = """
            [
              {"packageName":"app.example","certSha256":"$cert",
               "capabilities":["status","tools"],
               "approvedAtMillis":1,"lastUsedAtMillis":2},
              {"packageName":"app.bad","certSha256":"nope",
               "capabilities":["status"],
               "approvedAtMillis":1,"lastUsedAtMillis":2},
              {"packageName":"app.empty","certSha256":"$cert",
               "capabilities":["tools"],
               "approvedAtMillis":1,"lastUsedAtMillis":2}
            ]
        """.trimIndent()
        val records = ApprovedCallerCodec.decode(serialized)
        assertEquals(1, records.size)
        assertEquals(
            setOf(IntegrationCapability.STATUS),
            records.single().caller.capabilities,
        )
    }

    @Test
    fun corruptDataDecodesToEmpty() {
        assertTrue(ApprovedCallerCodec.decode(null).isEmpty())
        assertTrue(ApprovedCallerCodec.decode("").isEmpty())
        assertTrue(ApprovedCallerCodec.decode("not json").isEmpty())
    }
}
