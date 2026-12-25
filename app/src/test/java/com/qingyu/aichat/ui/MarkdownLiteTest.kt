package com.qingyu.aichat.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [MarkdownLite] 的 JVM 单元测试：链接安全性、块级解析与行内解析。 */
class MarkdownLiteTest {

    // ------------------------------------------------------------ isSafeLink

    @Test fun safeLinksAcceptHttpAndHttpsOnly() {
        assertTrue(MarkdownLite.isSafeLink("http://example.com"))
        assertTrue(MarkdownLite.isSafeLink("https://example.com/a?b=1#c"))
        assertTrue(MarkdownLite.isSafeLink("HTTPS://Example.COM/Path"))
        assertTrue(MarkdownLite.isSafeLink("  https://example.com  "))
    }

    @Test fun unsafeLinksAreRejected() {
        assertFalse(MarkdownLite.isSafeLink("javascript:alert(1)"))
        assertFalse(MarkdownLite.isSafeLink("file:///etc/passwd"))
        assertFalse(MarkdownLite.isSafeLink("content://com.example/secret"))
        assertFalse(MarkdownLite.isSafeLink("data:text/html,<script>alert(1)</script>"))
        assertFalse(MarkdownLite.isSafeLink("ftp://example.com"))
        assertFalse(MarkdownLite.isSafeLink("mailto:a@b.com"))
        assertFalse(MarkdownLite.isSafeLink("//example.com"))
        assertFalse(MarkdownLite.isSafeLink("example.com"))
        assertFalse(MarkdownLite.isSafeLink(""))
        assertFalse(MarkdownLite.isSafeLink("https"))
        assertFalse(MarkdownLite.isSafeLink(":https"))
    }

    // ------------------------------------------------------------ blocks

    @Test fun emptyMarkdownParsesToNoBlocks() {
        assertTrue(MarkdownLite.parse("").isEmpty())
        assertTrue(MarkdownLite.parse("   \n\n\t\n").isEmpty())
    }

    @Test fun paragraphsAreSeparatedByBlankLines() {
        val blocks = MarkdownLite.parse("first line\nsecond line\n\nnext paragraph")
        assertEquals(2, blocks.size)
        val first = blocks[0] as MdBlock.Paragraph
        assertEquals(listOf(MdSpan("first line\nsecond line")), first.spans)
        val second = blocks[1] as MdBlock.Paragraph
        assertEquals(listOf(MdSpan("next paragraph")), second.spans)
    }

    @Test fun headingsHaveLevelAndTrimmedContent() {
        val blocks = MarkdownLite.parse("# One\n### Three ###\n####### too many\n#nospace")
        assertEquals(3, blocks.size)
        val h1 = blocks[0] as MdBlock.Heading
        assertEquals(1, h1.level)
        assertEquals(listOf(MdSpan("One")), h1.spans)
        val h3 = blocks[1] as MdBlock.Heading
        assertEquals(3, h3.level)
        assertEquals(listOf(MdSpan("Three")), h3.spans)
        val rest = blocks[2] as MdBlock.Paragraph
        assertEquals(listOf(MdSpan("####### too many\n#nospace")), rest.spans)
    }

    @Test fun headingInlineFormattingIsParsed() {
        val heading = MarkdownLite.parse("## Title with **bold**")[0] as MdBlock.Heading
        assertEquals(2, heading.level)
        assertEquals(listOf(MdSpan("Title with "), MdSpan("bold", bold = true)), heading.spans)
    }

    @Test fun fencedCodeBlockKeepsRawContent() {
        val markdown = "```kotlin\nval x = 1\n**not bold**\n\nval y = 2\n```\nafter"
        val blocks = MarkdownLite.parse(markdown)
        assertEquals(2, blocks.size)
        val code = blocks[0] as MdBlock.CodeBlock
        assertEquals("kotlin", code.language)
        assertEquals("val x = 1\n**not bold**\n\nval y = 2", code.code)
        assertEquals(listOf(MdSpan("after")), (blocks[1] as MdBlock.Paragraph).spans)
    }

    @Test fun unterminatedFenceStillProducesCodeBlock() {
        val blocks = MarkdownLite.parse("```\nline 1\nline 2")
        assertEquals(1, blocks.size)
        val code = blocks[0] as MdBlock.CodeBlock
        assertEquals("", code.language)
        assertEquals("line 1\nline 2", code.code)
    }

    @Test fun inlineBackticksInsideCodeFenceDoNotCloseIt() {
        val blocks = MarkdownLite.parse("```\na ``` b\n```")
        assertEquals(1, blocks.size)
        assertEquals("a ``` b", (blocks[0] as MdBlock.CodeBlock).code)
    }

