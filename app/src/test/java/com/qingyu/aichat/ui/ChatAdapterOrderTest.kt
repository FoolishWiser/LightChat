package com.qingyu.aichat.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.qingyu.aichat.R
import com.qingyu.aichat.data.Message
import com.qingyu.aichat.data.MessageUi
import com.qingyu.aichat.data.SearchSource
import com.qingyu.aichat.data.ToolStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** 消息行回归：思考、搜索过程、参考来源必须排在最终回答之前，流式重绑不能改变该顺序。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatAdapterOrderTest {

    private val context: Context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_Qingyu)
    private val callbacks = object : ChatAdapter.Callbacks {
        override fun onCopy(message: Message) = Unit
        override fun onRetry(message: Message) = Unit
        override fun onRegenerate(message: Message) = Unit
        override fun onOpenSource(source: SearchSource) = Unit
        override fun onOpenImage(path: String) = Unit
        override fun onImageLoadFailed() = Unit
    }

    @Test
    fun streamingAnswerAppearsAfterReasoningToolStepsAndSources() {
        val (adapter, holder) = bind(
            assistant(
                content = "根据搜索到的资料，答案是 42。",
                reasoning = "需要先查询最新资料，再给出结论。",
                steps = listOf(
                    ToolStep(ToolStep.KIND_SEARCH, "LightChat 最新版本", state = ToolStep.STATE_DONE, resultCount = 3)
                ),
                sources = listOf(source()),
                status = Message.STATUS_STREAMING
            )
        )
        layout(holder)

        assertEquals(
            listOf(
                R.id.reasoning_panel,
                R.id.tool_steps_container,
                R.id.search_status_row,
                R.id.sources_container,
                R.id.assistant_text,
                R.id.error_banner,
                R.id.assistant_status,
                R.id.action_row
            ),
            childIds(holder)
        )
        val reasoning = view(holder, R.id.reasoning_panel)
        val steps = view(holder, R.id.tool_steps_container)
        val sources = view(holder, R.id.sources_container)
        val answer = answer(holder)
        assertTrue(reasoning.isVisible)
        assertTrue(steps.isVisible)
        assertTrue(sources.isVisible)
        assertTrue(answer.isVisible)
        assertFalse(view(holder, R.id.search_status_row).isVisible)
        assertFalse(view(holder, R.id.action_row).isVisible)
        assertEquals("根据搜索到的资料，答案是 42。", answer.text.toString())
        assertTrue("工具步骤应在思考面板下方", steps.top >= reasoning.bottom)
        assertTrue("参考来源应在工具步骤下方", sources.top >= steps.bottom)
        assertTrue("最终正文应在参考来源下方", answer.top >= sources.bottom)
        assertEquals(gap(), (answer.layoutParams as LinearLayout.LayoutParams).topMargin)
    }

    @Test
    fun longerStreamingAnswerStaysBelowEvidenceWhenLastRowIsUpdated() {
        val steps = listOf(
            ToolStep(ToolStep.KIND_SEARCH, "Android 流式布局", state = ToolStep.STATE_DONE, resultCount = 2)
        )
        val sources = listOf(source())
        val first = assistant(
            content = "正在根据资料整理答案",
            reasoning = "先检索资料。",
            steps = steps,
            sources = sources
        )
        val (adapter, holder) = bind(first)
        layout(holder)
        val sourcesTop = view(holder, R.id.sources_container).top
        val firstBottom = answer(holder).bottom

        val longer = first.copy(
            content = "正在根据资料整理答案。\n\n" + "这是搜索完成后继续追加的最终回答内容。".repeat(12),
            updatedAt = first.updatedAt + 500
        )
        adapter.updateLast(MessageUi(longer))
        adapter.onBindViewHolder(holder, 0)
        layout(holder)

        val answer = answer(holder)
        assertTrue(answer.isVisible)
        assertTrue(answer.text.toString().endsWith("。"))
        assertTrue("过程区的位置不应随正文追加而移动", view(holder, R.id.sources_container).top == sourcesTop)
        assertTrue("最终正文应在参考来源下方继续增长", answer.top >= view(holder, R.id.sources_container).bottom)
        assertTrue("追加回答后正文占用高度应继续增长", answer.bottom > firstBottom)
        assertTrue("回答变长后仍完整位于过程区之后", answer.top >= view(holder, R.id.tool_steps_container).bottom)
        assertFalse(view(holder, R.id.action_row).isVisible)
    }

    @Test
    fun answerWaitsBelowSearchPlaceholderWhileSearchIsStillRunning() {
        val searching = assistant(content = "正在等待检索结果的回答草稿。", reasoning = "先联网查一下。").copy(
            searchQuery = "Android 流式回复布局",
            searchState = Message.SEARCH_SEARCHING
        )
        val (_, holder) = bind(searching)
        layout(holder)

        val status = view(holder, R.id.search_status_row)
        val answer = answer(holder)
        assertTrue(status.isVisible)
        assertTrue(answer.isVisible)
        assertTrue("搜索进行中时正文也必须在搜索状态下方", answer.top >= status.bottom)
        assertTrue("搜索状态应在思考面板下方", status.top >= view(holder, R.id.reasoning_panel).bottom)
        assertEquals(gap(), (answer.layoutParams as LinearLayout.LayoutParams).topMargin)
    }

    @Test
    fun completedAnswerAndActionsComeAfterSources() {
        val (_, holder) = bind(
            assistant(
                content = "**结论：** LightChat 采用 Gitee 主源、GitHub 镜像回退。",
                reasoning = "对比两类更新地址。",
                steps = listOf(
                    ToolStep(ToolStep.KIND_FETCH, "https://gitee.com/FoolishWiser/LightChat", title = "轻语 LightChat", state = ToolStep.STATE_DONE)
                ),
                sources = listOf(source()),
                status = Message.STATUS_DONE
            )
        )
        layout(holder)

        val sources = view(holder, R.id.sources_container)
        val answer = answer(holder)
        val actions = view(holder, R.id.action_row)
        assertTrue(sources.isVisible)
        assertTrue(answer.isVisible)
        assertTrue(actions.isVisible)
        assertTrue("Markdown 回答也应在来源之后", answer.top >= sources.bottom)
        assertTrue("复制与重新生成操作应位于回答之后", actions.top >= answer.bottom)
        assertTrue((view(holder, R.id.btn_copy) as View).isVisible)
        assertTrue(answer.text.toString().contains("结论"))
    }

    @Test
    fun legacyPreSearchSourcesComeBeforeAnswerWithoutToolSteps() {
        val (_, holder) = bind(
            assistant(
                content = "旧版预搜索路径的回答。",
                steps = emptyList(),
                sources = listOf(source()),
                status = Message.STATUS_DONE
            )
        )
        layout(holder)

        val steps = view(holder, R.id.tool_steps_container)
        val sources = view(holder, R.id.sources_container)
        val answer = answer(holder)
        assertFalse(steps.isVisible)
        assertTrue(sources.isVisible)
        assertTrue(answer.isVisible)
        assertTrue("预搜索来源也应先于回答", sources.top >= steps.bottom && answer.top >= sources.bottom)
        assertEquals(gap(), (answer.layoutParams as LinearLayout.LayoutParams).topMargin)
    }

    @Test
    fun plainAnswerKeepsOriginalSpacingWhenThereIsNoSearchActivity() {
        val (_, holder) = bind(assistant(content = "普通回答。", status = Message.STATUS_STREAMING))
        layout(holder)

        val answer = answer(holder)
        assertTrue(answer.isVisible)
        assertFalse(view(holder, R.id.reasoning_panel).isVisible)
        assertFalse(view(holder, R.id.tool_steps_container).isVisible)
        assertFalse(view(holder, R.id.search_status_row).isVisible)
        assertFalse(view(holder, R.id.sources_container).isVisible)
        assertEquals(0, (answer.layoutParams as LinearLayout.LayoutParams).topMargin)
    }

    private fun bind(message: Message): Pair<ChatAdapter, RecyclerView.ViewHolder> {
        val adapter = ChatAdapter(callbacks)
        adapter.submit(listOf(ChatAdapter.Row(MessageUi(message), isLast = true)))
        val holder = adapter.onCreateViewHolder(FrameLayout(context), adapter.getItemViewType(0))
        adapter.onBindViewHolder(holder, 0)
        return adapter to holder
    }

    private fun layout(holder: RecyclerView.ViewHolder) {
        val root = holder.itemView
        val width = (360 * context.resources.displayMetrics.density).toInt()
        root.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
    }

    private fun view(holder: RecyclerView.ViewHolder, id: Int): View = holder.itemView.findViewById(id)

    private fun answer(holder: RecyclerView.ViewHolder): TextView = view(holder, R.id.assistant_text) as TextView

    private fun childIds(holder: RecyclerView.ViewHolder): List<Int> {
        val column = view(holder, R.id.assistant_column) as ViewGroup
        return (0 until column.childCount).map { column.getChildAt(it).id }
    }

    private fun gap(): Int = context.resources.getDimensionPixelSize(R.dimen.message_vertical_gap)

    private fun source(): SearchSource = SearchSource(
        title = "LightChat 开源仓库",
        url = "https://example.org/lightchat",
        snippet = "轻语是一款本地优先的 Android AI 聊天客户端。",
        engine = "示例来源"
    )

    private fun assistant(
        content: String,
        reasoning: String = "",
        steps: List<ToolStep> = emptyList(),
        sources: List<SearchSource> = emptyList(),
        status: String = Message.STATUS_STREAMING
    ): Message = Message(
        id = 1L,
        conversationId = "conversation-1",
        role = Message.ROLE_ASSISTANT,
        content = content,
        reasoning = reasoning,
        status = status,
        error = null,
        createdAt = 1_000L,
        updatedAt = 5_000L,
        webSearch = sources.isNotEmpty(),
        searchQuery = null,
        searchState = if (sources.isEmpty()) Message.SEARCH_NONE else Message.SEARCH_DONE,
        sources = sources,
        toolSteps = steps
    )
}
