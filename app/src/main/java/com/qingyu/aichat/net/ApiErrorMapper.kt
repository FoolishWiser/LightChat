package com.qingyu.aichat.net

import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import javax.net.ssl.SSLException

/** 带 HTTP 状态码与可直接展示给用户的中文提示的异常。 */
class ApiException(val code: Int, val userMessage: String) : Exception(userMessage)

/** 把 HTTP / 网络错误转换为简短、可展示的中文提示（不拼接 Key 或整段 body）。 */
object ApiErrorMapper {

    private const val MAX_MESSAGE_CHARS = 160
    private const val MAX_BRIEF_CHARS = 120

    fun mapHttpError(code: Int, body: String?, retryAfterSeconds: Long? = null): String {
        val brief = extractErrorMessage(body)?.let { clipText(it, MAX_BRIEF_CHARS) }
        val message = when (code) {
            400 -> if (brief != null) "请求无效（HTTP 400）：$brief" else "请求无效（HTTP 400），请检查模型或参数"
            401 -> "API Key 无效或已过期，请在设置中检查"
            402 -> "余额或额度不足（HTTP 402），请检查账户余额或 Go 额度"
            403 -> {
                val lowered = brief?.lowercase(Locale.US) ?: ""
                if (lowered.contains("entitlement") || lowered.contains("subscription") || lowered.contains("go plan")) {
                    "无权限访问：当前 Key 没有可用的 Go 订阅，请确认订阅已开通并生效"
                } else {
                    "无权限访问：可能需要有效的 Go 订阅，或当前地区暂不支持"
                }
            }
            404 -> "接口不存在（HTTP 404），请检查 Base URL"
            405 -> "请求方法不被支持（HTTP 405），请检查 Base URL"
            408 -> "请求超时，请稍后重试"
            409 -> "请求冲突，请稍后重试"
            413 -> "请求内容过大（HTTP 413），请减少图片或上下文后重试"
            422 -> if (brief != null) "请求参数无效（HTTP 422）：$brief" else "请求参数无效（HTTP 422）"
            429 -> {
                val wait = retryAfterSeconds?.takeIf { it > 0 }
                if (wait != null) "请求过于频繁或额度已用尽，请 $wait 秒后重试" else "请求过于频繁或额度已用尽，请稍后重试"
            }
            in 500..599 -> "服务暂时不可用（HTTP $code），请稍后重试"
            else -> if (brief != null) "请求失败（HTTP $code）：$brief" else "请求失败（HTTP $code）"
        }
        return clipText(message, MAX_MESSAGE_CHARS)
    }

    /** 把常见网络异常转换为中文提示；不泄露内部细节与 Key。 */
    fun mapException(e: IOException): String {
        val lowered = e.message?.lowercase(Locale.US) ?: ""
        return when {
            e is SocketTimeoutException -> "请求超时，请检查网络后重试"
            e is UnknownHostException -> "无法解析域名，请检查网络连接或 Base URL"
            e is NoRouteToHostException -> "网络不可用，请检查网络连接后重试"
            e is ConnectException -> "无法连接服务器，请检查网络或 Base URL"
            e is SSLException -> "安全连接失败，请检查网络或证书设置"
            lowered.contains("timeout") || lowered.contains("timed out") -> "请求超时，请检查网络后重试"
            lowered.contains("unable to resolve host") || lowered.contains("unknown host") ||
                lowered.contains("no address associated") -> "无法解析域名，请检查网络连接或 Base URL"
            lowered.contains("network is unreachable") || lowered.contains("no route to host") ->
                "网络不可用，请检查网络连接后重试"
            lowered.contains("connection refused") || lowered.contains("failed to connect") ->
                "无法连接服务器，请检查网络或 Base URL"
            lowered.contains("canceled") || lowered.contains("cancelled") || lowered.contains("closed") ->
                "连接已中断，请重试"
            else -> "网络异常，请检查网络连接后重试"
        }
    }

    /** 从 API 错误 body（JSON 或纯文本/HTML）中提取简短错误信息；无法提取时返回 null。 */
    fun extractErrorMessage(body: String?): String? {
        val raw = body?.trim() ?: return null
        if (raw.isEmpty()) return null
        val fromJson = extractFromJson(raw)
        if (fromJson != null) return fromJson
        if (looksLikeJson(raw)) return null
        val plain = stripHtmlLite(raw)
        return plain.takeIf { it.isNotEmpty() }?.let { clipText(it, 300) }
    }

    private fun looksLikeJson(raw: String): Boolean {
        val first = raw.firstOrNull() ?: return false
        return first == '{' || first == '['
    }

    private fun extractFromJson(raw: String): String? {
        val root = try {
            JSONObject(raw)
        } catch (e: Exception) {
            return null
        }
        val error = root.opt("error")
        if (error is JSONObject) {
            firstString(error, "message", "msg", "detail", "error_description", "type", "code")?.let { return it }
            val nested = error.opt("error")
            if (nested is JSONObject) {
                firstString(nested, "message", "msg", "detail", "type")?.let { return it }
            }
        }
        if (error is String) {
            val text = error.trim()
            if (text.isNotEmpty()) return text
        }
        firstString(root, "message", "msg", "error_description", "detail")?.let { return it }
        val detail = root.opt("detail")
        if (detail is JSONObject) {
            firstString(detail, "message", "msg", "detail", "error")?.let { return it }
        }
        return null
    }

    private fun firstString(obj: JSONObject, vararg keys: String): String? {
        for (key in keys) {
            val value = obj.opt(key)
            if (value is String) {
                val text = value.trim()
                if (text.isNotEmpty()) return text
            }
        }
        return null
    }

    private fun stripHtmlLite(raw: String): String {
        var text = raw
        text = Regex("""(?is)<(script|style|noscript)\b[^>]*>.*?</\1\s*>""").replace(text, " ")
        text = Regex("""(?s)<!--.*?-->""").replace(text, " ")
        text = Regex("""(?s)<[^>]*>""").replace(text, " ")
        text = SearchCleaner.decodeEntities(text)
        return text.replace(Regex("""[\s\u00A0]+"""), " ").trim()
    }
}

/** 按 Unicode 码点截断，超长时末尾用省略号补齐，保证结果不超过 maxChars 个码点。 */
internal fun clipText(text: String, maxChars: Int): String {
    if (maxChars <= 0) return ""
    val count = text.codePointCount(0, text.length)
    if (count <= maxChars) return text
    if (maxChars == 1) return "…"
    val end = text.offsetByCodePoints(0, maxChars - 1)
    return text.substring(0, end) + "…"
}

