package com.qingyu.aichat.net

import com.qingyu.aichat.data.SearchSource
import java.net.URLDecoder
import java.util.Base64
import java.util.Locale

/** 清理搜索解析结果：HTML 去标签、实体解码、跳转链接还原、相关性过滤、去重与截断。 */
object SearchCleaner {

    const val MAX_SNIPPET_CHARS = 300
    const val MAX_TITLE_CHARS = 200
    const val MAX_URL_CHARS = 1000

    private val SCRIPT_STYLE = Regex("""(?is)<(script|style|noscript)\b[^>]*>.*?</\1\s*>""")
    private val COMMENT = Regex("""(?s)<!--.*?-->""")
    private val TAG = Regex("""(?s)<[^>]*>""")
    private val SPACES = Regex("""[\s\u00A0]+""")
    private val ENTITY = Regex("""&(#x[0-9a-fA-F]+|#\d+|[a-zA-Z][a-zA-Z0-9]+);""")
    private val CJK_RUN = Regex("""[\u3400-\u4DBF\u4E00-\u9FFF\uF900-\uFAFF]+""")
    private val NON_LATIN = Regex("""[^a-z0-9]+""")
    private val BING_CK = Regex("""^https?://(?:[a-z0-9-]+\.)*bing\.com/ck/a(?:[/?#]|$)""", RegexOption.IGNORE_CASE)

    /** 去掉 HTML 标签与注释（含 script/style），解码实体并压缩空白。 */
    fun stripHtml(s: String): String {
        if (s.isEmpty()) return ""
        var text = s
        text = SCRIPT_STYLE.replace(text, " ")
        text = COMMENT.replace(text, " ")
        text = TAG.replace(text, " ")
        text = decodeEntities(text)
        return SPACES.replace(text, " ").trim()
    }

    /** 解码常见 HTML 实体（命名、十进制、十六进制）；未知实体原样保留。 */
    fun decodeEntities(s: String): String {
        if (!s.contains('&')) return s
        return ENTITY.replace(s) { match ->
            val body = match.groupValues[1]
            when {
                body.startsWith("#x") || body.startsWith("#X") -> {
                    val codePoint = body.substring(2).toIntOrNull(16)
                    codePointToString(codePoint) ?: match.value
                }
                body.startsWith("#") -> {
                    val codePoint = body.substring(1).toIntOrNull()
                    codePointToString(codePoint) ?: match.value
                }
                else -> namedEntity(body) ?: match.value
            }
        }
    }

    private fun codePointToString(codePoint: Int?): String? {
        if (codePoint == null) return null
        if (codePoint <= 0 || codePoint > 0x10FFFF) return null
        if (codePoint in 0xD800..0xDFFF) return null
        return String(Character.toChars(codePoint))
    }

    private fun namedEntity(name: String): String? {
        return when (name.lowercase(Locale.ROOT)) {
            "amp" -> "&"
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos" -> "'"
            "nbsp" -> " "
            "ensp", "emsp", "thinsp" -> " "
            "mdash" -> "—"
            "ndash" -> "–"
            "hellip" -> "…"
            "lsquo" -> "‘"
            "rsquo" -> "’"
            "ldquo" -> "“"
            "rdquo" -> "”"
            "bull" -> "•"
            "middot" -> "·"
            "laquo" -> "«"
            "raquo" -> "»"
            "copy" -> "©"
            "reg" -> "®"
            "trade" -> "™"
            "times" -> "×"
            "divide" -> "÷"
            "deg" -> "°"
            "yen" -> "¥"
            "euro" -> "€"
            "pound" -> "£"
            "cent" -> "¢"
            "sect" -> "§"
            "para" -> "¶"
            "zwj", "zwnj", "lrm", "rlm" -> ""
            else -> null
        }
    }

    /** 还原 Bing 的 ck/a 跳转链接（u 参数为 a1 前缀的 base64url 编码目标地址）；非跳转链接原样返回。 */
    fun decodeBingUrl(url: String): String {
        val raw = url.trim()
        if (raw.isEmpty()) return raw
        val decoded = decodeEntities(raw)
        if (!BING_CK.containsMatchIn(decoded)) return raw
        val encoded = queryParam(decoded, "u") ?: return raw
        var value = encoded
        if (value.contains('%')) {
            value = try {
                URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
            } catch (e: Exception) {
                value
            }
        }
        if (value.startsWith("a1")) value = value.substring(2)
        val normalized = value.replace('-', '+').replace('_', '/')
        val padded = normalized + "=".repeat((4 - normalized.length % 4) % 4)
        val target = try {
            String(Base64.getDecoder().decode(padded), Charsets.UTF_8)
        } catch (e: Exception) {
            return raw
        }
        return if (target.startsWith("http://", true) || target.startsWith("https://", true)) target else raw
    }

