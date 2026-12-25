package com.ayar.agent.chat

import com.ayar.agent.api.ModelInfo

/** Search, filter, grouping and ordering for the model bottom sheet (pure, unit tested). */
object ModelCatalog {
    enum class Filter { FREE, ALL, STARRED }
    enum class Section { RECENT, STARRED, PROVIDER }

    sealed class Row {
        abstract val id: String
        data class Header(val section: Section, val title: String) : Row() {
            override val id get() = "h:" + section + ":" + title
        }
        data class Item(val section: Section, val model: ModelInfo, val starred: Boolean, val current: Boolean) : Row() {
            override val id get() = "m:" + section + ":" + model.key
        }
    }

    const val MAX_RECENT = 5
    private const val FREE_WORD_FA = "رایگان"

    fun defaultFilter(models: List<ModelInfo>): Filter = if (models.any { it.free }) Filter.FREE else Filter.ALL

    /** Every word of the query must appear in the name, id or provider; "free"/«رایگان» matches free models. */
    fun matches(m: ModelInfo, query: String): Boolean {
        val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        val hay = (m.name + " " + m.modelId + " " + m.providerName + " " + m.providerId).lowercase()
        return words.all { w -> hay.contains(w) || (m.free && (w == "free" || w == FREE_WORD_FA)) }
    }

    private fun passes(m: ModelInfo, filter: Filter, favorites: Set<String>) = when (filter) {
        Filter.FREE -> m.free
        Filter.ALL -> true
        Filter.STARRED -> m.key in favorites
    }

    private val inGroup = compareByDescending<ModelInfo> { it.free }.thenBy { it.name.lowercase() }

    /**
     * Rows for the sheet. Without a query: recent models, then starred, then every provider group
     * (OpenCode's own provider first, free models first inside a group). With a query: matching provider groups only.
     */
    fun arrange(
        models: List<ModelInfo>,
        query: String,
        filter: Filter,
        favorites: Set<String>,
        recents: List<String>,
        currentKey: String?,
    ): List<Row> {
        val visible = models.filter { passes(it, filter, favorites) && matches(it, query) }
        val out = ArrayList<Row>()
        fun item(s: Section, m: ModelInfo) = Row.Item(s, m, m.key in favorites, m.key == currentKey)
        if (query.isBlank()) {
            val byKey = visible.associateBy { it.key }
            val rec = recents.mapNotNull { byKey[it] }.distinctBy { it.key }.take(MAX_RECENT)
            if (rec.isNotEmpty()) {
                out.add(Row.Header(Section.RECENT, ""))
                rec.forEach { out.add(item(Section.RECENT, it)) }
            }
            if (filter != Filter.STARRED) {
                val fav = visible.filter { it.key in favorites }.sortedWith(inGroup)
                if (fav.isNotEmpty()) {
                    out.add(Row.Header(Section.STARRED, ""))
                    fav.forEach { out.add(item(Section.STARRED, it)) }
                }
            }
        }
        val groups = visible.groupBy { it.providerId }
        // OpenCode's own provider first, then the on-phone offline model (2.2), then the rest
        val order = groups.keys.sortedWith(compareBy<String> { when (it) { "opencode" -> 0; com.ayar.agent.runtime.LocalLlm.PROVIDER_ID -> 1; else -> 2 } }
            .thenByDescending { k -> groups[k]!!.any { it.free } }
            .thenBy { k -> groups[k]!!.first().providerName.lowercase() })
        for (p in order) {
            val ms = groups[p]!!.sortedWith(inGroup)
            out.add(Row.Header(Section.PROVIDER, ms.first().providerName))
            ms.forEach { out.add(item(Section.PROVIDER, it)) }
        }
        return out
    }

    /** Moves [key] to the front of the recent list, keeping at most [max] entries. */
    fun pushRecent(recents: List<String>, key: String, max: Int = MAX_RECENT + 3): List<String> =
        (listOf(key) + recents.filter { it != key }).take(max)

    fun toggle(favorites: Set<String>, key: String): Set<String> = if (key in favorites) favorites - key else favorites + key
}
