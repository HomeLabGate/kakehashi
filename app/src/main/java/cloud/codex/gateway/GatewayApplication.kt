package cloud.codex.gateway

import android.app.Application
import cloud.codex.gateway.net.HealthCheckManager
import cloud.codex.gateway.net.LocalEndpointManager

/**
 * App-start hooks: background provider health checks and the optional local
 * endpoint (only when the user enabled it in Settings). Both live and die
 * with the app process.
 */
class GatewayApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        HealthCheckManager.start(this)
        LocalEndpointManager.sync(this)
    }
}
