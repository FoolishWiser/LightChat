package com.qingyu.aichat.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

class PageExtractorTest {

    private val url = "https://example.com/page"

    private fun utf8(text: String): ByteArray = text.toByteArray(Charsets.UTF_8)

    @Test
    fun extractsTitleAndDescriptionAndFallsBackToOpenGraph() {
        val normal = PageExtractor.extract(
            utf8(
                """
                <html><head>
                  <title>  测试 &amp; 标题  </title>
                  <meta content="页面描述 &quot;一&quot;" name="description">
                </head><body><p>正文内容</p></body></html>
                """.trimIndent()
            ),
            "text/html; charset=utf-8",
            url
        )
        assertEquals("测试 & 标题", normal.title)
        assertEquals("页面描述 \"一\"", normal.description)
        assertEquals("正文内容", normal.text)

        val fallback = PageExtractor.extract(
            utf8(
                """
                <html><head>
                  <title>   </title>
                  <meta property="og:title" content="OG 标题 &amp; 副标题">
                  <meta name="description" content="&nbsp;">
                  <meta property="og:description" content="OG 描述">
                </head><body><p>另一段正文</p></body></html>
                """.trimIndent()
            ),
            "text/html",
            url
        )
        assertEquals("OG 标题 & 副标题", fallback.title)
        assertEquals("OG 描述", fallback.description)
        assertEquals("另一段正文", fallback.text)
    }

    @Test
    fun removesScriptStyleCommentsHeadAndEmbeddedElements() {
        val html = """
            <html><head>
              <title>干净的标题</title>
              <style>.hidden { color: red; }</style>
              <script>var headSecret = "不应出现";</script>
            </head><body>
              <!-- 注释里的隐藏文字 -->
              <script>alert('脚本不应出现')</script>
              <style>.body { display: none; }</style>
              <noscript>请启用脚本</noscript>
              <template><p>模板内容不应出现</p></template>
              <svg><text>图形文字不应出现</text></svg>
              <iframe src="https://example.com/frame">框架内文字不应出现</iframe>
              <p>唯一可见的正文</p>
            </body></html>
        """.trimIndent()
        val page = PageExtractor.extract(utf8(html), "text/html", url)
        assertEquals("干净的标题", page.title)
        assertEquals("唯一可见的正文", page.text)
        assertFalse(page.text.contains("不应出现"))
        assertFalse(page.text.contains("脚本"))
    }

    @Test
    fun prefersArticleThenMainThenWholeDocument() {
        val withArticle = """
            <body><nav>导航栏</nav><article><h1>文章标题</h1><p>第一段。</p><p>第二段。</p></article><main><p>主区域不应出现</p></main><footer>页脚</footer></body>
        """.trimIndent()
        val articlePage = PageExtractor.extract(utf8(withArticle), "text/html", url)
        assertEquals("文章标题\n第一段。\n第二段。", articlePage.text)
        assertFalse(articlePage.text.contains("导航栏"))
        assertFalse(articlePage.text.contains("主区域"))

        val withMain = """<body><header>页头</header><main><p>主体一</p><p>主体二</p></main><footer>页脚不应出现</footer></body>"""
        val mainPage = PageExtractor.extract(utf8(withMain), "text/html", url)
        assertEquals("主体一\n主体二", mainPage.text)
        assertFalse(mainPage.text.contains("页头"))

        val whole = """<body><div><p>全文一</p><p>全文二</p></div></body>"""
        assertEquals("全文一\n全文二", PageExtractor.extract(utf8(whole), "text/html", url).text)

        val emptyArticle = """<body><article>  </article><main><p>主区域生效</p></main></body>"""
        assertEquals("主区域生效", PageExtractor.extract(utf8(emptyArticle), "text/html", url).text)
    }

    @Test
    fun decodesNamedAndNumericEntitiesWithoutTurningTextIntoMarkup() {
        val html = """<p>&amp; &lt; &gt; &quot; &apos; &nbsp; &#123; &#x1F600; &#X41; &unknown; &lt;script&gt;alert(1)&lt;/script&gt;</p>"""
        val page = PageExtractor.extract(utf8(html), "text/html", url)
        assertEquals("& < > \" ' { 😀 A &unknown; <script>alert(1)</script>", page.text)
    }

    @Test
    fun collapsesInlineWhitespaceKeepsBlockLinesAndDropsBlankLines() {
        val html = "<p>Hello   world&nbsp;!</p>\n\n<p>Second\t line<br>next line</p>"
        val page = PageExtractor.extract(utf8(html), "text/html", url)
        assertEquals("Hello world !\nSecond line\nnext line", page.text)
    }

    @Test
    fun truncatesBodyTo5000CodePointsWithoutSplittingSurrogatePairs() {
        val longAscii = "<p>" + "b".repeat(6000) + "</p>"
        val asciiPage = PageExtractor.extract(utf8(longAscii), "text/html", url)
        assertEquals(5000, asciiPage.text.length)
        assertEquals("b".repeat(5000), asciiPage.text)

        val boundary = "a".repeat(4999) + "😀" + "tail"
        val page = PageExtractor.extract(utf8("<p>$boundary</p>"), "text/html", url)
        assertEquals(5000, page.text.codePointCount(0, page.text.length))
        assertEquals(5001, page.text.length)
        assertTrue(page.text.endsWith("😀"))
        assertFalse(page.text.contains("tail"))
    }

