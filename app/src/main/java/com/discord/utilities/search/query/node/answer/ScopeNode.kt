package com.discord.utilities.search.query.node.answer

import com.discord.utilities.search.network.SearchQuery
import com.discord.utilities.search.query.FilterType
import com.discord.utilities.search.validation.SearchData

/**
 * `scope:all` / `scope:current` (Manticord addition, after the Lupa plugin).
 *
 * Not a REST parameter: [SearchQuery.PARAM_SCOPE] only tells `SearchFetcher` to send a DM search to
 * the cross-DM endpoint instead of the open DM.
 */
data class ScopeNode(
    val all: Boolean,
    override val text: CharSequence,
) : AnswerNode() {

    override val validFilters: Set<FilterType> get() = setOf(FilterType.SCOPE)

    override fun isValid(searchData: SearchData): Boolean = true

    override fun updateQuery(
        queryBuilder: SearchQuery.Builder,
        searchData: SearchData,
        filterType: FilterType?,
    ) {
        if (filterType !in validFilters) return
        queryBuilder.appendParam(
            SearchQuery.PARAM_SCOPE,
            if (all) SearchQuery.SCOPE_ALL else SearchQuery.SCOPE_CURRENT,
        )
    }
}