    @Test fun quotesMergeConsecutiveLines() {
        val blocks = MarkdownLite.parse("> quoted **one**\n> second\n\nplain")
        assertEquals(2, blocks.size)
        val quote = blocks[0] as MdBlock.Quote
        assertEquals(listOf(MdSpan("quoted "), MdSpan("one", bold = true), MdSpan("\nsecond")), quote.spans)
        assertTrue(blocks[1] is MdBlock.Paragraph)
    }

    @Test fun unorderedListSupportsDashStarPlus() {
        val blocks = MarkdownLite.parse("- dash\n* star\n+ plus\n-not a list")
        assertEquals(4, blocks.size)
        val dash = blocks[0] as MdBlock.ListItem
        assertFalse(dash.ordered)
        assertEquals(0, dash.number)
        assertEquals(listOf(MdSpan("dash")), dash.spans)
        assertEquals(listOf(MdSpan("star")), (blocks[1] as MdBlock.ListItem).spans)
        assertEquals(listOf(MdSpan("plus")), (blocks[2] as MdBlock.ListItem).spans)
        assertTrue(blocks[3] is MdBlock.Paragraph)
    }

    @Test fun orderedListKeepsNumber() {
        val blocks = MarkdownLite.parse("1. first\n12) twelfth\n1.no-space\n3.5 not list")
        assertEquals(3, blocks.size)
        val first = blocks[0] as MdBlock.ListItem
        assertTrue(first.ordered)
        assertEquals(1, first.number)
        val twelfth = blocks[1] as MdBlock.ListItem
        assertTrue(twelfth.ordered)
        assertEquals(12, twelfth.number)
        assertEquals(listOf(MdSpan("twelfth")), twelfth.spans)
        val rest = blocks[2] as MdBlock.Paragraph
        assertEquals(listOf(MdSpan("1.no-space\n3.5 not list")), rest.spans)
    }

    @Test fun crlfLineEndingsAreNormalized() {
        val blocks = MarkdownLite.parse("line1\r\nline2\r\n\r\n# title\r\n")
        assertEquals(2, blocks.size)
        assertEquals(listOf(MdSpan("line1\nline2")), (blocks[0] as MdBlock.Paragraph).spans)
        assertEquals(1, (blocks[1] as MdBlock.Heading).level)
    }

    @Test fun mixedBlocksKeepOrder() {
        val markdown = "# H\n\npara\n\n- item\n\n> quote\n\n```\ncode\n```"
        val blocks = MarkdownLite.parse(markdown)
        assertEquals(5, blocks.size)
        assertTrue(blocks[0] is MdBlock.Heading)
        assertTrue(blocks[1] is MdBlock.Paragraph)
        assertTrue(blocks[2] is MdBlock.ListItem)
        assertTrue(blocks[3] is MdBlock.Quote)
        assertTrue(blocks[4] is MdBlock.CodeBlock)
    }

    // ------------------------------------------------------------ inline spans

    @Test fun plainTextIsSingleSpan() {
        assertEquals(listOf(MdSpan("hello world")), MarkdownLite.parseInline("hello world"))
        assertTrue(MarkdownLite.parseInline("plain").single().isPlain)
    }

    @Test fun boldItalicAndBoldItalic() {
        assertEquals(
            listOf(
                MdSpan("b", bold = true), MdSpan(" "),
                MdSpan("i", italic = true), MdSpan(" "),
                MdSpan("bi", bold = true, italic = true)
            ),
            MarkdownLite.parseInline("**b** *i* ***bi***")
        )
        assertEquals(listOf(MdSpan("under", bold = true)), MarkdownLite.parseInline("__under__"))
        assertEquals(listOf(MdSpan("it", italic = true)), MarkdownLite.parseInline("_it_"))
    }

    @Test fun nestedFormattingCombinesFlags() {
        val spans = MarkdownLite.parseInline("*a **b** c*")
        assertEquals(
            listOf(MdSpan("a ", italic = true), MdSpan("b", bold = true, italic = true), MdSpan(" c", italic = true)),
            spans
        )
    }

    @Test fun underscoresInsideWordsStayLiteral() {
        assertEquals(listOf(MdSpan("snake_case_name")), MarkdownLite.parseInline("snake_case_name"))
        assertEquals(listOf(MdSpan("_a_b")), MarkdownLite.parseInline("_a_b"))
    }

    @Test fun unclosedMarkersStayLiteral() {
        assertEquals(listOf(MdSpan("**unclosed")), MarkdownLite.parseInline("**unclosed"))
        assertEquals(listOf(MdSpan("*unclosed")), MarkdownLite.parseInline("*unclosed"))
        assertEquals(listOf(MdSpan("a * b")), MarkdownLite.parseInline("a * b"))
        assertEquals(listOf(MdSpan("`unclosed")), MarkdownLite.parseInline("`unclosed"))
        assertEquals(listOf(MdSpan("****")), MarkdownLite.parseInline("****"))
    }

