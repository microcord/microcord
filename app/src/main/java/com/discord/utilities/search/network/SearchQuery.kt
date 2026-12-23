package com.discord.utilities.search.network

import com.discord.utilities.search.SearchTarget
import com.discord.utilities.search.query.FilterType
import com.discord.utilities.search.query.node.QueryNode
import com.discord.utilities.search.query.node.answer.AnswerNode
import com.discord.utilities.search.query.node.content.ContentNode
import com.discord.utilities.search.query.node.filter.FilterNode
import com.discord.utilities.search.validation.SearchData

/**
 * A parsed query flattened into the REST parameters of `messages/search`.
 *
 * Every key can repeat — two `from:` filters mean two `author_id` values — which is why [params] is
 * a map of lists rather than a map of strings.
 */
class SearchQuery(val params: Map<String, List<String>>, val includeNsfw: Boolean) {

    /**
     * A query with no parameters at all would match everything, so it is never sent. `scope:` only
     * picks the endpoint, so on its own it does not count.
     */
    val isValid: Boolean get() = params.keys.any { it != PARAM_SCOPE }

    /** `scope:all`: a DM search widened to every DM. */
    val isScopeAll: Boolean get() = params[PARAM_SCOPE]?.lastOrNull() == SCOPE_ALL

    /** Only cross-DM searches use the tabs endpoint and its opaque page cursor. */
    internal fun usesCursor(target: SearchTarget): Boolean =
        target.type == SearchTarget.Type.DMS || (target.type == SearchTarget.Type.CHANNEL && isScopeAll)

    /**
     * Walks a query AST once, in order, remembering the filter most recently seen.
     *
     * An answer contributes its parameter only when it follows a filter it actually answers;
     * otherwise it degrades to free text, so typing `has:` and then a username searches for the
     * username rather than silently dropping it.
     *
     * A filter binds to exactly one node: the filter is cleared again as soon as any answer or
     * content node has been consumed, so `from: alice#0001 bob#0002` searches for messages by alice
     * containing the text `bob#0002`, not for messages by either user. Confirmed at bytecode level —
     * the `FilterNode` branch of `SearchQuery$Builder.buildFrom` jumps to the loop head while both
     * consuming branches jump one instruction earlier, to the `filterType = null` store.
     */
    class Builder {
        /** RN keeps the free-text runs in a set, so a repeated run is searched once. */
        private val content = LinkedHashSet<String>()
        private val paramsMap = LinkedHashMap<String, MutableList<String>>()
        private var includeNsfw: Boolean = false

        fun setIncludeNsfw(includeNsfw: Boolean): Builder = apply { this.includeNsfw = includeNsfw }

        fun appendParam(paramKey: String, param: String) {
            paramsMap.getOrPut(paramKey) { ArrayList() }.add(param)
        }

        private fun appendContent(text: CharSequence) {
            text.trim().takeIf { it.isNotEmpty() }?.let { content += it.toString() }
        }

        fun buildFrom(queryNodes: List<QueryNode>, searchData: SearchData): SearchQuery {
            var currentFilter: FilterType? = null
            queryNodes.forEach { node ->
                when (node) {
                    is FilterNode -> currentFilter = node.filterType
                    is AnswerNode -> {
                        if (currentFilter in node.validFilters) {
                            node.updateQuery(this, searchData, currentFilter)
                        } else {
                            appendContent(node.text)
                        }
                        currentFilter = null
                    }
                    // `linkFrom:`, `fileType:` and `fileName:` take one unvalidated token, so
                    // their answer is whatever text follows. Resolved here rather than by a parser
                    // rule: a rule broad enough to match any token would swallow ordinary search
                    // terms, since the parser has no memory of which filter preceded them.
                    is ContentNode -> {
                        val textParam = TEXT_FILTER_PARAMS[currentFilter]
                        val userParam = when (currentFilter) {
                            FilterType.FROM -> PARAM_AUTHOR_ID
                            FilterType.MENTIONS -> PARAM_MENTIONS
                            else -> null
                        }
                        val text = node.text.toString()
                        val userId = userParam?.let { searchData.getUserId(text) }
                        val channelIds = if (currentFilter == FilterType.IN) searchData.getChannelIds(text) else emptyList()
                        when {
                            userParam != null && userId != null -> appendParam(userParam, userId.toString())
                            channelIds.isNotEmpty() -> channelIds.forEach { appendParam(PARAM_CHANNEL_ID, it.toString()) }
                            textParam != null -> appendParam(textParam, node.text.toString())
                            else -> appendContent(node.text)
                        }
                        currentFilter = null
                    }
                    // Any other node kind leaves the pending filter in place.
                    else -> Unit
                }
            }
            if (content.isNotEmpty()) paramsMap[PARAM_CONTENT] = mutableListOf(content.joinToString(" "))
            return SearchQuery(paramsMap, includeNsfw)
        }
    }

    companion object {
        const val PARAM_AUTHOR_ID = "author_id"
        const val PARAM_MENTIONS = "mentions"
        const val PARAM_CHANNEL_ID = "channel_id"
        const val PARAM_HAS = "has"
        const val PARAM_CONTENT = "content"
        const val PARAM_AUTHOR_TYPE = "author_type"
        const val PARAM_LINK_HOSTNAME = "link_hostname"
        const val PARAM_ATTACHMENT_EXTENSION = "attachment_extension"
        const val PARAM_ATTACHMENT_FILENAME = "attachment_filename"
        const val PARAM_MIN_ID = "min_id"
        const val PARAM_MAX_ID = "max_id"
        const val PARAM_PINNED = "pinned"
        /** Client-side only; never sent. See [com.discord.utilities.search.query.node.answer.ScopeNode]. */
        const val PARAM_SCOPE = "scope"
        const val SCOPE_ALL = "all"
        const val SCOPE_CURRENT = "current"

        private val TEXT_FILTER_PARAMS = mapOf(
            FilterType.LINK_FROM to PARAM_LINK_HOSTNAME,
            FilterType.FILE_TYPE to PARAM_ATTACHMENT_EXTENSION,
            FilterType.FILE_NAME to PARAM_ATTACHMENT_FILENAME,
        )
    }
}
