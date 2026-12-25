package com.qingyu.aichat.net

import com.qingyu.aichat.data.PromptMessage
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * OpenCodeClient 的本地集成测试：全部走 127.0.0.1 上的临时 HttpServer，不访问真实网络。
 */
class OpenCodeClientTest {

    private lateinit var server: HttpServer
    private var executor: ExecutorService? = null
    private val client = OpenCodeClient("LightChatTest/1.0")

    private data class RecordedRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: String
    )

    private class Collector : OpenCodeClient.StreamCallbacks {
        val contents = CopyOnWriteArrayList<String>()
        val reasonings = CopyOnWriteArrayList<String>()
        val finishes = CopyOnWriteArrayList<String?>()
        val errors = CopyOnWriteArrayList<String>()
        val retries = CopyOnWriteArrayList<String>()
        val cancelled = AtomicInteger(0)
        val toolCalls = CopyOnWriteArrayList<List<ToolCall>>()
        val usages = CopyOnWriteArrayList<StreamUsage>()

        override fun onDelta(content: String, reasoning: String) {
            if (content.isNotEmpty()) contents.add(content)
            if (reasoning.isNotEmpty()) reasonings.add(reasoning)
        }

        override fun onFinish(reason: String?) { finishes.add(reason) }
        override fun onError(message: String) { errors.add(message) }
        override fun onCancelled() { cancelled.incrementAndGet() }
        override fun onRetry(attempt: Int, maxAttempts: Int, reason: String) { retries.add("$attempt/$maxAttempts:$reason") }
        override fun onToolCalls(calls: List<ToolCall>) { toolCalls.add(calls) }
        override fun onUsage(usage: StreamUsage) { usages.add(usage) }

        fun content(): String = contents.joinToString("")
        fun reasoning(): String = reasonings.joinToString("")
    }

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        executor = Executors.newCachedThreadPool()
        server.executor = executor
    }

    @After
    fun tearDown() {
        try {
            server.stop(0)
        } catch (_: Exception) {
        }
        executor?.shutdownNow()
    }

    private fun baseUrl(): String = "http://127.0.0.1:${server.address.port}"

    private fun startServer(handler: (HttpExchange) -> Unit) {
        server.createContext("/") { exchange ->
            try {
                handler(exchange)
            } catch (_: Exception) {
                // 客户端取消后连接被关闭，服务端写入会失败，测试里忽略。
                try {
                    exchange.close()
                } catch (_: Exception) {
                }
            }
        }
        server.start()
    }

    private fun record(exchange: HttpExchange): RecordedRequest {
        val headers = LinkedHashMap<String, String>()
        for ((name, values) in exchange.requestHeaders) {
            if (values.isNotEmpty()) headers[name.lowercase()] = values[0]
        }
        val body = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
        return RecordedRequest(exchange.requestMethod, exchange.requestURI.path, headers, body)
    }

    private fun respond(
        exchange: HttpExchange,
        code: Int,
        body: String,
        contentType: String = "application/json",
        extraHeaders: Map<String, String> = emptyMap()
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", contentType)
        for ((name, value) in extraHeaders) exchange.responseHeaders.add(name, value)
        exchange.sendResponseHeaders(code, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private fun stream(
        collector: Collector,
        base: String = baseUrl(),
        cancelFlag: AtomicBoolean = AtomicBoolean(false),
        connectionRef: AtomicReference<HttpURLConnection?> = AtomicReference<HttpURLConnection?>(null),
        callbacks: OpenCodeClient.StreamCallbacks = collector
    ) {
        client.streamChat(
            baseUrl = base,
            apiKey = "sk-test-key",
            sessionId = "sess-1",
            model = "test-model",
            systemPrompt = "系统提示",
            messages = listOf(PromptMessage("user", "你好")),
            imageBase64 = { null },
            cancelFlag = cancelFlag,
            connectionRef = connectionRef,
            callbacks = callbacks
        )
    }

    @Test
    fun streamsDeltasReasoningArrayContentAndFinishReason() {
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        val sse = """
            : keep-alive

            data: {"choices":[{"delta":{"content":"你"},"finish_reason":null}]}

            data: {"choices":[{"delta":{"reasoning_content":"想"},"finish_reason":null}]}

            data: {"choices":[{"delta":{"content":[{"type":"text","text":"好"},{"type":"text","text":"！"}],"reasoning":"继续想"},"finish_reason":null}]}

            data: {"choices":[{"delta":{},"finish_reason":"stop"}]}

            data: [DONE]
        """.trimIndent() + "\n\n"
        startServer { ex ->
            requests.add(record(ex))
            respond(ex, 200, sse, contentType = "text/event-stream")
        }
        val collector = Collector()
        val ref = AtomicReference<HttpURLConnection?>(null)
        stream(collector, connectionRef = ref)

        assertEquals(1, requests.size)
        val req = requests[0]
        assertEquals("POST", req.method)
        assertEquals("/openai/v1/chat/completions", req.path)
        assertEquals("Bearer sk-test-key", req.headers["authorization"])
        assertEquals("application/json", req.headers["content-type"])
        assertEquals("text/event-stream", req.headers["accept"])
        assertEquals("LightChatTest/1.0", req.headers["user-agent"])
        assertNull(req.headers["x-opencode-session"])
        val body = JSONObject(req.body)
        assertEquals("test-model", body.getString("model"))
        assertTrue(body.getBoolean("stream"))
        assertFalse(body.has("max_tokens"))
        val messages = body.getJSONArray("messages")
        assertEquals("system", messages.getJSONObject(0).getString("role"))
        assertEquals("系统提示", messages.getJSONObject(0).getString("content"))
        assertEquals("user", messages.getJSONObject(1).getString("role"))
        assertEquals("你好", messages.getJSONObject(1).getString("content"))

        assertEquals("你好！", collector.content())
        assertEquals("想继续想", collector.reasoning())
        assertEquals(listOf<String?>("stop"), collector.finishes)
        assertTrue(collector.errors.isEmpty())
        assertEquals(0, collector.cancelled.get())
        assertNull(ref.get())
    }

    @Test
    fun streamsMessageContentFallbackAndReasoningField() {
        val sse = """
            data: {"choices":[{"message":{"content":"完整回复","reasoning":"思考过程"},"finish_reason":"length"}]}

            data: [DONE]
        """.trimIndent() + "\n\n"
        startServer { ex ->
            record(ex)
            respond(ex, 200, sse, contentType = "text/event-stream")
        }
        val collector = Collector()
        stream(collector)
        assertEquals("完整回复", collector.content())
        assertEquals("思考过程", collector.reasoning())
        assertEquals(listOf<String?>("length"), collector.finishes)
        assertTrue(collector.errors.isEmpty())
        assertEquals(0, collector.cancelled.get())
    }

    @Test
    fun reports400ErrorWithoutRetryWhenNotAboutMaxTokens() {
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        startServer { ex ->
            requests.add(record(ex))
            respond(ex, 400, """{"error":{"message":"model is required"}}""")
        }
        val collector = Collector()
        stream(collector)
        assertEquals(1, requests.size)
        assertEquals(1, collector.errors.size)
        assertTrue(collector.errors[0].contains("model is required"))
        assertTrue(collector.finishes.isEmpty())
        assertEquals(0, collector.cancelled.get())
    }

    @Test
    fun maps429WithRetryAfterHeader() {
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        startServer { ex ->
            requests.add(record(ex))
            respond(ex, 429, """{"error":{"message":"rate limit"}}""", extraHeaders = mapOf("Retry-After" to "30"))
        }
        val collector = Collector()
        stream(collector)
        assertEquals(1, requests.size)
        assertEquals(1, collector.errors.size)
        assertTrue(collector.errors[0].contains("30 秒"))
        assertTrue(collector.errors[0].contains("频繁") || collector.errors[0].contains("额度"))
        assertTrue(collector.finishes.isEmpty())
        assertEquals(0, collector.cancelled.get())
    }

    @Test
    fun stopsStreamOnErrorObjectAndDoesNotFinish() {
        val sse = """
            data: {"error":{"message":"Rate limit exceeded"}}

            data: {"choices":[{"delta":{"content":"late"}}]}

            data: [DONE]
        """.trimIndent() + "\n\n"
        startServer { ex ->
            record(ex)
            respond(ex, 200, sse, contentType = "text/event-stream")
        }
        val collector = Collector()
        stream(collector)
        assertEquals(1, collector.errors.size)
        assertTrue(collector.errors[0].contains("频繁") || collector.errors[0].contains("额度"))
        assertTrue(collector.finishes.isEmpty())
        assertEquals(0, collector.cancelled.get())
        assertTrue(collector.content().isEmpty())
    }

    @Test
    fun cancelsBeforeConnectingWhenFlagAlreadySet() {
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        startServer { ex ->
            requests.add(record(ex))
            respond(ex, 200, "data: [DONE]\n\n", contentType = "text/event-stream")
        }
        val collector = Collector()
        val ref = AtomicReference<HttpURLConnection?>(null)
        stream(collector, cancelFlag = AtomicBoolean(true), connectionRef = ref)
        assertTrue(requests.isEmpty())
        assertEquals(1, collector.cancelled.get())
        assertTrue(collector.errors.isEmpty())
        assertTrue(collector.finishes.isEmpty())
        assertNull(ref.get())
    }

    @Test
    fun cancelsMidStreamWhenFlagSetInsideDeltaCallback() {
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        startServer { ex ->
            requests.add(record(ex))
            ex.responseHeaders.add("Content-Type", "text/event-stream")
            ex.sendResponseHeaders(200, 0)
            ex.responseBody.use { out ->
                out.write("data: {\"choices\":[{\"delta\":{\"content\":\"第一段\"}}]}\n\n".toByteArray(Charsets.UTF_8))
                out.flush()
                Thread.sleep(300)
                out.write("data: [DONE]\n\n".toByteArray(Charsets.UTF_8))
                out.flush()
            }
        }
        val cancelFlag = AtomicBoolean(false)
        val collector = Collector()
        val ref = AtomicReference<HttpURLConnection?>(null)
        val callbacks = object : OpenCodeClient.StreamCallbacks {
            override fun onDelta(content: String, reasoning: String) {
                collector.onDelta(content, reasoning)
                cancelFlag.set(true)
            }

            override fun onFinish(reason: String?) { collector.onFinish(reason) }
            override fun onError(message: String) { collector.onError(message) }
            override fun onCancelled() { collector.onCancelled() }
        }
        stream(collector, cancelFlag = cancelFlag, connectionRef = ref, callbacks = callbacks)
        assertEquals(1, requests.size)
        assertEquals("第一段", collector.content())
        assertEquals(1, collector.cancelled.get())
        assertTrue(collector.finishes.isEmpty())
        assertTrue(collector.errors.isEmpty())
        assertNull(ref.get())
    }

    @Test
    fun reportsNetworkErrorAndClearsConnectionRef() {
        val port = ServerSocket(0).use { it.localPort }
        val collector = Collector()
        val ref = AtomicReference<HttpURLConnection?>(null)
        stream(collector, base = "http://127.0.0.1:$port", connectionRef = ref)
        assertEquals(1, collector.errors.size)
        assertEquals(2, collector.retries.size)
        assertEquals("1/2:网络异常", collector.retries[0])
        assertEquals("2/2:网络异常", collector.retries[1])
        assertTrue(collector.errors[0].isNotBlank())
        assertFalse(collector.errors[0].contains("sk-test-key"))
        assertTrue(collector.finishes.isEmpty())
        assertEquals(0, collector.cancelled.get())
        assertNull(ref.get())
    }

    @Test
    fun streamChatReportsInvalidBaseWithoutNetwork() {
        val invalid = Collector()
        client.streamChat(
            "ftp://example.com", "k", "s", "m", "", listOf(PromptMessage("user", "hi")),
            { null }, AtomicBoolean(false), AtomicReference<HttpURLConnection?>(null), invalid
        )
        assertEquals(1, invalid.errors.size)
        assertTrue(invalid.errors[0].contains("API 地址"))
        val missing = Collector()
        client.streamChat(
            "   ", "k", "s", "m", "", listOf(PromptMessage("user", "hi")),
            { null }, AtomicBoolean(false), AtomicReference<HttpURLConnection?>(null), missing
        )
        assertEquals(1, missing.errors.size)
        assertTrue(missing.errors[0].contains("API 地址"))
    }

    @Test
    fun fetchModelsSendsAuthorizationAndParsesSortedModels() {
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        val body = """
            {"object":"list","data":[
              {"id":"zeta-chat","name":"Zeta","type":"chat","api":{"chat-completions":{}},"modalities":{"input":["text"]},"go":{"featured":false},"cost":{"text":{"input":{"price":1},"output":{"price":2}}}},
              {"id":"alpha-chat","name":"Alpha","type":"chat","api":{"chat-completions":{}},"modalities":{"input":["text","image/png"]},"limit":{"context":1000},"go":{"featured":true},"cost":{"text":{"input":{"price":1},"output":{"price":2}}}},
              {"id":"embed-1","type":"embedding","api":{"embeddings":{}}}
            ]}
        """.trimIndent()
        startServer { ex ->
            requests.add(record(ex))
            respond(ex, 200, body)
        }
        val models = client.fetchModels(baseUrl(), "key-123")
        assertEquals(listOf("alpha-chat", "zeta-chat"), models.map { it.id })
        assertEquals("Alpha", models[0].name)
        assertTrue(models[0].supportsVision)
        assertEquals(1000, models[0].contextLimit)
        assertTrue(models[0].featured)
        assertFalse(models[0].isFree)
        assertEquals(1, requests.size)
        assertEquals("GET", requests[0].method)
        assertEquals("/v1/models", requests[0].path)
        assertEquals("Bearer key-123", requests[0].headers["authorization"])
        assertEquals("application/json", requests[0].headers["accept"])
        assertEquals("LightChatTest/1.0", requests[0].headers["user-agent"])

        client.fetchModels(baseUrl(), "  ")
        assertEquals(2, requests.size)
        assertNull(requests[1].headers["authorization"])
    }

    @Test
    fun fetchModelsMapsHttpErrorsAndEmptyList() {
        val counter = AtomicInteger(0)
        startServer { ex ->
            record(ex)
            when (counter.incrementAndGet()) {
                1 -> respond(ex, 401, """{"type":"error","error":{"type":"AuthError","message":"Unauthorized"}}""")
                else -> respond(ex, 200, """{"object":"list","data":[]}""")
            }
        }
        val err = assertThrows(ApiException::class.java) { client.fetchModels(baseUrl(), "bad-key") }
        assertEquals(401, err.code)
        assertTrue(err.userMessage.contains("Key"))
        assertFalse(err.userMessage.contains("bad-key"))
        val empty = assertThrows(ApiException::class.java) { client.fetchModels(baseUrl(), "key") }
        assertEquals(200, empty.code)
        assertTrue(empty.userMessage.contains("未获取到可用模型"))
    }

    @Test
    fun fetchUsageParsesNestedRollingWeeklyMonthlyAndKeepsRawJson() {
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        val body = """{"rolling":{"percent":42.5,"status":"active"},"weekly":{"used":30,"limit":100},"monthly":{"percentage":7}}"""
        startServer { ex ->
            requests.add(record(ex))
            respond(ex, 200, body)
        }
        val usage = client.fetchUsage(baseUrl(), "key-123")
        assertEquals(42.5, usage.rolling!!.usedPercent!!, 0.0001)
        assertEquals("active", usage.rolling!!.status)
        assertEquals(30.0, usage.weekly!!.usedPercent!!, 0.0001)
        assertEquals(7.0, usage.monthly!!.usedPercent!!, 0.0001)
        assertEquals(body, usage.rawJson)
        assertEquals(1, requests.size)
        assertEquals("GET", requests[0].method)
        assertEquals("/v1/usage", requests[0].path)
        assertEquals("Bearer key-123", requests[0].headers["authorization"])
        assertEquals("application/json", requests[0].headers["accept"])
    }

    @Test
    fun fetchUsageParsesFlatKeysAndStringNumbers() {
        val body = """{"data":{"rolling_percent":"10.0","weekly_percent":20.5,"monthly_percent":30}}"""
        startServer { ex ->
            record(ex)
            respond(ex, 200, body)
        }
        val usage = client.fetchUsage(baseUrl(), "key-123")
        assertEquals(10.0, usage.rolling!!.usedPercent!!, 0.0001)
        assertEquals(20.5, usage.weekly!!.usedPercent!!, 0.0001)
        assertEquals(30.0, usage.monthly!!.usedPercent!!, 0.0001)
    }

    @Test
    fun fetchUsageRejectsEmptyKeyMalformedJsonAndHttpErrors() {
        val counter = AtomicInteger(0)
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        startServer { ex ->
            requests.add(record(ex))
            when (counter.incrementAndGet()) {
                1 -> respond(ex, 200, "not json")
                2, 3, 4 -> respond(ex, 500, """{"error":{"message":"boom"}}""")
                else -> respond(ex, 401, """{"type":"error","error":{"type":"AuthError","message":"Unauthorized"}}""")
            }
        }
        val emptyKey = assertThrows(ApiException::class.java) { client.fetchUsage(baseUrl(), "  ") }
        assertEquals(401, emptyKey.code)
        assertTrue(emptyKey.userMessage.contains("Key"))
        assertEquals(0, requests.size)

        val malformed = assertThrows(ApiException::class.java) { client.fetchUsage(baseUrl(), "key") }
        assertEquals(0, malformed.code)
        assertTrue(malformed.userMessage.contains("解析失败"))

        val serverError = assertThrows(ApiException::class.java) { client.fetchUsage(baseUrl(), "key") }
        assertEquals(500, serverError.code)
        assertTrue(serverError.userMessage.contains("服务暂时不可用"))

        val unauthorized = assertThrows(ApiException::class.java) { client.fetchUsage(baseUrl(), "key") }
        assertEquals(401, unauthorized.code)
        assertTrue(unauthorized.userMessage.contains("Key"))
        assertEquals(5, requests.size)
    }

    @Test
    fun fetchModelsAndFetchUsageRejectInvalidBaseUrl() {
        val modelsError = assertThrows(ApiException::class.java) { client.fetchModels("ftp://example.com", "k") }
        assertEquals(0, modelsError.code)
        assertTrue(modelsError.userMessage.contains("API 地址"))
        val usageError = assertThrows(ApiException::class.java) { client.fetchUsage("not a url", "k") }
        assertEquals(0, usageError.code)
        assertTrue(usageError.userMessage.contains("API 地址"))
    }

    @Test
    fun testConnectionReturnsUsageSummaryWithPercentAndStatus() {
        val body = """{"rolling":{"percent":42.5,"status":"active"},"weekly":{"percent":100,"status":"limit_reached"},"monthly":{"used":50,"limit":200}}"""
        startServer { ex ->
            record(ex)
            respond(ex, 200, body)
        }
        val message = client.testConnection(baseUrl(), "key-123", "test-model")
        assertTrue(message.startsWith("连接成功"))
        assertTrue(message.contains("5 小时窗口 已用 42.5%"))
        assertTrue(message.contains("每周 已用 100%，已达上限"))
        assertTrue(message.contains("每月 已用 25%"))
        assertFalse(message.contains("key-123"))
    }

    @Test
    fun testConnectionWithoutUsageInfoReturnsBasicSuccess() {
        startServer { ex ->
            record(ex)
            respond(ex, 200, """{"ok":true}""")
        }
        assertEquals("连接成功（用量接口正常）", client.testConnection(baseUrl(), "key-123", "m"))
    }

    @Test
    fun testConnectionFallsBackToChatProbeWhenUsageReturns404() {
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        startServer { ex ->
            requests.add(record(ex))
            if (ex.requestURI.path == "/v1/usage") {
                respond(ex, 404, """{"error":{"message":"not found"}}""")
            } else {
                respond(ex, 200, """{"id":"chatcmpl-1","object":"chat.completion"}""")
            }
        }
        val message = client.testConnection(baseUrl(), "key-123", "probe-model")
        assertEquals("连接成功（模型可用）", message)
        assertEquals(2, requests.size)
        assertEquals("/v1/usage", requests[0].path)
        assertEquals("GET", requests[0].method)
        assertEquals("/openai/v1/chat/completions", requests[1].path)
        assertEquals("POST", requests[1].method)
        assertEquals("Bearer key-123", requests[1].headers["authorization"])
        assertEquals("application/json", requests[1].headers["content-type"])
        assertEquals("application/json", requests[1].headers["accept"])
        assertEquals("LightChatTest/1.0", requests[1].headers["user-agent"])
        val body = JSONObject(requests[1].body)
        assertEquals("probe-model", body.getString("model"))
        assertEquals(1, body.getInt("max_tokens"))
        assertFalse(body.getBoolean("stream"))
        val messages = body.getJSONArray("messages")
        assertEquals(1, messages.length())
        assertEquals("user", messages.getJSONObject(0).getString("role"))
        assertEquals("hi", messages.getJSONObject(0).getString("content"))
    }

    @Test
    fun testConnectionProbeValidatesModelAndSurfacesChatErrors() {
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        startServer { ex ->
            requests.add(record(ex))
            if (ex.requestURI.path == "/v1/usage") {
                respond(ex, 405, """{"error":{"message":"method not allowed"}}""")
            } else {
                respond(ex, 400, """{"error":{"message":"model not found"}}""")
            }
        }
        val noModel = assertThrows(ApiException::class.java) { client.testConnection(baseUrl(), "key-123", "  ") }
        assertEquals(400, noModel.code)
        assertTrue(noModel.userMessage.contains("先选择模型"))
        assertEquals(1, requests.size)

        val bad = assertThrows(ApiException::class.java) { client.testConnection(baseUrl(), "key-123", "bad-model") }
        assertEquals(400, bad.code)
        assertTrue(bad.userMessage.contains("model not found"))
        assertEquals(3, requests.size)
        assertEquals("/v1/usage", requests[1].path)
        assertEquals("/openai/v1/chat/completions", requests[2].path)
    }

    @Test
    fun testConnectionPropagates401WithoutChatProbe() {
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        startServer { ex ->
            requests.add(record(ex))
            respond(ex, 401, """{"type":"error","error":{"type":"AuthError","message":"Unauthorized"}}""")
        }
        val error = assertThrows(ApiException::class.java) { client.testConnection(baseUrl(), "bad-key", "m") }
        assertEquals(401, error.code)
        assertTrue(error.userMessage.contains("Key"))
        assertEquals(1, requests.size)
        assertEquals("/v1/usage", requests[0].path)
        assertFalse(error.userMessage.contains("bad-key"))
    }

    @Test
    fun streamWithoutDoneOrFinishReasonReportsIncompleteError() {
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        startServer { ex ->
            requests.add(record(ex))
            respond(
                ex, 200,
                "data: {\"choices\":[{\"delta\":{\"content\":\"半截\"}}]}\n\n",
                contentType = "text/event-stream"
            )
        }
        val collector = Collector()
        stream(collector)
        assertEquals("半截", collector.content())
        assertTrue(collector.finishes.isEmpty())
        assertEquals(1, collector.errors.size)
        assertTrue(collector.errors[0].contains("不完整"))
        // 已经输出过内容，即使连接异常结束也不自动重试，避免重复拼接。
        assertEquals(1, requests.size)
        assertTrue(collector.retries.isEmpty())
    }

    @Test
    fun streamWithLengthFinishReasonPassesReason() {
        startServer { ex ->
            record(ex)
            respond(
                ex, 200,
                "data: {\"choices\":[{\"delta\":{\"content\":\"截断\"},\"finish_reason\":\"length\"}]}\n\ndata: [DONE]\n\n",
                contentType = "text/event-stream"
            )
        }
        val collector = Collector()
        stream(collector)
        assertEquals("截断", collector.content())
        assertEquals(listOf<String?>("length"), collector.finishes)
        assertTrue(collector.errors.isEmpty())
    }

    @Test
    fun streamWithFinishReasonButNoDoneStillFinishes() {
        startServer { ex ->
            record(ex)
            respond(
                ex, 200,
                "data: {\"choices\":[{\"delta\":{\"content\":\"完成\"},\"finish_reason\":\"stop\"}]}\n\n",
                contentType = "text/event-stream"
            )
        }
        val collector = Collector()
        stream(collector)
        assertEquals("完成", collector.content())
        assertEquals(listOf<String?>("stop"), collector.finishes)
        assertTrue(collector.errors.isEmpty())
    }

    @Test
    fun streamWithDoneButNoFinishReasonStillFinishes() {
        startServer { ex ->
            record(ex)
            respond(
                ex, 200,
                "data: {\"choices\":[{\"delta\":{\"content\":\"完成\"}}]}\n\ndata: [DONE]\n\n",
                contentType = "text/event-stream"
            )
        }
        val collector = Collector()
        stream(collector)
        assertEquals("完成", collector.content())
        assertEquals(listOf<String?>(null), collector.finishes)
        assertTrue(collector.errors.isEmpty())
    }

    @Test
    fun retriesTransientServerErrorBeforeAnyOutput() {
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        val counter = AtomicInteger(0)
        startServer { ex ->
            requests.add(record(ex))
            if (counter.incrementAndGet() == 1) {
                respond(ex, 503, """{"error":{"message":"temporarily unavailable"}}""")
            } else {
                respond(
                    ex, 200,
                    "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n",
                    contentType = "text/event-stream"
                )
            }
        }
        val collector = Collector()
        stream(collector)
        assertEquals(2, requests.size)
        assertEquals(1, collector.retries.size)
        assertEquals("1/2:HTTP 503", collector.retries[0])
        assertEquals("ok", collector.content())
        assertEquals(listOf<String?>("stop"), collector.finishes)
        assertTrue(collector.errors.isEmpty())
        assertEquals(0, collector.cancelled.get())
    }

    @Test
    fun cancellingDuringRetryBackoffStopsWithoutFurtherRequests() {
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        startServer { ex ->
            requests.add(record(ex))
            respond(ex, 503, """{"error":{"message":"temporarily unavailable"}}""")
        }
        val cancelFlag = AtomicBoolean(false)
        val collector = Collector()
        val callbacks = object : OpenCodeClient.StreamCallbacks {
            override fun onDelta(content: String, reasoning: String) { collector.onDelta(content, reasoning) }
            override fun onFinish(reason: String?) { collector.onFinish(reason) }
            override fun onError(message: String) { collector.onError(message) }
            override fun onCancelled() { collector.onCancelled() }
            override fun onRetry(attempt: Int, maxAttempts: Int, reason: String) {
                collector.onRetry(attempt, maxAttempts, reason)
                cancelFlag.set(true)
            }
        }
        stream(collector, cancelFlag = cancelFlag, callbacks = callbacks)
        assertEquals(1, requests.size)
        assertEquals(1, collector.retries.size)
        assertEquals(1, collector.cancelled.get())
        assertTrue(collector.errors.isEmpty())
        assertTrue(collector.finishes.isEmpty())
    }

    @Test
    fun testConnectionWithEmptyKeyOnCustomBaseProbesChatWithoutAuthorization() {
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        startServer { ex ->
            requests.add(record(ex))
            respond(ex, 200, "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\"}")
        }
        val message = client.testConnection(baseUrl(), "  ", "probe-model")
        assertEquals("连接成功（模型可用）", message)
        assertEquals(1, requests.size)
        assertEquals("/openai/v1/chat/completions", requests[0].path)
        assertNull(requests[0].headers["authorization"])
        assertEquals("probe-model", JSONObject(requests[0].body).getString("model"))
    }

    @Test
    fun streamChatAccumulatesToolCallsAndUsageWhenEnabled() {
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        val sse = """
            data: {"choices":[{"delta":{"content":"先查一下"},"finish_reason":null}]}

            data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"web_search","arguments":"{\"query\":\"天"}}]},"finish_reason":null}]}

            data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"气\"}"}}]},"finish_reason":"tool_calls"}]}

            data: {"choices":[],"usage":{"prompt_tokens":10,"completion_tokens":5,"total_tokens":15,"opencode":{"allowance":0.0012}}}

            data: [DONE]
        """.trimIndent() + "\n\n"
        startServer { ex ->
            requests.add(record(ex))
            respond(ex, 200, sse, contentType = "text/event-stream")
        }
        val tools = JSONArray().put(JSONObject().put("type", "function").put("name", "web_search"))
        val collector = Collector()
        client.streamChat(
            baseUrl = baseUrl(),
            apiKey = "sk-test-key",
            sessionId = "sess-1",
            model = "test-model",
            systemPrompt = "系统提示",
            messages = listOf(PromptMessage("user", "你好")),
            imageBase64 = { null },
            cancelFlag = AtomicBoolean(false),
            connectionRef = AtomicReference<HttpURLConnection?>(null),
            callbacks = collector,
            tools = tools,
            includeUsage = true
        )
        val body = JSONObject(requests[0].body)
        assertEquals(1, body.getJSONArray("tools").length())
        assertEquals("auto", body.getString("tool_choice"))
        assertTrue(body.getJSONObject("stream_options").getBoolean("include_usage"))
        assertFalse(body.has("max_tokens"))
        assertEquals("先查一下", collector.content())
        assertEquals(1, collector.toolCalls.size)
        val call = collector.toolCalls[0][0]
        assertEquals("call_1", call.id)
        assertEquals("web_search", call.name)
        assertEquals("{\"query\":\"天气\"}", call.arguments)
        assertTrue(collector.finishes.isEmpty())
        assertEquals(1, collector.usages.size)
        assertEquals(0.0012, collector.usages[0].allowanceUsd!!, 0.000001)
        assertEquals(15, collector.usages[0].totalTokens)
        assertTrue(collector.errors.isEmpty())
    }

    @Test
    fun streamChatHttpErrorCanBeTakenOverByCallback() {
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        startServer { ex ->
            requests.add(record(ex))
            respond(ex, 400, """{"error":{"message":"tools not supported"}}""")
        }
        val errors = CopyOnWriteArrayList<String>()
        val taken = CopyOnWriteArrayList<String>()
        val callbacks = object : OpenCodeClient.StreamCallbacks {
            override fun onDelta(content: String, reasoning: String) {}
            override fun onFinish(reason: String?) {}
            override fun onError(message: String) { errors.add(message) }
            override fun onCancelled() {}
            override fun onHttpError(code: Int, message: String, bodySnippet: String): Boolean {
                taken.add("$code:$message:$bodySnippet")
                return true
            }
        }
        client.streamChat(
            baseUrl = baseUrl(),
            apiKey = "sk-test-key",
            sessionId = "sess-1",
            model = "test-model",
            systemPrompt = "系统提示",
            messages = listOf(PromptMessage("user", "你好")),
            imageBase64 = { null },
            cancelFlag = AtomicBoolean(false),
            connectionRef = AtomicReference<HttpURLConnection?>(null),
            callbacks = callbacks,
            tools = JSONArray().put(JSONObject().put("type", "function").put("name", "web_search")),
            includeUsage = true
        )
        assertEquals(1, taken.size)
        assertTrue(taken[0].startsWith("400:"))
        assertTrue(taken[0].contains("tools not supported"))
        assertTrue(errors.isEmpty())
    }

    @Test
    fun streamResponsesStreamsTextReasoningUsageAndFinish() {
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        val sse = """
            event: response.created
            data: {"type":"response.created"}

            event: response.reasoning_summary_text.delta
            data: {"type":"response.reasoning_summary_text.delta","delta":"先想"}

            event: response.output_text.delta
            data: {"type":"response.output_text.delta","delta":"你好"}

            event: response.output_text.delta
            data: {"type":"response.output_text.delta","delta":"，世界"}

            event: response.completed
            data: {"type":"response.completed","response":{"id":"resp_1","status":"completed","usage":{"input_tokens":12,"output_tokens":8,"total_tokens":20,"opencode":{"allowance":0.0025}}}}
        """.trimIndent() + "\n\n"
        startServer { ex ->
            requests.add(record(ex))
            respond(ex, 200, sse, contentType = "text/event-stream")
        }
        val collector = Collector()
        val ref = AtomicReference<HttpURLConnection?>(null)
        client.streamResponses(
            baseUrl = baseUrl(),
            apiKey = "sk-test-key",
            sessionId = "sess-1",
            model = "gpt-test",
            systemPrompt = "系统提示",
            messages = listOf(PromptMessage("user", "你好")),
            imageBase64 = { null },
            tools = null,
            inputItems = emptyList(),
            cancelFlag = AtomicBoolean(false),
            connectionRef = ref,
            callbacks = collector
        )
        val req = requests[0]
        assertEquals("/openai/v1/responses", req.path)
        assertEquals("Bearer sk-test-key", req.headers["authorization"])
        assertNull(req.headers["x-opencode-session"])
        val body = JSONObject(req.body)
        assertEquals("gpt-test", body.getString("model"))
        assertTrue(body.getBoolean("stream"))
        assertFalse(body.getBoolean("store"))
        assertFalse(body.has("max_tokens"))
        assertFalse(body.has("max_output_tokens"))
        assertEquals("系统提示", body.getString("instructions"))
        assertEquals("你好", body.getJSONArray("input").getJSONObject(0).getString("content"))
        assertEquals("先想", collector.reasoning())
        assertEquals("你好，世界", collector.content())
        assertEquals(listOf<String?>(null), collector.finishes)
        assertEquals(1, collector.usages.size)
        assertEquals(0.0025, collector.usages[0].allowanceUsd!!, 0.000001)
        assertEquals(20, collector.usages[0].totalTokens)
        assertTrue(collector.errors.isEmpty())
    }

    @Test
    fun streamResponsesDeliversAccumulatedFunctionCalls() {
        val sse = """
            event: response.output_item.added
            data: {"type":"response.output_item.added","output_index":0,"item":{"id":"item_1","type":"function_call","call_id":"call_abc","name":"web_fetch","arguments":""}}

            event: response.function_call_arguments.delta
            data: {"type":"response.function_call_arguments.delta","item_id":"item_1","output_index":0,"delta":"{\"url\":"}

            event: response.function_call_arguments.delta
            data: {"type":"response.function_call_arguments.delta","item_id":"item_1","output_index":0,"delta":"\"https://example.com\"}"}

            event: response.function_call_arguments.done
            data: {"type":"response.function_call_arguments.done","item_id":"item_1","output_index":0,"arguments":"{\"url\":\"https://example.com\"}"}

            event: response.completed
            data: {"type":"response.completed","response":{"id":"resp_1","status":"completed","output":[{"id":"item_1","type":"function_call","call_id":"call_abc","name":"web_fetch","arguments":"{\"url\":\"https://example.com\"}"}]}}
        """.trimIndent() + "\n\n"
        startServer { ex ->
            record(ex)
            respond(ex, 200, sse, contentType = "text/event-stream")
        }
        val collector = Collector()
        client.streamResponses(
            baseUrl = baseUrl(),
            apiKey = "sk-test-key",
            sessionId = "sess-1",
            model = "gpt-test",
            systemPrompt = "系统提示",
            messages = listOf(PromptMessage("user", "读取网页")),
            imageBase64 = { null },
            tools = JSONArray().put(JSONObject().put("type", "function").put("name", "web_fetch")),
            inputItems = emptyList(),
            cancelFlag = AtomicBoolean(false),
            connectionRef = AtomicReference<HttpURLConnection?>(null),
            callbacks = collector
        )
        assertEquals(1, collector.toolCalls.size)
        val call = collector.toolCalls[0][0]
        assertEquals("call_abc", call.id)
        assertEquals("web_fetch", call.name)
        assertEquals("{\"url\":\"https://example.com\"}", call.arguments)
        assertEquals("item_1", call.itemId)
        assertTrue(collector.finishes.isEmpty())
        assertTrue(collector.errors.isEmpty())
    }

    @Test
    fun streamResponsesMapsIncompleteAndFailedTerminalEvents() {
        val counter = AtomicInteger(0)
        startServer { ex ->
            record(ex)
            if (counter.incrementAndGet() == 1) {
                respond(
                    ex, 200,
                    "data: {\"type\":\"response.incomplete\",\"response\":{\"incomplete_details\":{\"reason\":\"max_output_tokens\"}}}\n\n",
                    contentType = "text/event-stream"
                )
            } else {
                respond(
                    ex, 200,
                    "data: {\"type\":\"response.failed\",\"response\":{\"status\":\"failed\",\"error\":{\"status\":402,\"message\":\"insufficient balance\"}}}\n\n",
                    contentType = "text/event-stream"
                )
            }
        }
        val first = Collector()
        client.streamResponses(
            baseUrl = baseUrl(), apiKey = "sk-test-key", sessionId = "sess-1", model = "m",
            systemPrompt = "s", messages = listOf(PromptMessage("user", "hi")), imageBase64 = { null },
            tools = null, inputItems = emptyList(), cancelFlag = AtomicBoolean(false),
            connectionRef = AtomicReference<HttpURLConnection?>(null), callbacks = first
        )
        assertEquals(listOf<String?>("length"), first.finishes)
        assertTrue(first.errors.isEmpty())

        val second = Collector()
        client.streamResponses(
            baseUrl = baseUrl(), apiKey = "sk-test-key", sessionId = "sess-1", model = "m",
            systemPrompt = "s", messages = listOf(PromptMessage("user", "hi")), imageBase64 = { null },
            tools = null, inputItems = emptyList(), cancelFlag = AtomicBoolean(false),
            connectionRef = AtomicReference<HttpURLConnection?>(null), callbacks = second
        )
        assertEquals(1, second.errors.size)
        assertTrue(second.errors[0].contains("402"))
        assertTrue(second.finishes.isEmpty())
    }

    @Test
    fun streamResponsesRetriesTransientHttpErrorAndAllowsHttpErrorFallback() {
        val counter = AtomicInteger(0)
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        startServer { ex ->
            requests.add(record(ex))
            when (counter.incrementAndGet()) {
                1 -> respond(ex, 503, """{"error":{"message":"temporarily unavailable"}}""")
                2 -> respond(
                    ex, 200,
                    "data: {\"type\":\"response.completed\",\"response\":{\"status\":\"completed\"}}\n\n",
                    contentType = "text/event-stream"
                )
                else -> respond(ex, 404, """{"error":{"message":"responses not found"}}""")
            }
        }
        val collector = Collector()
        client.streamResponses(
            baseUrl = baseUrl(), apiKey = "sk-test-key", sessionId = "sess-1", model = "m",
            systemPrompt = "s", messages = listOf(PromptMessage("user", "hi")), imageBase64 = { null },
            tools = null, inputItems = emptyList(), cancelFlag = AtomicBoolean(false),
            connectionRef = AtomicReference<HttpURLConnection?>(null), callbacks = collector
        )
        assertEquals(2, requests.size)
        assertEquals(1, collector.retries.size)
        assertEquals("1/2:HTTP 503", collector.retries[0])
        assertEquals(listOf<String?>(null), collector.finishes)
        assertTrue(collector.errors.isEmpty())

        val errors = CopyOnWriteArrayList<String>()
        val fallback = object : OpenCodeClient.StreamCallbacks {
            override fun onDelta(content: String, reasoning: String) {}
            override fun onFinish(reason: String?) {}
            override fun onError(message: String) { errors.add(message) }
            override fun onCancelled() {}
            override fun onHttpError(code: Int, message: String, bodySnippet: String): Boolean = code == 404
        }
        client.streamResponses(
            baseUrl = baseUrl(), apiKey = "sk-test-key", sessionId = "sess-1", model = "m",
            systemPrompt = "s", messages = listOf(PromptMessage("user", "hi")), imageBase64 = { null },
            tools = null, inputItems = emptyList(), cancelFlag = AtomicBoolean(false),
            connectionRef = AtomicReference<HttpURLConnection?>(null), callbacks = fallback
        )
        assertTrue(errors.isEmpty())
    }

    @Test
    fun fetchUsageParsesOfficialWindowShapeWithStatusAndResetsAt() {
        val body = """{"usage":{"rolling":{"status":"ok","percent":30,"resetsAt":"2026-11-21T15:00:00.000Z"},"weekly":{"status":"rate-limited","percent":100,"resetsAt":"2026-11-24T00:00:00.000Z"},"monthly":{"status":"ok","percent":12.5,"resetsAt":"2026-12-01T00:00:00.000Z"}}}"""
        startServer { ex ->
            record(ex)
            respond(ex, 200, body)
        }
        val usage = client.fetchUsage(baseUrl(), "key-123")
        assertEquals("ok", usage.rolling!!.status)
        assertEquals(30.0, usage.rolling!!.usedPercent!!, 0.0001)
        assertEquals("2026-11-21T15:00:00.000Z", usage.rolling!!.resetsAt)
        assertEquals("rate-limited", usage.weekly!!.status)
        assertEquals(100.0, usage.weekly!!.usedPercent!!, 0.0001)
        assertEquals(12.5, usage.monthly!!.usedPercent!!, 0.0001)
    }
}
