package com.qingyu.aichat.ui

/** 轻量 Markdown 块级元素。支持代码块、标题、列表、引用、段落与独立展示的数学公式。 */
sealed class MdBlock {
    data class Paragraph(val spans: List<MdSpan>) : MdBlock()
    data class Heading(val level: Int, val spans: List<MdSpan>) : MdBlock()
    data class ListItem(val ordered: Boolean, val number: Int, val spans: List<MdSpan>) : MdBlock()
    data class Quote(val spans: List<MdSpan>) : MdBlock()
    data class CodeBlock(val language: String, val code: String) : MdBlock()
    data class MathBlock(val latex: String, val display: Boolean = true) : MdBlock()
}

/** 行内片段。link 仅会是 http/https 地址，否则为 null；math 为 true 时 text 是 LaTeX 源码。 */
data class MdSpan(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val code: Boolean = false,
    val link: String? = null,
    val math: Boolean = false,
    val displayMath: Boolean = false
) {
    val isPlain: Boolean get() = !bold && !italic && !code && link == null && !math
}

/**
 * 轻量 Markdown 解析器（纯 Kotlin，无 Android 依赖，可直接 JVM 单测）。
 * 支持：围栏代码块、行内代码、粗体、斜体、标题、有序/无序列表、引用、链接，
 * 以及 TeX 数学公式（$$...$$、\[...\]、\(...\)、$...$ 与常见 \begin{...} 环境）。
 * 不支持表格、远程图片与 HTML：这些内容按普通文本原样保留，不会被解释执行。
 * 链接只对 http/https 可点，其余协议的链接仅保留文字。
 */
object MarkdownLite {

    private val BEGIN_ENV_PATTERN = Regex("""\\begin\{([A-Za-z*]+)\}""")

    fun isSafeLink(url: String): Boolean {
        val trimmed = url.trim()
        val colon = trimmed.indexOf(':')
        if (colon <= 0) return false
        val scheme = trimmed.substring(0, colon).lowercase()
        return scheme == "http" || scheme == "https"
    }

    fun parse(markdown: String): List<MdBlock> {
        val normalized = markdown.replace("\r\n", "\n").replace('\r', '\n')
        val lines = normalized.split('\n')
        val blocks = ArrayList<MdBlock>()
        val paragraph = ArrayList<String>()
        fun flushParagraph() {
            if (paragraph.isNotEmpty()) {
                blocks.add(MdBlock.Paragraph(parseInline(paragraph.joinToString("\n"))))
                paragraph.clear()
            }
        }
        var i = 0
        while (i < lines.size) {
            val raw = lines[i]
            val trimmed = raw.trimStart()
            if (trimmed.startsWith("```")) {
                flushParagraph()
                val language = trimmed.removePrefix("```").trim()
                val code = StringBuilder()
                i++
                while (i < lines.size && !lines[i].trimStart().startsWith("```")) {
                    code.append(lines[i].trimEnd()).append('\n')
                    i++
                }
                val content = if (code.endsWith("\n")) code.substring(0, code.length - 1) else code.toString()
                blocks.add(MdBlock.CodeBlock(language, content))
                if (i < lines.size) i++
                continue
            }
            if (trimmed.isBlank()) {
                flushParagraph()
                i++
                continue
            }
            val mathBlock = parseMathBlock(lines, i)
            if (mathBlock != null) {
                flushParagraph()
                blocks.add(mathBlock.first)
                i = mathBlock.second
                continue
            }
            val heading = parseHeading(trimmed)
            if (heading != null) {
                flushParagraph()
                blocks.add(heading)
                i++
                continue
            }
            if (trimmed.startsWith(">")) {
                flushParagraph()
                val quoteLines = ArrayList<String>()
                while (i < lines.size) {
                    val t = lines[i].trimStart()
                    if (!t.startsWith(">")) break
                    var content = t.removePrefix(">")
                    if (content.startsWith(" ")) content = content.substring(1)
                    quoteLines.add(content.trimEnd())
                    i++
                }
                blocks.add(MdBlock.Quote(parseInline(quoteLines.joinToString("\n"))))
                continue
            }
            val listItem = parseListItem(trimmed)
            if (listItem != null) {
                flushParagraph()
                blocks.add(listItem)
                i++
                continue
            }
            paragraph.add(raw.trimEnd())
            i++
        }
        flushParagraph()
        return blocks
    }

