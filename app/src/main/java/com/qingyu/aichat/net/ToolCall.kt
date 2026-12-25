package com.qingyu.aichat.net

/** 模型请求执行的一次函数工具调用；id 为回填工具结果时使用的 call_id。 */
data class ToolCall(
    val id: String,
    val name: String,
    val arguments: String,
    val itemId: String? = null
)

/** 流式响应中解析出的额度/用量信息；allowanceUsd 仅 Go 额度端点返回。 */
data class StreamUsage(
    val allowanceUsd: Double? = null,
    val inputTokens: Int? = null,
    val outputTokens: Int? = null,
    val totalTokens: Int? = null
)
