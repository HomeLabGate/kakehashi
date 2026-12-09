package app.nagisumi.kakehashi.agent

import app.nagisumi.kakehashi.net.GatewayMessage
import app.nagisumi.kakehashi.net.ToolCall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentLogicTest {
    @Test fun `prompt tells model workspace is connected and to list first`() {
        val prompt = SystemPrompt.build("Documents", workspaceConnected = true)
        assertTrue(prompt.contains("Kakehashi"))
        assertTrue(prompt.contains("Documents"))
        assertTrue(prompt.contains("MUST"))
        assertTrue(prompt.contains("list_files"))
        assertTrue(prompt.contains("Never say you cannot"))
        assertFalse(prompt.contains("Codex Cloud"))
    }

    @Test fun `prompt without workspace asks user to choose one`() {
        val prompt = SystemPrompt.build("No workspace selected", workspaceConnected = false)
        assertTrue(prompt.contains("No workspace folder is connected"))
        assertFalse(prompt.contains("list_files first"))
    }

    @Test fun `sanitizer drops stale system error and orphan tool rows`() {
        val messages = listOf(
            GatewayMessage("system", "old prompt: no workspace"),
            GatewayMessage("user", "list files"),
            GatewayMessage("tool", "orphan", toolCallId = "missing"),
            GatewayMessage(
                "assistant",
                toolCalls = listOf(ToolCall("a", "list_files", "{}")),
            ),
            GatewayMessage("error", "boom"),
        )
        val clean = TranscriptSanitizer.sanitize(messages)
        assertEquals(listOf("user"), clean.map { it.role })
    }

    @Test fun `sanitizer keeps matched tool call and result once`() {
        val messages = listOf(
            GatewayMessage("user", "list files"),
            GatewayMessage(
                "assistant",
                toolCalls = listOf(
                    ToolCall("a", "list_files", "{}"),
                    ToolCall("b", "read_file", "{}"),
                ),
            ),
            GatewayMessage("tool", "result", toolCallId = "a"),
            GatewayMessage("tool", "duplicate", toolCallId = "a"),
            GatewayMessage("assistant", "done"),
        )
        val clean = TranscriptSanitizer.sanitize(messages)
        assertEquals(listOf("user", "assistant", "tool", "assistant"), clean.map { it.role })
        assertEquals(listOf("a"), clean[1].toolCalls.map { it.id })
    }
}
