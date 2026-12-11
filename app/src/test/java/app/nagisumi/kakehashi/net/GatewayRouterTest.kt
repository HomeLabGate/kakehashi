package app.nagisumi.kakehashi.net

import app.nagisumi.kakehashi.data.GatewaySettings
import app.nagisumi.kakehashi.data.Protocol
import app.nagisumi.kakehashi.data.ProviderConfig
import app.nagisumi.kakehashi.data.ProxyConfig
import app.nagisumi.kakehashi.data.RouteStrategy
import app.nagisumi.kakehashi.data.RouteTimeouts
import java.io.IOException
import java.net.SocketTimeoutException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class GatewayRouterTest {
    private var now = 1_000_000L
    private val clock = { now }

    private fun provider(id: String, enabled: Boolean = true) =
        ProviderConfig(id, id, Protocol.OPENAI, "https://example.test", model = "m-$id", enabled = enabled)

    private fun settings(strategy: RouteStrategy, vararg providers: ProviderConfig, single: String = "") =
        GatewaySettings(providers.toList(), strategy, ProxyConfig(), single, RouteTimeouts(cooldownMs = 60_000))

    /** Fake transport: ids in [failing] throw, [latency] advances the fake clock. */
    private inner class Fake(
        val failing: Set<String> = emptySet(),
        val latency: Map<String, Long> = emptyMap(),
        val error: (String) -> Exception = { IOException("unavailable") },
    ) : ChatTransport {
        val attempts = mutableListOf<String>()
        var lastTimeouts: RouteTimeouts? = null
        override fun send(config: ProviderConfig, messages: List<GatewayMessage>, tools: List<ToolDefinition>, proxy: ProxyConfig, timeouts: RouteTimeouts): GatewayReply {
            attempts.add(config.id)
            lastTimeouts = timeouts
            now += latency[config.id] ?: 10
            if (config.id in failing) throw error(config.id)
            return GatewayReply(GatewayMessage("assistant", "ok"), config.id, JSONObject())
        }
    }

    private fun router(fake: Fake, health: ProviderHealth = ProviderHealth(clock)) =
        GatewayRouter(fake, RateLimiter(clock) { now += it }, health, clock)

    private val hi = listOf(GatewayMessage("user", "hi"))

    @Test fun `fallback fails over in order`() {
        val fake = Fake(failing = setOf("first"))
        val reply = router(fake).send(settings(RouteStrategy.FALLBACK, provider("first"), provider("second")), hi, emptyList())
        assertEquals("second", reply.providerId)
        assertEquals(listOf("first", "second"), fake.attempts)
    }

    @Test fun `round robin rotates starting provider`() {
        val fake = Fake()
        val r = router(fake)
        repeat(2) { r.send(settings(RouteStrategy.ROUND_ROBIN, provider("a"), provider("b")), hi, emptyList()) }
        assertEquals(listOf("a", "b"), fake.attempts)
    }

    @Test fun `single uses only the chosen provider and never cycles`() {
        val fake = Fake()
        val r = router(fake)
        val s = settings(RouteStrategy.SINGLE, provider("a"), provider("b", enabled = false), provider("c"), single = "b")
        repeat(3) { assertEquals("b", r.send(s, hi, emptyList()).providerId) }
        assertEquals(listOf("b", "b", "b"), fake.attempts)
    }

    @Test fun `single reports errors instead of failing over`() {
        val fake = Fake(failing = setOf("b"))
        try {
            router(fake).send(settings(RouteStrategy.SINGLE, provider("a"), provider("b"), single = "b"), hi, emptyList())
            fail("expected failure")
        } catch (error: IOException) {
            assertTrue(error.message!!.contains("Single mode"))
        }
        assertEquals(listOf("b"), fake.attempts)
    }

    @Test fun `single falls back to first enabled when the choice was deleted`() {
        val fake = Fake()
        val reply = router(fake).send(settings(RouteStrategy.SINGLE, provider("a", false), provider("b"), single = "gone"), hi, emptyList())
        assertEquals("b", reply.providerId)
    }

    @Test fun `slow provider times out, fails over, and is skipped while cooling down`() {
        val health = ProviderHealth(clock)
        val fake = Fake(failing = setOf("slow"), error = { SocketTimeoutException("Read timed out") })
        val r = router(fake, health)
        val failovers = mutableListOf<String>()
        val s = settings(RouteStrategy.FALLBACK, provider("slow"), provider("fast"))
        r.send(s, hi, emptyList(), onFailover = { p, reason -> failovers.add("${p.id}: $reason") })
        assertEquals(listOf("slow", "fast"), fake.attempts)
        assertTrue(failovers.single().contains("slow provider"))
        // Health is per (provider, model) target now, so one model cooling
        // down does not bench the provider's other models.
        assertTrue(health.isCoolingDown(app.nagisumi.kakehashi.data.RouteTarget("slow", "m-slow").key))
        // Next request goes straight to the healthy provider.
        fake.attempts.clear()
        r.send(s, hi, emptyList())
        assertEquals(listOf("fast"), fake.attempts)
        // After the cooldown the priority order is restored.
        now += 61_000
        assertEquals(listOf("slow", "fast"), r.plan(s).map { it.id })
    }

    @Test fun `cooling down providers are still tried as a last resort`() {
        val health = ProviderHealth(clock)
        health.recordFailure("a", "boom", 60_000)
        health.recordFailure("b", "boom", 60_000)
        val fake = Fake(failing = setOf("a"))
        val reply = router(fake, health).send(settings(RouteStrategy.FALLBACK, provider("a"), provider("b")), hi, emptyList())
        assertEquals("b", reply.providerId)
        assertFalse(health.isCoolingDown("b"))
    }

    @Test fun `fastest orders by measured latency then untested`() {
        val health = ProviderHealth(clock)
        health.recordSuccess("a", 900)
        health.recordSuccess("b", 200)
        val r = router(Fake(), health)
        assertEquals(listOf("b", "a", "c"), r.plan(settings(RouteStrategy.FASTEST, provider("a"), provider("b"), provider("c"))).map { it.id })
    }

    @Test fun `router records latency and passes timeouts to transport`() {
        val health = ProviderHealth(clock)
        val fake = Fake(latency = mapOf("a" to 1_500))
        val s = settings(RouteStrategy.FALLBACK, provider("a")).copy(timeouts = RouteTimeouts(connectMs = 5_000, responseMs = 20_000))
        router(fake, health).send(s, hi, emptyList())
        assertEquals(1_500L, health.snapshot("a")!!.avgLatencyMs)
        assertEquals(20_000, fake.lastTimeouts!!.responseMs)
    }

    @Test fun `rate limited provider is skipped when another can answer`() {
        val fake = Fake()
        val r = router(fake)
        val limited = provider("a").copy(requestsPerMinute = 1)
        val s = settings(RouteStrategy.FALLBACK, limited, provider("b"))
        r.send(s, hi, emptyList())
        r.send(s, hi, emptyList())
        assertEquals(listOf("a", "b"), fake.attempts)
    }

    @Test fun `cancellation never fails over`() {
        val fake = Fake()
        val cancellation = CallCancellation()
        cancellation.cancel()
        try {
            router(fake).send(
                settings(RouteStrategy.FALLBACK, provider("a"), provider("b")),
                hi, emptyList(), cancellation = cancellation,
            )
            fail("expected cancellation")
        } catch (error: StreamCancelledException) {
            // expected
        }
        assertEquals(emptyList<String>(), fake.attempts)
    }

    @Test fun `first token timeout is described for failover`() {
        val reason = GatewayRouter.describe(
            FirstTokenTimeoutException(30_000),
            RouteTimeouts(firstTokenMs = 30_000),
        )
        assertTrue(reason.contains("no first token within 30s"))
    }

    @Test fun `no enabled providers is an error`() {
        try {
            router(Fake()).send(settings(RouteStrategy.FALLBACK, provider("a", false)), hi, emptyList())
            fail("expected failure")
        } catch (error: IOException) {
            assertTrue(error.message!!.contains("No providers"))
        }
    }
}
