package app.nagisumi.kakehashi.net

import org.json.JSONArray
import org.json.JSONObject

/** Token counts from a provider reply's `usage` object, when it sends one. */
data class TokenUsage(
    val promptTokens: Long? = null,
    val completionTokens: Long? = null,
    val totalTokens: Long? = null,
)

/** Reads the OpenAI, Anthropic and Responses `usage` shapes. Pure. */
object UsageParser {
    fun parse(raw: JSONObject): TokenUsage? {
        val usage = raw.optJSONObject("usage") ?: return null
        val prompt = usage.longOrNull("prompt_tokens") ?: usage.longOrNull("input_tokens")
        val completion = usage.longOrNull("completion_tokens")
            ?: usage.longOrNull("output_tokens")
        val total = usage.longOrNull("total_tokens")
            ?: if (prompt != null || completion != null) (prompt ?: 0) + (completion ?: 0) else null
        if (prompt == null && completion == null && total == null) return null
        return TokenUsage(prompt, completion, total)
    }

    private fun JSONObject.longOrNull(key: String): Long? =
        if (has(key) && !isNull(key)) optLong(key, -1).takeIf { it >= 0 } else null
}

/**
 * Per provider/model usage: request counts, token totals and latency
 * percentiles. Latency samples are capped per target so a long-lived process
 * (or the persisted copy) stays small; percentiles are nearest-rank over the
 * retained samples, which is plenty for a Settings readout.
 */
class UsageTracker {
    data class Stats(
        val providerId: String,
        val model: String,
        val requests: Long = 0,
        val successes: Long = 0,
        val failures: Long = 0,
        val promptTokens: Long = 0,
        val completionTokens: Long = 0,
        val totalTokens: Long = 0,
        val latencySamplesMs: List<Long> = emptyList(),
    ) {
        fun percentile(percent: Int): Long? {
            if (latencySamplesMs.isEmpty()) return null
            val sorted = latencySamplesMs.sorted()
            val rank = ((percent.coerceIn(1, 100) / 100.0) * sorted.size)
                .let { kotlin.math.ceil(it).toInt() }.coerceIn(1, sorted.size)
            return sorted[rank - 1]
        }

        val p50Ms: Long? get() = percentile(50)
        val p95Ms: Long? get() = percentile(95)
    }

    private val stats = linkedMapOf<String, Stats>()

    /** Set by the persistence layer; called after every recorded request. */
    var onChanged: (() -> Unit)? = null

    @Synchronized
    fun record(
        providerId: String,
        model: String,
        success: Boolean,
        latencyMs: Long,
        usage: TokenUsage? = null,
    ) {
        val key = key(providerId, model)
        val old = stats[key] ?: Stats(providerId, model)
        stats[key] = old.copy(
            requests = old.requests + 1,
            successes = old.successes + if (success) 1 else 0,
            failures = old.failures + if (success) 0 else 1,
            promptTokens = old.promptTokens + (usage?.promptTokens ?: 0),
            completionTokens = old.completionTokens + (usage?.completionTokens ?: 0),
            totalTokens = old.totalTokens + (usage?.totalTokens ?: 0),
            latencySamplesMs = (old.latencySamplesMs + latencyMs.coerceAtLeast(0))
                .takeLast(MAX_SAMPLES),
        )
        // Bound the number of tracked targets; oldest-inserted goes first.
        while (stats.size > MAX_TARGETS) stats.remove(stats.keys.first())
        onChanged?.invoke()
    }

    @Synchronized
    fun snapshot(): List<Stats> = stats.values.sortedByDescending { it.requests }

    @Synchronized
    fun clear() {
        stats.clear()
        onChanged?.invoke()
    }

    @Synchronized
    fun toJson(): String {
        val array = JSONArray()
        stats.values.forEach { s ->
            array.put(
                JSONObject()
                    .put("providerId", s.providerId)
                    .put("model", s.model)
                    .put("requests", s.requests)
                    .put("successes", s.successes)
                    .put("failures", s.failures)
                    .put("promptTokens", s.promptTokens)
                    .put("completionTokens", s.completionTokens)
                    .put("totalTokens", s.totalTokens)
                    .put("latency", JSONArray(s.latencySamplesMs)),
            )
        }
        return array.toString()
    }

    companion object {
        const val MAX_SAMPLES = 100
        const val MAX_TARGETS = 200

        /** Process-wide instance for callers without a persistence layer. */
        val shared = UsageTracker()

        fun key(providerId: String, model: String) = "$providerId\u0000$model"

        fun fromJson(raw: String?): UsageTracker {
            val tracker = UsageTracker()
            if (raw.isNullOrBlank()) return tracker
            runCatching {
                val array = JSONArray(raw)
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val providerId = item.optString("providerId")
                    if (providerId.isBlank()) continue
                    val model = item.optString("model")
                    val latency = item.optJSONArray("latency")?.let { samples ->
                        (0 until samples.length()).map { samples.optLong(it) }
                    }.orEmpty().takeLast(MAX_SAMPLES)
                    tracker.stats[key(providerId, model)] = Stats(
                        providerId = providerId,
                        model = model,
                        requests = item.optLong("requests"),
                        successes = item.optLong("successes"),
                        failures = item.optLong("failures"),
                        promptTokens = item.optLong("promptTokens"),
                        completionTokens = item.optLong("completionTokens"),
                        totalTokens = item.optLong("totalTokens"),
                        latencySamplesMs = latency,
                    )
                }
            }
            return tracker
        }
    }
}
