package app.nagisumi.kakehashi.net

import app.nagisumi.kakehashi.data.GatewaySettings
import app.nagisumi.kakehashi.data.Protocol
import app.nagisumi.kakehashi.data.ProviderConfig
import app.nagisumi.kakehashi.data.ProxyConfig
import app.nagisumi.kakehashi.data.RouteStrategy
import app.nagisumi.kakehashi.data.RouteTarget
import app.nagisumi.kakehashi.data.RouteTimeouts
import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Combo routing, error classification in the router, and health probes. */
class ComboRoutingTest {
    private var now = 1_000_000L
    private val clock = { now }

    private fun provider(id: String, model: String = "m-$id", enabled: Boolean = true) =
        ProviderConfig(id, id, Protocol.OPENAI, "https://example.test", model = model, enabled = enabled)

    private fun settings(
        strategy: RouteStrategy,
        providers: List<ProviderConfig>,
        combo: List<RouteTarget> = emptyList(),
        single: String = "",
    ) = GatewaySettings(
        providers, strategy, ProxyConfig(), single,
        RouteTimeouts(cooldownMs = 60_000), combo = combo,
    )

    /** Fake transport failing per (provider, model) with a chosen error. */
    private inner class Fake(
        val errors: Map<Pair<String, String>, Exception> = emptyMap(),
    ) : ChatTransport {
        val attempts = mutableListOf<Pair<String, String>>()
        override fun send(
            config: ProviderConfig,
            messages: List<GatewayMessage>,
            tools: List<ToolDefinition>,
            proxy: ProxyConfig,
            timeouts: RouteTimeouts,
        ): GatewayReply {
            attempts.add(config.id to config.model)
            now += 10
            errors[config.id to config.model]?.let { throw it }
            return GatewayReply(
                GatewayMessage("assistant", "ok"),
                config.id,
                JSONObject(
                    """{"model":"${config.model}","usage":{"prompt_tokens":3,"completion_tokens":2,"total_tokens":5}}""",
                ),
            )
        }
    }

    private fun router(
        fake: Fake,
        health: ProviderHealth = ProviderHealth(clock),
        usage: UsageTracker = UsageTracker(),
    ) = GatewayRouter(fake, RateLimiter(clock) { now += it }, health, clock, usage)

    private val hi = listOf(GatewayMessage("user", "hi"))

    @Test fun `combo fails over across models on one provider`() {
        val aggregator = provider("agg", model = "default")
        val combo = listOf(
            RouteTarget("agg", "vendor/one"),
            RouteTarget("agg", "vendor/two"),
            RouteTarget("agg", "vendor/three"),
        )
        val fake = Fake(
            errors = mapOf(
                ("agg" to "vendor/one") to ProviderHttpException(404, "model not found"),
                ("agg" to "vendor/two") to ProviderHttpException(503, "down"),
            ),
        )
        val reply = router(fake).send(
            settings(RouteStrategy.FALLBACK, listOf(aggregator), combo), hi, emptyList(),
        )
        assertEquals("vendor/three", reply.model)
        assertEquals(
            listOf("agg" to "vendor/one", "agg" to "vendor/two", "agg" to "vendor/three"),
            fake.attempts,
        )
    }

    @Test fun `combo overrides enabled providers and drops deleted ones`() {
        val a = provider("a")
        val b = provider("b")
        val combo = listOf(RouteTarget("gone", "x"), RouteTarget("b", "special"))
        val plan = router(Fake()).plan(settings(RouteStrategy.FALLBACK, listOf(a, b), combo))
        assertEquals(listOf("b" to "special"), plan.map { it.id to it.model })
    }

    @Test fun `single mode is a combo of one`() {
        val a = provider("a")
        val b = provider("b")
        val combo = listOf(RouteTarget("b", "chosen"), RouteTarget("a", "other"))
        val fake = Fake(errors = mapOf(("b" to "chosen") to ProviderHttpException(500, "boom")))
        try {
            router(fake).send(settings(RouteStrategy.SINGLE, listOf(a, b), combo), hi, emptyList())
            fail("expected failure")
        } catch (error: IOException) {
            assertTrue(error.message!!.contains("Single mode"))
        }
        assertEquals(listOf("b" to "chosen"), fake.attempts)
    }

    @Test fun `400 stops immediately without trying the next target or cooling down`() {
        val health = ProviderHealth(clock)
        val fake = Fake(
            errors = mapOf(("a" to "m-a") to ProviderHttpException(400, "bad request")),
        )
        try {
            router(fake, health).send(
                settings(RouteStrategy.FALLBACK, listOf(provider("a"), provider("b"))),
                hi, emptyList(),
            )
            fail("expected failure")
        } catch (error: IOException) {
            assertTrue(error.message!!.contains("no failover"))
        }
        assertEquals(listOf("a" to "m-a"), fake.attempts)
        assertFalse(health.isCoolingDown(RouteTarget("a", "m-a").key))
    }