    private fun parseHeading(trimmed: String): MdBlock.Heading? {
        var level = 0
        while (level < trimmed.length && level < 6 && trimmed[level] == '#') level++
        if (level == 0) return null
        if (level >= trimmed.length || trimmed[level] != ' ') return null
        var content = trimmed.substring(level).trim()
        while (content.endsWith("#")) content = content.substring(0, content.length - 1).trimEnd()
        if (content.isEmpty()) return null
        return MdBlock.Heading(level, parseInline(content))
    }

    private fun parseListItem(trimmed: String): MdBlock.ListItem? {
        if (trimmed.length >= 2 && (trimmed[0] == '-' || trimmed[0] == '*' || trimmed[0] == '+') && trimmed[1] == ' ') {
            val content = trimmed.substring(2).trim()
            if (content.isNotEmpty()) return MdBlock.ListItem(false, 0, parseInline(content))
        }
        var digits = 0
        while (digits < trimmed.length && digits < 9 && trimmed[digits].isDigit()) digits++
        if (digits > 0 && digits + 1 < trimmed.length && (trimmed[digits] == '.' || trimmed[digits] == ')') && trimmed[digits + 1] == ' ') {
            val number = trimmed.substring(0, digits).toIntOrNull() ?: return null
            val content = trimmed.substring(digits + 2).trim()
            if (content.isNotEmpty()) return MdBlock.ListItem(true, number, parseInline(content))
        }
        return null
    }

    fun parseInline(text: String): List<MdSpan> = parseInlineInternal(text, bold = false, italic = false, link = null, allowLinks = true)

    private fun parseInlineInternal(
        text: String,
        bold: Boolean,
        italic: Boolean,
        link: String?,
        allowLinks: Boolean
    ): List<MdSpan> {
        val out = ArrayList<MdSpan>()
        val buffer = StringBuilder()
        fun flush() {
            if (buffer.isNotEmpty()) {
                out.add(MdSpan(buffer.toString(), bold, italic, false, link))
                buffer.setLength(0)
            }
        }
        var i = 0
        val n = text.length
        while (i < n) {
            val c = text[i]
            if (c == '$') {
                val dollars = tryParseDollarMath(text, i)
                if (dollars != null) {
                    flush()
                    out.add(MdSpan(dollars.first, bold, italic, code = false, link = link, math = true, displayMath = dollars.third))
                    i = dollars.second
                    continue
                }
            }
            if (c == '\\' && i + 1 < n) {
                val next = text[i + 1]
                if (next == '(' || next == '[') {
                    val closeToken = if (next == '(') "\\)" else "\\]"
                    val close = text.indexOf(closeToken, i + 2)
                    if (close > i + 2) {
                        val content = text.substring(i + 2, close)
                        if (content.isNotBlank()) {
                            flush()
                            out.add(MdSpan(content.trim(), bold, italic, code = false, link = link, math = true, displayMath = next == '['))
                            i = close + closeToken.length
                            continue
                        }
                    }
                } else if (next == 'b' && text.startsWith("\\begin{", i)) {
                    val match = BEGIN_ENV_PATTERN.find(text, i)
                    if (match != null && match.range.first == i) {
                        val envName = match.groupValues[1]
                        if (envName in MATH_ENVIRONMENTS) {
                            val closeToken = "\\end{$envName}"
                            val close = text.indexOf(closeToken, match.range.last + 1)
                            if (close > match.range.last) {
                                val end = close + closeToken.length
                                val content = text.substring(i, end)
                                flush()
                                out.add(MdSpan(content, bold, italic, code = false, link = link, math = true, displayMath = envName != "math"))
                                i = end
                                continue
                            }
                        }
                    }
                }
                if (isEscapable(next)) {
                    buffer.append(next)
                    i += 2
                    continue
                }
            }
            if (c == '`') {
                val close = text.indexOf('`', i + 1)
                if (close > i) {
                    flush()
                    val content = text.substring(i + 1, close)
                    if (content.isNotEmpty()) out.add(MdSpan(content, bold, italic, code = true, link = null))
                    i = close + 1
                    continue
                }
                buffer.append(c)
                i++
                continue
            }
            if (c == '*' || c == '_') {
                val ch = c
                val next = if (i + 1 < n) text[i + 1] else '\u0000'
                val next2 = if (i + 2 < n) text[i + 2] else '\u0000'
                val triple = next == ch && next2 == ch
                val double = !triple && next == ch
                val marker = if (triple) "$ch$ch$ch" else if (double) "$ch$ch" else ch.toString()
                val intraword = ch == '_' && i > 0 && text[i - 1].isLetterOrDigit()
                val contentStart = i + marker.length
                val close = if (intraword || contentStart >= n) -1 else findClosing(text, marker, contentStart)
                if (close > contentStart) {
                    val after = close + marker.length
                    val blockedClose = ch == '_' && after < n && text[after].isLetterOrDigit()
                    if (!blockedClose) {
                        flush()
                        val inner = text.substring(contentStart, close)
                        val nextBold = bold || triple || double
                        val nextItalic = italic || triple || (!double && !triple)
                        out.addAll(parseInlineInternal(inner, nextBold, nextItalic, link, allowLinks))
                        i = after
                        continue
                    }
                }
                buffer.append(c)
                i++
                continue
            }
            if (c == '[' && allowLinks) {
                val parsed = tryParseLink(text, i, bold, italic)
                if (parsed != null) {
                    flush()
                    out.addAll(parsed.first)
                    i = parsed.second
                    continue
                }
                buffer.append(c)
                i++
                continue
            }
            buffer.append(c)
            i++
        }
        flush()
        return merge(out)
    }

