package com.qingyu.aichat.net

import org.json.JSONArray
import org.json.JSONObject

/** 模型目录中的一条模型信息（仅保留应用需要的字段）。 */
data class ModelInfo(
    val id: String,
    val name: String,
    val supportsVision: Boolean,
    val contextLimit: Int?,
    val reasoning: Boolean,
    val featured: Boolean,
    val isFree: Boolean,
    val monthlyUsageUsd: Double?
)

/** 拉取 / 缓存 / 查询模型目录。 */
object ModelCatalog {

    /** 网络不可用或缓存无效时的内置兜底模型列表（来自 opencode.ai 实际接口数据）。 */
    val FALLBACK: List<ModelInfo> = listOf(
        ModelInfo(
            id = "deepseek-v4.1-flash",
            name = "DeepSeek V4.1 Flash 1214",
            supportsVision = true,
            contextLimit = 1_000_000,
            reasoning = true,
            featured = true,
            isFree = false,
            monthlyUsageUsd = 100.0
        ),
        ModelInfo(
            id = "glm-5.3",
            name = "GLM-5.3",
            supportsVision = false,
            contextLimit = 1_000_000,
            reasoning = true,
            featured = true,
            isFree = false,
            monthlyUsageUsd = 200.0
        ),
        ModelInfo(
            id = "deepseek-v4-pro",
            name = "DeepSeek V4 Pro",
            supportsVision = false,
            contextLimit = 1_000_000,
            reasoning = true,
            featured = false,
            isFree = false,
            monthlyUsageUsd = 15.0
        ),
        ModelInfo(
            id = "deepseek-v4.1-flash-fast",
            name = "DeepSeek V4.1 Flash 1214 Fast",
            supportsVision = true,
            contextLimit = 1_000_000,
            reasoning = true,
            featured = false,
            isFree = false,
            monthlyUsageUsd = 20.0
        ),
        ModelInfo(
            id = "kimi-k3",
            name = "Kimi K3",
            supportsVision = true,
            contextLimit = 1_048_576,
            reasoning = true,
            featured = false,
            isFree = false,
            monthlyUsageUsd = 15.0
        ),
        ModelInfo(
            id = "mimo-v2.6-flash",
            name = "MiMo-V2.6-Flash",
            supportsVision = true,
            contextLimit = 1_048_576,
            reasoning = true,
            featured = false,
            isFree = false,
            monthlyUsageUsd = 60.0
        ),
        ModelInfo(
            id = "minimax-m3.1-flash",
            name = "MiniMax M3.1 Flash",
            supportsVision = true,
            contextLimit = 1_000_000,
            reasoning = true,
            featured = false,
            isFree = false,
            monthlyUsageUsd = 20.0
        )
    )

    private const val CACHE_VERSION = 1

    /** 解析 /v1/models 响应；过滤 type=="chat" 且提供 chat-completions API 的模型。 */
    fun parse(json: String): List<ModelInfo> {
        if (json.isBlank()) return emptyList()
        val entries: JSONArray = parseEntries(json) ?: return emptyList()
        val result = ArrayList<ModelInfo>()
        for (index in 0 until entries.length()) {
            val obj = entries.optJSONObject(index) ?: continue
            if (obj.optText("type") != "chat") continue
            if (!supportsChatCompletions(obj)) continue
            val id = obj.optText("id").trim()
            if (id.isEmpty()) continue
            val name = obj.optText("name").trim().ifEmpty { id }
            val modalities = obj.optJSONObject("modalities")
            val input = modalities?.optJSONArray("input")
            var supportsVision = false
            if (input != null) {
                for (i in 0 until input.length()) {
                    val value = input.opt(i)
                    if (value is String) {
                        val lowered = value.lowercase()
                        if (lowered == "image" || lowered.startsWith("image/")) {
                            supportsVision = true
                            break
                        }
                    }
                }
            }
            val contextLimit = obj.optJSONObject("limit")?.optIntOrNull("context")?.takeIf { it > 0 }
            val capabilities = obj.optJSONObject("capabilities")
            val reasoningNode = capabilities?.opt("reasoning")
            val reasoning = when (reasoningNode) {
                is Boolean -> reasoningNode
                is JSONObject -> reasoningNode.optBooleanOrFalse("supported")
                else -> false
            }
            val go = obj.optJSONObject("go")
            val featured = go?.optBooleanOrFalse("featured") ?: false
            val monthlyUsage = go?.optJSONObject("monthly_usage")?.optDoubleOrNull("go")
            result.add(
                ModelInfo(
                    id = id,
                    name = name,
                    supportsVision = supportsVision,
                    contextLimit = contextLimit,
                    reasoning = reasoning,
                    featured = featured,
                    isFree = detectFree(obj, go),
                    monthlyUsageUsd = monthlyUsage
                )
            )
        }
        result.sortWith(compareByDescending<ModelInfo> { it.featured }.thenBy { it.id })
        return result
    }

    private fun parseEntries(json: String): JSONArray? {
        return try {
            JSONObject(json).optJSONArray("data")
        } catch (e: Exception) {
            try {
                JSONArray(json)
            } catch (e2: Exception) {
                null
            }
        }
    }

