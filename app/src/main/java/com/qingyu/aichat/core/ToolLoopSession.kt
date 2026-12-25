package com.qingyu.aichat.core

import com.qingyu.aichat.data.Message
import com.qingyu.aichat.data.SearchSource
import com.qingyu.aichat.data.ToolStep
import java.net.URI

/** 一次工具调用轮次的结果登记（保留全局编号）。 */
data class NumberedSource(val number: Int, val source: SearchSource)

data class SearchRegistration(val accepted: List<NumberedSource>, val skipped: Int)

/**
 * 联网工具循环的纯 Kotlin 状态：来源去重与全局编号、预算计数、工具步骤与最终搜索状态。
 * 不做任何网络 I/O，也不触碰数据库，便于单测与在 ChatController 中按序调用。
 */
class ToolLoopSession {

    private val sourceList = ArrayList<SearchSource>()
    private val stepList = ArrayList<ToolStep>()
    private var searchCalls = 0
    private var fetchCalls = 0
    private var resultChars = 0

    var anyAttempt: Boolean = false
        private set
    var anySuccess: Boolean = false
        private set

    fun sources(): List<SearchSource> = sourceList.toList()

    fun steps(): List<ToolStep> = stepList.toList()

    fun searchCalls(): Int = searchCalls

    fun fetchCalls(): Int = fetchCalls

    fun canCall(kind: String): Boolean = when (kind) {
        ToolStep.KIND_SEARCH -> searchCalls < MAX_SEARCH_CALLS
        ToolStep.KIND_FETCH -> fetchCalls < MAX_FETCH_CALLS
        else -> false
    }

    fun remainingResultChars(): Int = (MAX_TOOL_RESULT_CHARS - resultChars).coerceAtLeast(0)

    /** 开始一次工具调用并登记为 RUNNING 步骤，返回步骤下标；预算不足时返回 -1。 */
    fun beginCall(kind: String, target: String): Int {
        if (!canCall(kind)) return -1
        when (kind) {
            ToolStep.KIND_SEARCH -> searchCalls++
            ToolStep.KIND_FETCH -> fetchCalls++
        }
        anyAttempt = true
        stepList.add(ToolStep(kind = kind, target = target, state = ToolStep.STATE_RUNNING))
        return stepList.lastIndex
    }

    fun updateStep(index: Int, step: ToolStep) {
        if (index in stepList.indices) stepList[index] = step
    }

    fun cancelRunningSteps() {
        for (i in stepList.indices) {
            if (stepList[i].state == ToolStep.STATE_RUNNING) {
                stepList[i] = stepList[i].copy(state = ToolStep.STATE_CANCELLED)
            }
        }
    }

    fun failRunningSteps(error: String?) {
        for (i in stepList.indices) {
            if (stepList[i].state == ToolStep.STATE_RUNNING) {
                stepList[i] = stepList[i].copy(state = ToolStep.STATE_FAILED, error = error)
            }
        }
    }

    /** 把一次工具结果限制在单次与总预算内；返回实际纳入的文本（可能为空）。 */
    fun consumeResult(text: String, perCallLimit: Int): String {
        val remaining = remainingResultChars()
        if (remaining <= 0) return ""
        val cap = minOf(perCallLimit, remaining)
        if (cap <= 0) return ""
        val clipped = if (text.length <= cap) text else text.take((cap - 1).coerceAtLeast(1)) + "…"
        resultChars += clipped.length
        return clipped
    }

    /** 登记一次搜索的结果：按 URL 去重并分配/复用全局编号；超出全局来源上限的跳过。 */
    fun registerSearchResults(results: List<SearchSource>): SearchRegistration {
        val accepted = ArrayList<NumberedSource>()
        val seenNumbers = HashSet<Int>()
        var skipped = 0
        for (raw in results) {
            val url = raw.url.trim()
            if (url.isEmpty()) continue
            var index = sourceList.indexOfFirst { it.url == url }
            if (index < 0) {
                if (sourceList.size >= MAX_SOURCES) {
                    skipped++
                    continue
                }
                val source = SearchSource(
                    title = raw.title.trim().ifBlank { url },
                    url = url,
                    snippet = raw.snippet.trim(),
                    engine = raw.engine
                )
                sourceList.add(source)
                index = sourceList.lastIndex
            }
            val number = index + 1
            if (seenNumbers.add(number)) accepted.add(NumberedSource(number, sourceList[index]))
        }
        return SearchRegistration(accepted, skipped)
    }

    /**
     * 登记一次网页读取：请求 URL 或最终 URL 命中已有来源时复用编号并更新为最终 URL/标题/摘要，
     * 否则新增编号（engine=网页阅读）；来源已达上限时返回 null。
     */
    fun registerFetchedPage(
        requestedUrl: String,
        finalUrl: String,
        title: String,
        description: String
    ): NumberedSource? {
        val requested = requestedUrl.trim()
        val final = finalUrl.trim().ifBlank { requested }
        if (final.isEmpty()) return null
        var index = sourceList.indexOfFirst { it.url == final }
        if (index < 0) index = sourceList.indexOfFirst { it.url == requested }
        val cleanTitle = title.trim().ifBlank { hostLabel(final) }
        val snippet = description.trim()
        if (index >= 0) {
            val updated = SearchSource(cleanTitle, final, snippet, ENGINE_WEB_FETCH)
            sourceList[index] = updated
            return NumberedSource(index + 1, updated)
        }
        if (sourceList.size >= MAX_SOURCES) return null
        val added = SearchSource(cleanTitle, final, snippet, ENGINE_WEB_FETCH)
        sourceList.add(added)
        return NumberedSource(sourceList.size, added)
    }

    /** 记录一次工具调用成功产出有效结果（搜索有结果或网页读取成功）。 */
    fun noteSuccess() {
        anySuccess = true
    }

    /** 本轮结束后的 searchState：有成功为 DONE，有尝试但全失败为 FAILED，否则 NONE。 */
    fun finalSearchState(webSearch: Boolean): String = when {
        !webSearch -> Message.SEARCH_NONE
        anySuccess -> Message.SEARCH_DONE
        anyAttempt -> Message.SEARCH_FAILED
        else -> Message.SEARCH_NONE
    }

    private fun hostLabel(url: String): String {
        return try {
            URI(url).host?.takeIf { it.isNotBlank() } ?: url
        } catch (_: Throwable) {
            url
        }
    }

    companion object {
        const val MAX_TOOL_ROUNDS = 5
        const val MAX_SEARCH_CALLS = 8
        const val MAX_FETCH_CALLS = 4
        const val MAX_QUERY_CHARS = 200
        const val MAX_SOURCES = 30
        const val MAX_SEARCH_SNIPPET_CHARS = 400
        const val MAX_SEARCH_TOOL_RESULT_CHARS = 2500
        const val MAX_FETCH_TOOL_RESULT_CHARS = 6000
        const val MAX_TOOL_RESULT_CHARS = 16000
        const val ENGINE_WEB_FETCH = "网页阅读"
    }
}
