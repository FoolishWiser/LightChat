package com.qingyu.aichat.net

import com.qingyu.aichat.data.SearchSource
import org.json.JSONArray
import org.json.JSONObject

/** 各搜索引擎结果解析器；对畸形输入（空串、截断 HTML/JSON、缺字段）容错，返回空列表或跳过坏条目。 */
object SearchParsers {

    private const val ENGINE_BING = "bing"
    private const val ENGINE_ANYSEARCH = "anysearch"
    private const val ENGINE_DUCKDUCKGO = "duckduckgo"
    private const val ENGINE_SEARXNG = "searxng"

    private val LI_OPEN = Regex("""(?is)<li\b([^>]*)>""")
    private val H2 = Regex("""(?is)<h2\b[^>]*>(.*?)</h2>""")
    private val ANCHOR = Regex("""(?is)<a\b([^>]*)>(.*?)</a>""")
    private val PARAGRAPH = Regex("""(?is)<p\b[^>]*>(.*?)</p>""")
    private val TD_OPEN = Regex("""(?is)<td\b([^>]*)>""")
    private val TR_OPEN = Regex("""(?is)<tr\b([^>]*)>""")
    private val ATTR_HREF = Regex("""(?:^|\s)href\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""", RegexOption.IGNORE_CASE)
    private val ATTR_CLASS = Regex("""(?:^|\s)class\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""", RegexOption.IGNORE_CASE)
    private val SPACE_SPLIT = Regex("""\s+""")

    /** 解析 Bing 搜索结果页：每个 b_algo 条目取 h2 内的 a（标题与链接）以及首个 p（摘要）。 */
    fun parseBing(html: String): List<SearchSource> {
        if (html.isBlank()) return emptyList()
        val starts = ArrayList<Int>()
        for (match in LI_OPEN.findAll(html)) {
            if (hasClass(match.groupValues[1], "b_algo")) starts.add(match.range.first)
        }
        if (starts.isEmpty()) return emptyList()
        val out = ArrayList<SearchSource>()
        for (i in starts.indices) {
            val start = starts[i]
            val end = if (i + 1 < starts.size) starts[i + 1] else html.length
            if (end <= start) continue
            val block = html.substring(start, end)
            val h2 = H2.find(block)?.groupValues?.get(1)
            val anchor = (if (h2 != null) parseAnchor(h2) else null) ?: findFirstHttpAnchor(block) ?: continue
            val rawHref = SearchCleaner.decodeEntities(anchor.first).trim()
            if (rawHref.isEmpty()) continue
            val url = SearchCleaner.decodeBingUrl(rawHref)
            if (url.isBlank()) continue
            val title = SearchCleaner.stripHtml(anchor.second)
            val snippetHtml = PARAGRAPH.find(block)?.groupValues?.get(1) ?: ""
            val snippet = SearchCleaner.stripHtml(snippetHtml)
            out.add(SearchSource(title, url, snippet, ENGINE_BING))
        }
        return out
    }

    /** 解析 AnySearch 响应：code 必须为 0（缺省时尽量解析），结果位于 data.results[].{url,title,snippet}。 */
    fun parseAnySearch(json: String): List<SearchSource> {
        if (json.isBlank()) return emptyList()
        val root = try {
            JSONObject(json)
        } catch (e: Exception) {
            return emptyList()
        }
        val codeValue = root.opt("code")
        if (codeValue != null && codeValue !== JSONObject.NULL) {
            val code = when (codeValue) {
                is Number -> codeValue.toInt()
                is String -> codeValue.trim().toDoubleOrNull()?.toInt() ?: -1
                else -> -1
            }
            if (code != 0) return emptyList()
        }
        val data = root.optJSONObject("data")
        val results = data?.optJSONArray("results") ?: root.optJSONArray("results") ?: return emptyList()
        val out = ArrayList<SearchSource>()
        for (i in 0 until results.length()) {
            val item = results.optJSONObject(i) ?: continue
            val url = item.optText("url").trim()
            if (url.isEmpty()) continue
            val title = SearchCleaner.stripHtml(item.optText("title"))
            val snippetRaw = item.optText("snippet").ifBlank { item.optText("content") }
            out.add(SearchSource(title, url, SearchCleaner.stripHtml(snippetRaw), ENGINE_ANYSEARCH))
        }
        return out
    }

