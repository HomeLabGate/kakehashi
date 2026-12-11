package app.nagisumi.kakehashi.net

class RateLimiter(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) },
) {
    private data class Window(var startedAt: Long, var count: Int)
    private val windows = mutableMapOf<String, Window>()

    /** Takes a slot without waiting; false when the provider's minute budget is spent. */
    fun tryAcquire(providerId: String, requestsPerMinute: Int): Boolean {
        require(requestsPerMinute > 0)
        synchronized(windows) {
            val now = clock()
            val window = windows.getOrPut(providerId) { Window(now, 0) }
            if (now - window.startedAt >= 60_000) {
                window.startedAt = now
                window.count = 0
            }
            if (window.count < requestsPerMinute) {
                window.count++
                return true
            }
            return false
        }
    }

    fun acquire(providerId: String, requestsPerMinute: Int) {
        require(requestsPerMinute > 0)
        while (true) {
            val wait: Long
            synchronized(windows) {
                val now = clock()
                val window = windows.getOrPut(providerId) { Window(now, 0) }
                if (now - window.startedAt >= 60_000) {
                    window.startedAt = now
                    window.count = 0
                }
                if (window.count < requestsPerMinute) {
                    window.count++
                    return
                }
                wait = (60_000 - (now - window.startedAt)).coerceAtLeast(1)
            }
            sleeper(wait)
        }
    }
}