    @Test fun inlineCodeIsNotFormattedFurther() {
        assertEquals(listOf(MdSpan("**x**", code = true)), MarkdownLite.parseInline("`**x**`"))
        assertEquals(
            listOf(MdSpan("run "), MdSpan("a_b", code = true), MdSpan(" now")),
            MarkdownLite.parseInline("run `a_b` now")
        )
    }

    @Test fun backslashEscapesMarkdownCharacters() {
        assertEquals(listOf(MdSpan("*not italic*")), MarkdownLite.parseInline("\\*not italic\\*"))
        assertEquals(listOf(MdSpan("a_b")), MarkdownLite.parseInline("a\\_b"))
        assertEquals(listOf(MdSpan("\\")), MarkdownLite.parseInline("\\\\"))
        assertEquals(listOf(MdSpan("\\q")), MarkdownLite.parseInline("\\q"))
    }

    @Test fun safeLinksBecomeClickableSpans() {
        val spans = MarkdownLite.parseInline("see [docs](https://example.com/a?b=1#c) now")
        assertEquals(
            listOf(MdSpan("see "), MdSpan("docs", link = "https://example.com/a?b=1#c"), MdSpan(" now")),
            spans
        )
    }

    @Test fun linkLabelSupportsFormatting() {
        val spans = MarkdownLite.parseInline("[**bold** link](https://example.com)")
        assertEquals(
            listOf(
                MdSpan("bold", bold = true, link = "https://example.com"),
                MdSpan(" link", link = "https://example.com")
            ),
            spans
        )
    }

    @Test fun unsafeLinkKeepsLabelAsPlainText() {
        assertEquals(
            listOf(MdSpan("click here")),
            MarkdownLite.parseInline("click [here](javascript:alert(1))")
        )
        assertEquals(listOf(MdSpan("x")), MarkdownLite.parseInline("[x](file:///etc/passwd)"))
        assertEquals(listOf(MdSpan("x")), MarkdownLite.parseInline("[x](ftp://example.com)"))
    }

    @Test fun linkDestinationSupportsAngleBracketsAndOptionalTitle() {
        assertEquals(
            listOf(MdSpan("spaced", link = "https://example.com/a b")),
            MarkdownLite.parseInline("[spaced](<https://example.com/a b>)")
        )
        assertEquals(
            listOf(MdSpan("titled", link = "https://example.com/x")),
            MarkdownLite.parseInline("[titled](https://example.com/x \"title\")")
        )
    }

    @Test fun malformedLinksStayLiteral() {
        assertEquals(listOf(MdSpan("[label]")), MarkdownLite.parseInline("[label]"))
        assertEquals(listOf(MdSpan("[label](https://example.com")), MarkdownLite.parseInline("[label](https://example.com"))
        assertEquals(listOf(MdSpan("[](https://example.com)")), MarkdownLite.parseInline("[](https://example.com)"))
        assertEquals(listOf(MdSpan("a", link = "https://example.com"), MdSpan(" tail")), MarkdownLite.parseInline("[a](https://example.com) tail"))
    }

    @Test fun unparsedHtmlIsKeptAsLiteralText() {
        assertEquals(listOf(MdSpan("<b>bold</b>")), MarkdownLite.parseInline("<b>bold</b>"))
        assertEquals(listOf(MdSpan("<script>alert(1)</script>")), MarkdownLite.parseInline("<script>alert(1)</script>"))
    }

    @Test fun blockInlineFormattingUsesInlineParser() {
        val item = MarkdownLite.parse("- **done** with `code`")[0] as MdBlock.ListItem
        assertEquals(
            listOf(MdSpan("done", bold = true), MdSpan(" with "), MdSpan("code", code = true)),
            item.spans
        )
    }


    // ------------------------------------------------------------ math

    @Test fun blockDoubleDollarMathIsRecognized() {
        val blocks = MarkdownLite.parse("$$\n\\frac{1}{2}\n$$")
        assertEquals(listOf<MdBlock>(MdBlock.MathBlock("\\frac{1}{2}", display = true)), blocks)
    }

    @Test fun blockBracketMathIsRecognized() {
        val blocks = MarkdownLite.parse("\\[ a^2 + b^2 = c^2 \\]")
        assertEquals(listOf<MdBlock>(MdBlock.MathBlock("a^2 + b^2 = c^2", display = true)), blocks)
    }

