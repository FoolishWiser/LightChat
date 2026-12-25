package com.qingyu.aichat.data

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** 一次联网工具调用的展示状态（搜索或网页读取）。 */
data class ToolStep(
    val kind: String,
    val target: String,
    val title: String? = null,
    val state: String = STATE_RUNNING,
    val resultCount: Int = 0,
    val error: String? = null
) {
    companion object {
        const val KIND_SEARCH = "search"
        const val KIND_FETCH = "fetch"
        const val STATE_RUNNING = "running"
        const val STATE_DONE = "done"
        const val STATE_FAILED = "failed"
        const val STATE_CANCELLED = "cancelled"
    }
}

/** tool_steps 列的 JSON 编解码；损坏数据安全降级为空列表。 */
object ToolStepsCodec {
    private val VALID_STATES = setOf(
        ToolStep.STATE_RUNNING,
        ToolStep.STATE_DONE,
        ToolStep.STATE_FAILED,
        ToolStep.STATE_CANCELLED
    )

    fun encode(steps: List<ToolStep>): String {
        if (steps.isEmpty()) return "[]"
        return try {
            val array = JSONArray()
            for (step in steps) {
                array.put(
                    JSONObject()
                        .put("kind", step.kind)
                        .put("target", step.target)
                        .put("title", step.title ?: JSONObject.NULL)
                        .put("state", step.state)
                        .put("resultCount", step.resultCount)
                        .put("error", step.error ?: JSONObject.NULL)
                )
            }
            array.toString()
        } catch (_: JSONException) {
            "[]"
        }
    }

    fun decode(raw: String?): List<ToolStep> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val array = JSONArray(raw)
            val result = ArrayList<ToolStep>(array.length())
            for (index in 0 until array.length()) {
                val obj = array.optJSONObject(index) ?: continue
                val kind = obj.optString("kind", ToolStep.KIND_SEARCH)
                if (kind != ToolStep.KIND_SEARCH && kind != ToolStep.KIND_FETCH) continue
                val rawState = obj.optString("state", ToolStep.STATE_DONE)
                val state = if (rawState in VALID_STATES) rawState else ToolStep.STATE_DONE
                result.add(
                    ToolStep(
                        kind = kind,
                        target = obj.optString("target", ""),
                        title = if (obj.isNull("title")) null else obj.optString("title", "").takeIf { it.isNotBlank() },
                        state = state,
                        resultCount = obj.optInt("resultCount", 0).coerceAtLeast(0),
                        error = if (obj.isNull("error")) null else obj.optString("error", "").takeIf { it.isNotBlank() }
                    )
                )
                if (result.size >= 100) break
            }
            result
        } catch (_: JSONException) {
            emptyList()
        }
    }
}
