package com.qingyu.aichat.tools

import java.nio.charset.Charset
import java.util.Locale

data class ExtractedPage(val title: String, val description: String, val text: String)

/**
 * 轻量网页提取器：负责字符集解码、标题/描述提取与正文纯文本化。
 * 纯 Kotlin/JVM 实现，不依赖 Android 或第三方 HTML 解析库；对畸形 HTML 保持容错。
 */
object PageExtractor {

    private const val MAX_TEXT_CODE_POINTS = 5000
    private const val META_SCAN_BYTES = 4096

    private val COMMENT = Regex("""(?s)<!--.*?(?:-->|\z)""")
    private val REMOVED_SELF_CLOSING = Regex("""(?is)<(script|style|noscript|template|svg|iframe|head)\b[^>]*?/\s*>""")
    private val REMOVED_BLOCKS = Regex("""(?is)<(script|style|noscript|template|svg|iframe)\b[^>]*>.*?(?:</\1\s*>|\z)""")
    private val HEAD_BLOCK = Regex("""(?is)<head\b[^>]*>.*?(?:</head\s*>|(?=<body\b)|\z)""")
    private val TITLE_TAG = Regex("""(?is)<title\b[^>]*>(.*?)</title\s*>""")
    private val META_TAG = Regex("""(?is)<meta\b((?:"[^"]*"|'[^']*'|[^'">])*)>""")
    private val ATTRIBUTE = Regex("""([a-zA-Z_:][a-zA-Z0-9_:.-]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+))""")
    private val CONTENT_TYPE_CHARSET = Regex("""(?i)\bcharset\s*=\s*["']?\s*([a-z0-9][a-z0-9._:-]*)""")
    private val META_CHARSET = Regex("""(?is)<meta\b[^>]*?charset\s*=\s*["']?\s*([a-z0-9][a-z0-9._:-]*)""")
    private val ENTITY = Regex("""&(#(?:[xX][0-9a-fA-F]{1,6}|[0-9]{1,7})|[a-zA-Z][a-zA-Z0-9]{1,31});""")
    private val INLINE_SPACE = Regex("[\\s\\u00A0\\u1680\\u2000-\\u200A\\u202F\\u205F\\u3000\\u200B\\uFEFF]+")

