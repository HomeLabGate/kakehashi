package app.nagisumi.kakehashi.tools

import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/** Turns a SAF tree document id into a human-readable folder name. */
object WorkspaceLabel {
    fun fromDocumentId(documentId: String?): String {
        if (documentId.isNullOrBlank()) return "Workspace"
        val decoded = runCatching {
            URLDecoder.decode(documentId, StandardCharsets.UTF_8.name())
        }.getOrDefault(documentId)
        val afterVolume = decoded.substringAfter(':', decoded)
        val name = afterVolume.trim('/').substringAfterLast('/').trim()
        return name.ifBlank { "Workspace" }
    }
}
