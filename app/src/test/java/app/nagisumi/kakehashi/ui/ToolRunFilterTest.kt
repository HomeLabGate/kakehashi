package app.nagisumi.kakehashi.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ToolRunFilterTest {
    private val listed = ToolRun("list_files", ToolRunState.DONE)
    private val read = ToolRun("read_file", ToolRunState.RUNNING)
    private val failed = ToolRun("append_file", ToolRunState.FAILED)
    private val runs = listOf(listed, read, failed)

    @Test fun blankQueryReturnsNewestFirst() {
        assertEquals(listOf(failed, read, listed), visibleToolRuns(runs, " ", ToolRunFilter.ALL))
    }

    @Test fun queryIgnoresCaseAndCombinesWithFilter() {
        assertEquals(listOf(read), visibleToolRuns(runs, "  READ ", ToolRunFilter.RUNNING))
        assertEquals(emptyList<ToolRun>(), visibleToolRuns(runs, "read", ToolRunFilter.FAILED))
    }

    @Test fun failedFilterHidesOtherStatuses() {
        assertEquals(listOf(failed), visibleToolRuns(runs, "", ToolRunFilter.FAILED))
    }
}
