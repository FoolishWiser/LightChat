package com.qingyu.aichat.net

import com.qingyu.aichat.data.PromptMessage
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import javax.net.ssl.SSLHandshakeException
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.GZIPInputStream

/**
 * OpenCode（OpenAI 兼容）接口客户端：流式聊天、模型列表、用量查询与连通性测试。
 * 只依赖 HttpURLConnection，可在 Android 与 JVM 上运行；不记录、不输出 API Key。
 */
class OpenCodeClient(private val userAgent: String) {

    /** 一个额度窗口：status（ok / rate-limited 等）、已用百分比与重置时间（原始字符串）。 */
    data class UsageWindow(
        val status: String?,
        val usedPercent: Double?,
        val resetsAt: String?
    )

    data class UsageSummary(
        val rolling: UsageWindow?,
        val weekly: UsageWindow?,
        val monthly: UsageWindow?,
        val rawJson: String?
    )

    interface StreamCallbacks {
        fun onDelta(content: String, reasoning: String)
        fun onFinish(reason: String?)
        fun onError(message: String)
        fun onCancelled()

        /** 自动重试前回调；attempt 从 1 开始，最多 MAX_RETRIES 次。 */
        fun onRetry(attempt: Int, maxAttempts: Int, reason: String) {}

        /** 流式结束信息中的额度/用量（Chat Completions 末包或 Responses completed）。 */
        fun onUsage(usage: StreamUsage) {}

        /** 模型请求执行函数工具；回调后本轮结束，不再触发 onFinish。 */
        fun onToolCalls(calls: List<ToolCall>) {}

        /**
         * 非 2xx 响应（重试耗尽或不可重试）的最终错误。返回 true 表示调用方会自行处理（如协议降级），
         * 此时不再触发 onError。
         */
        fun onHttpError(code: Int, message: String, bodySnippet: String): Boolean = false
    }

    private class HttpResult(val code: Int, val body: String, val retryAfterSeconds: Long?)

    private class PartialToolCall {
        var id: String? = null
        var name: String = ""
        val arguments = StringBuilder()
    }

