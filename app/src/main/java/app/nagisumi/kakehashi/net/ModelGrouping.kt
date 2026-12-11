package app.nagisumi.kakehashi.net

/** One row of the model picker: a group header or a selectable model. */
sealed interface ModelPickerRow {
    data class Header(val title: String, val count: Int) : ModelPickerRow
    data class Model(val info: ModelInfo, val favourite: Boolean) : ModelPickerRow
}

/**
 * Groups model ids by their prefix (`openrouter/`, `nvidia/`, ...) so an
 * aggregator returning 6k+ ids stays navigable, with favourites first.
 *
 * Single pass over the models plus a sort of the (small) group list: O(n)
 * bucketing, no per-model scans of the whole list. The picker feeds the rows
 * to a recycling ListView adapter, so only visible rows become views.
 */
object ModelGrouping {
    const val FAVOURITES_TITLE = "★ Favourites"
    const val NO_PREFIX_TITLE = "(no prefix)"

    fun prefixOf(modelId: String): String {
        val slash = modelId.indexOf('/')
        return if (slash > 0) modelId.substring(0, slash + 1) else NO_PREFIX_TITLE
    }

    /**
     * Rows for [query] (case-insensitive substring over id and label).
     * Favourites also stay in their prefix group, so the full list remains
     * complete; the favourites section is a shortcut, not a move.
     */
    fun rows(
        models: List<ModelInfo>,
        favourites: Set<String>,
        query: String = "",
    ): List<ModelPickerRow> {
        val needle = query.trim().lowercase()
        val favouriteModels = mutableListOf<ModelInfo>()
        val groups = linkedMapOf<String, MutableList<ModelInfo>>()
        for (model in models) {
            if (needle.isNotEmpty() &&
                needle !in model.id.lowercase() && needle !in model.label.lowercase()
            ) {
                continue
            }
            if (model.id in favourites) favouriteModels.add(model)
            groups.getOrPut(prefixOf(model.id)) { mutableListOf() }.add(model)
        }
        val rows = mutableListOf<ModelPickerRow>()
        if (favouriteModels.isNotEmpty()) {
            rows.add(ModelPickerRow.Header(FAVOURITES_TITLE, favouriteModels.size))
            favouriteModels.forEach { rows.add(ModelPickerRow.Model(it, favourite = true)) }
        }
        // Prefix groups alphabetically; "(no prefix)" sorts after real prefixes.
        val ordered = groups.entries.sortedWith(
            compareBy({ it.key == NO_PREFIX_TITLE }, { it.key.lowercase() }),
        )
        for ((prefix, members) in ordered) {
            rows.add(ModelPickerRow.Header(prefix, members.size))
            members.forEach {
                rows.add(ModelPickerRow.Model(it, favourite = it.id in favourites))
            }
        }
        return rows
    }
}