    /** 解析 DuckDuckGo Lite 页面：result-link 锚点与 result-snippet 单元格按出现顺序配对。 */
    fun parseDuckDuckGoLite(html: String): List<SearchSource> {
        if (html.isBlank()) return emptyList()
        val links = ArrayList<Pair<String, String>>()
        for (match in ANCHOR.findAll(html)) {
            val attrs = match.groupValues[1]
            if (!hasClass(attrs, "result-link")) continue
            val href = attrValue(attrs, ATTR_HREF)?.trim().orEmpty()
            links.add(href to match.groupValues[2])
        }
        if (links.isEmpty()) return emptyList()
        val snippets = ArrayList<String>()
        for (match in TD_OPEN.findAll(html)) {
            if (!hasClass(match.groupValues[1], "result-snippet")) continue
            val start = match.range.last + 1
            val close = html.indexOf("</td", start, ignoreCase = true)
            val inner = if (close >= 0) html.substring(start, close) else html.substring(start)
            snippets.add(inner)
        }
        val out = ArrayList<SearchSource>()
        for (i in links.indices) {
            val rawHref = links[i].first
            if (rawHref.isEmpty()) continue
            val url = SearchCleaner.decodeDuckDuckGoUrl(rawHref)
            if (url.isBlank()) continue
            val title = SearchCleaner.stripHtml(links[i].second)
            val snippet = SearchCleaner.stripHtml(snippets.getOrNull(i) ?: "")
            out.add(SearchSource(title, url, snippet, ENGINE_DUCKDUCKGO))
        }
        return out
    }

    /** 解析 SearXNG JSON 响应：results[].{url,title,content|snippet}。 */
    fun parseSearxng(json: String): List<SearchSource> {
        if (json.isBlank()) return emptyList()
        val root = try {
            JSONObject(json)
        } catch (e: Exception) {
            return emptyList()
        }
        val results: JSONArray = root.optJSONArray("results") ?: return emptyList()
        val out = ArrayList<SearchSource>()
        for (i in 0 until results.length()) {
            val item = results.optJSONObject(i) ?: continue
            val url = item.optText("url").trim()
            if (url.isEmpty()) continue
            val title = SearchCleaner.stripHtml(item.optText("title"))
            val snippetRaw = item.optText("content").ifBlank { item.optText("snippet") }
            out.add(SearchSource(title, url, SearchCleaner.stripHtml(snippetRaw), "searxng"))
        }
        return out
    }

    // ---------- 内部辅助 ----------

    private fun parseAnchor(html: String): Pair<String, String>? {
        val match = ANCHOR.find(html) ?: return null
        val href = attrValue(match.groupValues[1], ATTR_HREF)?.trim() ?: return null
        if (href.isEmpty()) return null
        return href to match.groupValues[2]
    }

    private fun findFirstHttpAnchor(block: String): Pair<String, String>? {
        for (match in ANCHOR.findAll(block)) {
            val href = attrValue(match.groupValues[1], ATTR_HREF)?.trim() ?: continue
            val lowered = href.lowercase()
            if (lowered.startsWith("http://") || lowered.startsWith("https://") || lowered.startsWith("//")) {
                return href to match.groupValues[2]
            }
        }
        return null
    }

    private fun attrValue(attrs: String, regex: Regex): String? {
        val match = regex.find(attrs) ?: return null
        val groups = match.groupValues
        return when {
            groups.size > 1 && groups[1].isNotEmpty() -> groups[1]
            groups.size > 2 && groups[2].isNotEmpty() -> groups[2]
            groups.size > 3 -> groups[3]
            else -> null
        }
    }

    private fun hasClass(attrs: String, name: String): Boolean {
        val value = attrValue(attrs, ATTR_CLASS) ?: return false
        return value.split(SPACE_SPLIT).any { it.equals(name, ignoreCase = true) }
    }
}

