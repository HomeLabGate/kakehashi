package app.nagisumi.kakehashi

import android.app.Application
import app.nagisumi.kakehashi.net.HealthCheckManager
import app.nagisumi.kakehashi.net.LocalEndpointManager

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
