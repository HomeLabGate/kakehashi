package app.nagisumi.kakehashi.net

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ErrorClassificationTest {
    @Test fun `bad requests do not fail over`() {
        for (status in listOf(400, 405, 413, 415, 422)) {
            assertEquals(
                "HTTP $status",
                FailoverDecision.DO_NOT_FAIL_OVER,
                ErrorClassification.classify(ProviderHttpException(status, "bad")),
            )
        }
    }

    @Test fun `auth model-not-found timeout rate-limit and server errors fail over`() {
        for (status in listOf(401, 402, 403, 404, 408, 409, 410, 425, 429, 500, 502, 503, 529)) {
            assertEquals(
                "HTTP $status",
                FailoverDecision.FAIL_OVER,
                ErrorClassification.classify(ProviderHttpException(status, "x")),
            )
        }
    }

    @Test fun `timeouts and connection errors fail over, config errors do not`() {
        assertEquals(FailoverDecision.FAIL_OVER, ErrorClassification.classify(SocketTimeoutException("Read timed out")))
        assertEquals(FailoverDecision.FAIL_OVER, ErrorClassification.classify(ConnectException("refused")))
        assertEquals(FailoverDecision.FAIL_OVER, ErrorClassification.classify(IOException("reset")))
        assertEquals(
            FailoverDecision.DO_NOT_FAIL_OVER,
            ErrorClassification.classify(IllegalArgumentException("Choose a model")),
        )
    }

    @Test fun `no http response at all fails over`() {
        // HttpURLConnection.responseCode is -1 when the connection dies
        // before a status line; that is transport failure, not a 4xx.
        assertEquals(
            FailoverDecision.FAIL_OVER,
            ErrorClassification.classify(ProviderHttpException(-1, "Provider request failed")),
        )
    }

    @Test fun `retry-after delta seconds`() {
        assertEquals(30_000L, ErrorClassification.parseRetryAfterMs("30", 1_000))
        assertEquals(0L, ErrorClassification.parseRetryAfterMs("0", 1_000))
        assertEquals(
            ErrorClassification.MAX_RETRY_AFTER_MS,
            ErrorClassification.parseRetryAfterMs("99999999", 1_000),
        )
    }

    @Test fun `retry-after http date`() {
        // Wed, 21 Oct 2015 07:28:00 GMT == 1445412480000
        val now = 1445412480000L - 90_000
        assertEquals(
            90_000L,
            ErrorClassification.parseRetryAfterMs("Wed, 21 Oct 2015 07:28:00 GMT", now),
        )
        // A date in the past means "retry now", not a negative wait.
        assertEquals(
            0L,
            ErrorClassification.parseRetryAfterMs("Wed, 21 Oct 2015 07:28:00 GMT", now + 200_000),
        )
    }

    @Test fun `retry-after garbage is ignored`() {
        assertNull(ErrorClassification.parseRetryAfterMs(null, 0))
        assertNull(ErrorClassification.parseRetryAfterMs("", 0))
        assertNull(ErrorClassification.parseRetryAfterMs("soon", 0))
        assertNull(ErrorClassification.parseRetryAfterMs("-5", 0))
    }

    @Test fun `429 retry-after wins over configured cooldown exactly`() {
        val error = ProviderHttpException(429, "slow down", retryAfterMs = 45_000)
        assertEquals(45_000L, ErrorClassification.cooldownMs(error, 60_000))
        assertTrue(ErrorClassification.hasServerCooldown(error))
        // Without the header the configured cooldown applies.
        val bare = ProviderHttpException(429, "slow down")
        assertEquals(60_000L, ErrorClassification.cooldownMs(bare, 60_000))
        // Retry-After on other statuses does not override.
        val other = ProviderHttpException(503, "down", retryAfterMs = 5_000)
        assertEquals(60_000L, ErrorClassification.cooldownMs(other, 60_000))
    }
}
