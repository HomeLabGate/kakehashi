package app.nagisumi.kakehashi.net

import app.nagisumi.kakehashi.data.GatewaySettings
import app.nagisumi.kakehashi.data.Protocol
import app.nagisumi.kakehashi.data.ProviderConfig
import app.nagisumi.kakehashi.data.ProxyConfig
import app.nagisumi.kakehashi.data.RouteStrategy
import app.nagisumi.kakehashi.data.RouteTimeouts
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Streaming over a real local socket: SSE delta assembly for both protocols,
 * first-token timeout failing over, no switch after the first token, Stop
 * cancelling the in-flight call, and the non-streaming fallback toggle.
 */
class StreamingTransportTest {
    private val hi = listOf(GatewayMessage("user", "hello"))
    private val timeouts = RouteTimeouts(connectMs = 2_000, responseMs = 10_000, firstTokenMs = 5_000)

    private fun provider(id: String, port: Int, protocol: Protocol = Protocol.OPENAI, streaming: Boolean = true) =
        ProviderConfig(
            id, id, protocol,
            if (protocol == Protocol.OPENAI) "http://127.0.0.1:$port/v1" else "http://127.0.0.1:$port",
            "fake-test-key", "test-model", enabled = true, streaming = streaming,
        )

    private class RecordingSink : StreamSink {
        val deltas = Collections.synchronizedList(mutableListOf<String>())
        val firstDelta = CountDownLatch(1)
        @Volatile var toolDeltas = 0
        @Volatile var reasoningDeltas = 0
        override fun onTextDelta(delta: String) {
            deltas.add(delta)
            firstDelta.countDown()
        }
        override fun onToolCallDelta() { toolDeltas++ }
        override fun onReasoningDelta() { reasoningDeltas++ }
        fun text(): String = synchronized(deltas) { deltas.joinToString("") }
    }

    @Test fun `openai stream assembles text and tool call deltas by index`() {
        val events = listOf(
            """{"choices":[{"delta":{"role":"assistant","content":""}}]}""",
            """{"choices":[{"delta":{"content":"Hel"}}]}""",
            """{"choices":[{"delta":{"content":"lo"}}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":1,"id":"call_b","type":"function","function":{"name":"second","arguments":"{\"y\":"}}]}}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_a","type":"function","function":{"name":"fir","arguments":"{\"x\""}}]}}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"name":"st","arguments":":1}"}},{"index":1,"function":{"arguments":"2}"}}]}}]}""",
            """{"choices":[{"delta":{},"finish_reason":"tool_calls"}]}""",
            """{"choices":[],"usage":{"prompt_tokens":3,"completion_tokens":5}}""",
        )
        val server = SseServer { _, out -> writeSse(out, events) }
        try {
            val sink = RecordingSink()
            val reply = HttpChatTransport().sendStreaming(
                provider("local", server.port), hi, emptyList(), ProxyConfig(), timeouts, sink,
            )
            server.await()
            assertTrue(JSONObject(server.bodies.single()).getBoolean("stream"))
            assertEquals(listOf("Hel", "lo"), sink.deltas.toList())
            assertEquals("Hello", reply.message.content)
            assertEquals(2, reply.message.toolCalls.size)
            assertEquals(ToolCall("call_a", "first", """{"x":1}"""), reply.message.toolCalls[0])
            assertEquals(ToolCall("call_b", "second", """{"y":2}"""), reply.message.toolCalls[1])
            assertEquals("tool_calls", reply.raw.getJSONArray("choices").getJSONObject(0).getString("finish_reason"))
            assertEquals(5, reply.raw.getJSONObject("usage").getInt("completion_tokens"))
        } finally { server.close() }
    }

