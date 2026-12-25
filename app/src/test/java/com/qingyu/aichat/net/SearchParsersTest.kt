package com.qingyu.aichat.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class SearchParsersTest {

    private fun bingRedirect(target: String): String {
        val encoded = "a1" + Base64.getUrlEncoder().withoutPadding().encodeToString(target.toByteArray(Charsets.UTF_8))
        return "https://www.bing.com/ck/a?!&&p=abc&u=$encoded&ntb=1"
    }

    @Test
    fun parseBingExtractsAlgoResultsWithDecodedRedirectUrls() {
        val target = "https://example.com/page?a=1&b=2"
        val html = """
            <html><body><ol id="b_results">
              <li class="b_algo" data-x="1"><h2><a href="${bingRedirect(target).replace("&", "&amp;")}">示例 <strong>标题</strong> &amp; 更多</a></h2>
                <div class="b_caption"><p class="b_lineclamp2">这是 摘要 &amp; 说明</p></div></li>
              <li class="b_algo"><h2><a href="https://example.org/direct">Direct Result</a></h2><p>Second snippet</p></li>
              <li class="b_ans">not a result</li>
            </ol></body></html>
        """.trimIndent()
        val results = SearchParsers.parseBing(html)
        assertEquals(2, results.size)
        assertEquals("示例 标题 & 更多", results[0].title)
        assertEquals(target, results[0].url)
        assertEquals("这是 摘要 & 说明", results[0].snippet)
        assertEquals("bing", results[0].engine)
        assertEquals("Direct Result", results[1].title)
        assertEquals("https://example.org/direct", results[1].url)
        assertEquals("Second snippet", results[1].snippet)
    }

    @Test
    fun parseBingAcceptsMultipleClassesSingleQuotesAndMissingSnippet() {
        val html = "<ul><li class='b_algo b_wide'><h2><a class=title href='https://a.example/x'>Title X</a></h2></li>" +
            "<li class=\"b_other b_algo\"><h2><a href=https://b.example/y>Title Y</a></h2><p>Snippet Y</p></li></ul>"
        val results = SearchParsers.parseBing(html)
        assertEquals(2, results.size)
        assertEquals("Title X", results[0].title)
        assertEquals("https://a.example/x", results[0].url)
        assertEquals("", results[0].snippet)
        assertEquals("Title Y", results[1].title)
        assertEquals("https://b.example/y", results[1].url)
        assertEquals("Snippet Y", results[1].snippet)
    }

    @Test
    fun parseBingFallsBackToFirstHttpAnchorInsideAlgoBlock() {
        val html = "<li class=\"b_algo\"><div class=\"no-heading\"><a href=\"https://fallback.example/a\">Fallback Title</a></div><p>Fallback snippet</p></li>"
        val results = SearchParsers.parseBing(html)
        assertEquals(1, results.size)
        assertEquals("Fallback Title", results[0].title)
        assertEquals("https://fallback.example/a", results[0].url)
        assertEquals("Fallback snippet", results[0].snippet)
    }

    @Test
    fun parseBingToleratesMalformedOrEmptyHtml() {
        assertTrue(SearchParsers.parseBing("").isEmpty())
        assertTrue(SearchParsers.parseBing("<html><body>no results</body></html>").isEmpty())
        assertTrue(SearchParsers.parseBing("<li class=\"b_algo\"><h2><a href=\"https://x.example\">Unclosed").isEmpty())
        assertTrue(SearchParsers.parseBing("<li class=\"b_algo\"><h2><a>no href</a></h2></li>").isEmpty())
        assertTrue(SearchParsers.parseBing("<<<>>>&&&").isEmpty())
    }

    @Test
    fun parseDuckDuckGoLitePairsResultLinksWithSnippets() {
        val target1 = "https://example.com/a?x=1&y=2"
        val target2 = "https://example.org/b"
        val encoded1 = java.net.URLEncoder.encode(target1, "UTF-8")
        val encoded2 = java.net.URLEncoder.encode(target2, "UTF-8")
        val html = """
            <html><body><table>
              <tr><td><a rel="nofollow" href="//duckduckgo.com/l/?uddg=$encoded1&rut=abc" class='result-link'>Result <b>One</b></a></td></tr>
              <tr><td class="result-snippet">Snippet &amp; <b>one</b></td></tr>
              <tr><td><a rel="nofollow" href="https://duckduckgo.com/l/?uddg=$encoded2" class="result-link result-link">Result Two</a></td></tr>
              <tr><td class="result-snippet">Snippet two</td></tr>
            </table></body></html>
        """.trimIndent()
        val results = SearchParsers.parseDuckDuckGoLite(html)
        assertEquals(2, results.size)
        assertEquals("Result One", results[0].title)
        assertEquals(target1, results[0].url)
        assertEquals("Snippet & one", results[0].snippet)
        assertEquals("duckduckgo", results[0].engine)
        assertEquals("Result Two", results[1].title)
        assertEquals(target2, results[1].url)
        assertEquals("Snippet two", results[1].snippet)
    }

    @Test
    fun parseDuckDuckGoLiteHandlesMissingSnippetsAndMalformedHtml() {
        val html = "<a href=\"https://duckduckgo.com/l/?uddg=https%3A%2F%2Fonly.example%2F\" class=\"result-link\">Only Link</a>"
        val results = SearchParsers.parseDuckDuckGoLite(html)
        assertEquals(1, results.size)
        assertEquals("https://only.example/", results[0].url)
        assertEquals("", results[0].snippet)

        val skewed = "<table><tr><td><a href=\"https://duckduckgo.com/l/?uddg=https%3A%2F%2Fa.example\" class=\"result-link\">A</a></td></tr>" +
            "<tr><td><a class=\"result-link\">No Href</a></td></tr>" +
            "<tr><td class=\"result-snippet\">S1</td></tr>" +
            "<tr><td><a href=\"https://duckduckgo.com/l/?uddg=https%3A%2F%2Fb.example\" class=\"result-link\">B</a></td></tr>" +
            "<tr><td class=\"result-snippet\">S2</td></tr></table>"
        val skewedResults = SearchParsers.parseDuckDuckGoLite(skewed)
        assertEquals(2, skewedResults.size)
        assertEquals("https://a.example", skewedResults[0].url)
        assertEquals("S1", skewedResults[0].snippet)
        assertEquals("https://b.example", skewedResults[1].url)
        // 无 href 的 result-link 仍占用序号，与参考实现一致：第三个链接取不到第二个摘要。
        assertEquals("", skewedResults[1].snippet)

        assertTrue(SearchParsers.parseDuckDuckGoLite("").isEmpty())
        assertTrue(SearchParsers.parseDuckDuckGoLite("<html><body>no results</body></html>").isEmpty())
        assertTrue(SearchParsers.parseDuckDuckGoLite("<a class=\"result-link\">broken").isEmpty())
    }

    @Test
    fun parseAnySearchReadsCodeZeroResultsAndSnippetFallback() {
        val json = """
            {"code":0,"data":{"results":[
              {"title":"<b>标题</b> A","url":"https://a.example/1","snippet":"摘要 &amp; 一"},
              {"title":"B","url":"","snippet":"skip"},
              {"title":"C","url":"https://c.example","content":"content fallback"},
              {"title":"D","url":"https://d.example"}
            ]}}
        """.trimIndent()
        val results = SearchParsers.parseAnySearch(json)
        assertEquals(3, results.size)
        assertEquals("标题 A", results[0].title)
        assertEquals("https://a.example/1", results[0].url)
        assertEquals("摘要 & 一", results[0].snippet)
        assertEquals("anysearch", results[0].engine)
        assertEquals("C", results[1].title)
        assertEquals("content fallback", results[1].snippet)
        assertEquals("D", results[2].title)
        assertEquals("", results[2].snippet)
    }

    @Test
    fun parseAnySearchAcceptsNumericOrStringZeroCodeAndFlatResults() {
        val flat = """{"results":[{"title":"T","url":"https://t.example","snippet":"S"}]}"""
        assertEquals(1, SearchParsers.parseAnySearch(flat).size)
        val stringCode = """{"code":"0","data":{"results":[{"title":"T2","url":"https://t2.example","snippet":"S2"}]}}"""
        assertEquals(1, SearchParsers.parseAnySearch(stringCode).size)
        val numericCode = """{"code":0.0,"data":{"results":[{"title":"T3","url":"https://t3.example"}]}}"""
        assertEquals(1, SearchParsers.parseAnySearch(numericCode).size)
    }

    @Test
    fun parseAnySearchRejectsErrorCodesAndMalformedJson() {
        assertTrue(SearchParsers.parseAnySearch("").isEmpty())
        assertTrue(SearchParsers.parseAnySearch("not json").isEmpty())
        assertTrue(SearchParsers.parseAnySearch("{\"code\":1,\"data\":{\"results\":[{\"url\":\"https://a.example\"}]}}").isEmpty())
        assertTrue(SearchParsers.parseAnySearch("{\"code\":\"400\",\"message\":\"bad\"}").isEmpty())
        assertTrue(SearchParsers.parseAnySearch("{\"code\":\"oops\",\"data\":{\"results\":[{\"url\":\"https://a.example\"}]}}").isEmpty())
        assertTrue(SearchParsers.parseAnySearch("{\"code\":0}").isEmpty())
        assertTrue(SearchParsers.parseAnySearch("{\"code\":0,\"data\":{\"results\":[null,1,{\"title\":\"no url\"}]}}").isEmpty())
        assertTrue(SearchParsers.parseAnySearch("{\"code\":0,\"data\":null}").isEmpty())
    }

    @Test
    fun parseSearxngReadsResultsContentAndSnippetFallback() {
        val json = """
            {"query":"q","results":[
              {"url":"https://a.example","title":"A &amp; B","content":"C <b>D</b>","engine":"google"},
              {"url":"https://b.example","title":"B","snippet":"S2"},
              {"title":"no url","content":"x"},
              null,
              "bad"
            ]}
        """.trimIndent()
        val results = SearchParsers.parseSearxng(json)
        assertEquals(2, results.size)
        assertEquals("A & B", results[0].title)
        assertEquals("https://a.example", results[0].url)
        assertEquals("C D", results[0].snippet)
        assertEquals("searxng", results[0].engine)
        assertEquals("B", results[1].title)
        assertEquals("S2", results[1].snippet)
    }

    @Test
    fun parseSearxngToleratesMalformedOrEmptyJson() {
        assertTrue(SearchParsers.parseSearxng("").isEmpty())
        assertTrue(SearchParsers.parseSearxng("not json").isEmpty())
        assertTrue(SearchParsers.parseSearxng("{").isEmpty())
        assertTrue(SearchParsers.parseSearxng("{}").isEmpty())
        assertTrue(SearchParsers.parseSearxng("""{"results":"oops"}""").isEmpty())
        assertTrue(SearchParsers.parseSearxng("""{"results":[]}""").isEmpty())
        assertTrue(SearchParsers.parseSearxng("""{"results":[{"title":"no url"}]}""").isEmpty())
    }
}

