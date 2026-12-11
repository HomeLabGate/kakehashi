package app.nagisumi.kakehashi.data

import android.content.Context
import app.nagisumi.kakehashi.net.UsageTracker

/**
 * Persists [UsageTracker] stats in app-private preferences so Settings can
 * show usage across restarts. One tracker instance per process is shared by
 * the chat router and the local endpoint; Settings reads through the same
 * instance, so there is a single writer.
 */
object UsageStore {
    private var tracker: UsageTracker? = null

    @Synchronized
    fun tracker(context: Context): UsageTracker {
        tracker?.let { return it }
        val preferences = context.applicationContext
            .getSharedPreferences("usage_stats", Context.MODE_PRIVATE)
        val loaded = UsageTracker.fromJson(preferences.getString(KEY_USAGE, null))
        loaded.onChanged = {
            preferences.edit().putString(KEY_USAGE, loaded.toJson()).apply()
        }
        tracker = loaded
        return loaded
    }

    private const val KEY_USAGE = "usage_by_target"
}