    /**
     * 流式聊天。回调只会触发一次结束事件（onFinish / onError / onCancelled）。
     * 取消方式：把 cancelFlag 置为 true 并 disconnect connectionRef 中的连接。
     */
    fun streamChat(
        baseUrl: String,
        apiKey: String,
        sessionId: String,
        model: String,
        systemPrompt: String,
        messages: List<PromptMessage>,
        imageBase64: (String) -> String?,
        cancelFlag: AtomicBoolean,
        connectionRef: AtomicReference<HttpURLConnection?>,
        callbacks: StreamCallbacks,
        tools: JSONArray? = null,
        extraMessages: List<JSONObject> = emptyList(),
        includeUsage: Boolean = false
    ) {
        val base = normalizeBaseUrl(baseUrl)
        if (base.isEmpty()) {
            callbacks.onError("请先在设置中填写 API 地址")
            return
        }
        if (!isHttpUrl(base)) {
            callbacks.onError("API 地址格式不正确，应以 http:// 或 https:// 开头")
            return
        }
        val baseHeaders = ChatRequestBuilder.buildHeaders(apiKey, base, sessionId, userAgent)
        var retryCount = 0
        try {
            while (true) {
                if (cancelFlag.get()) {
                    callbacks.onCancelled()
                    return
                }
                // 本次尝试是否已经向界面输出过增量。已输出内容后绝不自动重试，避免重复拼接。
                var anyDelta = false
                var sawToolDelta = false
                val partialCalls = LinkedHashMap<Int, PartialToolCall>()
                var requestConn: HttpURLConnection? = null
                try {
                    val requestJson = ChatRequestBuilder.buildWithTools(
                        model = model,
                        systemPrompt = systemPrompt,
                        messages = messages,
                        imageBase64 = imageBase64,
                        tools = tools,
                        extraMessages = extraMessages,
                        includeUsage = includeUsage
                    )
                    val payload = requestJson.toByteArray(StandardCharsets.UTF_8)
                    val conn = URL("$base/openai/v1/chat/completions").openConnection() as HttpURLConnection
                    requestConn = conn
                    conn.requestMethod = "POST"
                    conn.connectTimeout = CONNECT_TIMEOUT_MS
                    conn.readTimeout = READ_TIMEOUT_MS
                    conn.useCaches = false
                    conn.doOutput = true
                    conn.doInput = true
                    // 不自动跟随重定向：Authorization 头不能被带到其它主机。
                    conn.instanceFollowRedirects = false
                    conn.setRequestProperty("Accept-Encoding", "identity")
                    for ((key, value) in baseHeaders) conn.setRequestProperty(key, value)
                    conn.setFixedLengthStreamingMode(payload.size)
                    connectionRef.set(conn)
                    try {
                        if (cancelFlag.get()) {
                            callbacks.onCancelled()
                            return
                        }
                        conn.outputStream.use { it.write(payload) }
                        if (cancelFlag.get()) {
                            callbacks.onCancelled()
                            return
                        }
                        val code = conn.responseCode
                        if (code !in 200..299) {
                            val errorBody = readErrorBody(conn)
                            val retryAfter = retryAfterSecondsOf(conn)
                            if (shouldRetryHttp(code, retryAfter) && retryCount < MAX_RETRIES) {
                                val delay = retryDelayMs(retryCount, retryAfter)
                                retryCount++
                                callbacks.onRetry(retryCount, MAX_RETRIES, "HTTP $code")
                                if (!sleepCancellable(delay, cancelFlag)) {
                                    callbacks.onCancelled()
                                    return
                                }
                                continue
                            }
                            val mapped = ApiErrorMapper.mapHttpError(code, errorBody, retryAfter)
                            if (callbacks.onHttpError(code, mapped, clipText(errorBody, 600))) return
                            callbacks.onError(mapped)
                            return
                        }
                        var finishReason: String? = null
                        var streamError: String? = null
                        var done = false
                        val encoding = conn.contentEncoding
                        val bodyStream = conn.inputStream
                        val stream = if (encoding?.contains("gzip", ignoreCase = true) == true) GZIPInputStream(bodyStream) else bodyStream
                        BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { reader ->
                            SseParser.parse(
                                reader = reader,
                                onEvent = { event ->
                                    val data = event.data.trim()
                                    if (data.isEmpty()) {
                                        // 忽略空 data。
                                    } else if (data == "[DONE]") {
                                        done = true
                                    } else {
                                        val obj = try {
                                            JSONObject(data)
                                        } catch (e: Exception) {
                                            null
                                        }
                                        if (obj != null) {
                                            val errorNode = obj.opt("error")
                                            if (errorNode != null && errorNode !== JSONObject.NULL) {
                                                streamError = streamErrorMessage(errorNode)
                                            } else {
                                                val usageNode = obj.optJSONObject("usage")
                                                if (usageNode != null) {
                                                    parseChatUsage(usageNode)?.let { callbacks.onUsage(it) }
                                                }
                                                val choices = obj.optJSONArray("choices")
                                                val choice = if (choices != null && choices.length() > 0) choices.optJSONObject(0) else null
                                                if (choice != null) {
                                                    val delta = choice.optJSONObject("delta")
                                                    val message = choice.optJSONObject("message")
                                                    val content = firstNonEmpty(
                                                        extractText(delta?.opt("content")),
                                                        extractText(message?.opt("content"))
                                                    )
                                                    val reasoning = firstNonEmpty(
                                                        extractText(delta?.opt("reasoning_content")),
                                                        extractText(delta?.opt("reasoning")),
                                                        extractText(message?.opt("reasoning_content")),
                                                        extractText(message?.opt("reasoning"))
                                                    )
                                                    if (content.isNotEmpty() || reasoning.isNotEmpty()) {
                                                        anyDelta = true
                                                        callbacks.onDelta(content, reasoning)
                                                    }
                                                    val toolDelta = delta?.optJSONArray("tool_calls") ?: message?.optJSONArray("tool_calls")
                                                    if (toolDelta != null && toolDelta.length() > 0) {
                                                        sawToolDelta = true
                                                        anyDelta = true
                                                        for (i in 0 until toolDelta.length()) {
                                                            val tc = toolDelta.optJSONObject(i) ?: continue
                                                            val index = tc.optInt("index", i)
                                                            val entry = partialCalls.getOrPut(index) { PartialToolCall() }
                                                            val id = tc.optString("id", "")
                                                            if (id.isNotBlank()) entry.id = id
                                                            val fn = tc.optJSONObject("function")
                                                            if (fn != null) {
                                                                val name = fn.optString("name", "")
                                                                if (name.isNotBlank()) entry.name = name
                                                                val args = extractText(fn.opt("arguments"))
                                                                if (!args.isNullOrEmpty()) entry.arguments.append(args)
                                                            }
                                                        }
                                                    }
                                                    val reason = choice.opt("finish_reason")
                                                    if (reason is String && reason.isNotBlank()) {
                                                        finishReason = reason
                                                    }
                                                }
                                            }
                                        }
                                    }
                                },
                                shouldStop = { done || streamError != null || cancelFlag.get() }
                            )
                        }
                        if (cancelFlag.get()) {
                            callbacks.onCancelled()
                            return
                        }
                        val failure = streamError
                        if (failure != null) {
                            callbacks.onError(failure)
                            return
                        }
                        // 既没有 [DONE] 也没有 finish_reason：服务端提前断开，不能当作完整回答。
                        if (!done && finishReason == null) {
                            if (!anyDelta && retryCount < MAX_RETRIES) {
                                val delay = retryDelayMs(retryCount, null)
                                retryCount++
                                callbacks.onRetry(retryCount, MAX_RETRIES, "连接中断")
                                if (!sleepCancellable(delay, cancelFlag)) {
                                    callbacks.onCancelled()
                                    return
                                }
                                continue
                            }
                            callbacks.onError("连接意外中断，回答可能不完整，请重试")
                            return
                        }
                        if (sawToolDelta && partialCalls.isNotEmpty()) {
                            val calls = partialCalls.entries.sortedBy { it.key }.mapNotNull { (index, partial) ->
                                if (partial.name.isBlank()) {
                                    null
                                } else {
                                    ToolCall(
                                        id = partial.id?.takeIf { it.isNotBlank() } ?: "call_local_$index",
                                        name = partial.name,
                                        arguments = partial.arguments.toString().ifBlank { "{}" }
                                    )
                                }
                            }
                            if (calls.isNotEmpty()) {
                                callbacks.onToolCalls(calls)
                                return
                            }
                        }
                        callbacks.onFinish(finishReason)
                        return
                    } finally {
                        connectionRef.compareAndSet(conn, null)
                        try {
                            conn.disconnect()
                        } catch (_: Exception) {
                        }
                    }
                } catch (e: IOException) {
                    if (cancelFlag.get()) {
                        callbacks.onCancelled()
                        return
                    }
                    // 只在本轮尚未收到任何增量时自动重试；已展示的部分回复不重复请求。
                    if (!anyDelta && retryCount < MAX_RETRIES && isRetryableNetworkError(e)) {
                        val delay = retryDelayMs(retryCount, null)
                        retryCount++
                        callbacks.onRetry(retryCount, MAX_RETRIES, "网络异常")
                        if (!sleepCancellable(delay, cancelFlag)) {
                            callbacks.onCancelled()
                            return
                        }
                        continue
                    }
                    callbacks.onError(ApiErrorMapper.mapException(e))
                    return
                } finally {
                    val attempted = requestConn
                    if (attempted != null) {
                        connectionRef.compareAndSet(attempted, null)
                    }
                }
            }
        } finally {
            val leftover = connectionRef.get()
            if (leftover != null) {
                connectionRef.compareAndSet(leftover, null)
                try {
                    leftover.disconnect()
                } catch (_: Exception) {
                }
            }
        }
    }

