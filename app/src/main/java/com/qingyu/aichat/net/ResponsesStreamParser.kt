package com.qingyu.aichat.net

import org.json.JSONArray
import org.json.JSONObject

/** 解析 OpenAI Responses HTTP 流式事件：文本/推理增量、函数调用与终态。纯 Kotlin，可在 JVM 单测。 */
class ResponsesStreamParser(private val listener: Listener) {

    interface Listener {
        fun onTextDelta(text: String)
        fun onReasoningDelta(text: String)
        fun onToolCallStarted() {}
        fun onCompleted(calls: List<ToolCall>, usage: StreamUsage?, incompleteReason: String?)
        fun onFailed(status: Int?, message: String?)
    }

    private class Pending(var key: String, var callId: String?, var name: String = "", var arguments: String = "")

    private val order = ArrayList<String>()
    private val pending = LinkedHashMap<String, Pending>()
    private var sawTextDelta = false
    private var sawReasoningDelta = false

    var terminal: Boolean = false
        private set
    var sawOutput: Boolean = false
        private set

    fun feed(event: SseEvent) {
        if (terminal) return
        val data = event.data.trim()
        if (data.isEmpty()) return
        if (data == "[DONE]") {
            terminal = true
            listener.onCompleted(collectCalls(), null, null)
            return
        }
        if (!data.startsWith("{")) return
        val obj = try {
            JSONObject(data)
        } catch (_: Exception) {
            return
        }
        val type = obj.optString("type", event.event ?: "")
        when (type) {
            "response.output_text.delta" -> {
                val delta = obj.optString("delta", "")
                if (delta.isNotEmpty()) {
                    sawTextDelta = true
                    sawOutput = true
                    listener.onTextDelta(delta)
                }
            }
            "response.reasoning_summary_text.delta", "response.reasoning_text.delta" -> {
                val delta = obj.optString("delta", "")
                if (delta.isNotEmpty()) {
                    sawReasoningDelta = true
                    sawOutput = true
                    listener.onReasoningDelta(delta)
                }
            }
            "response.output_item.added" -> {
                val item = obj.optJSONObject("item")
                if (item != null && item.optString("type") == "function_call") {
                    sawOutput = true
                    listener.onToolCallStarted()
                    registerItem(item, obj.optInt("output_index", -1))
                }
            }
            "response.function_call_arguments.delta" -> {
                val delta = obj.optString("delta", "")
                if (delta.isNotEmpty()) {
                    sawOutput = true
                    listener.onToolCallStarted()
                    val entry = findOrCreate(
                        itemId = obj.optString("item_id", ""),
                        outputIndex = obj.optInt("output_index", -1)
                    )
                    entry.arguments += delta
                }
            }
            "response.function_call_arguments.done" -> {
                val entry = findOrCreate(
                    itemId = obj.optString("item_id", ""),
                    outputIndex = obj.optInt("output_index", -1)
                )
                val arguments = obj.optString("arguments", "")
                if (arguments.isNotEmpty()) entry.arguments = arguments
            }
            "response.output_item.done" -> {
                val item = obj.optJSONObject("item")
                if (item != null && item.optString("type") == "function_call") {
                    registerItem(item, obj.optInt("output_index", -1))
                }
            }
            "response.completed" -> {
                val response = responseOf(obj)
                absorbOutput(response)
                terminal = true
                listener.onCompleted(collectCalls(), parseUsage(response), null)
            }
            "response.incomplete" -> {
                val response = responseOf(obj)
                absorbOutput(response)
                val details = response.optJSONObject("incomplete_details") ?: obj.optJSONObject("incomplete_details")
                val reason = details?.optString("reason", "")?.takeIf { it.isNotBlank() } ?: "unknown"
                terminal = true
                listener.onCompleted(collectCalls(), parseUsage(response), reason)
            }
            "response.failed" -> {
                val response = responseOf(obj)
                val error = response.optJSONObject("error") ?: obj.optJSONObject("error")
                val status = intOrNull(error?.opt("status")) ?: intOrNull(error?.opt("status_code"))
                    ?: intOrNull(response.opt("status"))
                val message = error?.optString("message", "")?.takeIf { it.isNotBlank() }
                    ?: error?.optString("code", "")?.takeIf { it.isNotBlank() }
                terminal = true
                listener.onFailed(status, message)
            }
            "error" -> {
                val error = obj.optJSONObject("error")
                val status = intOrNull(error?.opt("status")) ?: intOrNull(obj.opt("status"))
                val message = error?.optString("message", "")?.takeIf { it.isNotBlank() }
                    ?: obj.optString("message", "").takeIf { it.isNotBlank() }
                terminal = true
                listener.onFailed(status, message)
            }
            else -> Unit
        }
    }