    @Test fun `422 also stops, 401 fails over`() {
        val fake422 = Fake(errors = mapOf(("a" to "m-a") to ProviderHttpException(422, "invalid")))
        try {
            router(fake422).send(
                settings(RouteStrategy.FALLBACK, listOf(provider("a"), provider("b"))),
                hi, emptyList(),
            )
            fail("expected failure")
        } catch (error: IOException) {
            assertTrue(error.message!!.contains("no failover"))
        }
        assertEquals(1, fake422.attempts.size)

        val fake401 = Fake(errors = mapOf(("a" to "m-a") to ProviderHttpException(401, "bad key")))
        val reply = router(fake401).send(
            settings(RouteStrategy.FALLBACK, listOf(provider("a"), provider("b"))),
            hi, emptyList(),
        )
        assertEquals("b", reply.providerId)
    }

    @Test fun `429 retry-after becomes the exact cooldown for that model only`() {
        val health = ProviderHealth(clock)
        val agg = provider("agg", model = "default")
        val combo = listOf(RouteTarget("agg", "one"), RouteTarget("agg", "two"))
        val fake = Fake(
            errors = mapOf(
                ("agg" to "one") to ProviderHttpException(429, "slow down", retryAfterMs = 45_000),
            ),
        )
        val r = router(fake, health)
        val s = settings(RouteStrategy.FALLBACK, listOf(agg), combo)
        r.send(s, hi, emptyList())
        // Exact server wait, not the configured 60 s and not doubled
        // (minus the fake transport's 10 ms for the successful attempt).
        assertEquals(44_990L, health.cooldownRemainingMs(RouteTarget("agg", "one").key))
        // The provider's other model is not benched, and ordering puts it first.
        assertFalse(health.isCoolingDown(RouteTarget("agg", "two").key))
        assertEquals(listOf("two", "one"), r.plan(s).map { it.model })
        // After the wait the combo order is restored.
        now += 45_001
        assertEquals(listOf("one", "two"), r.plan(s).map { it.model })
    }

    @Test fun `usage is recorded for successes and failures`() {
        val usage = UsageTracker()
        val fake = Fake(errors = mapOf(("a" to "m-a") to ProviderHttpException(500, "boom")))
        router(fake, usage = usage).send(
            settings(RouteStrategy.FALLBACK, listOf(provider("a"), provider("b"))),
            hi, emptyList(),
        )
        val byProvider = usage.snapshot().associateBy { it.providerId }
        assertEquals(1L, byProvider.getValue("a").failures)
        assertEquals(1L, byProvider.getValue("b").successes)
        assertEquals(5L, byProvider.getValue("b").totalTokens)
    }

    @Test fun `health probe feeds provider health and skips chatgpt oauth`() {
        val health = ProviderHealth(clock)
        val probed = mutableListOf<String>()
        val checker = HealthChecker(
            probe = { provider, _ ->
                probed.add(provider.id)
                if (provider.id == "down") {
                    throw ProviderHttpException(503, "unavailable")
                }
            },
            health = health,
            clock = clock,
        )
        val oauth = provider("chatgpt").copy(
            authType = app.nagisumi.kakehashi.data.AuthType.CHATGPT_OAUTH,
        )
        val s = settings(
            RouteStrategy.FALLBACK,
            listOf(provider("up"), provider("down"), oauth, provider("off", enabled = false)),
        ).copy(healthCheckMinutes = 5)
        val results = checker.probeAll(s)
        assertEquals(listOf("up", "down"), probed) // oauth + disabled skipped
        assertTrue(results.first { it.providerId == "chatgpt" }.skipped)
        assertFalse(health.isCoolingDown("up"))
        assertTrue(health.isCoolingDown("down"))
        // Cooldown runs until roughly the next probe.
        assertEquals(5 * 60_000L, health.cooldownRemainingMs("down"))
        // A later successful probe clears it.
        val recovering = HealthChecker(probe = { _, _ -> }, health = health, clock = clock)
        recovering.probeOne(provider("down"), s)
        assertFalse(health.isCoolingDown("down"))
    }

    @Test fun `health probe does not bench a provider without a models endpoint`() {
        val health = ProviderHealth(clock)
        val checker = HealthChecker(
            probe = { _, _ -> throw ProviderHttpException(404, "no such route") },
            health = health,
            clock = clock,
        )
        val s = settings(RouteStrategy.FALLBACK, listOf(provider("a")))
        checker.probeAll(s)
        assertFalse(health.isCoolingDown("a"))
    }

    @Test fun `health probe honours retry-after`() {
        val health = ProviderHealth(clock)
        val checker = HealthChecker(
            probe = { _, _ -> throw ProviderHttpException(429, "slow", retryAfterMs = 12_000) },
            health = health,
            clock = clock,
        )
        val s = settings(RouteStrategy.FALLBACK, listOf(provider("a"))).copy(healthCheckMinutes = 5)
        checker.probeAll(s)
        assertEquals(12_000L, health.cooldownRemainingMs("a"))
    }

    @Test fun `background health checks are off by default`() {
        assertEquals(0, GatewaySettings.DEFAULT_HEALTH_CHECK_MINUTES)
        assertEquals(0, settings(RouteStrategy.FALLBACK, listOf(provider("a"))).healthCheckMinutes)
    }
}
