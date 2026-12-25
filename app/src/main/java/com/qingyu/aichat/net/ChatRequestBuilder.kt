package com.qingyu.aichat.net

import com.qingyu.aichat.data.PromptMessage
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.Locale

/** 构造 OpenAI 兼容的 chat/completions 请求体与请求头。 */
object ChatRequestBuilder {

    private const val PLACEHOLDER = "[图片]"

    fun build(
        model: String,
        systemPrompt: String,
        messages: List<PromptMessage>,
        imageBase64: (String) -> String?
    ): String = buildWithTools(
        model = model,
        systemPrompt = systemPrompt,
        messages = messages,
        imageBase64 = imageBase64,
        tools = null,
        extraMessages = emptyList(),
        includeUsage = false
    )

    /**
     * 构造带函数工具、工具调用记录与 usage 选项的 Chat Completions 请求体。
     * extraMessages 为工具循环中的 assistant tool_calls / tool 结果消息（按顺序追加在历史之后）。
     */
    fun buildWithTools(
        model: String,
        systemPrompt: String,
        messages: List<PromptMessage>,
        imageBase64: (String) -> String?,
        tools: JSONArray?,
        extraMessages: List<JSONObject>,
        includeUsage: Boolean
    ): String {
        val root = JSONObject()
        root.put("model", model)
        root.put("stream", true)
        // 不发送 max_tokens：回复长度交给模型与服务端默认上限，客户端不做截断。
        val array = JSONArray()
        if (systemPrompt.isNotBlank()) {
            array.put(JSONObject().put("role", "system").put("content", systemPrompt))
        }
        for (message in messages) {
            val role = message.role.trim().lowercase(Locale.US)
            if (role == "user") {
                array.put(buildUserMessage(message, imageBase64))
            } else {
                val outRole = if (role == "assistant") "assistant" else if (role == "system") "system" else "user"
                if (outRole == "user") {
                    array.put(buildUserMessage(message, imageBase64))
                } else {
                    array.put(JSONObject().put("role", outRole).put("content", message.text))
                }
            }
        }
        for (extra in extraMessages) {
            array.put(extra)
        }
        root.put("messages", array)
        if (tools != null && tools.length() > 0) {
            root.put("tools", tools)
            root.put("tool_choice", "auto")
        }
        if (includeUsage) {
            root.put("stream_options", JSONObject().put("include_usage", true))
        }
        return root.toString()
    }

    /** Chat Completions 工具循环中回放的 assistant tool_calls 消息；不包含推理内容。 */
    fun assistantToolCallMessage(content: String, calls: List<ToolCall>): JSONObject {
        val toolCalls = JSONArray()
        for (call in calls) {
            toolCalls.put(
                JSONObject()
                    .put("id", call.id)
                    .put("type", "function")
                    .put(
                        "function",
                        JSONObject().put("name", call.name).put("arguments", call.arguments)
                    )
            )
        }
        return JSONObject()
            .put("role", "assistant")
            .put("content", content)
            .put("tool_calls", toolCalls)
    }

    /** Chat Completions 工具结果消息。 */
    fun toolResultMessage(callId: String, content: String): JSONObject {
        return JSONObject()
            .put("role", "tool")
            .put("tool_call_id", callId)
            .put("content", content)
    }

    private fun buildUserMessage(message: PromptMessage, imageBase64: (String) -> String?): JSONObject {
        val images = ArrayList<String>()
        for (path in message.imagePaths) {
            val base64 = try {
                imageBase64(path)
            } catch (e: Exception) {
                null
            }
            if (base64.isNullOrBlank()) continue
            val trimmed = base64.trim()
            val url = if (trimmed.startsWith("data:", ignoreCase = true)) {
                trimmed
            } else {
                val clean = trimmed.filterNot { it.isWhitespace() }
                if (clean.isEmpty()) continue
                "data:${mimeTypeFor(path)};base64,$clean"
            }
            images.add(url)
        }
        if (images.isEmpty()) {
            val text = message.text.ifBlank { PLACEHOLDER }
            return JSONObject().put("role", "user").put("content", text)
        }
        val content = JSONArray()
        if (message.text.isNotBlank()) {
            content.put(JSONObject().put("type", "text").put("text", message.text))
        }
        for (url in images) {
            content.put(
                JSONObject()
                    .put("type", "image_url")
                    .put("image_url", JSONObject().put("url", url))
            )
        }
        return JSONObject().put("role", "user").put("content", content)
    }

    private fun mimeTypeFor(path: String): String {
        val cleaned = path.substringBefore('?').substringBefore('#')
        val ext = cleaned.substringAfterLast('.', "").lowercase(Locale.US)
        return when (ext) {
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "bmp" -> "image/bmp"
            "jpg", "jpeg" -> "image/jpeg"
            else -> "image/jpeg"
        }
    }

    fun buildHeaders(apiKey: String, baseUrl: String, sessionId: String, userAgent: String): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        val key = apiKey.trim()
        if (key.isNotEmpty()) {
            headers["Authorization"] = "Bearer $key"
        }
        headers["Content-Type"] = "application/json"
        headers["Accept"] = "text/event-stream"
        headers["User-Agent"] = userAgent
        if (isOpenCodeHost(baseUrl) && sessionId.isNotBlank()) {
            headers["x-opencode-session"] = sessionId
        }
        return headers
    }

    /** baseUrl 的 host 是否为 opencode.ai（含其子域名）。 */
    internal fun isOpenCodeHost(baseUrl: String): Boolean {
        val host = hostOf(baseUrl) ?: return false
        return host == "opencode.ai" || host.endsWith(".opencode.ai")
    }

    /** 容错地从 baseUrl 提取小写 host；解析失败返回 null。 */
    internal fun hostOf(baseUrl: String): String? {
        val raw = baseUrl.trim()
        if (raw.isEmpty()) return null
        try {
            val uri = URI(raw)
            val host = uri.host
            if (!host.isNullOrBlank()) return host.lowercase(Locale.US)
        } catch (e: Exception) {
            // fall through to regex
        }
        val match = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://([^/?#:]+)").find(raw) ?: return null
        return match.groupValues[1].lowercase(Locale.US)
    }
}

