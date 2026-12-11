package app.nagisumi.kakehashi.net

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * A non-2xx provider reply, carrying the status (and any Retry-After) so the
 * router can classify it instead of guessing from the message text. The
 * message keeps the historical "HTTP <status>: ..." shape for the UI.
 */
class ProviderHttpException(
    val status: Int,
    detail: String,
    val retryAfterMs: Long? = null,
) : IOException("HTTP $status: $detail")

enum class FailoverDecision {
    /** Trying the next combo target may succeed. */
    FAIL_OVER,

    /** The request itself is wrong; every target would reject it the same way. */
    DO_NOT_FAIL_OVER,
}

/**
 * Which failures are worth failing over on.
 *
 * Bad requests (400/422 and other client errors not listed below) are not
 * retried on the next target: the same payload would fail everywhere and
 * would only burn quota. Auth, model-not-found, timeouts, rate limits and
 * server errors are target-specific, so the next combo entry gets a chance.
 * Note some aggregators report an unknown model as 400; per the brief those
 * still do not fail over, because a 400 cannot be told apart from a genuinely
 * malformed request without trusting provider-specific error bodies.
 */
object ErrorClassification {
    private val failOverStatuses = setOf(401, 402, 403, 404, 408, 409, 410, 425, 429)

    fun classify(error: Throwable): FailoverDecision = when {
        error is ProviderHttpException -> classifyStatus(error.status)
        error is SocketTimeoutException -> FailoverDecision.FAIL_OVER
        error is ConnectException -> FailoverDecision.FAIL_OVER
        error is UnknownHostException -> FailoverDecision.FAIL_OVER
        // Transport-level I/O (reset, EOF, TLS, ...): another target may work.
        error is IOException -> FailoverDecision.FAIL_OVER
        // Programming/configuration errors repeat identically on every target.
        else -> FailoverDecision.DO_NOT_FAIL_OVER
    }

    fun classifyStatus(status: Int): FailoverDecision = when {
        // No valid HTTP response at all (HttpURLConnection reports -1 when
        // the connection dies before a status line): a transport failure,
        // not a rejection of the request, so the next target may work.
        status < 100 -> FailoverDecision.FAIL_OVER
        status in failOverStatuses -> FailoverDecision.FAIL_OVER
        status >= 500 -> FailoverDecision.FAIL_OVER
        // 400/422 and every other 4xx: the request is the problem.
        else -> FailoverDecision.DO_NOT_FAIL_OVER
    }

    /** True when the failure says something bad about the target's health. */
    fun penalizesTarget(error: Throwable): Boolean =
        classify(error) == FailoverDecision.FAIL_OVER

    /**
     * Cooldown for a failure: a 429's Retry-After wins over the configured
     * cooldown and is honoured exactly (no exponential doubling on top of a
     * server-provided wait), capped at a day so a bogus header cannot bench a
     * target forever.
     */
    fun cooldownMs(error: Throwable, configuredCooldownMs: Long): Long {
        val retryAfter = (error as? ProviderHttpException)?.retryAfterMs
        return if (error is ProviderHttpException && error.status == 429 && retryAfter != null) {
            retryAfter.coerceIn(0, MAX_RETRY_AFTER_MS)
        } else {
            configuredCooldownMs
        }
    }

    fun hasServerCooldown(error: Throwable): Boolean =
        error is ProviderHttpException && error.status == 429 && error.retryAfterMs != null

    /**
     * Parses a Retry-After header: delta-seconds or an HTTP-date.
     * Returns milliseconds to wait from [nowMs], or null when unparsable.
     */
    fun parseRetryAfterMs(header: String?, nowMs: Long): Long? {
        val value = header?.trim().orEmpty()
        if (value.isEmpty()) return null
        value.toLongOrNull()?.let { seconds ->
            return if (seconds < 0) null else (seconds * 1000).coerceAtMost(MAX_RETRY_AFTER_MS)
        }
        for (pattern in HTTP_DATE_PATTERNS) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("GMT")
                    isLenient = false
                }.parse(value)?.time
            }.getOrNull()
            if (parsed != null) {
                return (parsed - nowMs).coerceIn(0, MAX_RETRY_AFTER_MS)
            }
        }
        return null
    }

    const val MAX_RETRY_AFTER_MS = 24L * 60 * 60 * 1000

    private val HTTP_DATE_PATTERNS = listOf(
        "EEE, dd MMM yyyy HH:mm:ss 'GMT'", // IMF-fixdate
        "EEEE, dd-MMM-yy HH:mm:ss 'GMT'", // RFC 850
        "EEE MMM d HH:mm:ss yyyy", // asctime
    )
}
