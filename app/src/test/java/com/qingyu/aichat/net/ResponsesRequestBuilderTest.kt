package com.qingyu.aichat.net

import com.qingyu.aichat.data.PromptMessage
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResponsesRequestBuilderTest {

    @Test
    fun buildsStatelessStreamingRequestWithInstructionsToolsAndHistory() {
        val tools = JSONArray().put(
            JSONObject().put("type", "function").put("name", "web_search").put("description", "搜索网页")
        )
        val history = listOf(
            PromptMessage("user", "查天气"),
            PromptMessage("assistant", "我来查一下")
        )
        val inputItems = listOf(
            ResponsesRequestBuilder.functionCallItem(ToolCall("call_1", "web_search", "{\"query\":\"天气\"}")),
            ResponsesRequestBuilder.functionCallOutputItem("call_1", "结果")
        )
        val root = JSONObject(
            ResponsesRequestBuilder.build(
                model = "gpt-test",
                instructions = "你是助手",
                messages = history,
                imageBase64 = { null },
                tools = tools,
                inputItems = inputItems
            )
        )
        assertEquals("gpt-test", root.getString("model"))
        assertTrue(root.getBoolean("stream"))
        assertFalse(root.getBoolean("store"))
        assertFalse(root.has("max_tokens"))
        assertFalse(root.has("max_output_tokens"))
        assertEquals("你是助手", root.getString("instructions"))
        assertEquals(1, root.getJSONArray("tools").length())
        assertEquals("web_search", root.getJSONArray("tools").getJSONObject(0).getString("name"))
        assertEquals("function", root.getJSONArray("tools").getJSONObject(0).getString("type"))
        val input = root.getJSONArray("input")
        assertEquals(4, input.length())
        assertEquals("user", input.getJSONObject(0).getString("role"))
        assertEquals("查天气", input.getJSONObject(0).getString("content"))
        assertEquals("assistant", input.getJSONObject(1).getString("role"))
        assertEquals("function_call", input.getJSONObject(2).getString("type"))
        assertEquals("call_1", input.getJSONObject(2).getString("call_id"))
        assertEquals("web_search", input.getJSONObject(2).getString("name"))
        assertEquals("function_call_output", input.getJSONObject(3).getString("type"))
        assertEquals("call_1", input.getJSONObject(3).getString("call_id"))
        assertEquals("结果", input.getJSONObject(3).getString("output"))
    }

    @Test
    fun userWithImageUsesInputTextAndInputImageParts() {
        val root = JSONObject(
            ResponsesRequestBuilder.build(
                model = "m",
                instructions = "",
                messages = listOf(PromptMessage("user", "看图", listOf("/tmp/a.png"))),
                imageBase64 = { "QUJD" },
                tools = null,
                inputItems = emptyList()
            )
        )
        assertFalse(root.has("instructions"))
        assertFalse(root.has("tools"))
        val content = root.getJSONArray("input").getJSONObject(0).getJSONArray("content")
        assertEquals(2, content.length())
        assertEquals("input_text", content.getJSONObject(0).getString("type"))
        assertEquals("看图", content.getJSONObject(0).getString("text"))
        assertEquals("input_image", content.getJSONObject(1).getString("type"))
        assertEquals("data:image/png;base64,QUJD", content.getJSONObject(1).getString("image_url"))
    }

    @Test
    fun userWithoutImagesUsesStringContent() {
        val root = JSONObject(
            ResponsesRequestBuilder.build(
                model = "m",
                instructions = "s",
                messages = listOf(PromptMessage("user", "你好")),
                imageBase64 = { null },
                tools = null,
                inputItems = emptyList()
            )
        )
        val item = root.getJSONArray("input").getJSONObject(0)
        assertTrue(item.get("content") is String)
        assertEquals("你好", item.getString("content"))
    }
}