    private fun isEscapable(c: Char): Boolean = "\\`*_{}[]()#+-.!>~|$".indexOf(c) >= 0

    private fun findClosing(text: String, marker: String, from: Int): Int {
        if (marker.length > 1) return text.indexOf(marker, from)
        val ch = marker[0]
        var i = from
        val n = text.length
        while (i < n) {
            if (text[i] == ch) {
                val prevSame = i > 0 && text[i - 1] == ch
                val nextSame = i + 1 < n && text[i + 1] == ch
                if (!prevSame && !nextSame) return i
            }
            i++
        }
        return -1
    }

    /** 返回 (LaTeX, endIndex, displayMath)；不是数学公式时返回 null。 */
    private fun tryParseDollarMath(text: String, start: Int): Triple<String, Int, Boolean>? {
        val n = text.length
        if (start + 2 < n && text[start + 1] == '$') {
            val close = text.indexOf("$$", start + 2)
            if (close <= start + 2) return null
            val content = text.substring(start + 2, close).trim()
            if (content.isEmpty()) return null
            return Triple(content, close + 2, true)
        }
        if (start + 1 >= n) return null
        val first = text[start + 1]
        if (first.isWhitespace() || first == '$') return null
        var j = start + 1
        while (j < n) {
            val ch = text[j]
            if (ch == '\n') return null
            if (ch == '$') {
                var backslashes = 0
                var k = j - 1
                while (k > start && text[k] == '\\') {
                    backslashes++
                    k--
                }
                val escaped = backslashes % 2 == 1
                if (!escaped) {
                    // 行内公式中不能再出现未转义的 $（无法闭合的 $ 放弃本次尝试，
                    // 留给后续循环作为新公式起点），避免把 "$5 和 $x$" 误判成一个公式。
                    if (text[j - 1].isWhitespace()) return null
                    if (j + 1 < n && text[j + 1].isDigit()) return null
                    val content = text.substring(start + 1, j)
                    if (content.isBlank()) return null
                    return Triple(content, j + 1, false)
                }
            }
            j++
        }
        return null
    }

    /** 识别行首的块级数学公式：$$...$$、\\[...\\] 与常见环境（可跨行）。 */
    private fun parseMathBlock(lines: List<String>, start: Int): Pair<MdBlock.MathBlock, Int>? {
        val first = lines[start].trimStart()
        if (first.startsWith("$$")) {
            return collectDelimitedMath(lines, start, 2, "$$")?.let { (latex, next) -> MdBlock.MathBlock(latex, true) to next }
        }
        if (first.startsWith("\\[")) {
            return collectDelimitedMath(lines, start, 2, "\\]")?.let { (latex, next) -> MdBlock.MathBlock(latex, true) to next }
        }
        val match = BEGIN_ENV_PATTERN.matchAtStart(first)
        if (match != null) {
            val envName = match.groupValues[1]
            if (envName in MATH_ENVIRONMENTS) {
                return collectEnvironmentMath(lines, start, envName)?.let { (latex, next) -> MdBlock.MathBlock(latex, true) to next }
            }
        }
        return null
    }

