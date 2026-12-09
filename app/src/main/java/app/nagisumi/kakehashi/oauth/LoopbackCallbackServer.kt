package app.nagisumi.kakehashi.oauth

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException

/**
 * One-shot loopback HTTP listener for OAuth redirects. Binds 127.0.0.1 on an
 * ephemeral port; the system browser (never a WebView) delivers the callback.
 */
class LoopbackCallbackServer(
    private val path: String = "/auth/callback",
    private val timeoutMs: Int = 180_000,
) {
    private val socket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    val redirectUri: String = "http://127.0.0.1:${socket.localPort}$path"

    @Volatile private var cancelled = false

    fun cancel() {
        cancelled = true
        runCatching { socket.close() }
    }

    /** Blocks until the callback arrives; returns its query parameters. */
    fun awaitCallback(): Map<String, String> {
        socket.soTimeout = timeoutMs
        try {
            socket.accept().use { client ->
                client.soTimeout = 10_000
                val reader = BufferedReader(InputStreamReader(client.getInputStream()))
                val requestLine = reader.readLine()
                    ?: throw IllegalStateException("Empty OAuth callback")
                val target = requestLine.split(' ').getOrNull(1)
                    ?: throw IllegalStateException("Malformed OAuth callback")
                val params = Pkce.parseCallback(target)
                val ok = params["error"].isNullOrBlank()
                val body = if (ok) {
                    "<html><body><h2>Connected</h2>" +
                        "<p>You can return to Kakehashi.</p></body></html>"
                } else {
                    "<html><body><h2>Connection failed</h2>" +
                        "<p>Return to Kakehashi and try again.</p></body></html>"
                }
                val response = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: text/html; charset=utf-8\r\n" +
                    "Content-Length: ${body.toByteArray(Charsets.UTF_8).size}\r\n" +
                    "Connection: close\r\n\r\n" + body
                client.getOutputStream().write(response.toByteArray(Charsets.UTF_8))
                client.getOutputStream().flush()
                return params
            }
        } catch (error: SocketTimeoutException) {
            throw IllegalStateException("OAuth sign-in timed out. Try again.")
        } catch (error: Exception) {
            if (cancelled) throw IllegalStateException("OAuth sign-in cancelled")
            throw error
        } finally {
            runCatching { socket.close() }
        }
    }
}