    private fun responseOf(obj: JSONObject): JSONObject = obj.optJSONObject("response") ?: obj

    private fun absorbOutput(response: JSONObject) {
        val output = response.optJSONArray("output") ?: return
        for (index in 0 until output.length()) {
            val item = output.optJSONObject(index) ?: continue
            when (item.optString("type")) {
                "function_call" -> {
                    sawOutput = true
                    registerItem(item, index)
                }
                "message" -> if (!sawTextDelta) {
                    val text = extractItemText(item, listOf("content"), setOf("output_text", "text"))
                    if (text.isNotEmpty()) {
                        sawTextDelta = true
                        sawOutput = true
                        listener.onTextDelta(text)
                    }
                }
                "reasoning" -> if (!sawReasoningDelta) {
                    val text = extractItemText(
                        item,
                        listOf("summary", "content"),
                        setOf("summary_text", "reasoning_text", "text")
                    )
                    if (text.isNotEmpty()) {
                        sawReasoningDelta = true
                        sawOutput = true
                        listener.onReasoningDelta(text)
                    }
                }
            }
        }
    }

    private fun extractItemText(item: JSONObject, arrayNames: List<String>, partTypes: Set<String>): String {
        val sb = StringBuilder()
        for (name in arrayNames) {
            val array = item.optJSONArray(name) ?: continue
            for (i in 0 until array.length()) {
                val part = array.optJSONObject(i) ?: continue
                if (part.optString("type", "") !in partTypes) continue
                val text = part.optString("text", "")
                if (text.isNotEmpty()) sb.append(text)
            }
        }
        return sb.toString()
    }

    private fun registerItem(item: JSONObject, outputIndex: Int) {
        val itemId = item.optString("id", "")
        val callId = item.optString("call_id", "").takeIf { it.isNotBlank() }
        val key = keyFor(itemId, outputIndex)
        val entry = pending[key] ?: Pending(key, callId).also {
            pending[key] = it
            order.add(key)
        }
        if (callId != null) entry.callId = callId
        val name = item.optString("name", "")
        if (name.isNotBlank()) entry.name = name
        val arguments = item.optString("arguments", "")
        if (arguments.isNotEmpty()) entry.arguments = arguments
    }

    private fun findOrCreate(itemId: String, outputIndex: Int): Pending {
        val key = keyFor(itemId, outputIndex)
        return pending[key] ?: Pending(key, null).also {
            pending[key] = it
            order.add(key)
        }
    }

    private fun keyFor(itemId: String, outputIndex: Int): String {
        if (itemId.isNotBlank()) return "item:$itemId"
        if (outputIndex >= 0) return "idx:$outputIndex"
        return "anon:${order.size}"
    }

    private fun collectCalls(): List<ToolCall> {
        val result = ArrayList<ToolCall>(order.size)
        var index = 0
        for (key in order) {
            val entry = pending[key] ?: continue
            if (entry.name.isBlank()) continue
            val id = entry.callId?.takeIf { it.isNotBlank() } ?: "call_local_${index}"
            result.add(
                ToolCall(
                    id = id,
                    name = entry.name,
                    arguments = entry.arguments.ifBlank { "{}" },
                    itemId = entry.key.removePrefix("item:").takeIf { entry.key.startsWith("item:") }
                )
            )
            index++
        }
        return result
    }

    private fun parseUsage(response: JSONObject): StreamUsage? {
        val usage = response.optJSONObject("usage") ?: return null
        val opencode = usage.optJSONObject("opencode")
        val allowance = doubleOrNull(opencode?.opt("allowance")) ?: doubleOrNull(opencode?.opt("cost"))
        val input = intOrNull(usage.opt("input_tokens"))
        val output = intOrNull(usage.opt("output_tokens"))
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

    private fun doubleOrNull(value: Any?): Double? {
        return when (value) {
            is Number -> value.toDouble()
            is String -> value.trim().toDoubleOrNull()
            else -> null
        }
    }
}
