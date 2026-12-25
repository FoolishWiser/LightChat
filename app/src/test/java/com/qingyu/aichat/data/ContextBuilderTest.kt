package com.qingyu.aichat.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextBuilderTest {

    private fun user(
        id: Long,
        text: String,
        createdAt: Long = id,
        status: String = Message.STATUS_DONE
    ): Message = Message(
        id = id,
        conversationId = "c1",
        role = Message.ROLE_USER,
        content = text,
        reasoning = "",
        status = status,
        error = null,
        createdAt = createdAt,
        updatedAt = createdAt,
        webSearch = false,
        searchQuery = null,
        searchState = Message.SEARCH_NONE,
        sources = emptyList()
    )

    private fun assistant(
        id: Long,
        text: String,
        createdAt: Long = id,
        status: String = Message.STATUS_DONE,
        reasoning: String = ""
    ): Message = Message(
        id = id,
        conversationId = "c1",
        role = Message.ROLE_ASSISTANT,
        content = text,
        reasoning = reasoning,
        status = status,
        error = null,
        createdAt = createdAt,
        updatedAt = createdAt,
        webSearch = false,
        searchQuery = null,
        searchState = Message.SEARCH_NONE,
        sources = emptyList()
    )

    private fun attachment(id: Long, messageId: Long, path: String): Attachment = Attachment(
        id = id,
        messageId = messageId,
        path = path,
        mime = "image/jpeg",
        width = 100,
        height = 100,
        size = 1024,
        createdAt = 0
    )

    // ---------- estimateTokens ----------

    @Test
    fun estimateTokensEmptyStringIsZero() {
        assertEquals(0, ContextBuilder.estimateTokens(""))
    }

    @Test
    fun estimateTokensAsciiQuarterPerCharRoundedUp() {
        assertEquals(1, ContextBuilder.estimateTokens("a"))
        assertEquals(1, ContextBuilder.estimateTokens("abcd"))
        assertEquals(2, ContextBuilder.estimateTokens("abcde"))
        assertEquals(8, ContextBuilder.estimateTokens("a".repeat(32)))
    }

    @Test
    fun estimateTokensCjkIsOnePerChar() {
        assertEquals(2, ContextBuilder.estimateTokens("中文"))
        assertEquals(10, ContextBuilder.estimateTokens("字".repeat(10)))
        assertEquals(3, ContextBuilder.estimateTokens("中文ab"))
        assertEquals(2, ContextBuilder.estimateTokens("a中"))
    }

    @Test
    fun estimateTokensOtherNonAsciiIsHalfPerCharRoundedUp() {
        assertEquals(1, ContextBuilder.estimateTokens("é"))
        assertEquals(1, ContextBuilder.estimateTokens("éé"))
        assertEquals(2, ContextBuilder.estimateTokens("ééé"))
        assertEquals(1, ContextBuilder.estimateTokens("😀"))
        assertEquals(2, ContextBuilder.estimateTokens("😀😀😀"))
    }

    @Test
    fun estimateTokensCjkPunctuationCountsAsCjk() {
        assertEquals(1, ContextBuilder.estimateTokens("，"))
        assertEquals(3, ContextBuilder.estimateTokens("你好，"))
    }

    // ---------- 基础过滤与排序 ----------

    @Test
    fun emptyHistoryReturnsEmptyList() {
        assertTrue(ContextBuilder.build(emptyList(), emptyMap(), supportsVision = true).isEmpty())
    }

    @Test
    fun skipsNonDoneAndEmptyAssistants() {
        val history = listOf(
            user(1, "q1"),
            assistant(2, "a1"),
            assistant(3, "streaming", status = Message.STATUS_STREAMING),
            assistant(4, "errored", status = Message.STATUS_ERROR),
            assistant(5, "cancelled", status = Message.STATUS_CANCELLED),
            assistant(6, "interrupted", status = Message.STATUS_INTERRUPTED),
            assistant(7, "   ", status = Message.STATUS_DONE),
            assistant(8, "", status = Message.STATUS_DONE),
            user(9, "q2")
        )
        val result = ContextBuilder.build(history, emptyMap(), supportsVision = false)
        assertEquals(listOf("user", "assistant", "user"), result.map { it.role })
        assertEquals(listOf("q1", "a1", "q2"), result.map { it.text })
    }

    @Test
    fun assistantSendsOnlyContentAndNoReasoning() {
        val history = listOf(
            user(1, "q1"),
            assistant(2, "final answer", reasoning = "secret chain of thought")
        )
        val result = ContextBuilder.build(history, emptyMap(), supportsVision = false)
        assertEquals(listOf("q1", "final answer"), result.map { it.text })
        assertTrue(result.none { it.text.contains("secret chain of thought") })
        assertTrue(result[1].imagePaths.isEmpty())
    }

    @Test
    fun outputIsSortedAscendingEvenWhenInputIsUnordered() {
        val history = listOf(
            assistant(2, "a1", createdAt = 200),
            user(3, "q2", createdAt = 300),
            user(1, "q1", createdAt = 100)
        )
        val result = ContextBuilder.build(history, emptyMap(), supportsVision = false)
        assertEquals(listOf("q1", "a1", "q2"), result.map { it.text })
        assertEquals(listOf("user", "assistant", "user"), result.map { it.role })
    }

    @Test
    fun sameTimestampOrderedByIdAscending() {
        val history = listOf(
            assistant(3, "a", createdAt = 100),
            user(2, "u", createdAt = 100),
            user(1, "z", createdAt = 100)
        )
        val result = ContextBuilder.build(history, emptyMap(), supportsVision = false)
        assertEquals(listOf("z", "u", "a"), result.map { it.text })
    }

    @Test
    fun retainsUserMessagesIncludingEmptyOnes() {
        val history = listOf(user(1, ""), user(2, "a"), assistant(3, "b"), user(4, "c"))
        val result = ContextBuilder.build(history, emptyMap(), supportsVision = false)
        assertEquals(listOf("", "a", "b", "c"), result.map { it.text })
    }

    @Test
    fun historyWithOnlyAssistantsStillWorks() {
        val history = listOf(assistant(1, "a1"), assistant(2, "a2"))
        val result = ContextBuilder.build(history, emptyMap(), supportsVision = false)
        assertEquals(listOf("a1", "a2"), result.map { it.text })
    }

    // ---------- 预算与当前消息 ----------

    @Test
    fun currentUserMessageIsAlwaysKeptEvenWhenOverBudget() {
        val history = listOf(
            user(1, "很长的历史".repeat(100)),
            assistant(2, "历史回答".repeat(100)),
            user(3, "现在的问题")
        )
        val result = ContextBuilder.build(
            history = history,
            attachments = emptyMap(),
            supportsVision = false,
            systemPromptTokens = 0,
            maxTokens = 10,
            reserveOutput = 0
        )
        assertEquals(listOf("现在的问题"), result.map { it.text })
    }

    @Test
    fun historyBudgetIsMaxTokensMinusReserveAndSystemPrompt() {
        val history = listOf(
            user(1, "旧"),
            assistant(2, "乙"),
            user(3, "丙"),
            assistant(4, "甲".repeat(68)),
            user(5, "现在")
        )
        // 预算 = 100 - 20 - 10 = 70；当前消息占 2，最近的 assistant 占 68，恰好 70。
        val exact = ContextBuilder.build(
            history = history,
            attachments = emptyMap(),
            supportsVision = false,
            systemPromptTokens = 10,
            maxTokens = 100,
            reserveOutput = 20
        )
        assertEquals(listOf("甲".repeat(68), "现在"), exact.map { it.text })

        // 预算降到 69 时，该 assistant 装不下；算法跳过它，继续往前装入更早的小消息（旧、乙、丙）。
        val tighter = ContextBuilder.build(
            history = history,
            attachments = emptyMap(),
            supportsVision = false,
            systemPromptTokens = 11,
            maxTokens = 100,
            reserveOutput = 20
        )
        assertEquals(listOf("旧", "乙", "丙", "现在"), tighter.map { it.text })
    }

    @Test
    fun systemPromptTokensReduceAvailableHistory() {
        val history = listOf(
            user(1, "旧"),
            assistant(2, "答".repeat(28)),
            user(3, "现在")
        )
        // 预算 = 100 - 20 - 50 = 30；当前占 2，assistant 占 28，恰好 30。
        val fits = ContextBuilder.build(history, emptyMap(), false, systemPromptTokens = 50, maxTokens = 100, reserveOutput = 20)
        assertEquals(listOf("答".repeat(28), "现在"), fits.map { it.text })

        // 预算 = 29 时 assistant 装不下，但更早的 1-token 用户消息可以装入。
        val dropped = ContextBuilder.build(history, emptyMap(), false, systemPromptTokens = 51, maxTokens = 100, reserveOutput = 20)
        assertEquals(listOf("旧", "现在"), dropped.map { it.text })
    }

    @Test
    fun newestMessagesArePreferredWhenBudgetIsLimited() {
        val history = (1..10).map { index ->
            val roleText = if (index % 2 == 1) "用户" else "回复"
            Message(
                id = index.toLong(),
                conversationId = "c1",
                role = if (index % 2 == 1) Message.ROLE_USER else Message.ROLE_ASSISTANT,
                content = roleText + "".padEnd(0) + "内容".repeat(5),
                reasoning = "",
                status = Message.STATUS_DONE,
                error = null,
                createdAt = index.toLong(),
                updatedAt = index.toLong(),
                webSearch = false,
                searchQuery = null,
                searchState = Message.SEARCH_NONE,
                sources = emptyList()
            )
        }
        // 每条消息 12 个汉字 = 12 tokens；预算 50，当前（第 10 条）占 12，剩余 38 只够再装 3 条（9、8、7）。
        val result = ContextBuilder.build(
            history = history,
            attachments = emptyMap(),
            supportsVision = false,
            systemPromptTokens = 0,
            maxTokens = 50,
            reserveOutput = 0
        )
        assertEquals(4, result.size)
        assertEquals(history[6].content, result[0].text)
        assertEquals(history[7].content, result[1].text)
        assertEquals(history[8].content, result[2].text)
        assertEquals(history[9].content, result[3].text)
        assertEquals(history.subList(6, 10).map { it.role }, result.map { it.role })
        assertEquals(history.subList(6, 10).map { it.content }, result.map { it.text })
    }

    @Test
    fun currentMessageIsTruncatedToMaxCurrentChars() {
        val longText = "字".repeat(25000)
        val result = ContextBuilder.build(listOf(user(1, longText)), emptyMap(), supportsVision = false)
        val text = result.single().text
        assertEquals(24000, text.length)
        assertEquals(24000, text.codePointCount(0, text.length))
        assertEquals("字".repeat(24000), text)
    }

    @Test
    fun currentMessageTruncationDoesNotSplitSurrogatePairs() {
        val text = "😀".repeat(24000) + "尾"
        val result = ContextBuilder.build(listOf(user(1, text)), emptyMap(), supportsVision = false)
        val truncated = result.single().text
        assertEquals("😀".repeat(24000), truncated)
        assertEquals(24000, truncated.codePointCount(0, truncated.length))
        assertEquals(48000, truncated.length)
    }

    @Test
    fun shortCurrentMessageIsNotTruncated() {
        val text = "字".repeat(24000)
        val result = ContextBuilder.build(listOf(user(1, text)), emptyMap(), supportsVision = false)
        assertEquals(text, result.single().text)
    }

    // ---------- 图片与视觉 ----------

    @Test
    fun nonVisionModelGetsNoImagesAndAllPlaceholders() {
        val history = listOf(user(1, "看看这张"), assistant(2, "好的"), user(3, "第二张"))
        val attachments = mapOf(
            1L to listOf(attachment(10, 1, "/img/a.jpg")),
            3L to listOf(attachment(11, 3, "/img/b.jpg"), attachment(12, 3, "/img/c.jpg"))
        )
        val result = ContextBuilder.build(history, attachments, supportsVision = false)
        assertEquals("看看这张\n[图片]", result[0].text)
        assertTrue(result[0].imagePaths.isEmpty())
        assertEquals("好的", result[1].text)
        assertTrue(result[1].imagePaths.isEmpty())
        assertEquals("第二张\n[图片]\n[图片]", result[2].text)
        assertTrue(result[2].imagePaths.isEmpty())
    }

    @Test
    fun visionModelKeepsImagesNewestFirstUpToMaxImages() {
        val history = listOf(user(1, "一"), user(2, "二"), user(3, "三"), user(4, "四"))
        val attachments = mapOf(
            1L to listOf(attachment(101, 1, "/1.jpg")),
            2L to listOf(attachment(102, 2, "/2a.jpg"), attachment(103, 2, "/2b.jpg")),
            3L to listOf(attachment(104, 3, "/3.jpg")),
            4L to listOf(attachment(105, 4, "/4.jpg"))
        )
        val result = ContextBuilder.build(history, attachments, supportsVision = true, maxImages = 2)
        assertEquals(4, result.size)
        // 最新两条（4、3）各保留 1 张；更早的 2（2 张）、1（1 张）全部退化为占位。
        assertTrue(result[0].imagePaths.isEmpty())
        assertEquals("一\n[图片]", result[0].text)
        assertTrue(result[1].imagePaths.isEmpty())
        assertEquals("二\n[图片]\n[图片]", result[1].text)
        assertEquals(listOf("/3.jpg"), result[2].imagePaths)
        assertEquals("三", result[2].text)
        assertEquals(listOf("/4.jpg"), result[3].imagePaths)
        assertEquals("四", result[3].text)
    }

    @Test
    fun visionImageBudgetSpillsToOlderMessages() {
        val history = listOf(user(1, "一"), user(2, "二"), user(3, "三"), user(4, "四"))
        val attachments = mapOf(
            1L to listOf(attachment(201, 1, "/1.jpg")),
            2L to listOf(attachment(202, 2, "/2a.jpg"), attachment(203, 2, "/2b.jpg")),
            4L to listOf(attachment(204, 4, "/4.jpg"))
        )
        val result = ContextBuilder.build(history, attachments, supportsVision = true, maxImages = 2)
        assertEquals(4, result.size)
        // 第 4 条保留 /4.jpg（剩余 1），第 3 条无图，第 2 条按顺序保留 /2a.jpg（剩余 0），第 1 条退化为占位。
        assertTrue(result[0].imagePaths.isEmpty())
        assertEquals("一\n[图片]", result[0].text)
        assertEquals(listOf("/2a.jpg"), result[1].imagePaths)
        assertEquals("二\n[图片]", result[1].text)
        assertEquals("三", result[2].text)
        assertEquals(listOf("/4.jpg"), result[3].imagePaths)
        assertEquals("四", result[3].text)
    }

    @Test
    fun visionModelKeepsAtMostMaxImagesWithinSingleMessage() {
        val history = listOf(user(1, ""))
        val attachments = mapOf(
            1L to listOf(attachment(1, 1, "/a.jpg"), attachment(2, 1, "/b.jpg"), attachment(3, 1, "/c.jpg"))
        )
        val result = ContextBuilder.build(history, attachments, supportsVision = true, maxImages = 2)
        assertEquals(listOf("/a.jpg", "/b.jpg"), result.single().imagePaths)
        // 文本为空时，未保留的 1 张图片生成占位，不带多余前导换行。
        assertEquals("[图片]", result.single().text)
    }

    @Test
    fun visionModelWithZeroMaxImagesFallsBackToPlaceholders() {
        val history = listOf(user(1, "看看"))
        val attachments = mapOf(1L to listOf(attachment(1, 1, "/a.jpg")))
        val result = ContextBuilder.build(history, attachments, supportsVision = true, maxImages = 0)
        assertTrue(result.single().imagePaths.isEmpty())
        assertEquals("看看\n[图片]", result.single().text)
    }

    @Test
    fun negativeMaxImagesIsTreatedAsZero() {
        val history = listOf(user(1, "看看"))
        val attachments = mapOf(1L to listOf(attachment(1, 1, "/a.jpg")))
        val result = ContextBuilder.build(history, attachments, supportsVision = true, maxImages = -1)
        assertTrue(result.single().imagePaths.isEmpty())
        assertEquals("看看\n[图片]", result.single().text)
    }

    @Test
    fun attachmentsOnAssistantMessagesAreIgnored() {
        val history = listOf(user(1, "q"), assistant(2, "a"))
        val attachments = mapOf(
            1L to listOf(attachment(8, 1, "/y.jpg")),
            2L to listOf(attachment(9, 2, "/x.jpg"))
        )
        val result = ContextBuilder.build(history, attachments, supportsVision = true, maxImages = 4)
        assertEquals(listOf("/y.jpg"), result[0].imagePaths)
        assertEquals("q", result[0].text)
        assertTrue(result[1].imagePaths.isEmpty())
        assertEquals("a", result[1].text)
    }

    @Test
    fun imagePlaceholdersCountTowardsBudget() {
        // 当前用户消息文本为空、带 10 张图：非视觉模型下占位约 10 * 3 = 30 tokens。
        val history = listOf(
            user(1, "旧"),
            assistant(2, "答".repeat(20)),
            user(3, "")
        )
        val attachments = mapOf(3L to (1..10).map { index -> attachment(index.toLong(), 3, "/$index.jpg") })
        // 预算 = 40：占位 10 个（首个 2 tokens + 9 个各 3 tokens = 29），只剩 11，装不下 20-token 的 assistant，但装得下 1-token 的旧用户消息。
        val result = ContextBuilder.build(
            history = history,
            attachments = attachments,
            supportsVision = false,
            systemPromptTokens = 0,
            maxTokens = 40,
            reserveOutput = 0
        )
        assertEquals(listOf("旧", "[图片]\n[图片]\n[图片]\n[图片]\n[图片]\n[图片]\n[图片]\n[图片]\n[图片]\n[图片]"), result.map { it.text })
    }

    @Test
    fun droppedOlderMessageDoesNotConsumeImageBudget() {
        // 更早的带图消息因预算被整条丢弃时，它的图片不应占用 maxImages 名额。
        val history = listOf(
            user(1, "旧".repeat(60)),
            user(2, "新")
        )
        val attachments = mapOf(
            1L to listOf(attachment(1, 1, "/old1.jpg"), attachment(2, 1, "/old2.jpg")),
            2L to listOf(attachment(3, 2, "/new.jpg"))
        )
        val result = ContextBuilder.build(
            history = history,
            attachments = attachments,
            supportsVision = true,
            systemPromptTokens = 0,
            maxTokens = 20,
            reserveOutput = 0,
            maxImages = 1
        )
        // 预算 20：当前消息“新”占 1（图片保留不产生占位），旧消息 60 tokens 装不下。
        assertEquals(1, result.size)
        assertEquals("新", result[0].text)
        assertEquals(listOf("/new.jpg"), result[0].imagePaths)
    }

    @Test
    fun retainedImagesCountTowardTokenBudget() {
        // 预算 1500：当前消息文本 2 + 图片 1000；旧用户消息文本 200 + 图片 1000 装不下，
        // 若图片不计 token，旧用户消息会错误地进入上下文。
        val history = listOf(user(1, "旧".repeat(200)), assistant(2, "旧答"), user(3, "现在"))
        val attachments = mapOf(
            1L to listOf(attachment(1, 1, "/old.jpg")),
            3L to listOf(attachment(2, 3, "/now.jpg"))
        )
        val result = ContextBuilder.build(
            history = history,
            attachments = attachments,
            supportsVision = true,
            systemPromptTokens = 0,
            maxTokens = 1500,
            reserveOutput = 0,
            maxImages = 2
        )
        assertEquals(listOf("旧答", "现在"), result.map { it.text })
        assertEquals(listOf("/now.jpg"), result.last().imagePaths)
    }

    @Test
    fun multipleImagesWithoutTextProducePlaceholdersWithoutLeadingNewline() {
        val history = listOf(user(1, ""))
        val attachments = mapOf(1L to listOf(attachment(1, 1, "/a.jpg"), attachment(2, 1, "/b.jpg")))
        val result = ContextBuilder.build(history, attachments, supportsVision = false)
        assertEquals("[图片]\n[图片]", result.single().text)
    }

    // ---------- 上下文条数上限 ----------

    @Test
    fun maxHistoryMessagesLimitsTotalIncludingCurrent() {
        val history = listOf(user(1, "u1"), assistant(2, "a1"), user(3, "u2"), assistant(4, "a2"), user(5, "u3"))
        val result = ContextBuilder.build(history, emptyMap(), supportsVision = false, maxHistoryMessages = 3)
        assertEquals(listOf("u2", "a2", "u3"), result.map { it.text })
        assertEquals(listOf(Message.ROLE_USER, Message.ROLE_ASSISTANT, Message.ROLE_USER), result.map { it.role })
    }

    @Test
    fun maxHistoryMessagesOneKeepsOnlyCurrentMessage() {
        val history = listOf(user(1, "u1"), assistant(2, "a1"), user(3, "u2"))
        val result = ContextBuilder.build(history, emptyMap(), supportsVision = false, maxHistoryMessages = 1)
        assertEquals(listOf("u2"), result.map { it.text })
    }

    @Test
    fun nonPositiveMaxHistoryMessagesMeansUnlimited() {
        val history = listOf(user(1, "u1"), assistant(2, "a1"), user(3, "u2"))
        assertEquals(3, ContextBuilder.build(history, emptyMap(), supportsVision = false, maxHistoryMessages = 0).size)
        assertEquals(3, ContextBuilder.build(history, emptyMap(), supportsVision = false, maxHistoryMessages = -1).size)
    }

    @Test
    fun maxHistoryMessagesStillRespectsTokenBudget() {
        val history = listOf(
            user(1, "旧".repeat(50)),
            assistant(2, "答".repeat(50)),
            user(3, "当前")
        )
        val result = ContextBuilder.build(
            history = history,
            attachments = emptyMap(),
            supportsVision = false,
            systemPromptTokens = 0,
            maxTokens = 10,
            reserveOutput = 0,
            maxHistoryMessages = 100
        )
        // 当前消息占 2 tokens；50 tokens 的 assistant 与旧 user 都装不下。
        assertEquals(listOf("当前"), result.map { it.text })
    }

    @Test
    fun maxHistoryMessagesSkipsFilteredMessagesWhenCounting() {
        val history = listOf(
            user(1, "u1"),
            assistant(2, "失败", status = Message.STATUS_ERROR),
            user(3, "u2"),
            assistant(4, "a2"),
            user(5, "u3")
        )
        val result = ContextBuilder.build(history, emptyMap(), supportsVision = false, maxHistoryMessages = 3)
        // 失败的 assistant 不进入候选、也不占条数：选中 u2、a2、u3。
        assertEquals(listOf("u2", "a2", "u3"), result.map { it.text })
    }

    @Test
    fun maxHistoryMessagesDropsOldImagesSoImagesFitWithinLimit() {
        val history = listOf(user(1, "旧"), assistant(2, "答"), user(3, "新"))
        val attachments = mapOf(
            1L to listOf(attachment(1, 1, "/old.jpg")),
            3L to listOf(attachment(2, 3, "/new.jpg"))
        )
        val result = ContextBuilder.build(
            history = history,
            attachments = attachments,
            supportsVision = true,
            maxImages = 1,
            maxHistoryMessages = 2
        )
        assertEquals(listOf("答", "新"), result.map { it.text })
        assertEquals(listOf("/new.jpg"), result.last().imagePaths)
        assertTrue(result.first().imagePaths.isEmpty())
    }
}
