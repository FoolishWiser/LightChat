package com.qingyu.aichat.net

import com.qingyu.aichat.data.PromptMessage
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatRequestBuilderTest {

    private fun buildSimple(): JSONObject {
        val messages = listOf(
            PromptMessage("user", "你好"),
            PromptMessage("assistant", "你好，有什么可以帮你？"),
            PromptMessage("user", "讲个笑话")
        )
        return JSONObject(ChatRequestBuilder.build("deepseek-v4.1-flash", "你是助手", messages, { null }))
    }

    @Test
    fun buildsModelStreamWithoutMaxTokensAndMessagesInOrder() {
        val root = buildSimple()
        assertEquals("deepseek-v4.1-flash", root.getString("model"))
        assertTrue(root.getBoolean("stream"))
        assertFalse(root.has("max_tokens"))
        val messages = root.getJSONArray("messages")
        assertEquals(4, messages.length())
        assertEquals("system", messages.getJSONObject(0).getString("role"))
        assertEquals("你是助手", messages.getJSONObject(0).getString("content"))
        assertEquals("user", messages.getJSONObject(1).getString("role"))
        assertEquals("你好", messages.getJSONObject(1).getString("content"))
        assertEquals("assistant", messages.getJSONObject(2).getString("role"))
        assertEquals("你好，有什么可以帮你？", messages.getJSONObject(2).getString("content"))
        assertEquals("user", messages.getJSONObject(3).getString("role"))
        assertEquals("讲个笑话", messages.getJSONObject(3).getString("content"))
    }

    @Test
    fun blankSystemPromptIsOmitted() {
        val root = JSONObject(ChatRequestBuilder.build("m", "   ", listOf(PromptMessage("user", "hi")), { null }))
        val messages = root.getJSONArray("messages")
        assertEquals(1, messages.length())
        assertEquals("user", messages.getJSONObject(0).getString("role"))
    }

    @Test
    fun assistantNeverUsesContentArrayEvenWithImages() {
        val messages = listOf(PromptMessage("assistant", "旧回复", listOf("/img/a.png")))
        var called = false
        val root = JSONObject(ChatRequestBuilder.build("m", "", messages, { called = true; "QUJD" }))
        assertFalse(called)
        val msg = root.getJSONArray("messages").getJSONObject(0)
        assertTrue(msg.get("content") is String)
        assertEquals("旧回复", msg.getString("content"))
    }

    @Test
    fun userWithImagesBuildsTextAndImageUrlPartsWithDataUrl() {
        val paths = listOf("/tmp/a.png", "/tmp/photo.JPG", "/tmp/pic.webp", "/tmp/x.bin")
        val messages = listOf(PromptMessage("user", "看看这些图", paths))
        val root = JSONObject(ChatRequestBuilder.build("m", "", messages, { path -> "BASE64_" + path.substringAfterLast('/') }))
        val content = root.getJSONArray("messages").getJSONObject(0).getJSONArray("content")
        assertEquals(5, content.length())
        assertEquals("text", content.getJSONObject(0).getString("type"))
        assertEquals("看看这些图", content.getJSONObject(0).getString("text"))
        assertEquals("image_url", content.getJSONObject(1).getString("type"))
        assertEquals("data:image/png;base64,BASE64_a.png", content.getJSONObject(1).getJSONObject("image_url").getString("url"))
        assertEquals("data:image/jpeg;base64,BASE64_photo.JPG", content.getJSONObject(2).getJSONObject("image_url").getString("url"))
        assertEquals("data:image/webp;base64,BASE64_pic.webp", content.getJSONObject(3).getJSONObject("image_url").getString("url"))
        assertEquals("data:image/jpeg;base64,BASE64_x.bin", content.getJSONObject(4).getJSONObject("image_url").getString("url"))
    }

    @Test
    fun userWithImageOnlyHasNoTextPart() {
        val messages = listOf(PromptMessage("user", "   ", listOf("/tmp/a.jpg")))
        val root = JSONObject(ChatRequestBuilder.build("m", "", messages, { "QUJD" }))
        val content = root.getJSONArray("messages").getJSONObject(0).getJSONArray("content")
        assertEquals(1, content.length())
        assertEquals("image_url", content.getJSONObject(0).getString("type"))
    }

    @Test
    fun allImagesFailWithEmptyTextFallsBackToPlaceholder() {
        val messages = listOf(PromptMessage("user", "", listOf("/tmp/a.png", "/tmp/b.png")))
        val root = JSONObject(ChatRequestBuilder.build("m", "", messages, { null }))
        val msg = root.getJSONArray("messages").getJSONObject(0)
        assertTrue(msg.get("content") is String)
        assertEquals("[图片]", msg.getString("content"))
    }

    @Test
    fun allImagesFailWithTextKeepsTextAsString() {
        val messages = listOf(PromptMessage("user", "只有文字问题", listOf("/tmp/a.png")))
        val root = JSONObject(ChatRequestBuilder.build("m", "", messages, { null }))
        val msg = root.getJSONArray("messages").getJSONObject(0)
        assertTrue(msg.get("content") is String)
        assertEquals("只有文字问题", msg.getString("content"))
    }

    @Test
    fun failingImageProviderIsSkippedAndExceptionIsTolerated() {
        val messages = listOf(PromptMessage("user", "图", listOf("/bad.png", "/good.png")))
        val root = JSONObject(ChatRequestBuilder.build("m", "", messages, { path ->
            if (path == "/bad.png") throw IllegalStateException("boom") else "T0s="
        }))
        val content = root.getJSONArray("messages").getJSONObject(0).getJSONArray("content")
        assertEquals(2, content.length())
        assertEquals("图", content.getJSONObject(0).getString("text"))
        assertEquals("data:image/png;base64,T0s=", content.getJSONObject(1).getJSONObject("image_url").getString("url"))
    }

    @Test
    fun blankBase64IsSkippedAndDataUrlPassesThrough() {
        val messages = listOf(PromptMessage("user", "图", listOf("/blank.png", "/data.png")))
        val root = JSONObject(ChatRequestBuilder.build("m", "", messages, { path ->
            if (path == "/blank.png") "   " else "data:image/png;base64,QUJD"
        }))
        val content = root.getJSONArray("messages").getJSONObject(0).getJSONArray("content")
        assertEquals(2, content.length())
        assertEquals("data:image/png;base64,QUJD", content.getJSONObject(1).getJSONObject("image_url").getString("url"))
    }

    @Test
    fun headersIncludeAuthorizationContentTypeAcceptAndUserAgent() {
        val headers = ChatRequestBuilder.buildHeaders("sk-test", "https://opencode.ai/inference/go", "sess-1", "LightChat/1.0")
        assertEquals("Bearer sk-test", headers["Authorization"])
        assertEquals("application/json", headers["Content-Type"])
        assertEquals("text/event-stream", headers["Accept"])
        assertEquals("LightChat/1.0", headers["User-Agent"])
        assertEquals("sess-1", headers["x-opencode-session"])
    }

    @Test
    fun emptyApiKeyOmitsAuthorization() {
        val headers = ChatRequestBuilder.buildHeaders("  ", "https://api.example.com/v1", "sess-1", "UA")
        assertFalse(headers.containsKey("Authorization"))
        assertFalse(headers.containsKey("x-opencode-session"))
    }

    @Test
    fun sessionHeaderOnlyForOpenCodeHost() {
        val sub = ChatRequestBuilder.buildHeaders("k", "https://api.opencode.ai/inference/go", "s", "UA")
        assertEquals("s", sub["x-opencode-session"])
        val lookalike = ChatRequestBuilder.buildHeaders("k", "https://opencode.ai.evil.example/inference/go", "s", "UA")
        assertFalse(lookalike.containsKey("x-opencode-session"))
        val other = ChatRequestBuilder.buildHeaders("k", "https://api.openai.com/v1", "s", "UA")
        assertFalse(other.containsKey("x-opencode-session"))
    }

    @Test
    fun emptyMessagesWithSystemPromptOnlyWorks() {
        val root = JSONObject(ChatRequestBuilder.build("m", "sys", emptyList(), { null }))
        assertEquals(1, root.getJSONArray("messages").length())
        assertEquals("system", root.getJSONArray("messages").getJSONObject(0).getString("role"))
        assertNull(root.opt("images"))
    }

    @Test
    fun buildWithToolsAddsToolsChoiceUsageAndExtraMessagesInOrder() {
        val tools = JSONArray().put(
            JSONObject().put("type", "function").put("name", "web_search").put("description", "搜索网页")
        )
        val extra = listOf(
            JSONObject().put("role", "assistant").put("content", "先查一下").put("tool_calls", JSONArray()),
            JSONObject().put("role", "tool").put("tool_call_id", "call_1").put("content", "结果")
        )
        val root = JSONObject(
            ChatRequestBuilder.buildWithTools(
                model = "m",
                systemPrompt = "sys",
                messages = listOf(PromptMessage("user", "今天天气")),
                imageBase64 = { null },
                tools = tools,
                extraMessages = extra,
                includeUsage = true
            )
        )
        assertTrue(root.getJSONArray("tools").getJSONObject(0).getString("name") == "web_search")
        assertEquals("auto", root.getString("tool_choice"))
        assertTrue(root.getJSONObject("stream_options").getBoolean("include_usage"))
        assertFalse(root.has("max_tokens"))
        val messages = root.getJSONArray("messages")
        assertEquals(4, messages.length())
        assertEquals("system", messages.getJSONObject(0).getString("role"))
        assertEquals("user", messages.getJSONObject(1).getString("role"))
        assertEquals("assistant", messages.getJSONObject(2).getString("role"))
        assertEquals("tool", messages.getJSONObject(3).getString("role"))
        assertEquals("call_1", messages.getJSONObject(3).getString("tool_call_id"))
    }

    @Test
    fun toolHelpersBuildOpenAiCompatibleMessages() {
        val call = ToolCall("call_1", "web_search", "{\"query\":\"天气\"}")
        val assistant = ChatRequestBuilder.assistantToolCallMessage("先查", listOf(call))
        assertEquals("assistant", assistant.getString("role"))
        assertEquals("先查", assistant.getString("content"))
        val tc = assistant.getJSONArray("tool_calls").getJSONObject(0)
        assertEquals("call_1", tc.getString("id"))
        assertEquals("function", tc.getString("type"))
        assertEquals("web_search", tc.getJSONObject("function").getString("name"))
        assertEquals("{\"query\":\"天气\"}", tc.getJSONObject("function").getString("arguments"))
        val result = ChatRequestBuilder.toolResultMessage("call_1", "结果")
        assertEquals("tool", result.getString("role"))
        assertEquals("call_1", result.getString("tool_call_id"))
        assertEquals("结果", result.getString("content"))
    }

    @Test
    fun buildWithToolsWithoutUsageOmitsStreamOptionsAndExtraMessages() {
        val root = JSONObject(
            ChatRequestBuilder.buildWithTools(
                model = "m",
                systemPrompt = "",
                messages = listOf(PromptMessage("user", "hi")),
                imageBase64 = { null },
                tools = null,
                extraMessages = emptyList(),
                includeUsage = false
            )
        )
        assertFalse(root.has("tools"))
        assertFalse(root.has("tool_choice"))
        assertFalse(root.has("stream_options"))
        assertEquals(1, root.getJSONArray("messages").length())
    }
}

