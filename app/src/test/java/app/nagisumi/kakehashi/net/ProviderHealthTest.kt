package app.nagisumi.kakehashi.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderHealthTest {
    private var now = 0L
    private val health = ProviderHealth { now }

    @Test fun `latency is a moving average`() {
        health.recordSuccess("p", 1_000)
        health.recordSuccess("p", 2_000)
        assertEquals(1_300L, health.snapshot("p")!!.avgLatencyMs)
        assertEquals(2_000L, health.snapshot("p")!!.lastLatencyMs)
    }

    @Test fun `cooldown doubles per consecutive failure and success clears it`() {
        health.recordFailure("p", "x", 10_000)
        assertEquals(10_000L, health.cooldownRemainingMs("p"))
        health.recordFailure("p", "x", 10_000)
        assertEquals(20_000L, health.cooldownRemainingMs("p"))
        repeat(5) { health.recordFailure("p", "x", 10_000) }
        assertEquals(80_000L, health.cooldownRemainingMs("p"))
        health.recordSuccess("p", 100)
        assertFalse(health.isCoolingDown("p"))
        assertEquals(0, health.snapshot("p")!!.consecutiveFailures)
    }

    @Test fun `zero cooldown never skips`() {
        health.recordFailure("p", "x", 0)
        assertFalse(health.isCoolingDown("p"))
        assertTrue(health.snapshot("p")!!.lastError == "x")
    }
}
