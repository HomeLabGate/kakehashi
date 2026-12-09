package app.nagisumi.kakehashi.net

import app.nagisumi.kakehashi.data.Protocol
import app.nagisumi.kakehashi.data.ProviderConfig
import app.nagisumi.kakehashi.data.ProxyConfig
import app.nagisumi.kakehashi.data.RouteStrategy
import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class GatewayRouterTest {
    private fun provider(id: String) = ProviderConfig(id, id, Protocol.OPENAI, "https://example.test", model = "m", enabled = true)

    @Test fun `router fails over in order`() {
        val attempts = mutableListOf<String>()
        val transport = object : ChatTransport {
            override fun send(config: ProviderConfig, messages: List<GatewayMessage>, tools: List<ToolDefinition>, proxy: ProxyConfig): GatewayReply {
                attempts.add(config.id)
                if (config.id == "first") throw IOException("unavailable")
                return GatewayReply(GatewayMessage("assistant", "ok"), config.id, JSONObject())
            }
        }
        val reply = GatewayRouter(transport).send(listOf(provider("first"), provider("second")), RouteStrategy.FALLBACK, ProxyConfig(), listOf(GatewayMessage("user", "hi")), emptyList())
        assertEquals("second", reply.providerId)
        assertEquals(listOf("first", "second"), attempts)
    }

    @Test fun `round robin rotates starting provider`() {
        val attempts = mutableListOf<String>()
        val transport = object : ChatTransport {
            override fun send(config: ProviderConfig, messages: List<GatewayMessage>, tools: List<ToolDefinition>, proxy: ProxyConfig): GatewayReply {
                attempts.add(config.id)
                return GatewayReply(GatewayMessage("assistant", "ok"), config.id, JSONObject())
            }
        }
        val router = GatewayRouter(transport)
        repeat(2) { router.send(listOf(provider("a"), provider("b")), RouteStrategy.ROUND_ROBIN, ProxyConfig(), listOf(GatewayMessage("user", "hi")), emptyList()) }
        assertEquals(listOf("a", "b"), attempts)
    }
}
