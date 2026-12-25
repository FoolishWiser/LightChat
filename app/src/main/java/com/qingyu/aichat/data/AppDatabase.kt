package com.qingyu.aichat.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * 应用数据库（qingyu.db，版本 2）：
 * - 启用 WAL；
 * - onConfigure 开启外键约束，messages / attachments 通过 ON DELETE CASCADE 级联删除；
 * - 表与列命名与 data/Models.kt 一一对应；
 * - v2 为 messages 增加 tool_steps 列（JSON），v1→v2 原地迁移不丢历史。
 */
class AppDatabase(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DATABASE_NAME, null, DATABASE_VERSION) {

    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_CONVERSATIONS (
                $COL_ID TEXT PRIMARY KEY NOT NULL,
                $COL_TITLE TEXT NOT NULL,
                $COL_CREATED_AT INTEGER NOT NULL,
                $COL_LAST_USED_AT INTEGER NOT NULL,
                $COL_PINNED INTEGER NOT NULL DEFAULT 0,
                $COL_PINNED_AT INTEGER,
                $COL_MODEL_ID TEXT
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_MESSAGES (
                $COL_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                $COL_CONVERSATION_ID TEXT NOT NULL,
                $COL_ROLE TEXT NOT NULL,
                $COL_CONTENT TEXT NOT NULL DEFAULT '',
                $COL_REASONING TEXT NOT NULL DEFAULT '',
                $COL_STATUS TEXT NOT NULL,
                $COL_ERROR TEXT,
                $COL_CREATED_AT INTEGER NOT NULL,
                $COL_UPDATED_AT INTEGER NOT NULL,
                $COL_WEB_SEARCH INTEGER NOT NULL DEFAULT 0,
                $COL_SEARCH_QUERY TEXT,
                $COL_SEARCH_STATE TEXT NOT NULL DEFAULT 'none',
                $COL_SOURCES TEXT NOT NULL DEFAULT '[]',
                $COL_TOOL_STEPS TEXT NOT NULL DEFAULT '[]',
                FOREIGN KEY ($COL_CONVERSATION_ID) REFERENCES $TABLE_CONVERSATIONS($COL_ID) ON DELETE CASCADE
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_ATTACHMENTS (
                $COL_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                $COL_MESSAGE_ID INTEGER NOT NULL,
                $COL_PATH TEXT NOT NULL,
                $COL_MIME TEXT NOT NULL,
                $COL_WIDTH INTEGER NOT NULL DEFAULT 0,
                $COL_HEIGHT INTEGER NOT NULL DEFAULT 0,
                $COL_SIZE INTEGER NOT NULL DEFAULT 0,
                $COL_CREATED_AT INTEGER NOT NULL,
                FOREIGN KEY ($COL_MESSAGE_ID) REFERENCES $TABLE_MESSAGES($COL_ID) ON DELETE CASCADE
            )
            """.trimIndent()
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_messages_conversation ON $TABLE_MESSAGES($COL_CONVERSATION_ID, $COL_ID)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_conversations_pinned ON $TABLE_CONVERSATIONS($COL_PINNED, $COL_PINNED_AT)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_conversations_last_used ON $TABLE_CONVERSATIONS($COL_LAST_USED_AT)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_attachments_message ON $TABLE_ATTACHMENTS($COL_MESSAGE_ID)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            // v1 → v2：保留全部会话、消息、附件与搜索来源，只追加工具步骤列。
            db.execSQL("ALTER TABLE $TABLE_MESSAGES ADD COLUMN $COL_TOOL_STEPS TEXT NOT NULL DEFAULT '[]'")
        }
        if (oldVersion < 1) {
            // 不存在 v0 数据库；仅作防御性兜底。
            db.execSQL("DROP TABLE IF EXISTS $TABLE_ATTACHMENTS")
            db.execSQL("DROP TABLE IF EXISTS $TABLE_MESSAGES")
            db.execSQL("DROP TABLE IF EXISTS $TABLE_CONVERSATIONS")
            onCreate(db)
        }
    }

    companion object {
        const val DATABASE_NAME = "qingyu.db"
        const val DATABASE_VERSION = 2

        internal const val TABLE_CONVERSATIONS = "conversations"
        internal const val TABLE_MESSAGES = "messages"
        internal const val TABLE_ATTACHMENTS = "attachments"

        internal const val COL_ID = "id"
        internal const val COL_TITLE = "title"
        internal const val COL_CREATED_AT = "created_at"
        internal const val COL_LAST_USED_AT = "last_used_at"
        internal const val COL_PINNED = "pinned"
        internal const val COL_PINNED_AT = "pinned_at"
        internal const val COL_MODEL_ID = "model_id"

        internal const val COL_CONVERSATION_ID = "conversation_id"
        internal const val COL_ROLE = "role"
        internal const val COL_CONTENT = "content"
        internal const val COL_REASONING = "reasoning"
        internal const val COL_STATUS = "status"
        internal const val COL_ERROR = "error"
        internal const val COL_UPDATED_AT = "updated_at"
        internal const val COL_WEB_SEARCH = "web_search"
        internal const val COL_SEARCH_QUERY = "search_query"
        internal const val COL_SEARCH_STATE = "search_state"
        internal const val COL_SOURCES = "sources"
        internal const val COL_TOOL_STEPS = "tool_steps"

        internal const val COL_MESSAGE_ID = "message_id"
        internal const val COL_PATH = "path"
        internal const val COL_MIME = "mime"
        internal const val COL_WIDTH = "width"
        internal const val COL_HEIGHT = "height"
        internal const val COL_SIZE = "size"
    }
}
