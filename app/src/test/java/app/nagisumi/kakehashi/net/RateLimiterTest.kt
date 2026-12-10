package app.nagisumi.kakehashi.net

import org.junit.Assert.assertEquals
import org.junit.Test

class RateLimiterTest {
    @Test fun `separate providers have separate windows`() {
        var now = 0L
        val sleeps = mutableListOf<Long>()
        val limiter = RateLimiter({ now }, { wait -> sleeps.add(wait); now += wait })
        limiter.acquire("a", 1)
        limiter.acquire("b", 1)
        assertEquals(0, sleeps.size)
        limiter.acquire("a", 1)
        assertEquals(listOf(60_000L), sleeps)
        limiter.acquire("a", 1)
        assertEquals(2, sleeps.size)
        limiter.acquire("b", 1)
        assertEquals(2, sleeps.size)
    }
}