    private val GB_CHARSET_NAMES = setOf(
        "gbk", "gb2312", "gb18030", "gb_2312-80", "gb_2312", "x-gbk", "cp936", "ms936",
        "windows-936", "euc-cn", "csgb2312"
    )
    private val RAW_TEXT_MIME_TYPES = setOf("text/plain", "text/markdown", "application/json")
    private val PREFERRED_CONTAINERS = listOf("article", "main")
    private val BLOCK_TAGS = setOf(
        "address", "article", "aside", "blockquote", "body", "caption", "center", "colgroup",
        "dd", "details", "dialog", "div", "dl", "dt", "fieldset", "figcaption", "figure",
        "footer", "form", "h1", "h2", "h3", "h4", "h5", "h6", "header", "hr", "html",
        "legend", "li", "main", "menu", "nav", "ol", "p", "pre", "section", "summary",
        "table", "tbody", "td", "tfoot", "th", "thead", "tr", "ul"
    )
    private val NAMED_ENTITIES = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ",
        "ensp" to " ", "emsp" to " ", "thinsp" to " ",
        "mdash" to "—", "ndash" to "–", "hellip" to "…",
        "lsquo" to "‘", "rsquo" to "’", "ldquo" to "“", "rdquo" to "”",
        "bull" to "•", "middot" to "·", "laquo" to "«", "raquo" to "»",
        "copy" to "©", "reg" to "®", "trade" to "™", "times" to "×", "divide" to "÷",
        "deg" to "°", "yen" to "¥", "euro" to "€", "pound" to "£", "cent" to "¢",
        "sect" to "§", "para" to "¶", "zwj" to "", "zwnj" to "", "lrm" to "", "rlm" to ""
    )

    /**
     * 按 BOM（UTF-8/UTF-16LE/BE）→ Content-Type charset → 前 4096 字节 meta charset → UTF-8 的顺序解码。
     * GBK/GB2312/GB18030 统一按 GB18030 解码；未知字符集回退 UTF-8。
     */
    fun decode(bytes: ByteArray, contentType: String?): String {
        if (bytes.isEmpty()) return ""
        return try {
            // UTF-8 BOM
            if (bytes.size >= 3 && unsigned(bytes[0]) == 0xEF && unsigned(bytes[1]) == 0xBB && unsigned(bytes[2]) == 0xBF) {
                return decodeRange(bytes, 3, bytes.size - 3, Charsets.UTF_8)
            }
            // UTF-16LE BOM
            if (bytes.size >= 2 && unsigned(bytes[0]) == 0xFF && unsigned(bytes[1]) == 0xFE) {
                return decodeRange(bytes, 2, bytes.size - 2, Charset.forName("UTF-16LE"))
            }
            // UTF-16BE BOM
            if (bytes.size >= 2 && unsigned(bytes[0]) == 0xFE && unsigned(bytes[1]) == 0xFF) {
                return decodeRange(bytes, 2, bytes.size - 2, Charset.forName("UTF-16BE"))
            }
            val declared = charsetFromContentType(contentType)
            val charset = declared ?: charsetFromMeta(bytes) ?: Charsets.UTF_8
            decodeRange(bytes, 0, bytes.size, charset)
        } catch (e: Exception) {
            String(bytes, Charsets.UTF_8).trimStart('\uFEFF')
        }
    }

    /**
     * 解码并提取网页内容。text/plain、text/markdown、application/json 按原始文本返回，其余按 HTML 解析。
     * 对畸形 HTML 不抛异常；正文最多返回 5000 个码点。
     */
    fun extract(bytes: ByteArray, contentType: String?, url: String): ExtractedPage {
        val decoded = try {
            decode(bytes, contentType)
        } catch (e: Exception) {
            String(bytes, Charsets.UTF_8).trimStart('\uFEFF')
        }
        val mime = mainMime(contentType)
        if (mime in RAW_TEXT_MIME_TYPES) {
            return ExtractedPage("", "", truncateCodePoints(decoded.trim(), MAX_TEXT_CODE_POINTS))
        }
        return try {
            extractHtml(decoded)
        } catch (e: Exception) {
            ExtractedPage("", "", truncateCodePoints(decoded.trim(), MAX_TEXT_CODE_POINTS))
        }
    }

    private fun mainMime(contentType: String?): String {
        return contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
    }

    private fun extractHtml(html: String): ExtractedPage {
        val withoutComments = COMMENT.replace(html, " ")
        val metas = parseMetaTags(withoutComments)
        val title = extractTitle(withoutComments, metas)
        val description = extractDescription(metas)
        val cleaned = removeNoise(withoutComments)
        val text = truncateCodePoints(extractMainText(cleaned), MAX_TEXT_CODE_POINTS)
        return ExtractedPage(title, description, text)
    }

    private fun extractTitle(source: String, metas: List<Map<String, String>>): String {
        val titleMatch = TITLE_TAG.find(source)
        if (titleMatch != null) {
            val title = inlineText(titleMatch.groupValues[1], stripMarkup = true)
            if (title.isNotEmpty()) return title
        }
        val ogTitle = metaContent(metas, "og:title") ?: return ""
        return inlineText(ogTitle, stripMarkup = true)
    }

    private fun extractDescription(metas: List<Map<String, String>>): String {
        val description = metaContent(metas, "description")
        if (description != null) {
            val text = inlineText(description, stripMarkup = false)
            if (text.isNotEmpty()) return text
        }
        val ogDescription = metaContent(metas, "og:description") ?: return ""
        return inlineText(ogDescription, stripMarkup = false)
    }

    private fun metaContent(metas: List<Map<String, String>>, key: String): String? {
        for (attrs in metas) {
            val name = attrs["name"]
            val property = attrs["property"]
            if (name.equals(key, ignoreCase = true) || property.equals(key, ignoreCase = true)) {
                val content = attrs["content"]
                if (!content.isNullOrBlank()) return content
            }
        }
        return null
    }

    private fun parseMetaTags(source: String): List<Map<String, String>> {
        val metas = ArrayList<Map<String, String>>()
        for (tagMatch in META_TAG.findAll(source)) {
            val attrs = HashMap<String, String>()
            for (attr in ATTRIBUTE.findAll(tagMatch.groupValues[1])) {
                val name = attr.groupValues[1].lowercase(Locale.ROOT)
                val value = attr.groupValues[2].ifEmpty { attr.groupValues[3].ifEmpty { attr.groupValues[4] } }
                attrs[name] = value
            }
            if (attrs.isNotEmpty()) metas.add(attrs)
        }
        return metas
    }

    /** 移除注释、head 与脚本/样式/模板等非正文元素；对未闭合的块一并丢弃到末尾或 body 前。 */
    private fun removeNoise(html: String): String {
        var text = html
        var guard = 0
        while (guard < 20) {
            val before = text
            text = REMOVED_SELF_CLOSING.replace(text, " ")
            text = HEAD_BLOCK.replace(text, " ")
            text = REMOVED_BLOCKS.replace(text, " ")
            guard++
            if (text == before) break
        }
        return text
    }

    private fun extractMainText(html: String): String {
        for (tag in PREFERRED_CONTAINERS) {
            val inner = firstElementInner(html, tag)
            if (inner != null) {
                val text = htmlToText(inner)
                if (text.isNotEmpty()) return text
            }
        }
        return htmlToText(html)
    }

    /** 取第一个指定元素的内部 HTML；未闭合时取到文末，空元素返回空串。 */
    private fun firstElementInner(html: String, tag: String): String? {
        val open = Regex("(?is)<$tag\\b[^>]*>").find(html) ?: return null
        if (open.value.trimEnd().endsWith("/>")) return ""
        val contentStart = open.range.last + 1
        if (contentStart >= html.length) return ""
        val close = Regex("(?is)</$tag\\s*>").find(html, contentStart)
        return if (close == null) html.substring(contentStart) else html.substring(contentStart, close.range.first)
    }

    private fun htmlToText(fragment: String): String {
        val converted = convertTags(fragment)
        val decoded = decodeEntities(converted)
        return normalizeLines(decoded)
    }

    private fun inlineText(fragment: String, stripMarkup: Boolean): String {
        val prepared = if (stripMarkup) convertTags(fragment) else fragment
        val decoded = decodeEntities(prepared)
        return INLINE_SPACE.replace(decoded, " ").trim()
    }

    /** 把 <br> 与块级标签替换成换行，同时剥掉其余所有标签；无法识别的 '<' 原样保留。 */
    private fun convertTags(html: String): String {
        val out = StringBuilder(html.length)
        val length = html.length
        var i = 0
        while (i < length) {
            val ch = html[i]
            if (ch != '<') {
                out.append(ch)
                i++
                continue
            }
            if (i + 1 >= length) {
                out.append('<')
                i++
                continue
            }
            if (html.startsWith("<!--", i)) {
                val end = html.indexOf("-->", i + 4)
                i = if (end < 0) length else end + 3
                continue
            }
            val next = html[i + 1]
            if (next == '!') {
                val end = html.indexOf('>', i + 1)
                i = if (end < 0) length else end + 1
                continue
            }
            if (!(next.isLetter() || next == '/' || next == '?')) {
                out.append('<')
                i++
                continue
            }
            var j = i + 1
            var quote = '\u0000'
            while (j < length) {
                val c = html[j]
                if (quote != '\u0000') {
                    if (c == quote) quote = '\u0000'
                } else if (c == '"' || c == '\'') {
                    quote = c
                } else if (c == '>') {
                    break
                }
                j++
            }
            if (j >= length) {
                out.append('<')
                i++
                continue
            }
            val tagBody = html.substring(i + 1, j)
            if (tagBody.startsWith("?") || tagBody.startsWith("!")) {
                i = j + 1
                continue
            }
            var k = 0
            if (k < tagBody.length && tagBody[k] == '/') k++
            while (k < tagBody.length && tagBody[k].isWhitespace()) k++
            val nameStart = k
            while (k < tagBody.length) {
                val c = tagBody[k]
                if (c.isLetterOrDigit() || c == ':' || c == '-' || c == '_') k++ else break
            }
            val tagName = tagBody.substring(nameStart, k).lowercase(Locale.ROOT)
            if (tagName == "br" || tagName in BLOCK_TAGS) out.append('\n')
            i = j + 1
        }
        return out.toString()
    }

    /** 解码常见 HTML 实体（含命名实体与十进制/十六进制数字实体）；未知实体原样保留。 */
    private fun decodeEntities(text: String): String {
        if (!text.contains('&')) return text
        return ENTITY.replace(text) { match ->
            val body = match.groupValues[1]
            val decoded = if (body.startsWith("#")) {
                decodeNumericEntity(body)
            } else {
                NAMED_ENTITIES[body.lowercase(Locale.ROOT)]
            }
            decoded ?: match.value
        }
    }

    private fun decodeNumericEntity(body: String): String? {
        val value = try {
            if (body.length > 2 && (body[1] == 'x' || body[1] == 'X')) {
                body.substring(2).toInt(16)
            } else {
                body.substring(1).toInt()
            }
        } catch (e: NumberFormatException) {
            return null
        }
        if (value <= 0 || value > 0x10FFFF || value in 0xD800..0xDFFF) return null
        return String(Character.toChars(value))
    }

    /** 合并行内空白、去掉空行，保留块之间的单换行。 */
    private fun normalizeLines(text: String): String {
        if (text.isEmpty()) return ""
        val unified = text.replace("\r\n", "\n").replace('\r', '\n')
        val out = StringBuilder(unified.length)
        for (line in unified.split('\n')) {
            val cleaned = INLINE_SPACE.replace(line, " ").trim()
            if (cleaned.isEmpty()) continue
            if (out.isNotEmpty()) out.append('\n')
            out.append(cleaned)
        }
        return out.toString()
    }

    private fun truncateCodePoints(text: String, maxCodePoints: Int): String {
        if (maxCodePoints <= 0 || text.isEmpty()) return ""
        if (text.codePointCount(0, text.length) <= maxCodePoints) return text
        val end = text.offsetByCodePoints(0, maxCodePoints)
        return text.substring(0, end)
    }

    private fun decodeRange(bytes: ByteArray, offset: Int, length: Int, charset: Charset): String {
        if (length <= 0) return ""
        return String(bytes, offset, length, charset).trimStart('\uFEFF')
    }

    private fun charsetFromContentType(contentType: String?): Charset? {
        if (contentType.isNullOrBlank()) return null
        val match = CONTENT_TYPE_CHARSET.find(contentType) ?: return null
        return lookupCharset(match.groupValues[1])
    }

    private fun charsetFromMeta(bytes: ByteArray): Charset? {
        val scanLength = minOf(bytes.size, META_SCAN_BYTES)
        if (scanLength <= 0) return null
        val head = String(bytes, 0, scanLength, Charsets.ISO_8859_1)
        val match = META_CHARSET.find(head) ?: return null
        return lookupCharset(match.groupValues[1])
    }

    private fun lookupCharset(rawName: String?): Charset? {
        val name = rawName?.trim()?.trim('"', '\'')?.lowercase(Locale.ROOT) ?: return null
        if (name.isEmpty()) return null
        return try {
            if (name in GB_CHARSET_NAMES) Charset.forName("GB18030") else Charset.forName(name)
        } catch (e: Exception) {
            null
        }
    }

    private fun unsigned(value: Byte): Int = value.toInt() and 0xFF
}