    @Test fun `anthropic stream assembles text and input json deltas`() {
        val events = listOf(
            """{"type":"message_start","message":{"usage":{"input_tokens":4,"output_tokens":1}}}""",
            """{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Hi "}}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"there"}}""",
            """{"type":"content_block_stop","index":0}""",
            """{"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"toolu_1","name":"lookup","input":{}}}""",
            """{"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"{\"q\":"}}""",
            """{"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"\"cats\"}"}}""",
            """{"type":"content_block_stop","index":1}""",
            """{"type":"message_delta","delta":{"stop_reason":"tool_use"},"usage":{"output_tokens":9}}""",
            """{"type":"message_stop"}""",
        )
        val server = SseServer { _, out -> writeSse(out, events, done = false) }
        try {
            val sink = RecordingSink()
            val reply = HttpChatTransport().sendStreaming(
                provider("local", server.port, Protocol.ANTHROPIC), hi, emptyList(), ProxyConfig(), timeouts, sink,
            )
            server.await()
            assertTrue(JSONObject(server.bodies.single()).getBoolean("stream"))
            assertEquals("Hi there", sink.text())
            assertEquals("Hi there", reply.message.content)
            assertEquals(listOf(ToolCall("toolu_1", "lookup", """{"q":"cats"}""")), reply.message.toolCalls)
            assertEquals("tool_use", reply.raw.getString("stop_reason"))
            assertEquals(9, reply.raw.getJSONObject("usage").getInt("output_tokens"))
        } finally { server.close() }
    }

    @Test fun `first token timeout aborts and router fails over`() {
        // First provider sends headers and a role-only delta, then stalls:
        // no token, so the attempt must be aborted and rerouted.
        val slow = SseServer { _, out ->
            writeHeaders(out)
            writeEvent(out, """{"choices":[{"delta":{"role":"assistant"}}]}""")
            Thread.sleep(5_000)
        }
        val fast = SseServer { _, out ->
            writeSse(out, listOf(
                """{"choices":[{"delta":{"content":"from second"}}]}""",
                """{"choices":[{"delta":{},"finish_reason":"stop"}]}""",
            ))
        }
        try {
            val settings = GatewaySettings(
                providers = listOf(provider("slow", slow.port), provider("fast", fast.port)),
                strategy = RouteStrategy.FALLBACK,
                timeouts = RouteTimeouts(connectMs = 2_000, responseMs = 10_000, firstTokenMs = 300),
            )
            val sink = RecordingSink()
            val failovers = mutableListOf<String>()
            val started = System.currentTimeMillis()
            val reply = GatewayRouter(HttpChatTransport()).send(
                settings, hi, emptyList(),
                onFailover = { p, reason -> failovers.add("${p.id}: $reason") },
                sink = sink,
            )
            val elapsed = System.currentTimeMillis() - started
            assertEquals("fast", reply.providerId)
            assertEquals("from second", reply.message.content)
            assertEquals("from second", sink.text())
            assertTrue(failovers.single().contains("no first token"))
            assertTrue("failover took ${elapsed}ms", elapsed < 4_000)
        } finally { slow.close(); fast.close() }
    }

    @Test fun `error after first token never switches provider`() {
        val first = SseServer { _, out ->
            writeHeaders(out)
            writeEvent(out, """{"choices":[{"delta":{"content":"partial "}}]}""")
            writeEvent(out, """{"error":{"message":"boom mid-stream"}}""")
        }
        val second = SseServer { _, out ->
            writeSse(out, listOf("""{"choices":[{"delta":{"content":"second"}}]}"""))
        }
        try {
            val settings = GatewaySettings(
                providers = listOf(provider("first", first.port), provider("second", second.port)),
                strategy = RouteStrategy.FALLBACK,
                timeouts = timeouts,
            )
            val sink = RecordingSink()
            try {
                GatewayRouter(HttpChatTransport()).send(settings, hi, emptyList(), sink = sink)
                fail("expected mid-stream failure")
            } catch (error: IOException) {
                assertTrue(error.message!!.contains("boom mid-stream"))
                assertTrue(error.message!!.contains("not switching provider"))
            }
            assertEquals("partial ", sink.text())
            assertEquals(0, second.requests.get())
        } finally { first.close(); second.close() }
    }

    @Test fun `stop cancels the in-flight streaming call`() {
        val server = SseServer { _, out ->
            writeHeaders(out)
            writeEvent(out, """{"choices":[{"delta":{"content":"start "}}]}""")
            Thread.sleep(10_000)
        }
        try {
            val sink = RecordingSink()
            val cancellation = CallCancellation()
            var failure: Exception? = null
            val worker = thread(isDaemon = true) {
                try {
                    HttpChatTransport().sendStreaming(
                        provider("local", server.port), hi, emptyList(), ProxyConfig(),
                        timeouts, sink, cancellation,
                    )
                } catch (error: Exception) {
                    failure = error
                }
            }
            assertTrue(sink.firstDelta.await(5, TimeUnit.SECONDS))
            val started = System.currentTimeMillis()
            cancellation.cancel()
            worker.join(5_000)
            assertTrue("cancel took too long", System.currentTimeMillis() - started < 4_000)
            assertTrue(failure is StreamCancelledException)
            assertEquals("start ", sink.text())
        } finally { server.close() }
    }

