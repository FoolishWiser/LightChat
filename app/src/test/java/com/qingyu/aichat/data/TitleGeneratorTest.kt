package com.qingyu.aichat.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TitleGeneratorTest {

    @Test
    fun normalTextIsKept() {
        assertEquals("你好世界", TitleGenerator.from("你好世界", hasImages = false))
        assertEquals("Hello world", TitleGenerator.from("Hello world", hasImages = false))
        assertEquals("Hello world", TitleGenerator.from("Hello world", hasImages = true))
    }

    @Test
    fun collapsesWhitespaceAndTrims() {
        assertEquals("hello world", TitleGenerator.from("  hello \n\t  world  ", hasImages = false))
        assertEquals("第一行 第二行", TitleGenerator.from("\n第一行\r\n\r\n第二行\t", hasImages = false))
        // 全角空格也按空白压缩为单个普通空格
        assertEquals("你好 世界", TitleGenerator.from("你好　世界", hasImages = false))
        // 不换行空格
        assertEquals("a b", TitleGenerator.from("a\u00A0b", hasImages = false))
    }

    @Test
    fun blankWithoutImagesFallsBackToNewConversation() {
        assertEquals("新对话", TitleGenerator.from("", hasImages = false))
        assertEquals("新对话", TitleGenerator.from("   \n\t ", hasImages = false))
        assertEquals("新对话", TitleGenerator.from("　　", hasImages = false))
    }

    @Test
    fun blankWithImagesFallsBackToImageConversation() {
        assertEquals("图片对话", TitleGenerator.from("", hasImages = true))
        assertEquals("图片对话", TitleGenerator.from("  \n ", hasImages = true))
        assertEquals("图片对话", TitleGenerator.from("　", hasImages = true))
    }

    @Test
    fun exactlyTwentyFourCodePointsIsNotTruncated() {
        val text = "字".repeat(24)
        assertEquals(text, TitleGenerator.from(text, hasImages = false))
        assertTrue(!TitleGenerator.from(text, hasImages = false).endsWith("…"))
    }

    @Test
    fun overTwentyFourCodePointsAddsEllipsis() {
        assertEquals("字".repeat(24) + "…", TitleGenerator.from("字".repeat(25), hasImages = false))
        assertEquals("a".repeat(24) + "…", TitleGenerator.from("a".repeat(100), hasImages = false))
        assertEquals("字".repeat(24) + "…", TitleGenerator.from("字".repeat(25), hasImages = true))
    }

    @Test
    fun truncatesByCodePointWithoutSplittingSurrogatePairs() {
        val emoji = "😀".repeat(30)
        val title = TitleGenerator.from(emoji, hasImages = false)
        assertEquals("😀".repeat(24) + "…", title)
        assertEquals(25, title.codePointCount(0, title.length))
        assertEquals(48 + 1, title.length)
        for (i in 0 until title.length - 1) {
            if (Character.isHighSurrogate(title[i])) {
                assertTrue(Character.isLowSurrogate(title[i + 1]))
            }
            assertTrue(!Character.isLowSurrogate(title[i]) || Character.isHighSurrogate(title[i - 1]))
        }
    }

    @Test
    fun mixedTextCountsCodePointsNotUtf16Units() {
        // 12 个汉字 + 12 个 emoji = 24 个码点（UTF-16 长度 36），不应截断
        val exactly24 = "字".repeat(12) + "😀".repeat(12)
        assertEquals(exactly24, TitleGenerator.from(exactly24, hasImages = false))
        // 再多一个码点就截断，且保留前 24 个码点
        val over = exactly24 + "尾"
        assertEquals(exactly24 + "…", TitleGenerator.from(over, hasImages = false))
    }

    @Test
    fun trailingWhitespaceBeforeEllipsisIsTrimmed() {
        val text = "a".repeat(23) + " " + "bbb"
        assertEquals("a".repeat(23) + "…", TitleGenerator.from(text, hasImages = false))
    }
}