    /**
     * 流式 Responses API 请求（OpenCode 主路径）：POST {base}/openai/v1/responses，stream=true、store=false。
     * 回调只触发一次终态（onFinish / onToolCalls / onError / onCancelled）；onHttpError 可接管非 2xx 响应。
     */
    fun streamResponses(
        baseUrl: String,
        apiKey: String,
        sessionId: String,
        model: String,
        systemPrompt: String,
        messages: List<PromptMessage>,
        imageBase64: (String) -> String?,
        tools: JSONArray?,
        inputItems: List<JSONObject>,
        cancelFlag: AtomicBoolean,
        connectionRef: AtomicReference<HttpURLConnection?>,
        callbacks: StreamCallbacks
    ) {
        val base = normalizeBaseUrl(baseUrl)
        if (base.isEmpty()) {
            callbacks.onError("请先在设置中填写 API 地址")
            return
        }
        if (!isHttpUrl(base)) {
            callbacks.onError("API 地址格式不正确，应以 http:// 或 https:// 开头")
            return
        }
        val baseHeaders = ChatRequestBuilder.buildHeaders(apiKey, base, sessionId, userAgent)
        var retryCount = 0
        try {
            while (true) {
                if (cancelFlag.get()) {
                    callbacks.onCancelled()
                    return
                }
                var anyDelta = false
                var terminal = false
                var failed = false
                var failedStatus: Int? = null
                var failedMessage: String? = null
                var incomplete: String? = null
                var finalCalls: List<ToolCall> = emptyList()
                var finalUsage: StreamUsage? = null
                var requestConn: HttpURLConnection? = null
                try {
                    val requestJson = ResponsesRequestBuilder.build(
                        model = model,
                        instructions = systemPrompt,
                        messages = messages,
                        imageBase64 = imageBase64,
                        tools = tools,
                        inputItems = inputItems
                    )
                    val payload = requestJson.toByteArray(StandardCharsets.UTF_8)
                    val conn = URL("$base/openai/v1/responses").openConnection() as HttpURLConnection
                    requestConn = conn
                    conn.requestMethod = "POST"
                    conn.connectTimeout = CONNECT_TIMEOUT_MS
                    conn.readTimeout = READ_TIMEOUT_MS
                    conn.useCaches = false
                    conn.doOutput = true
                    conn.doInput = true
                    conn.instanceFollowRedirects = false
                    conn.setRequestProperty("Accept-Encoding", "identity")
                    for ((key, value) in baseHeaders) conn.setRequestProperty(key, value)
                    conn.setFixedLengthStreamingMode(payload.size)
                    connectionRef.set(conn)
                    try {
                        if (cancelFlag.get()) {
                            callbacks.onCancelled()
                            return
                        }
                        conn.outputStream.use { it.write(payload) }
                        if (cancelFlag.get()) {
                            callbacks.onCancelled()
                            return
                        }
                        val code = conn.responseCode
                        if (code !in 200..299) {
                            val errorBody = readErrorBody(conn)
                            val retryAfter = retryAfterSecondsOf(conn)
                            if (shouldRetryHttp(code, retryAfter) && retryCount < MAX_RETRIES) {
                                val delay = retryDelayMs(retryCount, retryAfter)
                                retryCount++
                                callbacks.onRetry(retryCount, MAX_RETRIES, "HTTP $code")
                                if (!sleepCancellable(delay, cancelFlag)) {
                                    callbacks.onCancelled()
                                    return
                                }
                                continue
                            }
                            val mapped = ApiErrorMapper.mapHttpError(code, errorBody, retryAfter)
                            if (callbacks.onHttpError(code, mapped, clipText(errorBody, 600))) return
                            callbacks.onError(mapped)
                            return
                        }
                        val parser = ResponsesStreamParser(object : ResponsesStreamParser.Listener {
                            override fun onTextDelta(text: String) {
                                anyDelta = true
                                callbacks.onDelta(text, "")
                            }

                            override fun onReasoningDelta(text: String) {
                                anyDelta = true
                                callbacks.onDelta("", text)
                            }

                            override fun onToolCallStarted() {
                                anyDelta = true
                            }

                            override fun onCompleted(calls: List<ToolCall>, usage: StreamUsage?, incompleteReason: String?) {
                                terminal = true
                                finalCalls = calls
                                finalUsage = usage
                                incomplete = incompleteReason
                            }

                            override fun onFailed(status: Int?, message: String?) {
                                terminal = true
                                failed = true
                                failedStatus = status
                                failedMessage = message
                            }
                        })
                        var readError: IOException? = null
                        val encoding = conn.contentEncoding
                        val bodyStream = conn.inputStream
                        val stream = if (encoding?.contains("gzip", ignoreCase = true) == true) GZIPInputStream(bodyStream) else bodyStream
                        try {
                            BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { reader ->
                                SseParser.parse(
                                    reader = reader,
                                    onEvent = { event -> parser.feed(event) },
                                    shouldStop = { parser.terminal || cancelFlag.get() }
                                )
                            }
                        } catch (e: IOException) {
                            readError = e
                        }
                        if (cancelFlag.get()) {
                            callbacks.onCancelled()
                            return
                        }
                        if (failed) {
                            val status = failedStatus
                            val message = failedMessage
                            val display = if (status != null && status in 400..599) {
                                ApiErrorMapper.mapHttpError(status, message)
                            } else {
                                streamErrorMessage(message)
                            }
                            callbacks.onError(display)
                            return
                        }
                        if (terminal) {
                            finalUsage?.let { callbacks.onUsage(it) }
                            val reason = incomplete
                            if (reason != null) {
                                when (reason) {
                                    "max_output_tokens" -> callbacks.onFinish("length")
                                    "content_filter" -> callbacks.onError("回答被服务端内容过滤中断，请调整后重试")
                                    else -> callbacks.onError("回答未完整生成，请重试")
                                }
                                return
                            }
                            if (finalCalls.isNotEmpty()) {
                                callbacks.onToolCalls(finalCalls)
                            } else {
                                callbacks.onFinish(null)
                            }
                            return
                        }
                        val networkError = readError
                        if (networkError != null) {
                            if (!anyDelta && retryCount < MAX_RETRIES && isRetryableNetworkError(networkError)) {
                                val delay = retryDelayMs(retryCount, null)
                                retryCount++
                                callbacks.onRetry(retryCount, MAX_RETRIES, "网络异常")
                                if (!sleepCancellable(delay, cancelFlag)) {
                                    callbacks.onCancelled()
                                    return
                                }
                                continue
                            }
                            callbacks.onError(ApiErrorMapper.mapException(networkError))
                            return
                        }
                        if (!anyDelta && retryCount < MAX_RETRIES) {
                            val delay = retryDelayMs(retryCount, null)
                            retryCount++
                            callbacks.onRetry(retryCount, MAX_RETRIES, "连接中断")
                            if (!sleepCancellable(delay, cancelFlag)) {
                                callbacks.onCancelled()
                                return
                            }
                            continue
                        }
                        callbacks.onError("连接意外中断，回答可能不完整，请重试")
                        return
                    } finally {
                        connectionRef.compareAndSet(conn, null)
                        try {
                            conn.disconnect()
                        } catch (_: Exception) {
                        }
                    }
                } catch (e: IOException) {
                    if (cancelFlag.get()) {
                        callbacks.onCancelled()
                        return
                    }
                    if (!anyDelta && retryCount < MAX_RETRIES && isRetryableNetworkError(e)) {
                        val delay = retryDelayMs(retryCount, null)
                        retryCount++
                        callbacks.onRetry(retryCount, MAX_RETRIES, "网络异常")
                        if (!sleepCancellable(delay, cancelFlag)) {
                            callbacks.onCancelled()
                            return
                        }
                        continue
                    }
                    callbacks.onError(ApiErrorMapper.mapException(e))
                    return
                } finally {
                    val attempted = requestConn
                    if (attempted != null) {
                        connectionRef.compareAndSet(attempted, null)
                    }
                }
            }
        } finally {
            val leftover = connectionRef.get()
            if (leftover != null) {
                connectionRef.compareAndSet(leftover, null)
                try {
                    leftover.disconnect()
                } catch (_: Exception) {
                }
            }
        }
    }