    @Test fun `reasoning content keeps a thinking model alive past the first token window`() {
        // Reasoning deltas every 150 ms for ~900 ms with a 400 ms first-token
        // window: without sign-of-life refresh this would fail over at 400 ms.
        val thinking = SseServer { _, out ->
            writeHeaders(out)
            repeat(6) {
                writeEvent(out, """{"choices":[{"delta":{"reasoning_content":"hmm "}}]}""")
                Thread.sleep(150)
            }
            writeEvent(out, """{"choices":[{"delta":{"content":"answer"}}]}""")
            writeEvent(out, """{"choices":[{"delta":{},"finish_reason":"stop"}]}""")
            out.write("data: [DONE]\n\n".toByteArray()); out.flush()
        }
        val second = SseServer { _, out ->
            writeSse(out, listOf("""{"choices":[{"delta":{"content":"second"}}]}"""))
        }
        try {
            val settings = GatewaySettings(
                providers = listOf(provider("thinking", thinking.port), provider("second", second.port)),
                strategy = RouteStrategy.FALLBACK,
                timeouts = RouteTimeouts(connectMs = 2_000, responseMs = 10_000, firstTokenMs = 400),
            )
            val sink = RecordingSink()
            val failovers = mutableListOf<String>()
            val reply = GatewayRouter(HttpChatTransport()).send(
                settings, hi, emptyList(),
                onFailover = { p, reason -> failovers.add("${p.id}: $reason") },
                sink = sink,
            )
            assertEquals("thinking", reply.providerId)
            assertEquals("answer", reply.message.content)
            assertEquals("answer", sink.text())
            assertTrue("reasoning deltas seen: ${sink.reasoningDeltas}", sink.reasoningDeltas >= 6)
            assertTrue(failovers.isEmpty())
            assertEquals(0, second.requests.get())
        } finally { thinking.close(); second.close() }
    }

    @Test fun `anthropic thinking deltas keep the stream alive past the first token window`() {
        val thinking = SseServer { _, out ->
            writeHeaders(out)
            writeEvent(out, """{"type":"message_start","message":{"usage":{"input_tokens":4}}}""")
            writeEvent(out, """{"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":""}}""")
            repeat(6) {
                writeEvent(out, """{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"hmm "}}""")
                Thread.sleep(150)
            }
            writeEvent(out, """{"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"sig"}}""")
            writeEvent(out, """{"type":"content_block_stop","index":0}""")
            writeEvent(out, """{"type":"content_block_start","index":1,"content_block":{"type":"text","text":""}}""")
            writeEvent(out, """{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"answer"}}""")
            writeEvent(out, """{"type":"message_delta","delta":{"stop_reason":"end_turn"}}""")
            writeEvent(out, """{"type":"message_stop"}""")
        }
        val second = SseServer { _, out ->
            writeSse(out, listOf("""{"choices":[{"delta":{"content":"second"}}]}"""))
        }
        try {
            val settings = GatewaySettings(
                providers = listOf(
                    provider("thinking", thinking.port, Protocol.ANTHROPIC),
                    provider("second", second.port),
                ),
                strategy = RouteStrategy.FALLBACK,
                timeouts = RouteTimeouts(connectMs = 2_000, responseMs = 10_000, firstTokenMs = 400),
            )
            val sink = RecordingSink()
            val failovers = mutableListOf<String>()
            val reply = GatewayRouter(HttpChatTransport()).send(
                settings, hi, emptyList(),
                onFailover = { p, reason -> failovers.add("${p.id}: $reason") },
                sink = sink,
            )
            assertEquals("thinking", reply.providerId)
            assertEquals("answer", reply.message.content)
            assertEquals("answer", sink.text())
            assertTrue("reasoning deltas seen: ${sink.reasoningDeltas}", sink.reasoningDeltas >= 6)
            assertTrue(failovers.isEmpty())
            assertEquals(0, second.requests.get())
        } finally { thinking.close(); second.close() }
    }