    @Test
    fun decodesGbkFromContentTypeMetaAndGbkAliases() {
        val gb18030 = Charset.forName("GB18030")
        val html = """<html><head><meta charset="gbk"><title>中文标题</title></head><body><p>中文正文，测试 GBK 解码。</p></body></html>"""
        val page = PageExtractor.extract(html.toByteArray(gb18030), null, url)
        assertEquals("中文标题", page.title)
        assertEquals("中文正文，测试 GBK 解码。", page.text)

        val headerOnly = """<html><head><title>中文标题</title></head><body><p>中文正文，测试 GBK 解码。</p></body></html>"""
        val headerPage = PageExtractor.extract(headerOnly.toByteArray(gb18030), "text/html; charset=GBK", url)
        assertEquals("中文标题", headerPage.title)
        assertEquals("中文正文，测试 GBK 解码。", headerPage.text)

        val gb18030Only = "汉字𠮷"
        assertEquals(gb18030Only, PageExtractor.decode(gb18030Only.toByteArray(gb18030), "text/plain; charset=gb2312"))
        assertEquals(gb18030Only, PageExtractor.decode(gb18030Only.toByteArray(gb18030), "text/plain; charset=GBK"))
        assertEquals(gb18030Only, PageExtractor.decode(gb18030Only.toByteArray(gb18030), "text/plain; charset=gb18030"))
    }

    @Test
    fun plainMarkdownAndJsonReturnRawTrimmedTextAndTruncateByCodePoints() {
        val raw = "  第一行\n第二行\t保留内部空白  \n\n"
        val plain = PageExtractor.extract(raw.toByteArray(Charsets.UTF_8), "text/plain; charset=utf-8", url)
        assertEquals("", plain.title)
        assertEquals("", plain.description)
        assertEquals("第一行\n第二行\t保留内部空白", plain.text)

        val markdown = PageExtractor.extract("# 标题\n\n正文".toByteArray(), "text/markdown", url)
        assertEquals("# 标题\n\n正文", markdown.text)

        val jsonText = """{"a": 1}"""
        val json = PageExtractor.extract(jsonText.toByteArray(), "application/json", url)
        assertEquals(jsonText, json.text)

        val boundary = "a".repeat(4999) + "😀" + "tail"
        val truncated = PageExtractor.extract(boundary.toByteArray(), "text/plain", url).text
        assertEquals(5000, truncated.codePointCount(0, truncated.length))
        assertEquals(5001, truncated.length)
        assertTrue(truncated.endsWith("😀"))
    }

    @Test
    fun decodePrioritizesBomOverContentTypeAndMetaCharset() {
        val gb18030 = Charset.forName("GB18030")
        val utf8Bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "中文 BOM".toByteArray(Charsets.UTF_8)
        assertEquals("中文 BOM", PageExtractor.decode(utf8Bom, "text/plain; charset=gbk"))

        val utf16le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "Hello 世界".toByteArray(Charset.forName("UTF-16LE"))
        assertEquals("Hello 世界", PageExtractor.decode(utf16le, "text/html; charset=gbk"))

        val utf16be = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + "Hello 世界".toByteArray(Charset.forName("UTF-16BE"))
        assertEquals("Hello 世界", PageExtractor.decode(utf16be, "text/html; charset=gbk"))

        val metaGbk = """<meta charset="gbk"><p>元数据声明编码</p>""".toByteArray(gb18030)
        val page = PageExtractor.extract(metaGbk, "text/html; charset=x-unknown-charset", url)
        assertEquals("元数据声明编码", page.text)

        assertEquals(
            "未知字符集回退 UTF-8",
            PageExtractor.decode("未知字符集回退 UTF-8".toByteArray(Charsets.UTF_8), "text/plain; charset=x-unknown-charset")
        )
    }

    @Test
    fun handlesMalformedHtmlWithoutThrowing() {
        val inputs = listOf(
            "<div><p>未闭合段落 <b>加粗 <span>嵌套",
            "<html><head><title>坏页面<body><p>正文<br>下一行",
            "<p>2 < 3 且 5 > 4</p>",
            "<<<>>>",
            "<article><p>文章未闭合",
            "<p>前文<!-- 未闭合注释 <p>隐藏",
            "<p>前文<script>alert(1)<p>后面",
            "<meta name=\"description\" content=\"未闭合",
            "</"
        )
        for (input in inputs) {
            val page = PageExtractor.extract(input.toByteArray(Charsets.UTF_8), "text/html", url)
            assertNotNull(page)
        }
        assertEquals("2 < 3 且 5 > 4", PageExtractor.extract("<p>2 < 3 且 5 > 4</p>".toByteArray(), "text/html", url).text)
        assertEquals("前文", PageExtractor.extract("<p>前文<!-- 未闭合注释 <p>隐藏".toByteArray(), "text/html", url).text)
        assertEquals("前文", PageExtractor.extract("<p>前文<script>alert(1)<p>后面".toByteArray(), "text/html", url).text)
        assertEquals("文章未闭合", PageExtractor.extract("<article><p>文章未闭合".toByteArray(), "text/html", url).text)
        assertEquals("正文\n下一行", PageExtractor.extract("<html><head><title>坏页面<body><p>正文<br>下一行".toByteArray(), "text/html", url).text)
    }
}
