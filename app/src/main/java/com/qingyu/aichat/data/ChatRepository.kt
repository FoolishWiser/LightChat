package com.qingyu.aichat.data

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * 聊天数据同步仓储：所有方法在调用线程直接读写 SQLite，不访问 UI、不自行切线程。
 * 由调用方保证在后台线程调用；会话删除会级联清理消息/附件，并同步删除对应图片文件。
 */
class ChatRepository(
    private val helper: AppDatabase,
    private val imageStore: ImageStore
) {

    private val db: SQLiteDatabase
        get() = helper.writableDatabase

    /**
     * 在单个数据库事务中执行 [block]：任一步抛异常则整体回滚，
     * 避免发送/重试时留下半写入的用户消息或无法结束的 streaming 占位。
     */
    fun <T> inTransaction(block: () -> T): T {
        val database = db
        database.beginTransaction()
        try {
            val result = block()
            database.setTransactionSuccessful()
            return result
        } finally {
            database.endTransaction()
        }
    }

    // ---------- 会话 ----------

    /** 置顶在前（pinned_at DESC，null 用 last_used_at），其余 last_used_at DESC。 */
    fun listConversations(): List<Conversation> {
        val sql = "SELECT * FROM ${AppDatabase.TABLE_CONVERSATIONS} ORDER BY " +
            "${AppDatabase.COL_PINNED} DESC, " +
            "CASE WHEN ${AppDatabase.COL_PINNED} = 1 THEN COALESCE(${AppDatabase.COL_PINNED_AT}, ${AppDatabase.COL_LAST_USED_AT}) ELSE 0 END DESC, " +
            "${AppDatabase.COL_LAST_USED_AT} DESC, " +
            "${AppDatabase.COL_ID} DESC"
        val result = ArrayList<Conversation>()
        db.rawQuery(sql, null).use { cursor ->
            while (cursor.moveToNext()) result.add(readConversation(cursor))
        }
        return result
    }

    fun getConversation(id: String): Conversation? {
        db.rawQuery(
            "SELECT * FROM ${AppDatabase.TABLE_CONVERSATIONS} WHERE ${AppDatabase.COL_ID} = ? LIMIT 1",
            arrayOf(id)
        ).use { cursor ->
            return if (cursor.moveToFirst()) readConversation(cursor) else null
        }
    }

    fun createConversation(conversation: Conversation) {
        val values = ContentValues().apply {
            put(AppDatabase.COL_ID, conversation.id)
            put(AppDatabase.COL_TITLE, conversation.title)
            put(AppDatabase.COL_CREATED_AT, conversation.createdAt)
            put(AppDatabase.COL_LAST_USED_AT, conversation.lastUsedAt)
            put(AppDatabase.COL_PINNED, if (conversation.pinned) 1 else 0)
            if (conversation.pinnedAt != null) {
                put(AppDatabase.COL_PINNED_AT, conversation.pinnedAt)
            } else {
                putNull(AppDatabase.COL_PINNED_AT)
            }
            if (conversation.modelId != null) {
                put(AppDatabase.COL_MODEL_ID, conversation.modelId)
            } else {
                putNull(AppDatabase.COL_MODEL_ID)
            }
        }
        db.insertOrThrow(AppDatabase.TABLE_CONVERSATIONS, null, values)
    }

    fun updateConversationTitle(id: String, title: String) {
        val values = ContentValues().apply { put(AppDatabase.COL_TITLE, title) }
        db.update(AppDatabase.TABLE_CONVERSATIONS, values, "${AppDatabase.COL_ID} = ?", arrayOf(id))
    }

    fun touchConversation(id: String, now: Long) {
        val values = ContentValues().apply { put(AppDatabase.COL_LAST_USED_AT, now) }
        db.update(AppDatabase.TABLE_CONVERSATIONS, values, "${AppDatabase.COL_ID} = ?", arrayOf(id))
    }

    /** 置顶时记录 pinned_at = now；取消置顶时 pinned_at 置空。 */
    fun setPinned(id: String, pinned: Boolean, now: Long) {
        val values = ContentValues().apply {
            put(AppDatabase.COL_PINNED, if (pinned) 1 else 0)
            if (pinned) {
                put(AppDatabase.COL_PINNED_AT, now)
            } else {
                putNull(AppDatabase.COL_PINNED_AT)
            }
        }
        db.update(AppDatabase.TABLE_CONVERSATIONS, values, "${AppDatabase.COL_ID} = ?", arrayOf(id))
    }

    fun setConversationModel(id: String, modelId: String) {
        val values = ContentValues().apply { put(AppDatabase.COL_MODEL_ID, modelId) }
        db.update(AppDatabase.TABLE_CONVERSATIONS, values, "${AppDatabase.COL_ID} = ?", arrayOf(id))
    }

    /** 级联删除消息/附件，并删除对应图片文件。 */
    fun deleteConversation(id: String) {
        val paths = ArrayList<String>()
        db.beginTransaction()
        try {
            db.rawQuery(
                "SELECT a.${AppDatabase.COL_PATH} FROM ${AppDatabase.TABLE_ATTACHMENTS} a " +
                    "INNER JOIN ${AppDatabase.TABLE_MESSAGES} m ON a.${AppDatabase.COL_MESSAGE_ID} = m.${AppDatabase.COL_ID} " +
                    "WHERE m.${AppDatabase.COL_CONVERSATION_ID} = ?",
                arrayOf(id)
            ).use { cursor ->
                while (cursor.moveToNext()) paths.add(cursor.getString(0))
            }
            db.delete(
                AppDatabase.TABLE_ATTACHMENTS,
                "${AppDatabase.COL_MESSAGE_ID} IN (SELECT ${AppDatabase.COL_ID} FROM ${AppDatabase.TABLE_MESSAGES} WHERE ${AppDatabase.COL_CONVERSATION_ID} = ?)",
                arrayOf(id)
            )
            db.delete(AppDatabase.TABLE_MESSAGES, "${AppDatabase.COL_CONVERSATION_ID} = ?", arrayOf(id))
            db.delete(AppDatabase.TABLE_CONVERSATIONS, "${AppDatabase.COL_ID} = ?", arrayOf(id))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        for (path in paths.distinct()) imageStore.deleteFile(path)
    }

    /** 删除所有会话、消息、附件记录及其对应的图片文件。 */
    fun deleteAllConversations() {
        val paths = ArrayList<String>()
        db.beginTransaction()
        try {
            db.rawQuery("SELECT ${AppDatabase.COL_PATH} FROM ${AppDatabase.TABLE_ATTACHMENTS}", null).use { cursor ->
                while (cursor.moveToNext()) paths.add(cursor.getString(0))
            }
            db.delete(AppDatabase.TABLE_ATTACHMENTS, null, null)
            db.delete(AppDatabase.TABLE_MESSAGES, null, null)
            db.delete(AppDatabase.TABLE_CONVERSATIONS, null, null)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        for (path in paths.distinct()) imageStore.deleteFile(path)
    }

    // ---------- 消息 ----------

    /**
     * 返回按 id 升序的消息。
     * beforeId 不为 null 时只取 id < beforeId 的最近 limit 条；beforeId 为 null 时取最近 limit 条。
     */
    fun listMessages(conversationId: String, limit: Int, beforeId: Long? = null): List<Message> {
        if (limit <= 0) return emptyList()
        val where: String
        val args: Array<String>
        if (beforeId != null) {
            where = "${AppDatabase.COL_CONVERSATION_ID} = ? AND ${AppDatabase.COL_ID} < ?"
            args = arrayOf(conversationId, beforeId.toString())
        } else {
            where = "${AppDatabase.COL_CONVERSATION_ID} = ?"
            args = arrayOf(conversationId)
        }
        val descending = ArrayList<Message>()
        db.rawQuery(
            "SELECT * FROM ${AppDatabase.TABLE_MESSAGES} WHERE $where ORDER BY ${AppDatabase.COL_ID} DESC LIMIT ?",
            args + limit.toString()
        ).use { cursor ->
            while (cursor.moveToNext()) descending.add(readMessage(cursor))
        }
        descending.reverse()
        return descending
    }

    /** 最近 limit 条消息，按 id 升序（用于构造模型上下文）。 */
    fun listMessagesForContext(conversationId: String, limit: Int = 200): List<Message> {
        return listMessages(conversationId, limit, null)
    }

    fun getMessage(id: Long): Message? {
        db.rawQuery(
            "SELECT * FROM ${AppDatabase.TABLE_MESSAGES} WHERE ${AppDatabase.COL_ID} = ? LIMIT 1",
            arrayOf(id.toString())
        ).use { cursor ->
            return if (cursor.moveToFirst()) readMessage(cursor) else null
        }
    }

    fun insertMessage(
        conversationId: String,
        role: String,
        content: String,
        reasoning: String = "",
        status: String = Message.STATUS_DONE,
        error: String? = null,
        createdAt: Long,
        webSearch: Boolean = false,
        searchQuery: String? = null,
        searchState: String = Message.SEARCH_NONE,
        sources: List<SearchSource> = emptyList(),
        toolSteps: List<ToolStep> = emptyList()
    ): Message {
        val values = ContentValues().apply {
            put(AppDatabase.COL_CONVERSATION_ID, conversationId)
            put(AppDatabase.COL_ROLE, role)
            put(AppDatabase.COL_CONTENT, content)
            put(AppDatabase.COL_REASONING, reasoning)
            put(AppDatabase.COL_STATUS, status)
            if (error != null) put(AppDatabase.COL_ERROR, error) else putNull(AppDatabase.COL_ERROR)
            put(AppDatabase.COL_CREATED_AT, createdAt)
            put(AppDatabase.COL_UPDATED_AT, createdAt)
            put(AppDatabase.COL_WEB_SEARCH, if (webSearch) 1 else 0)
            if (searchQuery != null) put(AppDatabase.COL_SEARCH_QUERY, searchQuery) else putNull(AppDatabase.COL_SEARCH_QUERY)
            put(AppDatabase.COL_SEARCH_STATE, searchState)
            put(AppDatabase.COL_SOURCES, encodeSources(sources))
            put(AppDatabase.COL_TOOL_STEPS, ToolStepsCodec.encode(toolSteps))
        }
        val id = db.insertOrThrow(AppDatabase.TABLE_MESSAGES, null, values)
        return Message(
            id = id,
            conversationId = conversationId,
            role = role,
            content = content,
            reasoning = reasoning,
            status = status,
            error = error,
            createdAt = createdAt,
            updatedAt = createdAt,
            webSearch = webSearch,
            searchQuery = searchQuery,
            searchState = searchState,
            sources = sources,
            toolSteps = toolSteps
        )
    }

    fun insertAttachment(messageId: Long, image: StoredImage, createdAt: Long): Attachment {
        val values = ContentValues().apply {
            put(AppDatabase.COL_MESSAGE_ID, messageId)
            put(AppDatabase.COL_PATH, image.path)
            put(AppDatabase.COL_MIME, image.mime)
            put(AppDatabase.COL_WIDTH, image.width)
            put(AppDatabase.COL_HEIGHT, image.height)
            put(AppDatabase.COL_SIZE, image.size)
            put(AppDatabase.COL_CREATED_AT, createdAt)
        }
        val id = db.insertOrThrow(AppDatabase.TABLE_ATTACHMENTS, null, values)
        return Attachment(
            id = id,
            messageId = messageId,
            path = image.path,
            mime = image.mime,
            width = image.width,
            height = image.height,
            size = image.size,
            createdAt = createdAt
        )
    }

    /** 更新 assistant 消息的正文、推理、状态、错误、搜索状态与来源（不修改 search_query / web_search）。 */
    fun updateAssistantMessage(
        id: Long,
        content: String,
        reasoning: String,
        status: String,
        error: String?,
        searchState: String,
        sources: List<SearchSource>,
        toolSteps: List<ToolStep> = emptyList(),
        updatedAt: Long
    ) {
        val values = ContentValues().apply {
            put(AppDatabase.COL_CONTENT, content)
            put(AppDatabase.COL_REASONING, reasoning)
            put(AppDatabase.COL_STATUS, status)
            if (error != null) put(AppDatabase.COL_ERROR, error) else putNull(AppDatabase.COL_ERROR)
            put(AppDatabase.COL_SEARCH_STATE, searchState)
            put(AppDatabase.COL_SOURCES, encodeSources(sources))
            put(AppDatabase.COL_TOOL_STEPS, ToolStepsCodec.encode(toolSteps))
            put(AppDatabase.COL_UPDATED_AT, updatedAt)
        }
        db.update(AppDatabase.TABLE_MESSAGES, values, "${AppDatabase.COL_ID} = ?", arrayOf(id.toString()))
    }

    /** 更新消息正文/推理/状态/错误与更新时间，保留全部 search 字段不变。 */
    fun updateMessage(id: Long, content: String, reasoning: String, status: String, error: String?, updatedAt: Long) {
        val values = ContentValues().apply {
            put(AppDatabase.COL_CONTENT, content)
            put(AppDatabase.COL_REASONING, reasoning)
            put(AppDatabase.COL_STATUS, status)
            if (error != null) put(AppDatabase.COL_ERROR, error) else putNull(AppDatabase.COL_ERROR)
            put(AppDatabase.COL_UPDATED_AT, updatedAt)
        }
        db.update(AppDatabase.TABLE_MESSAGES, values, "${AppDatabase.COL_ID} = ?", arrayOf(id.toString()))
    }

    // ---------- 附件 ----------

    /** 返回存在附件的消息对应的附件列表（每条消息按附件 id 升序）；无附件的消息不包含在结果 map 中。 */
    fun attachmentsFor(messageIds: List<Long>): Map<Long, List<Attachment>> {
        if (messageIds.isEmpty()) return emptyMap()
        val result = LinkedHashMap<Long, MutableList<Attachment>>()
        val distinctIds = messageIds.distinct()
        var start = 0
        while (start < distinctIds.size) {
            val end = minOf(start + MAX_SQL_VARIABLES, distinctIds.size)
            val chunk = distinctIds.subList(start, end)
            val placeholders = chunk.joinToString(",") { "?" }
            val args = chunk.map { it.toString() }.toTypedArray()
            db.rawQuery(
                "SELECT * FROM ${AppDatabase.TABLE_ATTACHMENTS} WHERE ${AppDatabase.COL_MESSAGE_ID} IN ($placeholders) " +
                    "ORDER BY ${AppDatabase.COL_MESSAGE_ID} ASC, ${AppDatabase.COL_ID} ASC",
                args
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val attachment = readAttachment(cursor)
                    result.getOrPut(attachment.messageId) { ArrayList() }.add(attachment)
                }
            }
            start = end
        }
        return result
    }

    /** 所有附件引用的图片路径（用于启动时的孤儿图片清理）。 */
    fun allAttachmentPaths(): Set<String> {
        val result = LinkedHashSet<String>()
        db.rawQuery("SELECT DISTINCT ${AppDatabase.COL_PATH} FROM ${AppDatabase.TABLE_ATTACHMENTS}", null).use { cursor ->
            while (cursor.moveToNext()) {
                val path = cursor.getString(0)
                if (!path.isNullOrEmpty()) result.add(path)
            }
        }
        return result
    }

    /** 把所有仍处于 streaming 的消息标记为 interrupted（error = "生成被中断"），并把未完成的工具步骤标为 cancelled，返回受影响行数。 */
    fun markStreamingInterrupted(now: Long): Int {
        val streaming = ArrayList<Pair<Long, String>>()
        db.rawQuery(
            "SELECT ${AppDatabase.COL_ID}, ${AppDatabase.COL_TOOL_STEPS} FROM ${AppDatabase.TABLE_MESSAGES} WHERE ${AppDatabase.COL_STATUS} = ?",
            arrayOf(Message.STATUS_STREAMING)
        ).use { cursor ->
            while (cursor.moveToNext()) {
                streaming.add(cursor.getLong(0) to (cursor.getString(1) ?: "[]"))
            }
        }
        for ((id, rawSteps) in streaming) {
            val steps = ToolStepsCodec.decode(rawSteps).map { step ->
                if (step.state == ToolStep.STATE_RUNNING) step.copy(state = ToolStep.STATE_CANCELLED) else step
            }
            val values = ContentValues().apply {
                put(AppDatabase.COL_STATUS, Message.STATUS_INTERRUPTED)
                put(AppDatabase.COL_ERROR, "生成被中断")
                put(AppDatabase.COL_UPDATED_AT, now)
                put(AppDatabase.COL_TOOL_STEPS, ToolStepsCodec.encode(steps))
            }
            db.update(AppDatabase.TABLE_MESSAGES, values, "${AppDatabase.COL_ID} = ?", arrayOf(id.toString()))
        }
        return streaming.size
    }

    /** 按 RetentionPolicy 淘汰超出上限的会话，删除并返回被删会话 id 列表。 */
    fun applyRetention(maxNonPinned: Int, protectedIds: Set<String>): List<String> {
        val toDelete = RetentionPolicy.selectForDeletion(listConversations(), maxNonPinned, protectedIds)
        val deletedIds = ArrayList<String>(toDelete.size)
        for (conversation in toDelete) {
            deleteConversation(conversation.id)
            deletedIds.add(conversation.id)
        }
        return deletedIds
    }

    // ---------- 行映射 ----------

    private fun readConversation(cursor: Cursor): Conversation {
        val pinnedAtIndex = cursor.getColumnIndexOrThrow(AppDatabase.COL_PINNED_AT)
        val modelIdIndex = cursor.getColumnIndexOrThrow(AppDatabase.COL_MODEL_ID)
        return Conversation(
            id = cursor.getString(cursor.getColumnIndexOrThrow(AppDatabase.COL_ID)),
            title = cursor.getString(cursor.getColumnIndexOrThrow(AppDatabase.COL_TITLE)),
            createdAt = cursor.getLong(cursor.getColumnIndexOrThrow(AppDatabase.COL_CREATED_AT)),
            lastUsedAt = cursor.getLong(cursor.getColumnIndexOrThrow(AppDatabase.COL_LAST_USED_AT)),
            pinned = cursor.getInt(cursor.getColumnIndexOrThrow(AppDatabase.COL_PINNED)) != 0,
            pinnedAt = if (cursor.isNull(pinnedAtIndex)) null else cursor.getLong(pinnedAtIndex),
            modelId = if (cursor.isNull(modelIdIndex)) null else cursor.getString(modelIdIndex)
        )
    }

    private fun readMessage(cursor: Cursor): Message {
        val errorIndex = cursor.getColumnIndexOrThrow(AppDatabase.COL_ERROR)
        val searchQueryIndex = cursor.getColumnIndexOrThrow(AppDatabase.COL_SEARCH_QUERY)
        return Message(
            id = cursor.getLong(cursor.getColumnIndexOrThrow(AppDatabase.COL_ID)),
            conversationId = cursor.getString(cursor.getColumnIndexOrThrow(AppDatabase.COL_CONVERSATION_ID)),
            role = cursor.getString(cursor.getColumnIndexOrThrow(AppDatabase.COL_ROLE)),
            content = cursor.getString(cursor.getColumnIndexOrThrow(AppDatabase.COL_CONTENT)) ?: "",
            reasoning = cursor.getString(cursor.getColumnIndexOrThrow(AppDatabase.COL_REASONING)) ?: "",
            status = cursor.getString(cursor.getColumnIndexOrThrow(AppDatabase.COL_STATUS)) ?: Message.STATUS_DONE,
            error = if (cursor.isNull(errorIndex)) null else cursor.getString(errorIndex),
            createdAt = cursor.getLong(cursor.getColumnIndexOrThrow(AppDatabase.COL_CREATED_AT)),
            updatedAt = cursor.getLong(cursor.getColumnIndexOrThrow(AppDatabase.COL_UPDATED_AT)),
            webSearch = cursor.getInt(cursor.getColumnIndexOrThrow(AppDatabase.COL_WEB_SEARCH)) != 0,
            searchQuery = if (cursor.isNull(searchQueryIndex)) null else cursor.getString(searchQueryIndex),
            searchState = cursor.getString(cursor.getColumnIndexOrThrow(AppDatabase.COL_SEARCH_STATE)) ?: Message.SEARCH_NONE,
            sources = decodeSources(cursor.getString(cursor.getColumnIndexOrThrow(AppDatabase.COL_SOURCES))),
            toolSteps = decodeToolSteps(cursor)
        )
    }

    private fun decodeToolSteps(cursor: Cursor): List<ToolStep> {
        val index = cursor.getColumnIndex(AppDatabase.COL_TOOL_STEPS)
        if (index < 0 || cursor.isNull(index)) return emptyList()
        return ToolStepsCodec.decode(cursor.getString(index))
    }

    private fun readAttachment(cursor: Cursor): Attachment {
        return Attachment(
            id = cursor.getLong(cursor.getColumnIndexOrThrow(AppDatabase.COL_ID)),
            messageId = cursor.getLong(cursor.getColumnIndexOrThrow(AppDatabase.COL_MESSAGE_ID)),
            path = cursor.getString(cursor.getColumnIndexOrThrow(AppDatabase.COL_PATH)),
            mime = cursor.getString(cursor.getColumnIndexOrThrow(AppDatabase.COL_MIME)),
            width = cursor.getInt(cursor.getColumnIndexOrThrow(AppDatabase.COL_WIDTH)),
            height = cursor.getInt(cursor.getColumnIndexOrThrow(AppDatabase.COL_HEIGHT)),
            size = cursor.getLong(cursor.getColumnIndexOrThrow(AppDatabase.COL_SIZE)),
            createdAt = cursor.getLong(cursor.getColumnIndexOrThrow(AppDatabase.COL_CREATED_AT))
        )
    }

    private companion object {
        /** 单条 SQL 的绑定参数上限，保守取值（SQLite 默认 999）。 */
        const val MAX_SQL_VARIABLES = 500
    }
}

/** SearchSource 列表编码为 JSON 数组；空列表存 "[]"。 */
private fun encodeSources(sources: List<SearchSource>): String {
    if (sources.isEmpty()) return "[]"
    return try {
        val array = JSONArray()
        for (source in sources) {
            array.put(
                JSONObject()
                    .put("title", source.title)
                    .put("url", source.url)
                    .put("snippet", source.snippet)
                    .put("engine", source.engine)
            )
        }
        array.toString()
    } catch (_: JSONException) {
        "[]"
    }
}

/** 解码 sources 列；空值、非法 JSON 或非对象元素均安全忽略。 */
private fun decodeSources(raw: String?): List<SearchSource> {
    if (raw.isNullOrBlank()) return emptyList()
    return try {
        val array = JSONArray(raw)
        val result = ArrayList<SearchSource>(array.length())
        for (index in 0 until array.length()) {
            val obj = array.optJSONObject(index) ?: continue
            result.add(
                SearchSource(
                    title = obj.optString("title", ""),
                    url = obj.optString("url", ""),
                    snippet = obj.optString("snippet", ""),
                    engine = obj.optString("engine", "")
                )
            )
        }
        result
    } catch (_: JSONException) {
        emptyList()
    }
}
