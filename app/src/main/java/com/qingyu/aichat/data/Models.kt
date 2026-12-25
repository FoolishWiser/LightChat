package com.qingyu.aichat.data

/** 会话。title 由首条用户消息生成，pinned 会话不参与自动保留上限清理。 */
data class Conversation(
    val id: String,
    val title: String,
    val createdAt: Long,
    val lastUsedAt: Long,
    val pinned: Boolean,
    val pinnedAt: Long?,
    val modelId: String?
)

/** 一条聊天消息。role: user / assistant。status 见 Message.STATUS_*。 */
data class Message(
    val id: Long,
    val conversationId: String,
    val role: String,
    val content: String,
    val reasoning: String,
    val status: String,
    val error: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val webSearch: Boolean,
    val searchQuery: String?,
    val searchState: String,
    val sources: List<SearchSource>,
    val toolSteps: List<ToolStep> = emptyList()
) {
    val isUser: Boolean get() = role == ROLE_USER
    val isAssistant: Boolean get() = role == ROLE_ASSISTANT
    val isStreaming: Boolean get() = status == STATUS_STREAMING
    val isFinished: Boolean get() = status == STATUS_DONE

    companion object {
        const val ROLE_USER = "user"
        const val ROLE_ASSISTANT = "assistant"

        const val STATUS_STREAMING = "streaming"
        const val STATUS_DONE = "done"
        const val STATUS_ERROR = "error"
        const val STATUS_CANCELLED = "cancelled"
        const val STATUS_INTERRUPTED = "interrupted"

        const val SEARCH_NONE = "none"
        const val SEARCH_SEARCHING = "searching"
        const val SEARCH_DONE = "done"
        const val SEARCH_FAILED = "failed"
    }
}

/** 消息附件（本地图片文件，位于应用私有 filesDir/images）。 */
data class Attachment(
    val id: Long,
    val messageId: Long,
    val path: String,
    val mime: String,
    val width: Int,
    val height: Int,
    val size: Long,
    val createdAt: Long
)

/** 联网搜索来源，sources 列以 JSON 数组存储。 */
data class SearchSource(
    val title: String,
    val url: String,
    val snippet: String,
    val engine: String = ""
)

/** 用户消息及其附件，供 UI 渲染和上下文构造使用。 */
data class MessageUi(
    val message: Message,
    val attachments: List<Attachment> = emptyList()
)

/** 已在后台压缩并存入应用私有目录的图片，等待随消息一起落库。 */
data class StoredImage(
    val path: String,
    val mime: String,
    val width: Int,
    val height: Int,
    val size: Long
)
