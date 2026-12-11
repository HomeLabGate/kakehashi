package app.nagisumi.kakehashi.tools

import org.junit.Assert.assertEquals
import org.junit.Test

class WorkspaceLabelTest {
    @Test fun `decodes primary storage document id`() {
        assertEquals(
            "Documents",
            WorkspaceLabel.fromDocumentId("primary%3ADocuments"),
        )
        assertEquals(
            "My Project",
            WorkspaceLabel.fromDocumentId("primary:Download/My%20Project"),
        )
    }

    @Test fun `falls back for blank ids`() {
        assertEquals("Workspace", WorkspaceLabel.fromDocumentId(null))
        assertEquals("Workspace", WorkspaceLabel.fromDocumentId("primary:"))
    }
}