    /** 还原 DuckDuckGo 的 uddg 跳转参数；无 uddg 时解码实体，// 开头补全为 https://。 */
    fun decodeDuckDuckGoUrl(url: String): String {
        val raw = url.trim()
        if (raw.isEmpty()) return raw
        val decoded = decodeEntities(raw)
        val uddg = queryParam(decoded, "uddg")
        if (uddg != null) {
            val target = urlDecode(uddg)
            if (target.startsWith("http://", true) || target.startsWith("https://", true)) return target
        }
        if (decoded.startsWith("//")) return "https:$decoded"
        return decoded
    }

    private fun urlDecode(value: String): String {
        return try {
            // 等价于 decodeURIComponent：保留字面量 '+'。
            URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
        } catch (e: Exception) {
            value
        }
    }

    private fun queryParam(url: String, name: String): String? {
        val question = url.indexOf('?')
        if (question < 0) return null
        val hash = url.indexOf('#', question)
        val end = if (hash >= 0) hash else url.length
        val query = url.substring(question + 1, end)
        for (part in query.split('&')) {
            val eq = part.indexOf('=')
            if (eq <= 0) continue
            if (part.substring(0, eq) == name) return part.substring(eq + 1)
        }
        return null
    }

    /** 查询词切分：中文连续串取相邻二元组，拉丁/数字小写按非字母数字切分并保留长度 >= 2 的词。 */
    fun tokens(query: String): List<String> {
        val out = LinkedHashSet<String>()
        for (match in CJK_RUN.findAll(query)) {
            val run = match.value
            for (i in 0 until run.length - 1) {
                out.add(run.substring(i, i + 2))
            }
        }
        for (word in query.lowercase(Locale.ROOT).split(NON_LATIN)) {
            if (word.length >= 2) out.add(word)
        }
        return out.toList()
    }

    /** 结果是否与查询相关：任一切片出现在标题、摘要或 URL 中即视为相关；查询无法切词时不过滤。 */
    fun isRelevant(query: String, source: SearchSource): Boolean {
        val terms = tokens(query)
        if (terms.isEmpty()) return true
        val haystack = (source.title + " " + source.snippet + " " + source.url).lowercase(Locale.ROOT)
        return terms.any { haystack.contains(it) }
    }

    /** 清洗解析结果：去重、仅保留 http/https、过滤不相关条目、空白归一、snippet 截断到 300 码点内。 */
    fun clean(query: String, raw: List<SearchSource>, maxResults: Int): List<SearchSource> {
        if (maxResults <= 0) return emptyList()
        val seen = HashSet<String>()
        val out = ArrayList<SearchSource>()
        for (source in raw) {
            if (out.size >= maxResults) break
            val url = sanitizeUrl(source.url) ?: continue
            val title = sanitizeField(source.title, MAX_TITLE_CHARS)
            val snippet = sanitizeField(source.snippet, MAX_SNIPPET_CHARS)
            val candidate = SearchSource(title, url, snippet, source.engine)
            if (!isRelevant(query, candidate)) continue
            if (!seen.add(url)) continue
            out.add(candidate)
        }
        return out
    }

    /** 归一标题/摘要：控制字符替换为空格、压缩空白并限制长度。 */
    private fun sanitizeField(raw: String, maxChars: Int): String {
        val cleaned = buildString(raw.length) {
            for (ch in raw) append(if (ch.isISOControl()) ' ' else ch)
        }
        return clipText(SPACES.replace(cleaned, " ").trim(), maxChars)
    }

    /** 只接受合法的 http/https URL，拒绝控制字符、空白与超长地址，避免破坏提示词结构。 */
    private fun sanitizeUrl(raw: String): String? {
        val url = raw.trim()
        if (url.isEmpty() || url.length > MAX_URL_CHARS) return null
        if (url.any { it.isISOControl() || it.isWhitespace() }) return null
        return try {
            val uri = java.net.URI(url)
            val scheme = uri.scheme?.lowercase(Locale.ROOT)
            if ((scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()) url else null
        } catch (_: Exception) {
            null
        }
    }
}