    @Test fun `silence after reasoning still fails over before anything is shown`() {
        // Thinking refreshes the deadline but does not commit to the provider:
        // a full silent window after the last reasoning delta fails over.
        val stalls = SseServer { _, out ->
            writeHeaders(out)
            repeat(2) {
                writeEvent(out, """{"choices":[{"delta":{"reasoning":"hmm "}}]}""")
                Thread.sleep(150)
            }
            Thread.sleep(5_000)
        }
        val fast = SseServer { _, out ->
            writeSse(out, listOf(
                """{"choices":[{"delta":{"content":"from second"}}]}""",
                """{"choices":[{"delta":{},"finish_reason":"stop"}]}""",
            ))
        }
        try {
            val settings = GatewaySettings(
                providers = listOf(provider("stalls", stalls.port), provider("fast", fast.port)),
                strategy = RouteStrategy.FALLBACK,
                timeouts = RouteTimeouts(connectMs = 2_000, responseMs = 10_000, firstTokenMs = 400),
            )
            val sink = RecordingSink()
            val started = System.currentTimeMillis()
            val reply = GatewayRouter(HttpChatTransport()).send(settings, hi, emptyList(), sink = sink)
            val elapsed = System.currentTimeMillis() - started
            assertEquals("fast", reply.providerId)
            assertEquals("from second", reply.message.content)
            assertEquals("from second", sink.text())
            assertTrue("failover took ${elapsed}ms", elapsed < 4_000)
        } finally { stalls.close(); fast.close() }
    }

    @Test fun `streaming toggle off uses the plain request path`() {
        val server = SseServer { _, out ->
            val body = """{"choices":[{"message":{"role":"assistant","content":"plain reply"}}]}"""
            val bytes = body.toByteArray(Charsets.UTF_8)
            out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
            out.write(bytes)
            out.flush()
        }
        try {
            val sink = RecordingSink()
            val reply = HttpChatTransport().sendStreaming(
                provider("local", server.port, streaming = false), hi, emptyList(),
                ProxyConfig(), timeouts, sink,
            )
            server.await()
            assertTrue(!JSONObject(server.bodies.single()).optBoolean("stream"))
            assertEquals("plain reply", reply.message.content)
            assertEquals(listOf("plain reply"), sink.deltas.toList())
        } finally { server.close() }
    }

    private fun writeHeaders(out: OutputStream) {
        out.write(
            "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n".toByteArray(),
        )
        out.flush()
    }

    private fun writeEvent(out: OutputStream, event: String) {
        out.write("data: $event\n\n".toByteArray(Charsets.UTF_8))
        out.flush()
    }

    private fun writeSse(out: OutputStream, events: List<String>, done: Boolean = true) {
        writeHeaders(out)
        events.forEach { writeEvent(out, it) }
        if (done) {
            out.write("data: [DONE]\n\n".toByteArray())
            out.flush()
        }
    }

    /** One-shot-per-connection raw HTTP server capturing request bodies. */
    private class SseServer(handler: (Socket, OutputStream) -> Unit) {
        private val server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val port: Int = server.localPort
        val requests = AtomicInteger(0)
        val bodies = Collections.synchronizedList(mutableListOf<String>())
        private val workers = Collections.synchronizedList(mutableListOf<Thread>())
        @Volatile private var open = true
        private val acceptor = thread(isDaemon = true) {
            while (open) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                requests.incrementAndGet()
                workers.add(thread(isDaemon = true) {
                    runCatching {
                        socket.use {
                            bodies.add(readRequest(it.getInputStream().buffered()))
                            handler(it, it.getOutputStream())
                        }
                    }
                })
            }
        }

        fun await() = workers.toList().forEach { it.join(5_000) }
        fun close() {
            open = false
            runCatching { server.close() }
            acceptor.join(1_000)
        }

        private fun readRequest(input: InputStream): String {
            var contentLength = 0
            readLine(input) // request line
            while (true) {
                val line = readLine(input)
                if (line.isEmpty()) break
                val parts = line.split(':', limit = 2)
                if (parts.size == 2 && parts[0].trim().lowercase() == "content-length") {
                    contentLength = parts[1].trim().toIntOrNull() ?: 0
                }
            }
            return String(input.readNBytes(contentLength), Charsets.UTF_8)
        }

        private fun readLine(input: InputStream): String {
            val output = ByteArrayOutputStream()
            while (true) {
                when (val next = input.read()) {
                    -1, 10 -> return String(output.toByteArray(), Charsets.UTF_8)
                    13 -> Unit
                    else -> output.write(next)
                }
            }
        }
    }
}