    /** 拉取模型列表；HTTP/解析失败抛 ApiException，网络异常抛 IOException。 */
    fun fetchModels(baseUrl: String, apiKey: String, sessionId: String = ""): List<ModelInfo> {
        val base = normalizeBaseUrl(baseUrl)
        if (!isHttpUrl(base)) {
            throw ApiException(0, "请先在设置中填写有效的 API 地址（需以 http:// 或 https:// 开头）")
        }
        val headers = apiHeaders(apiKey, base, sessionId, jsonBody = false)
        val result = request("GET", "$base/v1/models", headers, null, 15_000, 60_000, null)
        if (result.code !in 200..299) {
            throw ApiException(result.code, ApiErrorMapper.mapHttpError(result.code, result.body, result.retryAfterSeconds))
        }
        val models = try {
            ModelCatalog.parse(result.body)
        } catch (e: Exception) {
            emptyList()
        }
        if (models.isEmpty()) {
            throw ApiException(result.code, "未获取到可用模型，请检查服务地址或稍后重试")
        }
        return models
    }

    /** 查询当前账号用量；失败抛 ApiException（401 等）或 IOException。 */
    fun fetchUsage(baseUrl: String, apiKey: String, sessionId: String = ""): UsageSummary {
        val base = normalizeBaseUrl(baseUrl)
        if (!isHttpUrl(base)) {
            throw ApiException(0, "请先在设置中填写有效的 API 地址（需以 http:// 或 https:// 开头）")
        }
        val key = apiKey.trim()
        if (key.isEmpty()) {
            throw ApiException(401, "API Key 无效或已过期，请在设置中检查")
        }
        val headers = apiHeaders(apiKey, base, sessionId, jsonBody = false)
        val result = request("GET", "$base/v1/usage", headers, null, 15_000, 60_000, null)
        if (result.code !in 200..299) {
            throw ApiException(result.code, ApiErrorMapper.mapHttpError(result.code, result.body, result.retryAfterSeconds))
        }
        return parseUsage(result.body)
    }