    private fun supportsChatCompletions(obj: JSONObject): Boolean {
        return when (val api = obj.opt("api")) {
            is JSONObject -> {
                val node = api.opt("chat-completions")
                node != null && node !== JSONObject.NULL
            }
            is JSONArray -> {
                var found = false
                for (i in 0 until api.length()) {
                    val value = api.opt(i)
                    if (value is String && value == "chat-completions" && value.isNotEmpty()) {
                        found = true
                        break
                    }
                }
                found
            }
            else -> false
        }
    }

    /** 免费判定：优先 cost.text.input.price / cost.text.output.price 全为 0；否则看 go.monthly_usage 是否缺失。 */
    private fun detectFree(obj: JSONObject, go: JSONObject?): Boolean {
        val cost = obj.optJSONObject("cost")
        val textCost = cost?.optJSONObject("text")
        val inputPrice = priceOf(textCost?.opt("input")) ?: priceOf(cost?.opt("input"))
        val outputPrice = priceOf(textCost?.opt("output")) ?: priceOf(cost?.opt("output"))
        val prices = listOfNotNull(inputPrice, outputPrice)
        if (prices.isNotEmpty()) {
            return prices.all { it <= 0.0 }
        }
        if (go == null) return false
        val monthly = go.opt("monthly_usage")
        return monthly == null || monthly === JSONObject.NULL
    }

    private fun priceOf(node: Any?): Double? {
        return when (node) {
            is Number -> node.toDouble()
            is JSONObject -> node.optDoubleOrNull("price") ?: node.optDoubleOrNull("amount")
            else -> null
        }
    }

    /** 将模型列表编码为可缓存的 JSON 字符串。 */
    fun encode(models: List<ModelInfo>): String {
        val array = JSONArray()
        for (model in models) {
            val obj = JSONObject()
            obj.put("id", model.id)
            obj.put("name", model.name)
            obj.put("supportsVision", model.supportsVision)
            obj.put("contextLimit", model.contextLimit ?: JSONObject.NULL)
            obj.put("reasoning", model.reasoning)
            obj.put("featured", model.featured)
            obj.put("isFree", model.isFree)
            obj.put("monthlyUsageUsd", model.monthlyUsageUsd ?: JSONObject.NULL)
            array.put(obj)
        }
        return JSONObject().put("v", CACHE_VERSION).put("models", array).toString()
    }

    /** 解码缓存；无效或为空时回退到内置 FALLBACK。 */
    fun decode(cachedJson: String?): List<ModelInfo> {
        if (cachedJson.isNullOrBlank()) return FALLBACK
        val array: JSONArray = try {
            val root = JSONObject(cachedJson)
            root.optJSONArray("models") ?: return FALLBACK
        } catch (e: Exception) {
            try {
                JSONArray(cachedJson)
            } catch (e2: Exception) {
                return FALLBACK
            }
        }
        val result = ArrayList<ModelInfo>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val id = obj.optText("id").trim()
            if (id.isEmpty()) continue
            val contextLimit = obj.optIntOrNull("contextLimit")?.takeIf { it > 0 }
            val monthlyUsage = obj.optDoubleOrNull("monthlyUsageUsd")
            result.add(
                ModelInfo(
                    id = id,
                    name = obj.optText("name").trim().ifEmpty { id },
                    supportsVision = obj.optBooleanOrFalse("supportsVision"),
                    contextLimit = contextLimit,
                    reasoning = obj.optBooleanOrFalse("reasoning"),
                    featured = obj.optBooleanOrFalse("featured"),
                    isFree = obj.optBooleanOrFalse("isFree"),
                    monthlyUsageUsd = monthlyUsage
                )
            )
        }
        return if (result.isEmpty()) FALLBACK else result
    }

    fun find(models: List<ModelInfo>, id: String): ModelInfo? {
        val wanted = id.trim()
        if (wanted.isEmpty()) return null
        return models.firstOrNull { it.id == wanted }
    }

    /** 未知模型按不支持图片处理（文本仍可用）。 */
    fun supportsVision(models: List<ModelInfo>, id: String): Boolean {
        return find(models, id)?.supportsVision ?: false
    }

    /** 展示名；未知模型回退为 id 本身。 */
    fun displayName(models: List<ModelInfo>, id: String): String {
        val found = find(models, id)
        val name = found?.name?.trim()
        return if (name.isNullOrEmpty()) id else name
    }
}

// ---------- 共享的 JSON 取值辅助（Android 与 org.json:json 对 NULL 的处理不同，统一封装） ----------

internal fun JSONObject.optText(key: String, fallback: String = ""): String {
    val value = opt(key) ?: return fallback
    if (value === JSONObject.NULL) return fallback
    return if (value is String) value else value.toString()
}

internal fun JSONObject.optDoubleOrNull(key: String): Double? {
    val value = opt(key) ?: return null
    if (value === JSONObject.NULL) return null
    return when (value) {
        is Number -> value.toDouble()
        is String -> value.trim().toDoubleOrNull()
        else -> null
    }
}

internal fun JSONObject.optIntOrNull(key: String): Int? {
    val value = opt(key) ?: return null
    if (value === JSONObject.NULL) return null
    return when (value) {
        is Number -> value.toInt()
        is String -> value.trim().toDoubleOrNull()?.toInt()
        else -> null
    }
}

internal fun JSONObject.optBooleanOrFalse(key: String): Boolean {
    val value = opt(key) ?: return false
    if (value === JSONObject.NULL) return false
    return when (value) {
        is Boolean -> value
        is String -> value.equals("true", ignoreCase = true) || value == "1"
        is Number -> value.toInt() != 0
        else -> false
    }
}

