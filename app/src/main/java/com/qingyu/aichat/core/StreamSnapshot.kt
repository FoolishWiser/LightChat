package com.qingyu.aichat.core

import com.qingyu.aichat.data.SearchSource
import com.qingyu.aichat.data.ToolStep

/** 当前活动流的内存快照，供 UI 在流式期间实时渲染。 */
data class StreamSnapshot(
    val conversationId: String,
    val userMessageId: Long,
    val assistantMessageId: Long,
    val content: String,
    val reasoning: String,
    val status: String,
    val searchState: String,
    val searchQuery: String?,
    val sources: List<SearchSource>,
    val error: String?,
    val toolSteps: List<ToolStep> = emptyList()
)