    /**
     * 测试连接：先请求 /v1/usage；成功返回额度摘要。
     * 自定义 Base URL 的 usage 返回 404/405 时，改用 1-token 非流式 chat 探测（modelId）。
     */
    fun testConnection(baseUrl: String, apiKey: String, modelId: String, sessionId: String = ""): String {
        val base = normalizeBaseUrl(baseUrl)
        if (!isHttpUrl(base)) {
            throw ApiException(0, "请先在设置中填写有效的 API 地址（需以 http:// 或 https:// 开头）")
        }
        // 自定义服务允许无 Key：跳过需要 Key 的 usage 接口，直接用 1-token chat 探测。
        if (apiKey.isBlank() && !ChatRequestBuilder.isOpenCodeHost(base)) {
            probeChat(base, apiKey, modelId, sessionId)
            return "连接成功（模型可用）"
        }
        try {
            val usage = fetchUsage(base, apiKey, sessionId)
            return usageSummaryText(usage)
        } catch (e: ApiException) {
            val isCustomBase = !ChatRequestBuilder.isOpenCodeHost(base)
            if (isCustomBase && (e.code == 404 || e.code == 405)) {
                probeChat(base, apiKey, modelId, sessionId)
                return "连接成功（模型可用）"
            }
            throw e
        }
    }

    // ---------- 内部实现 ----------

