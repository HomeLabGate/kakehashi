package app.nagisumi.kakehashi.net

import org.json.JSONObject

/**
 * Minimal Server-Sent Events reader over raw lines: `data:` payloads are
 * accumulated until a blank line, `event:`/`id:`/comment lines are ignored
 * (both supported protocols carry the event type inside the JSON), and
 * `[DONE]` ends the stream. A payload that is already complete JSON is
 * flushed early, so providers that omit the blank-line separator still work.
 */
internal class SseEvents(private val lines: Iterator<String>) {
    private var finished = false

    /** Next JSON event, or null at `[DONE]` / end of stream. */
    fun next(): JSONObject? {
        if (finished) return null
        val data = StringBuilder()
        pending?.let { data.append(it); pending = null }
        while (lines.hasNext()) {
            val line = lines.next().trimEnd('\r')
            when {
                line.isEmpty() -> if (data.isNotEmpty()) return parse(data.toString())
                line.startsWith(":") -> Unit // comment / keepalive
                line.startsWith("data:") -> {
                    val payload = line.removePrefix("data:").trimStart()
                    if (payload == "[DONE]") {
                        finished = true
                        return if (data.isEmpty()) null else parse(data.toString())
                    }
                    if (data.isNotEmpty() && isCompleteJson(data.toString())) {
                        // No blank line between events: hand back the previous
                        // event and keep this payload for the next call.
                        pending = payload
                        return parse(data.toString())
                    }
                    if (data.isNotEmpty()) data.append('\n')
                    data.append(payload)
                }
                else -> Unit // event:, id:, retry: and anything unknown
            }
        }
        finished = true
        return if (data.isEmpty()) null else parse(data.toString())
    }

    private var pending: String? = null

    private fun parse(payload: String): JSONObject? =
        runCatching { JSONObject(payload) }.getOrNull()

    private fun isCompleteJson(payload: String): Boolean =
        runCatching { JSONObject(payload) }.isSuccess
}

/** Extracts a human message from a provider `{"error": {...}}` event. */
internal fun streamErrorMessage(event: JSONObject, fallback: String): String {
    val error = event.opt("error")
    val message = when (error) {
        is JSONObject -> error.optString("message")
        is String -> error
        else -> event.optString("message")
    }
    return message.ifBlank { fallback }.take(500)
}