    private fun collectDelimitedMath(lines: List<String>, start: Int, openLength: Int, closeToken: String): Pair<String, Int>? {
        val first = lines[start].trimStart()
        val rest = first.substring(openLength)
        val sameLineClose = rest.indexOf(closeToken)
        if (sameLineClose >= 0) {
            if (rest.substring(sameLineClose + closeToken.length).isNotBlank()) return null
            val latex = rest.substring(0, sameLineClose).trim()
            if (latex.isEmpty()) return null
            return latex to (start + 1)
        }
        val content = StringBuilder()
        if (rest.isNotBlank()) content.append(rest)
        var j = start + 1
        while (j < lines.size) {
            val line = lines[j]
            val close = line.indexOf(closeToken)
            if (close >= 0) {
                if (line.substring(close + closeToken.length).isNotBlank()) return null
                val before = line.substring(0, close)
                if (before.isNotBlank()) {
                    if (content.isNotEmpty()) content.append('\n')
                    content.append(before)
                }
                val latex = content.toString().trim()
                if (latex.isEmpty()) return null
                return latex to (j + 1)
            }
            if (content.isNotEmpty()) content.append('\n')
            content.append(line.trimEnd())
            j++
        }
        return null
    }

    private fun collectEnvironmentMath(lines: List<String>, start: Int, envName: String): Pair<String, Int>? {
        val closeToken = "\\end{$envName}"
        val first = lines[start].trimStart()
        val firstClose = first.indexOf(closeToken, "\\begin{$envName}".length)
        if (firstClose >= 0) {
            if (first.substring(firstClose + closeToken.length).isNotBlank()) return null
            val latex = first.substring(0, firstClose + closeToken.length).trim()
            if (latex.isEmpty()) return null
            return latex to (start + 1)
        }
        val content = StringBuilder(first.trimEnd())
        var j = start + 1
        while (j < lines.size) {
            val line = lines[j]
            val close = line.indexOf(closeToken)
            if (close >= 0) {
                if (line.substring(close + closeToken.length).isNotBlank()) return null
                content.append('\n').append(line.substring(0, close + closeToken.length).trimEnd())
                return content.toString().trim() to (j + 1)
            }
            content.append('\n').append(line.trimEnd())
            j++
        }
        return null
    }

    private fun Regex.matchAtStart(input: String): MatchResult? {
        val match = find(input) ?: return null
        return if (match.range.first == 0) match else null
    }

    /** 返回 (spans, endIndex)；语法不完整时返回 null。 */
    private fun tryParseLink(text: String, start: Int, bold: Boolean, italic: Boolean): Pair<List<MdSpan>, Int>? {
        val closeBracket = text.indexOf(']', start + 1)
        if (closeBracket <= start + 1) return null
        if (closeBracket + 1 >= text.length || text[closeBracket + 1] != '(') return null
        var closeParen = -1
        var depth = 1
        var j = closeBracket + 2
        while (j < text.length) {
            val ch = text[j]
            if (ch == '\\' && j + 1 < text.length) {
                j += 2
                continue
            }
            if (ch == '(') depth++
            else if (ch == ')') {
                depth--
                if (depth == 0) {
                    closeParen = j
                    break
                }
            }
            j++
        }
        if (closeParen < 0) return null
        val label = text.substring(start + 1, closeBracket)
        val target = text.substring(closeBracket + 2, closeParen).trim()
        val url = parseLinkDestination(target)
        val safeUrl = if (url != null && isSafeLink(url)) url else null
        val spans = parseInlineInternal(label, bold, italic, safeUrl, allowLinks = false)
        return spans to (closeParen + 1)
    }

    private fun parseLinkDestination(target: String): String? {
        if (target.isEmpty()) return null
        if (target.startsWith("<")) {
            val end = target.indexOf('>')
            if (end <= 1) return null
            return target.substring(1, end).trim()
        }
        val token = target.substringBefore(' ').substringBefore('\t')
        return token.trim().takeIf { it.isNotEmpty() }
    }

    private fun merge(spans: List<MdSpan>): List<MdSpan> {
        if (spans.isEmpty()) return emptyList()
        val merged = ArrayList<MdSpan>(spans.size)
        for (span in spans) {
            if (span.text.isEmpty()) continue
            val last = merged.lastOrNull()
            if (last != null && !last.math && !span.math && last.bold == span.bold && last.italic == span.italic &&
                last.code == span.code && last.link == span.link) {
                merged[merged.size - 1] = last.copy(text = last.text + span.text)
            } else {
                merged.add(span)
            }
        }
        return merged
    }
}
