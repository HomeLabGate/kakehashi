package app.nagisumi.kakehashi.net

import android.content.Context
import app.nagisumi.kakehashi.data.LocalEndpointTokenStore
import app.nagisumi.kakehashi.data.ProviderStore
import app.nagisumi.kakehashi.data.UsageStore
import app.nagisumi.kakehashi.integration.LocalGatewayHandler
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Background health checks while the app process is open: one probe round on
 * start, then every `healthCheckMinutes` (0 disables). A one-minute tick
 * re-reads settings, so changing the interval in Settings needs no restart.
 * There is deliberately no foreground service or WorkManager job: checks stop
 * when the process dies, which matches "while the app is open".
 */
object HealthCheckManager {
    private val started = AtomicBoolean(false)
    private val probing = AtomicBoolean(false)
    @Volatile private var lastProbeAtMs = 0L

    fun start(context: Context) {
        if (!started.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        val scheduler = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "kakehashi-health-checks").apply { isDaemon = true }
        }
        scheduler.scheduleWithFixedDelay(
            { runCatching { tick(appContext) } },
            0,
            1,
            TimeUnit.MINUTES,
        )
    }

    /** Ask for a probe round on the next tick (e.g. interval just changed). */
    fun requestProbeSoon() {
        lastProbeAtMs = 0L
    }

    private fun tick(context: Context) {
        val settings = ProviderStore(context).getSettings()
        val minutes = settings.healthCheckMinutes
        if (minutes <= 0) return
        val now = System.currentTimeMillis()
        if (lastProbeAtMs != 0L && now - lastProbeAtMs < minutes * 60_000L) return
        if (!probing.compareAndSet(false, true)) return
        try {
            lastProbeAtMs = now
            val catalog = ModelCatalog(context)
            val checker = HealthChecker(
                probe = { provider, current ->
                    catalog.probe(provider, current.proxy, current.timeouts)
                },
            )
            checker.probeAll(settings)
        } finally {
            probing.set(false)
        }
    }
}

/**
 * Owns the optional local endpoint server. [sync] reconciles the running
 * server with Settings: off by default, loopback only, and it refuses to
 * start without a token (there is no unauthenticated mode).
 */
object LocalEndpointManager {
    private var server: LocalGatewayServer? = null
    private var runningPort: Int = -1

    @Volatile
    var lastError: String? = null
        private set

    val isRunning: Boolean get() = server?.running == true

    @Synchronized
    fun sync(context: Context) {
        val appContext = context.applicationContext
        val settings = ProviderStore(appContext).getSettings()
        if (!settings.localEndpointEnabled) {
            stopLocked()
            lastError = null
            return
        }
        if (isRunning && runningPort == settings.localEndpointPort) return
        stopLocked()
        val tokens = LocalEndpointTokenStore(appContext)
        if (tokens.current().isBlank()) {
            // Settings generates a token when enabling; never serve without one.
            lastError = "No endpoint token exists yet. Open Settings to generate one."
            return
        }
        val router = GatewayRouter(
            HttpChatTransport(appContext),
            usage = UsageStore.tracker(appContext),
        )
        val handler = LocalGatewayHandler(
            settings = { ProviderStore(appContext).getSettings() },
            chat = { current, messages -> router.send(current, messages, emptyList()) },
            tokenMatches = { presented -> tokens.matches(presented) },
        )
        val candidate = LocalGatewayServer(settings.localEndpointPort, handler)
        try {
            candidate.start()
            server = candidate
            runningPort = settings.localEndpointPort
            lastError = null
        } catch (error: Exception) {
            lastError = "Could not listen on 127.0.0.1:${settings.localEndpointPort}: " +
                (error.message ?: error.javaClass.simpleName)
            server = null
            runningPort = -1
        }
    }

    private fun stopLocked() {
        server?.stop()
        server = null
        runningPort = -1
    }
}
