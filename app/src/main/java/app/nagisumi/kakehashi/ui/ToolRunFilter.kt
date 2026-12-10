package app.nagisumi.kakehashi.ui

internal enum class ToolRunState { RUNNING, DONE, FAILED }

internal data class ToolRun(val name: String, val state: ToolRunState)

internal enum class ToolRunFilter { ALL, RUNNING, FAILED }

internal fun visibleToolRuns(
    runs: Collection<ToolRun>,
    query: String,
    filter: ToolRunFilter,
): List<ToolRun> {
    val needle = query.trim()
    return runs.asSequence()
        .filter { it.name.contains(needle, ignoreCase = true) }
        .filter {
            when (filter) {
                ToolRunFilter.ALL -> true
                ToolRunFilter.RUNNING -> it.state == ToolRunState.RUNNING
                ToolRunFilter.FAILED -> it.state == ToolRunState.FAILED
            }
        }
        .toList()
        .asReversed()
}
