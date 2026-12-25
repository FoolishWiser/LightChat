package com.qingyu.aichat.net

import com.qingyu.aichat.data.PromptMessage
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** 构造 OpenAI Responses HTTP API 请求体（OpenCode 主路径，无状态、每轮重放完整 input）。 */
object ResponsesRequestBuilder {

    private const val PLACEHOLDER = "[图片]"

    fun build(
        model: String,
        instructions: String,
        messages: List<PromptMessage>,
        imageBase64: (String) -> String?,
        tools: JSONArray?,
        inputItems: List<JSONObject>
    ): String {
        val root = JSONObject()
        root.put("model", model)
        root.put("stream", true)
        root.put("store", false)
        if (instructions.isNotBlank()) {
            root.put("instructions", instructions)
        }
        val input = JSONArray()
        for (message in messages) {
            input.put(buildMessageItem(message, imageBase64))
        }
        for (item in inputItems) {
            input.put(item)
        }
        root.put("input", input)
        if (tools != null && tools.length() > 0) {
            root.put("tools", tools)
        }
        // 不发送 max_output_tokens / max_tokens：客户端不做回复长度截断。
        return root.toString()
    }

    private fun buildMessageItem(message: PromptMessage, imageBase64: (String) -> String?): JSONObject {
        val role = message.role.trim().lowercase(Locale.US)
        if (role != "user") {
            val outRole = if (role == "assistant") "assistant" else if (role == "system") "system" else "user"
            if (outRole != "user") {
                return JSONObject().put("role", outRole).put("content", message.text)
            }
        }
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
            return JSONObject().put("role", "user").put("content", message.text.ifBlank { PLACEHOLDER })
        }
        val content = JSONArray()
        if (message.text.isNotBlank()) {
            content.put(JSONObject().put("type", "input_text").put("text", message.text))
        }
        for (url in images) {
            content.put(
                JSONObject()
                    .put("type", "input_image")
                    .put("image_url", url)
            )
        }
        return JSONObject().put("role", "user").put("content", content)
    }

    /** 把一次工具调用写成 Responses 的 function_call 输入项（回放给模型）。 */
    fun functionCallItem(call: ToolCall): JSONObject {
        return JSONObject()
            .put("type", "function_call")
            .put("call_id", call.id)
            .put("name", call.name)
            .put("arguments", call.arguments)
    }

    /** 工具执行结果输入项。 */
    fun functionCallOutputItem(callId: String, output: String): JSONObject {
        return JSONObject()
            .put("type", "function_call_output")
            .put("call_id", callId)
            .put("output", output)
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
}