    /** 非流式 JSON 请求头：OpenCode 主机附带安装级 x-opencode-session。 */
    private fun apiHeaders(apiKey: String, base: String, sessionId: String, jsonBody: Boolean): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        val key = apiKey.trim()
        if (key.isNotEmpty()) headers["Authorization"] = "Bearer $key"
        if (jsonBody) headers["Content-Type"] = "application/json"
        headers["Accept"] = "application/json"
        headers["User-Agent"] = userAgent
        if (ChatRequestBuilder.isOpenCodeHost(base) && sessionId.isNotBlank()) {
            headers["x-opencode-session"] = sessionId
        }
        return headers
    }

    private fun probeChat(base: String, apiKey: String, modelId: String, sessionId: String) {
        if (modelId.isBlank()) {
            throw ApiException(400, "请先选择模型后再测试连接")
        }
        val body = JSONObject()
            .put("model", modelId)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "hi")))
            .put("max_tokens", 1)
            .put("stream", false)
            .toString()
        val headers = apiHeaders(apiKey, base, sessionId, jsonBody = true)
        val result = request(
            "POST",
            "$base/openai/v1/chat/completions",
            headers,
            body.toByteArray(StandardCharsets.UTF_8),
            15_000,
            60_000,
            null
        )
        if (result.code !in 200..299) {
            throw ApiException(result.code, ApiErrorMapper.mapHttpError(result.code, result.body, result.retryAfterSeconds))
        }
    }

    private fun usageSummaryText(usage: UsageSummary): String {
        val parts = ArrayList<String>()
        usage.rolling?.let { parts.add("5 小时窗口 " + usageWindowText(it)) }
        usage.weekly?.let { parts.add("每周 " + usageWindowText(it)) }
        usage.monthly?.let { parts.add("每月 " + usageWindowText(it)) }
        return if (parts.isEmpty()) "连接成功（用量接口正常）" else "连接成功，当前用量：" + parts.joinToString("，")
    }

    private fun usageWindowText(window: UsageWindow): String {
        val parts = ArrayList<String>()
        window.usedPercent?.let { parts.add("已用 ${formatPercent(it)}") }
        val status = window.status?.trim()?.lowercase(Locale.ROOT)
        if (!status.isNullOrEmpty() && status != "ok" && status != "active" && status != "normal") {
            val text = if (status.contains("limit") || status.contains("exceed") || status.contains("block") || status.contains("exhaust")) {
                "已达上限"
            } else {
                "状态 ${clipText(status, 20)}"
            }
            parts.add(text)
        }
        window.resetsAt?.takeIf { it.isNotBlank() }?.let { parts.add("重置 $it") }
        return if (parts.isEmpty()) "正常" else parts.joinToString("，")
    }

    private fun formatPercent(value: Double): String {
        val rounded = Math.round(value * 10.0) / 10.0
        return if (rounded == rounded.toLong().toDouble()) "${rounded.toLong()}%" else "$rounded%"
    }

    private fun parseUsage(json: String): UsageSummary {
        val root = try {
            JSONObject(json)
        } catch (e: Exception) {
            throw ApiException(0, "用量信息解析失败，请稍后重试")
        }
        val scope = root.optJSONObject("usage") ?: root
        return UsageSummary(
            rolling = findWindow(scope, ROLLING_KEYS),
            weekly = findWindow(scope, WEEKLY_KEYS),
            monthly = findWindow(scope, MONTHLY_KEYS),
            rawJson = json
        )
    }

    /** 在 JSON 中广度优先查找指定窗口（rolling/weekly/monthly），兼容多层包装。 */
    private fun findWindow(root: JSONObject, keys: Set<String>): UsageWindow? {
        val queue = ArrayDeque<JSONObject>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 500) {
            val node = queue.removeFirst()
            visited++
            for (key in node.keys()) {
                val value = node.opt(key)
                if (normalizeKey(key) in keys) {
                    val window = toWindow(value)
                    if (window != null) return window
                }
                if (value is JSONObject) queue.add(value)
            }
        }
        return null
    }

    private fun toWindow(value: Any?): UsageWindow? {
        if (value == null || value === JSONObject.NULL) return null
        if (value is JSONObject) {
            val status = (value.opt("status") as? String)?.trim()?.takeIf { it.isNotBlank() }
            val percent = extractPercent(value)
            var resetsAt: String? = null
            for (key in value.keys()) {
                if (normalizeKey(key) in RESET_KEYS) {
                    val raw = value.opt(key)
                    val text = when (raw) {
                        is String -> raw.trim()
                        is Number -> raw.toString()
                        else -> null
                    }
                    if (!text.isNullOrEmpty()) {
                        resetsAt = text
                        break
                    }
                }
            }
            if (status == null && percent == null && resetsAt == null) return null
            return UsageWindow(status, percent, resetsAt)
        }
        val percent = extractPercent(value) ?: return null
        return UsageWindow(null, percent, null)
    }

    /** 解析 Chat Completions 流末包的 usage（含 OpenCode Go 的 allowance）。 */
    private fun parseChatUsage(usage: JSONObject): StreamUsage? {
        val opencode = usage.optJSONObject("opencode")
        val allowance = toDoubleOrNull(opencode?.opt("allowance"))
        val input = intOrNull(usage.opt("prompt_tokens")) ?: intOrNull(usage.opt("input_tokens"))
        val output = intOrNull(usage.opt("completion_tokens")) ?: intOrNull(usage.opt("output_tokens"))
        val total = intOrNull(usage.opt("total_tokens"))
        if (allowance == null && input == null && output == null && total == null) return null
        return StreamUsage(
            allowanceUsd = allowance,
            inputTokens = input,
            outputTokens = output,
            totalTokens = total
        )
    }

    private fun intOrNull(value: Any?): Int? {
        return when (value) {
            is Number -> value.toInt()
            is String -> value.trim().toIntOrNull()
            else -> null
        }
    }

    private fun normalizeKey(key: String): String {
        return key.lowercase(Locale.ROOT).replace("_", "").replace("-", "").replace(" ", "")
    }

    /** 从窗口对象中提取百分比：支持直接数值、{percent:..} 与 {used,limit} 形态。 */
    private fun extractPercent(value: Any?): Double? {
        return when (value) {
            is Number -> value.toDouble()
            is String -> value.trim().toDoubleOrNull()
            is JSONObject -> {
                for (key in PERCENT_KEYS) {
                    val found = toDoubleOrNull(value.opt(key))
                    if (found != null) return found
                }
                val used = toDoubleOrNull(value.opt("used")) ?: toDoubleOrNull(value.opt("usage")) ?: toDoubleOrNull(value.opt("current"))
                val limit = toDoubleOrNull(value.opt("limit")) ?: toDoubleOrNull(value.opt("max")) ?: toDoubleOrNull(value.opt("total"))
                if (used != null && limit != null && limit > 0.0) used / limit * 100.0 else null
            }
            else -> null
        }
    }

    private fun toDoubleOrNull(value: Any?): Double? {
        return when (value) {
            is Number -> value.toDouble()
            is String -> value.trim().toDoubleOrNull()
            else -> null
        }
    }

    private fun extractText(node: Any?): String? {
        return when (node) {
            null -> null
            is String -> node
            is JSONArray -> {
                val builder = StringBuilder()
                for (i in 0 until node.length()) {
                    when (val item = node.opt(i)) {
                        is String -> builder.append(item)
                        is JSONObject -> {
                            val text = item.opt("text")
                            if (text is String) builder.append(text)
                        }
                    }
                }
                builder.toString()
            }
            else -> null
        }
    }

    private fun firstNonEmpty(vararg values: String?): String {
        for (value in values) {
            if (!value.isNullOrEmpty()) return value
        }
        return ""
    }

    /** 把 SSE 流内 error 对象转换为中文提示。 */
    private fun streamErrorMessage(error: Any?): String {
        var text: String? = null
        var code: Int? = null
        if (error is JSONObject) {
            val message = error.opt("message")
            if (message is String) text = message.trim()
            if (text.isNullOrEmpty()) {
                val type = error.opt("type")
                if (type is String) text = type.trim()
            }
            code = when (val rawCode = error.opt("code")) {
                is Number -> rawCode.toInt()
                is String -> rawCode.trim().toIntOrNull()
                else -> null
            }
        } else if (error is String) {
            text = error.trim()
        }
        val lowered = text?.lowercase(Locale.ROOT) ?: ""
        return when {
            lowered.contains("rate limit") || lowered.contains("rate_limit") || lowered.contains("too many requests") ->
                "请求过于频繁或额度已用尽，请稍后重试"
            lowered.contains("quota") || lowered.contains("insufficient") || lowered.contains("credit") ||
                lowered.contains("balance") || lowered.contains("usage limit") ->
                "额度已用尽，请检查 Go 订阅或用量"
            lowered.contains("unauthorized") || lowered.contains("invalid api key") ||
                lowered.contains("invalid_api_key") || lowered.contains("authentication") ->
                "API Key 无效或已过期，请在设置中检查"
            lowered.contains("context length") || lowered.contains("context_length") ||
                lowered.contains("maximum context") || lowered.contains("too many tokens") ->
                "上下文过长，请精简对话后重试"
            lowered.contains("model") && (lowered.contains("not found") || lowered.contains("not exist") ||
                lowered.contains("does not exist") || lowered.contains("not available") ||
                lowered.contains("unsupported") || lowered.contains("not supported")) ->
                "模型不可用，请切换模型后重试"
            code != null && code in 400..599 -> ApiErrorMapper.mapHttpError(code, text)
            !text.isNullOrEmpty() -> clipText("请求失败：$text", 160)
            else -> "服务返回错误，请稍后重试"
        }
    }

    /**
     * 带自动重试的请求封装：仅对瞬时网络错误与可重试 HTTP 状态重试，
     * 认证/参数错误（401/403/400 等）立即返回。用于模型列表、用量与连接测试。
     */
    private fun request(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: ByteArray?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        connectionRef: AtomicReference<HttpURLConnection?>?
    ): HttpResult {
        var attempt = 0
        while (true) {
            val result = try {
                requestOnce(method, url, headers, body, connectTimeoutMs, readTimeoutMs, connectionRef)
            } catch (e: IOException) {
                if (attempt < MAX_RETRIES && isRetryableNetworkError(e)) {
                    val delay = retryDelayMs(attempt, null)
                    attempt++
                    sleepUninterruptibly(delay)
                    continue
                }
                throw e
            }
            if (shouldRetryHttp(result.code, result.retryAfterSeconds) && attempt < MAX_RETRIES) {
                val delay = retryDelayMs(attempt, result.retryAfterSeconds)
                attempt++
                sleepUninterruptibly(delay)
                continue
            }
            return result
        }
    }

    private fun requestOnce(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: ByteArray?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        connectionRef: AtomicReference<HttpURLConnection?>?
    ): HttpResult {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = connectTimeoutMs
        conn.readTimeout = readTimeoutMs
        conn.useCaches = false
        // 不自动跟随重定向：Authorization 头不能被带到其它主机。
        conn.instanceFollowRedirects = false
        conn.setRequestProperty("Accept-Encoding", "identity")
        for ((key, value) in headers) conn.setRequestProperty(key, value)
        if (body != null) {
            conn.doOutput = true
            conn.doInput = true
            conn.setFixedLengthStreamingMode(body.size)
        }
        connectionRef?.set(conn)
        try {
            if (body != null) conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            val rawStream = if (code in 200..299) conn.inputStream else conn.errorStream
            val bytes = if (rawStream != null) {
                val stream = if (conn.contentEncoding?.contains("gzip", ignoreCase = true) == true) GZIPInputStream(rawStream) else rawStream
                stream.use { readLimited(it, MAX_JSON_BYTES) }
            } else {
                ByteArray(0)
            }
            return HttpResult(code, String(bytes, StandardCharsets.UTF_8), retryAfterSecondsOf(conn))
        } finally {
            connectionRef?.compareAndSet(conn, null)
            try {
                conn.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    private fun readErrorBody(conn: HttpURLConnection): String {
        return try {
            val raw = conn.errorStream ?: return ""
            val stream = if (conn.contentEncoding?.contains("gzip", ignoreCase = true) == true) GZIPInputStream(raw) else raw
            val bytes = stream.use { readLimited(it, ERROR_BODY_LIMIT_BYTES) }
            String(bytes, StandardCharsets.UTF_8)
        } catch (e: IOException) {
            ""
        }
    }

    private fun readLimited(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (total < maxBytes) {
            val read = input.read(buffer)
            if (read < 0) break
            val take = minOf(read, maxBytes - total)
            out.write(buffer, 0, take)
            total += take
            if (take < read) break
        }
        return out.toByteArray()
    }

    private fun retryAfterSecondsOf(conn: HttpURLConnection): Long? {
        val value = try {
            conn.getHeaderField("Retry-After")?.trim()
        } catch (e: Exception) {
            null
        } ?: return null
        if (value.isEmpty()) return null
        value.toLongOrNull()?.let { return it.coerceAtLeast(0L) }
        return try {
            val format = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)
            format.timeZone = TimeZone.getTimeZone("GMT")
            val target = format.parse(value) ?: return null
            ((target.time - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
        } catch (e: Exception) {
            null
        }
    }

    private fun shouldRetryHttp(code: Int, retryAfterSeconds: Long?): Boolean {
        if (code !in RETRYABLE_HTTP_CODES) return false
        // 服务端明确要求等待较久时不做自动重试，直接提示用户稍后再试。
        if (code == 429 && retryAfterSeconds != null && retryAfterSeconds > MAX_RETRY_AFTER_SECONDS) return false
        return true
    }

    private fun isRetryableNetworkError(e: IOException): Boolean {
        // 证书/握手校验失败重试也不会成功，避免无意义等待与告警噪音。
        return e !is SSLHandshakeException
    }

    private fun retryDelayMs(retryIndex: Int, retryAfterSeconds: Long?): Long {
        val exponential = RETRY_BASE_DELAY_MS shl retryIndex.coerceIn(0, 4)
        val fromServer = retryAfterSeconds?.let { (it * 1000L).coerceAtMost(RETRY_MAX_DELAY_MS) } ?: 0L
        return minOf(RETRY_MAX_DELAY_MS, maxOf(exponential, fromServer))
    }

    private fun sleepCancellable(delayMs: Long, cancelFlag: AtomicBoolean): Boolean {
        var remaining = delayMs
        while (remaining > 0) {
            if (cancelFlag.get()) return false
            val chunk = minOf(remaining, 50L)
            try {
                Thread.sleep(chunk)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
            remaining -= chunk
        }
        return !cancelFlag.get()
    }

    private fun sleepUninterruptibly(delayMs: Long) {
        try {
            Thread.sleep(delayMs)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun normalizeBaseUrl(baseUrl: String): String {
        return baseUrl.trim().trimEnd('/')
    }

    private fun isHttpUrl(base: String): Boolean {
        if (base.startsWith("https://", ignoreCase = true)) return true
        // 明文只允许本机回环（JVM 单测的本地 HTTP 服务）；设置页本身只保存 https。
        if (!base.startsWith("http://", ignoreCase = true)) return false
        return try {
            val host = java.net.URI(base).host
            host == "127.0.0.1" || host == "localhost" || host == "::1" || host == "[::1]"
        } catch (_: Exception) {
            false
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 15_000

        // 推理模型可能长时间没有增量输出，读取等待放宽到 3 分钟；真正断网由重试与取消兜底。
        const val READ_TIMEOUT_MS = 180_000
        const val MAX_RETRIES = 2
        const val RETRY_BASE_DELAY_MS = 600L
        const val RETRY_MAX_DELAY_MS = 8_000L
        const val MAX_RETRY_AFTER_SECONDS = 5L
        const val MAX_JSON_BYTES = 2 * 1024 * 1024
        const val ERROR_BODY_LIMIT_BYTES = 64 * 1024

        // 可自动重试的 HTTP 状态：请求超时、限流与服务端瞬时故障。
        val RETRYABLE_HTTP_CODES = setOf(408, 425, 429, 500, 502, 503, 504)

        val RESET_KEYS = setOf(
            "resetsat", "resetat", "resets", "reset", "reseton", "resetson", "resettime", "resetdatetime", "resetdate"
        )

        val PERCENT_KEYS = listOf(
            "percent", "percentage", "usage_percent", "used_percent", "usedPercentage",
            "usagePercent", "usage_percentage", "rolling_percent", "weekly_percent", "monthly_percent"
        )

        val ROLLING_KEYS = setOf(
            "rolling", "rollingpercent", "rollingpercentage", "rollingusage", "rollingusagepercent",
            "rollingusagepercentage", "rollingwindowpercent", "rolling5hpercent", "rolling5h",
            "session", "sessionpercent", "sessionusagepercent"
        )

        val WEEKLY_KEYS = setOf(
            "weekly", "weeklypercent", "weeklypercentage", "weeklyusage", "weeklyusagepercent",
            "weeklyusagepercentage", "week", "weekpercent", "weekusagepercent", "7d", "7dpercent",
            "sevendaypercent"
        )

        val MONTHLY_KEYS = setOf(
            "monthly", "monthlypercent", "monthlypercentage", "monthlyusage", "monthlyusagepercent",
            "monthlyusagepercentage", "month", "monthpercent", "monthusagepercent", "30d", "30dpercent",
            "thirtydaypercent"
        )
    }
}

