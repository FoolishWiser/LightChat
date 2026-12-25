package com.qingyu.aichat.settings

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import java.util.UUID

/** 普通设置项（非敏感），保存在应用私有 SharedPreferences（qingyu_settings）。 */
class SettingsStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** API 基础地址，默认 https://opencode.ai/inference/go。 */
    var apiBaseUrl: String
        get() = prefs.getString(KEY_BASE_URL, DEFAULT_BASE_URL)?.takeIf { it.isNotBlank() } ?: DEFAULT_BASE_URL
        set(value) {
            val normalized = normalizeBaseUrl(value) ?: return
            prefs.edit().putString(KEY_BASE_URL, normalized).apply()
        }

    /** 当前/上次使用的模型 id，默认 deepseek-v4.1-flash。 */
    var modelId: String
        get() = prefs.getString(KEY_MODEL_ID, DEFAULT_MODEL)?.takeIf { it.isNotBlank() } ?: DEFAULT_MODEL
        set(value) {
            val normalized = value.trim()
            if (normalized.isEmpty()) return
            prefs.edit().putString(KEY_MODEL_ID, normalized).apply()
        }

    /** 未置顶会话最多保留数量，默认 50，范围 0..500（0 表示不限）。 */
    var maxNonPinned: Int
        get() = prefs.getInt(KEY_MAX_NON_PINNED, DEFAULT_MAX_NON_PINNED).coerceIn(MIN_MAX_NON_PINNED, MAX_MAX_NON_PINNED)
        set(value) {
            prefs.edit().putInt(KEY_MAX_NON_PINNED, value.coerceIn(MIN_MAX_NON_PINNED, MAX_MAX_NON_PINNED)).apply()
        }

    /** 联网搜索开关，默认开启。 */
    var webSearchEnabled: Boolean
        get() = prefs.getBoolean(KEY_WEB_SEARCH_ENABLED, true)
        set(value) {
            prefs.edit().putBoolean(KEY_WEB_SEARCH_ENABLED, value).apply()
        }

    /** 搜索引擎：auto/bing/anysearch/duckduckgo/searxng，默认 auto；未知值按 auto 处理。 */
    var searchEngine: String
        get() = prefs.getString(KEY_SEARCH_ENGINE, SEARCH_ENGINE_AUTO)?.takeIf { it in SEARCH_ENGINES } ?: SEARCH_ENGINE_AUTO
        set(value) {
            val normalized = if (value in SEARCH_ENGINES) value else SEARCH_ENGINE_AUTO
            prefs.edit().putString(KEY_SEARCH_ENGINE, normalized).apply()
        }

    /** 带入模型的上下文对话条目数量上限（含当前消息），默认 200，范围 1..200。 */
    var contextMessageLimit: Int
        get() = prefs.getInt(KEY_CONTEXT_MESSAGE_LIMIT, DEFAULT_CONTEXT_MESSAGE_LIMIT)
            .coerceIn(MIN_CONTEXT_MESSAGE_LIMIT, MAX_CONTEXT_MESSAGE_LIMIT)
        set(value) {
            prefs.edit().putInt(KEY_CONTEXT_MESSAGE_LIMIT, value.coerceIn(MIN_CONTEXT_MESSAGE_LIMIT, MAX_CONTEXT_MESSAGE_LIMIT)).apply()
        }

    /** 每次联网搜索的结果数量，默认 6，范围 3..10。 */
    var searchResultCount: Int
        get() = prefs.getInt(KEY_SEARCH_RESULT_COUNT, DEFAULT_SEARCH_RESULT_COUNT)
            .coerceIn(MIN_SEARCH_RESULT_COUNT, MAX_SEARCH_RESULT_COUNT)
        set(value) {
            prefs.edit().putInt(KEY_SEARCH_RESULT_COUNT, value.coerceIn(MIN_SEARCH_RESULT_COUNT, MAX_SEARCH_RESULT_COUNT)).apply()
        }

    /** 模型目录缓存 JSON（null 表示无缓存）。 */
    var modelsJson: String?
        get() = prefs.getString(KEY_MODELS_JSON, null)
        set(value) {
            val editor = prefs.edit()
            if (value == null) editor.remove(KEY_MODELS_JSON) else editor.putString(KEY_MODELS_JSON, value)
            editor.apply()
        }

    /** 模型目录缓存时间戳（毫秒），默认 0。 */
    var modelsFetchedAt: Long
        get() = prefs.getLong(KEY_MODELS_FETCHED_AT, 0L)
        set(value) {
            prefs.edit().putLong(KEY_MODELS_FETCHED_AT, value).apply()
        }

    /**
     * 安装级会话标识：用于非聊天请求（模型列表、额度、连通性探测）的 x-opencode-session，
     * 首次读取时生成并持久化，保证长期稳定、方便路由与缓存。
     */
    val installSessionId: String
        get() = synchronized(this) {
            prefs.getString(KEY_INSTALL_SESSION_ID, null)?.takeIf { it.isNotBlank() }
                ?: UUID.randomUUID().toString().also { prefs.edit().putString(KEY_INSTALL_SESSION_ID, it).apply() }
        }

    /** 最近一次回复计入 Go 额度的美元数（来自 usage.opencode.allowance，null 表示尚无记录）。 */
    val lastAllowanceUsd: Double?
        get() = if (prefs.contains(KEY_LAST_ALLOWANCE_USD)) prefs.getFloat(KEY_LAST_ALLOWANCE_USD, 0f).toDouble() else null

    /** 最近一次记录额度的本地时间戳（毫秒）。 */
    val lastAllowanceAt: Long
        get() = prefs.getLong(KEY_LAST_ALLOWANCE_AT, 0L)

    /** 记录最近一次回复的额度消耗；USD 为 null 或负数时忽略。 */
    fun recordAllowance(usd: Double?, now: Long) {
        if (usd == null || usd.isNaN() || usd.isInfinite() || usd < 0.0) return
        prefs.edit()
            .putFloat(KEY_LAST_ALLOWANCE_USD, usd.toFloat())
            .putLong(KEY_LAST_ALLOWANCE_AT, now)
            .apply()
    }

    /**
     * 保存 API Base URL：只接受 https，规范化（去首尾空白与尾部斜杠）后保存；
     * 非法输入返回 false 且不覆盖旧值。
     */
    fun saveBaseUrl(raw: String): Boolean {
        val normalized = normalizeBaseUrl(raw) ?: return false
        prefs.edit().putString(KEY_BASE_URL, normalized).apply()
        return true
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://opencode.ai/inference/go"
        const val DEFAULT_MODEL = "deepseek-v4.1-flash"

        const val SEARCH_ENGINE_AUTO = "auto"
        const val SEARCH_ENGINE_BING = "bing"
        const val SEARCH_ENGINE_ANYSEARCH = "anysearch"
        const val SEARCH_ENGINE_DUCKDUCKGO = "duckduckgo"
        const val SEARCH_ENGINE_SEARXNG = "searxng"

        /** 允许的搜索引擎取值。 */
        val SEARCH_ENGINES: Set<String> = setOf(
            SEARCH_ENGINE_AUTO,
            SEARCH_ENGINE_BING,
            SEARCH_ENGINE_ANYSEARCH,
            SEARCH_ENGINE_DUCKDUCKGO,
            SEARCH_ENGINE_SEARXNG
        )

        private const val PREFS_NAME = "qingyu_settings"
        private const val KEY_BASE_URL = "api_base_url"
        private const val KEY_MODEL_ID = "model_id"
        private const val KEY_MAX_NON_PINNED = "max_non_pinned"
        private const val KEY_WEB_SEARCH_ENABLED = "web_search_enabled"
        private const val KEY_SEARCH_ENGINE = "search_engine"
        private const val KEY_SEARCH_RESULT_COUNT = "search_result_count"
        private const val KEY_CONTEXT_MESSAGE_LIMIT = "context_message_limit"
        private const val KEY_MODELS_JSON = "models_json"
        private const val KEY_MODELS_FETCHED_AT = "models_fetched_at"
        private const val KEY_INSTALL_SESSION_ID = "install_session_id"
        private const val KEY_LAST_ALLOWANCE_USD = "last_allowance_usd"
        private const val KEY_LAST_ALLOWANCE_AT = "last_allowance_at"

        private const val DEFAULT_MAX_NON_PINNED = 50
        private const val MIN_MAX_NON_PINNED = 0
        private const val MAX_MAX_NON_PINNED = 500
        private const val DEFAULT_SEARCH_RESULT_COUNT = 6
        private const val MIN_SEARCH_RESULT_COUNT = 3
        private const val MAX_SEARCH_RESULT_COUNT = 10
        private const val DEFAULT_CONTEXT_MESSAGE_LIMIT = 200
        const val MIN_CONTEXT_MESSAGE_LIMIT = 1
        const val MAX_CONTEXT_MESSAGE_LIMIT = 200

        /** 校验并规范化 Base URL：仅接受带主机名的 https URL，去掉尾部斜杠。 */
        internal fun normalizeBaseUrl(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            if (trimmed.any { it.isWhitespace() }) return null
            val uri = try {
                Uri.parse(trimmed)
            } catch (_: Exception) {
                return null
            }
            if (!uri.scheme.equals("https", ignoreCase = true)) return null
            if (uri.host.isNullOrBlank()) return null
            if (uri.userInfo != null) return null
            if (uri.query != null || uri.fragment != null) return null
            val normalized = trimmed.trimEnd('/')
            if (normalized.isEmpty() || !normalized.startsWith("https://", ignoreCase = true)) return null
            return normalized
        }
    }
}
