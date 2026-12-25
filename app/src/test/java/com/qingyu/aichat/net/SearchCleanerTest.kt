package com.qingyu.aichat.net

import com.qingyu.aichat.data.SearchSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class SearchCleanerTest {

    @Test
    fun stripHtmlRemovesTagsScriptsCommentsAndDecodesEntities() {
        val html = "<div>Hello&nbsp;<b>World</b><!-- hidden --><script>alert(1)</script><style>p{}</style></div>"
        assertEquals("Hello World", SearchCleaner.stripHtml(html))
        assertEquals("A & B < C > D", SearchCleaner.stripHtml("<p>A &amp; B &lt; C &gt; D</p>"))
        assertEquals("", SearchCleaner.stripHtml(""))
        assertEquals("plain text", SearchCleaner.stripHtml("  plain\n\t text  "))
    }

    @Test
    fun decodeEntitiesHandlesNamedDecimalAndHexEntities() {
        assertEquals("A & B < C > D \" '", SearchCleaner.decodeEntities("A &amp; B &lt; C &gt; D &quot; &#39;"))
        assertEquals("中文 空格", SearchCleaner.decodeEntities("&#x4E2D;&#25991;&nbsp;空格"))
        assertEquals("— – …", SearchCleaner.decodeEntities("&mdash; &ndash; &hellip;"))
        assertEquals("&unknown; &amp", SearchCleaner.decodeEntities("&unknown; &amp"))
        assertEquals("no entities", SearchCleaner.decodeEntities("no entities"))
        assertEquals("&#x110000; &#0;", SearchCleaner.decodeEntities("&#x110000; &#0;"))
        assertEquals("’", SearchCleaner.decodeEntities("&rsquo;"))
        assertEquals("A & B", SearchCleaner.decodeEntities("A &amp; B"))
    }

    private fun bingUrl(target: String, prefix: String = "a1"): String {
        val encoded = prefix + Base64.getUrlEncoder().withoutPadding().encodeToString(target.toByteArray(Charsets.UTF_8))
        return "https://www.bing.com/ck/a?!&&p=abc&u=$encoded&ntb=1"
    }

    @Test
    fun decodeBingUrlRestoresBase64UrlTarget() {
        val target = "https://example.com/path?a=1&b=2"
        assertEquals(target, SearchCleaner.decodeBingUrl(bingUrl(target)))
        val targetWithUnicode = "https://example.com/搜索/路径?q=中文"
        assertEquals(targetWithUnicode, SearchCleaner.decodeBingUrl(bingUrl(targetWithUnicode)))
        val subdomain = "http://cn.bing.com/ck/a?u=" + ("a1" + Base64.getUrlEncoder().withoutPadding().encodeToString("https://target.example/x".toByteArray(Charsets.UTF_8))) + "&ntb=1"
        assertEquals("https://target.example/x", SearchCleaner.decodeBingUrl(subdomain))
        val entityEncoded = "https://www.bing.com/ck/a?u=" + ("a1" + Base64.getUrlEncoder().withoutPadding().encodeToString("https://target.example/y".toByteArray(Charsets.UTF_8))) + "&amp;ntb=1"
        assertEquals("https://target.example/y", SearchCleaner.decodeBingUrl(entityEncoded))
    }

    @Test
    fun decodeBingUrlLeavesNonRedirectAndBrokenLinksUntouched() {
        assertEquals("https://example.com/a", SearchCleaner.decodeBingUrl("https://example.com/a"))
        assertEquals("https://www.bing.com/ck/a?p=1", SearchCleaner.decodeBingUrl("https://www.bing.com/ck/a?p=1"))
        assertEquals("https://www.bing.com/ck/a?u=!!!notbase64!!!", SearchCleaner.decodeBingUrl("https://www.bing.com/ck/a?u=!!!notbase64!!!"))
        val ftpTarget = "ftp://example.com/file"
        assertEquals(bingUrl(ftpTarget, prefix = "a2"), SearchCleaner.decodeBingUrl(bingUrl(ftpTarget, prefix = "a2")))
        assertEquals("https://bing.com/ck/a?u=a1" + Base64.getUrlEncoder().withoutPadding().encodeToString("javascript:alert(1)".toByteArray()), SearchCleaner.decodeBingUrl("https://bing.com/ck/a?u=a1" + Base64.getUrlEncoder().withoutPadding().encodeToString("javascript:alert(1)".toByteArray())))
    }

    @Test
    fun decodeBingUrlAcceptsUnprefixedBase64ForRobustness() {
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString("https://example.com/z".toByteArray(Charsets.UTF_8))
        assertEquals("https://example.com/z", SearchCleaner.decodeBingUrl("https://www.bing.com/ck/a?u=$encoded"))
    }

    @Test
    fun decodeDuckDuckGoUrlRestoresUddgParameter() {
        val target = "https://example.com/path?a=1&b=2"
        val encoded = java.net.URLEncoder.encode(target, "UTF-8")
        val link = "//duckduckgo.com/l/?uddg=$encoded&rut=abc"
        assertEquals(target, SearchCleaner.decodeDuckDuckGoUrl(link))
        val unicodeTarget = "https://example.com/搜索?q=中文"
        val unicodeLink = "https://duckduckgo.com/l/?uddg=" + java.net.URLEncoder.encode(unicodeTarget, "UTF-8") + "&rut=1"
        assertEquals(unicodeTarget, SearchCleaner.decodeDuckDuckGoUrl(unicodeLink))
        assertEquals("https://example.com/plain", SearchCleaner.decodeDuckDuckGoUrl("https://example.com/plain"))
        assertEquals("https://example.com/proto", SearchCleaner.decodeDuckDuckGoUrl("//example.com/proto"))
        assertEquals("https://example.com/amp?a=1&b=2", SearchCleaner.decodeDuckDuckGoUrl("https://duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Famp%3Fa%3D1%26b%3D2"))
    }

    @Test
    fun decodeDuckDuckGoUrlLeavesUnrecoverableUddgUntouched() {
        val link = "//duckduckgo.com/l/?uddg=not-a-url&rut=1"
        assertEquals("https://duckduckgo.com/l/?uddg=not-a-url&rut=1", SearchCleaner.decodeDuckDuckGoUrl(link))
        assertEquals("", SearchCleaner.decodeDuckDuckGoUrl("   "))
    }

    @Test
    fun tokensSplitsChineseBigramsAndLatinWordsAtLeastTwoChars() {
        assertEquals(
            listOf("人工", "工智", "智能", "能搜", "搜索", "deepseek", "v4", "api"),
            SearchCleaner.tokens("人工智能搜索 DeepSeek v4 API a")
        )
        assertEquals(listOf("机器", "器学", "学习", "ai"), SearchCleaner.tokens("AI 与 机器学习"))
        assertEquals(listOf("模型", "测试"), SearchCleaner.tokens("模型 模型 测试"))
        assertTrue(SearchCleaner.tokens("").isEmpty())
        assertTrue(SearchCleaner.tokens("a ! ? 中").isEmpty())
        assertEquals(listOf("x1"), SearchCleaner.tokens("X1"))
    }

    @Test
    fun isRelevantMatchesAnyTokenAcrossTitleSnippetAndUrl() {
        val relevantTitle = SearchSource("量子计算最新进展", "https://news.example/a", "介绍", "bing")
        assertTrue(SearchCleaner.isRelevant("量子计算", relevantTitle))
        val irrelevant = SearchSource("今日天气预报", "https://weather.example/b", "晴转多云", "bing")
        assertFalse(SearchCleaner.isRelevant("量子计算", irrelevant))
        val relevantSnippet = SearchSource("Guide", "https://docs.example/kotlin", "Kotlin coroutines tutorial", "searxng")
        assertTrue(SearchCleaner.isRelevant("kotlin coroutines", relevantSnippet))
        val relevantUrl = SearchCleaner.isRelevant("example.org", SearchSource("标题", "https://example.org/page", "", ""))
        assertTrue(relevantUrl)
        val relevantAnyToken = SearchSource("Kotlin 协程指南", "https://docs.example/guide", "其他", "")
        assertTrue(SearchCleaner.isRelevant("kotlin coroutines", relevantAnyToken))
        assertTrue(SearchCleaner.isRelevant("!!!", irrelevant))
    }

    @Test
    fun cleanDeduplicatesByUrlAndKeepsFirstOccurrence() {
        val raw = listOf(
            SearchSource("量子计算 A", "https://a.example/1", "第一条", "bing"),
            SearchSource("量子计算 A 重复", "https://a.example/1", "第二条", "bing"),
            SearchSource("量子计算 B", "https://b.example/2", "第三条", "bing")
        )
        val cleaned = SearchCleaner.clean("量子计算", raw, 10)
        assertEquals(listOf("https://a.example/1", "https://b.example/2"), cleaned.map { it.url })
        assertEquals("第一条", cleaned[0].snippet)
    }

    @Test
    fun cleanKeepsOnlyHttpAndHttpsUrls() {
        val raw = listOf(
            SearchSource("量子计算 ftp", "ftp://example.com/a", "x", "bing"),
            SearchSource("量子计算 js", "javascript:alert(1)", "x", "bing"),
            SearchSource("量子计算 rel", "/relative/path", "x", "bing"),
            SearchSource("量子计算 empty", "   ", "x", "bing"),
            SearchSource("量子计算 ok", "https://ok.example/a", "x", "bing"),
            SearchSource("量子计算 http", "http://ok.example/b", "x", "bing")
        )
        val cleaned = SearchCleaner.clean("量子计算", raw, 10)
        assertEquals(listOf("https://ok.example/a", "http://ok.example/b"), cleaned.map { it.url })
    }

    @Test
    fun cleanFiltersIrrelevantEntriesAndRespectsMaxResults() {
        val raw = listOf(
            SearchSource("天气预报", "https://w.example", "晴", "bing"),
            SearchSource("量子计算一", "https://a.example", "摘要", "bing"),
            SearchSource("量子计算二", "https://b.example", "摘要", "bing"),
            SearchSource("量子计算三", "https://c.example", "摘要", "bing")
        )
        assertEquals(listOf("https://a.example", "https://b.example"), SearchCleaner.clean("量子计算", raw, 2).map { it.url })
        assertTrue(SearchCleaner.clean("量子计算", raw, 0).isEmpty())
        assertTrue(SearchCleaner.clean("量子计算", raw, -1).isEmpty())
        assertTrue(SearchCleaner.clean("量子计算", emptyList(), 5).isEmpty())
    }

    @Test
    fun cleanNormalizesWhitespaceAndPreservesEngine() {
        val raw = listOf(SearchSource("  量子\n  计算\t标题 ", " https://a.example/x ", " 摘要\n\t 内容  ", "searxng"))
        val cleaned = SearchCleaner.clean("量子计算", raw, 5)
        assertEquals(1, cleaned.size)
        assertEquals("量子 计算 标题", cleaned[0].title)
        assertEquals("https://a.example/x", cleaned[0].url)
        assertEquals("摘要 内容", cleaned[0].snippet)
        assertEquals("searxng", cleaned[0].engine)
    }

    @Test
    fun cleanTruncatesSnippetTo300CodePointsWithEllipsis() {
        val longText = "好".repeat(350)
        val cleaned = SearchCleaner.clean("量子计算", listOf(SearchSource("量子计算", "https://a.example", longText, "bing")), 1)
        val snippet = cleaned[0].snippet
        assertEquals(300, snippet.codePointCount(0, snippet.length))
        assertTrue(snippet.endsWith("…"))
        assertEquals("好".repeat(299) + "…", snippet)

        val exact = "好".repeat(300)
        val unchanged = SearchCleaner.clean("量子计算", listOf(SearchSource("量子计算", "https://a.example", exact, "bing")), 1)
        assertEquals(exact, unchanged[0].snippet)

        val emoji = "😀".repeat(400)
        val emojiCleaned = SearchCleaner.clean("量子计算", listOf(SearchSource("量子计算", "https://a.example", emoji, "bing")), 1)
        val emojiSnippet = emojiCleaned[0].snippet
        assertEquals(300, emojiSnippet.codePointCount(0, emojiSnippet.length))
        assertEquals("😀".repeat(299) + "…", emojiSnippet)
    }

    @Test
    fun cleanRejectsUnsafeUrlsAndSanitizesLongFields() {
        val longUrl = "https://b.example/" + "a".repeat(1200)
        val raw = listOf(
            SearchSource("量子计算", "https://a.example/bad\nheader", "x", "bing"),
            SearchSource("量子计算", longUrl, "x", "bing"),
            SearchSource(
                "量子计算" + "长".repeat(300),
                "https://c.example/ok",
                "量子\n计算\u0000摘要",
                "bing"
            )
        )
        val cleaned = SearchCleaner.clean("量子计算", raw, 10)
        assertEquals(1, cleaned.size)
        val item = cleaned[0]
        assertEquals("https://c.example/ok", item.url)
        assertEquals(200, item.title.codePointCount(0, item.title.length))
        assertTrue(item.title.endsWith("…"))
        assertEquals("量子 计算 摘要", item.snippet)
    }
}