    @Test fun blockEnvironmentMathSpansLines() {
        val input = """
\begin{align*}
x &= 1 \\
y &= 2
\end{align*}
""".trimIndent()
        val blocks = MarkdownLite.parse(input)
        assertEquals(listOf<MdBlock>(MdBlock.MathBlock(input, display = true)), blocks)
    }

    @Test fun starredBlockEnvironmentIsRecognized() {
        val latex = "\\begin{equation*}\nx = 1\n\\end{equation*}"
        assertEquals(listOf<MdBlock>(MdBlock.MathBlock(latex, display = true)), MarkdownLite.parse(latex))
    }

    @Test fun inlineDollarMathProducesMathSpan() {
        assertEquals(
            listOf(MdSpan("面积 "), MdSpan("\\pi r^2", math = true), MdSpan(" 单位")),
            MarkdownLite.parseInline("面积 $\\pi r^2$ 单位")
        )
    }

    @Test fun inlineDisplayDollarMathProducesDisplaySpan() {
        assertEquals(
            listOf(MdSpan("前 "), MdSpan("x^2", math = true, displayMath = true), MdSpan(" 后")),
            MarkdownLite.parseInline("前 \$\$x^2\$\$ 后")
        )
    }

    @Test fun inlineParenAndBracketMathAreRecognized() {
        assertEquals(
            listOf(
                MdSpan("设 "),
                MdSpan("x > 0", math = true),
                MdSpan("，则 "),
                MdSpan("x^2", math = true, displayMath = true),
                MdSpan(" 成立")
            ),
            MarkdownLite.parseInline("设 \\(x > 0\\)，则 \\[x^2\\] 成立")
        )
    }

    @Test fun inlineEnvironmentMathProducesSingleSpan() {
        val latex = """\begin{pmatrix}1 & 2\\3 & 4\end{pmatrix}"""
        assertEquals(
            listOf(MdSpan(latex, math = true, displayMath = true)),
            MarkdownLite.parseInline(latex)
        )
        val mathEnv = """\begin{math}x+y\end{math}"""
        assertEquals(
            listOf(MdSpan(mathEnv, math = true, displayMath = false)),
            MarkdownLite.parseInline(mathEnv)
        )
    }

    @Test fun mathInsideCodeIsNotParsed() {
        val spans = MarkdownLite.parseInline("`\$x\$` 和 `\$\$y\$\$`")
        assertEquals(
            listOf(MdSpan("\$x\$", code = true), MdSpan(" 和 "), MdSpan("\$\$y\$\$", code = true)),
            spans
        )
        val block = MarkdownLite.parse("```\n$$\nx\n$$\n```").single() as MdBlock.CodeBlock
        assertEquals("$$\nx\n$$", block.code)
    }

    @Test fun escapedDollarStaysLiteral() {
        assertEquals(listOf(MdSpan("价格 $5 元")), MarkdownLite.parseInline("价格 \$5 元"))
    }

    @Test fun currencyAmountsAreNotMistakenForMath() {
        assertEquals(listOf(MdSpan("花了 $5 和 $10 元")), MarkdownLite.parseInline("花了 $5 和 $10 元"))
        val mixed = "价格 " + '$' + "5，公式 " + '$' + "x" + '$'
        assertEquals(
            listOf(MdSpan("价格 $5，公式 "), MdSpan("x", math = true)),
            MarkdownLite.parseInline(mixed)
        )
    }

    @Test fun unclosedMathStaysLiteral() {
        assertEquals(listOf(MdSpan("\$x + y")), MarkdownLite.parseInline("\$x + y"))
        val blocks = MarkdownLite.parse("$$\nnot closed")
        assertEquals(1, blocks.size)
        assertEquals(listOf(MdSpan("$$\nnot closed")), (blocks[0] as MdBlock.Paragraph).spans)
    }

    @Test fun adjacentMathSpansAreNotMerged() {
        val text = "\$x\$\$y\$"
        assertEquals(
            listOf(MdSpan("x", math = true), MdSpan("y", math = true)),
            MarkdownLite.parseInline(text)
        )
    }

    @Test fun blockMathWithTrailingTextFallsBackToInlineSpans() {
        val blocks = MarkdownLite.parse("\$\$x\$\$ tail")
        assertEquals(
            listOf(MdSpan("x", math = true, displayMath = true), MdSpan(" tail")),
            (blocks[0] as MdBlock.Paragraph).spans
        )
    }

    @Test fun trailingSpacesAreTrimmedInBlocks() {
        val blocks = MarkdownLite.parse("text   \n\n```\ncode   \n```")
        assertEquals(listOf(MdSpan("text")), (blocks[0] as MdBlock.Paragraph).spans)
        assertEquals("code", (blocks[1] as MdBlock.CodeBlock).code)
    }
}
