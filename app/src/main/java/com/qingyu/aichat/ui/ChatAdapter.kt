package com.qingyu.aichat.ui

import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.qingyu.aichat.R
import com.qingyu.aichat.data.Message
import com.qingyu.aichat.data.MessageUi
import com.qingyu.aichat.data.SearchSource
import com.qingyu.aichat.data.ToolStep
import com.qingyu.aichat.databinding.ItemMessageAssistantBinding
import com.qingyu.aichat.databinding.ItemMessageUserBinding
import com.qingyu.aichat.databinding.ItemSourceCardBinding
import com.qingyu.aichat.databinding.ItemToolStepBinding

/** 聊天消息列表：用户气泡与附件缩略图、助手推理折叠 / Markdown / 搜索状态 / 来源 / 错误 / 操作行。 */
class ChatAdapter(private val callbacks: Callbacks) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    interface Callbacks {
        fun onCopy(message: Message)
        fun onRetry(message: Message)
        fun onRegenerate(message: Message)
        fun onOpenSource(source: SearchSource)
        fun onOpenImage(path: String)
        fun onImageLoadFailed()
    }

    data class Row(val ui: MessageUi, val isLast: Boolean)

    private var rows: List<Row> = emptyList()
    private val expandedReasoning = HashSet<Long>()
    private val expandedSources = HashSet<String>()
    private val expandedSourceSections = HashSet<Long>()

    init {
        setHasStableIds(true)
    }

    /** 流式增量：只替换并重绑最后一行，避免整表 DiffUtil。 */
    fun updateLast(ui: MessageUi) {
        val index = rows.lastIndex
        if (index < 0) return
        val old = rows[index]
        if (old.ui == ui) return
        val newRows = rows.toMutableList()
        newRows[index] = Row(ui, old.isLast)
        rows = newRows
        notifyItemChanged(index)
    }

    fun submit(newRows: List<Row>) {
        val oldRows = rows
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldRows.size
            override fun getNewListSize(): Int = newRows.size
            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                val old = oldRows[oldItemPosition].ui.message
                val new = newRows[newItemPosition].ui.message
                return old.id == new.id && old.role == new.role
            }
            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                val old = oldRows[oldItemPosition]
                val new = newRows[newItemPosition]
                return old.ui == new.ui && old.isLast == new.isLast
            }
        }, false)
        rows = newRows
        diff.dispatchUpdatesTo(this)
    }

    fun toggleReasoning(messageId: Long) {
        if (!expandedReasoning.remove(messageId)) expandedReasoning.add(messageId)
        val index = rows.indexOfFirst { it.ui.message.id == messageId }
        if (index >= 0) notifyItemChanged(index)
    }

    /** 展开/收起某条消息的单个来源摘要（默认收起）。 */
    fun toggleSource(messageId: Long, index: Int) {
        val key = sourceKey(messageId, index)
        if (!expandedSources.remove(key)) expandedSources.add(key)
        val position = rows.indexOfFirst { it.ui.message.id == messageId }
        if (position >= 0) notifyItemChanged(position)
    }

    /** 展开/收起某条消息的整个参考来源区块（默认收起为一行标题）。 */
    fun toggleSourcesSection(messageId: Long) {
        if (!expandedSourceSections.remove(messageId)) expandedSourceSections.add(messageId)
        val position = rows.indexOfFirst { it.ui.message.id == messageId }
        if (position >= 0) notifyItemChanged(position)
    }

    fun clearExpanded() {
        if (expandedReasoning.isEmpty() && expandedSources.isEmpty() && expandedSourceSections.isEmpty()) return
        expandedReasoning.clear()
        expandedSources.clear()
        expandedSourceSections.clear()
        notifyItemRangeChanged(0, itemCount)
    }

    override fun getItemCount(): Int = rows.size

    override fun getItemId(position: Int): Long = rows[position].ui.message.id

    override fun getItemViewType(position: Int): Int = if (rows[position].ui.message.isUser) TYPE_USER else TYPE_ASSISTANT

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_USER) {
            UserHolder(ItemMessageUserBinding.inflate(inflater, parent, false))
        } else {
            AssistantHolder(ItemMessageAssistantBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val row = rows[position]
        when (holder) {
            is UserHolder -> holder.bind(row.ui)
            is AssistantHolder -> holder.bind(row.ui, row.isLast, row.ui.message.id in expandedReasoning) {
                toggleReasoning(row.ui.message.id)
            }
        }
    }

    private inner class UserHolder(private val binding: ItemMessageUserBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(ui: MessageUi) {
            val context = binding.root.context
            val message = ui.message
            binding.userAvatar.contentDescription = context.getString(R.string.chat_desc_user)
            binding.userText.text = message.content
            binding.userText.isVisible = message.content.isNotBlank()
            binding.userImagesContainer.isVisible = ui.attachments.isNotEmpty()
            binding.userImagesContainer.removeAllViews()
            if (ui.attachments.isEmpty()) return
            val resources = binding.root.resources
            val thumbPx = resources.getDimensionPixelSize(R.dimen.attachment_thumb_size)
            val gapPx = resources.getDimensionPixelSize(R.dimen.attachment_thumb_gap)
            ui.attachments.forEachIndexed { index, attachment ->
                val image = ImageView(context)
                val params = LinearLayout.LayoutParams(thumbPx, thumbPx)
                params.gravity = Gravity.END
                if (index > 0) params.topMargin = gapPx
                image.layoutParams = params
                image.scaleType = ImageView.ScaleType.CENTER_CROP
                image.setBackgroundResource(R.drawable.bg_pending_thumb)
                image.clipToOutline = true
                image.contentDescription = context.getString(R.string.chat_desc_view_image)
                image.setOnClickListener { callbacks.onOpenImage(attachment.path) }
                ImageLoader.load(image, attachment.path, thumbPx, thumbPx) { callbacks.onImageLoadFailed() }
                binding.userImagesContainer.addView(image)
            }
        }
    }

    private fun toolStepDetail(context: Context, step: ToolStep): String {
        return when (step.state) {
            ToolStep.STATE_RUNNING -> context.getString(R.string.chat_tool_running)
            ToolStep.STATE_CANCELLED -> context.getString(R.string.chat_tool_cancelled)
            ToolStep.STATE_FAILED -> {
                val raw = step.error?.takeIf { it.isNotBlank() } ?: context.getString(R.string.chat_error_unknown)
                val clipped = if (raw.length > 120) raw.take(120) + "…" else raw
                context.getString(R.string.chat_tool_failed, clipped)
            }
            ToolStep.STATE_DONE -> {
                if (step.kind == ToolStep.KIND_FETCH) {
                    val title = step.title?.trim().orEmpty()
                    if (title.isNotEmpty()) {
                        context.getString(R.string.chat_tool_fetch_result, title)
                    } else {
                        context.getString(R.string.chat_tool_done)
                    }
                } else {
                    context.getString(R.string.chat_tool_search_result, step.resultCount)
                }
            }
            else -> ""
        }
    }

    private inner class AssistantHolder(private val binding: ItemMessageAssistantBinding) : RecyclerView.ViewHolder(binding.root) {
        private var renderedMarkdown: String? = null
        private var renderedWidth = 0

        init {
            // 旋转/分屏等只改尺寸不重建 Activity：消息列宽度变化后按新宽度重建公式，避免按旧宽度缩放或裁切。
            binding.assistantColumn.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
                if (right - left == oldRight - oldLeft) return@addOnLayoutChangeListener
                val markdown = renderedMarkdown ?: return@addOnLayoutChangeListener
                binding.assistantColumn.post {
                    if (renderedMarkdown != markdown) return@post
                    val width = MarkdownRenderer.resolveAvailableWidth(binding.assistantText)
                    if (width != renderedWidth) {
                        renderedWidth = MarkdownRenderer.render(binding.assistantText, markdown)
                    }
                }
            }
        }

        fun bind(ui: MessageUi, isLast: Boolean, expanded: Boolean, onToggleReasoning: () -> Unit) {
            val context = binding.root.context
            val message = ui.message
            val content = message.content
            val hasReasoning = message.reasoning.isNotBlank()
            binding.assistantAvatar.contentDescription = context.getString(R.string.chat_desc_assistant)

            // 推理过程
            binding.reasoningPanel.isVisible = hasReasoning
            if (hasReasoning) {
                binding.reasoningHeaderText.text = if (message.isStreaming) {
                    context.getString(R.string.chat_reasoning_streaming)
                } else {
                    val seconds = ((message.updatedAt - message.createdAt) / 1000L).toInt().coerceAtLeast(1)
                    context.getString(R.string.chat_reasoning_collapsed, seconds)
                }
                if (expanded) {
                    binding.reasoningBody.text = message.reasoning
                    binding.reasoningBody.isVisible = true
                } else {
                    binding.reasoningBody.text = ""
                    binding.reasoningBody.isVisible = false
                }
                binding.reasoningIcon.rotation = if (expanded) 180f else 0f
                binding.reasoningHeader.contentDescription = context.getString(R.string.chat_desc_reasoning_toggle)
                binding.reasoningHeader.isClickable = true
                binding.reasoningHeader.setOnClickListener { onToggleReasoning() }
            } else {
                binding.reasoningHeader.setOnClickListener(null)
                binding.reasoningBody.text = ""
            }

            // 正文：位于工具步骤、搜索状态和参考来源之后，随着流式回复增长始终作为过程区的后续内容。
            // 流式期间用纯文本避免频繁重排，结束后渲染 Markdown
            binding.assistantText.isVisible = content.isNotBlank()
            if (content.isNotBlank()) {
                if (message.isStreaming) {
                    renderedMarkdown = null
                    binding.assistantText.movementMethod = null
                    binding.assistantText.text = content
                } else {
                    renderedMarkdown = content
                    renderedWidth = MarkdownRenderer.render(binding.assistantText, content)
                }
            } else {
                renderedMarkdown = null
                binding.assistantText.text = ""
            }

            // 工具步骤（边想边搜 / 网页读取）
            val steps = message.toolSteps
            val showToolSteps = steps.isNotEmpty()
            binding.toolStepsContainer.isVisible = showToolSteps
            if (showToolSteps) {
                val signature = message.id * 31L + steps.hashCode()
                if (binding.toolStepsContainer.getTag(R.id.tag_tool_steps_signature) != signature) {
                    binding.toolStepsContainer.setTag(R.id.tag_tool_steps_signature, signature)
                    binding.toolStepsContainer.removeAllViews()
                    val inflater = LayoutInflater.from(context)
                    steps.forEach { step ->
                        val item = ItemToolStepBinding.inflate(inflater, binding.toolStepsContainer, false)
                        val running = step.state == ToolStep.STATE_RUNNING
                        item.toolStepProgress.isVisible = running
                        item.toolStepIcon.isVisible = !running
                        if (!running) {
                            val (icon, tint) = when (step.state) {
                                ToolStep.STATE_DONE -> R.drawable.ic_check to R.color.success
                                ToolStep.STATE_FAILED -> R.drawable.ic_error to R.color.danger
                                else -> R.drawable.ic_close to R.color.text_secondary
                            }
                            item.toolStepIcon.setImageResource(icon)
                            item.toolStepIcon.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(context, tint))
                        }
                        item.toolStepTitle.text = if (step.kind == ToolStep.KIND_FETCH) {
                            context.getString(R.string.chat_tool_fetch_label, step.target)
                        } else {
                            context.getString(R.string.chat_tool_search_label, step.target)
                        }
                        val detail = toolStepDetail(context, step)
                        item.toolStepDetail.text = detail
                        item.toolStepDetail.isVisible = detail.isNotBlank()
                        binding.toolStepsContainer.addView(item.root)
                    }
                }
            } else {
                binding.toolStepsContainer.removeAllViews()
                binding.toolStepsContainer.setTag(R.id.tag_tool_steps_signature, null)
            }

            // 搜索状态行（工具步骤存在时由步骤列表展示状态）
            var searchText: String? = null
            var searching = false
            if (!showToolSteps) {
                when (message.searchState) {
                    Message.SEARCH_SEARCHING -> {
                        searching = true
                        val query = message.searchQuery?.trim().orEmpty()
                        searchText = if (query.isNotEmpty()) {
                            context.getString(R.string.chat_status_searching_query, query)
                        } else {
                            context.getString(R.string.chat_status_tool_idle)
                        }
                    }
                    Message.SEARCH_FAILED -> searchText = context.getString(R.string.chat_status_search_failed)
                }
            }
            binding.searchStatusRow.isVisible = searchText != null
            if (searchText != null) {
                binding.searchStatusText.text = searchText
                binding.searchProgress.isVisible = searching
                binding.searchStatusIcon.isVisible = !searching
                if (!searching) {
                    binding.searchStatusIcon.setImageResource(R.drawable.ic_error)
                    binding.searchStatusIcon.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.danger))
                }
            }

            // 参考来源：整个区块默认收起为一行标题，点击后再展开卡片列表；卡片摘要仍默认收起。
            val showSources = message.sources.isNotEmpty()
            binding.sourcesContainer.isVisible = showSources
            if (!showSources) {
                expandedSourceSections.remove(message.id)
                expandedSources.removeAll { it.startsWith("${message.id}:") }
                binding.sourcesTitle.setOnClickListener(null)
                binding.sourcesList.removeAllViews()
                binding.sourcesList.setTag(R.id.tag_sources_signature, null)
            } else {
                val sectionExpanded = message.id in expandedSourceSections
                binding.sourcesTitle.text = context.getString(
                    if (sectionExpanded) R.string.chat_sources_title_expanded else R.string.chat_sources_title_collapsed,
                    message.sources.size
                )
                binding.sourcesTitle.setOnClickListener { toggleSourcesSection(message.id) }
                binding.sourcesList.isVisible = sectionExpanded
                if (!sectionExpanded) {
                    binding.sourcesList.removeAllViews()
                    binding.sourcesList.setTag(R.id.tag_sources_signature, null)
                } else {
                val expandedBits = message.sources.indices.joinToString("") {
                    if (sourceKey(message.id, it) in expandedSources) "1" else "0"
                }
                val signature = message.id * 31L + message.sources.hashCode() * 31L + expandedBits.hashCode()
                if (binding.sourcesList.getTag(R.id.tag_sources_signature) != signature) {
                    binding.sourcesList.setTag(R.id.tag_sources_signature, signature)
                    binding.sourcesList.removeAllViews()
                    val inflater = LayoutInflater.from(context)
                    message.sources.forEachIndexed { index, source ->
                        val item = ItemSourceCardBinding.inflate(inflater, binding.sourcesList, false)
                        item.sourceIndex.text = (index + 1).toString()
                        item.sourceTitle.text = source.title.trim().ifEmpty { source.url }
                        val hasSnippet = source.snippet.isNotBlank()
                        val expanded = sourceKey(message.id, index) in expandedSources
                        item.sourceSnippet.text = source.snippet
                        item.sourceSnippet.isVisible = hasSnippet && expanded
                        item.sourceEngine.text = source.engine
                        item.sourceEngine.isVisible = source.engine.isNotBlank()
                        item.sourceToggle.isVisible = hasSnippet
                        if (hasSnippet) {
                            item.sourceToggle.text = context.getString(
                                if (expanded) R.string.chat_source_collapse else R.string.chat_source_expand
                            )
                            item.sourceToggle.setOnClickListener { toggleSource(message.id, index) }
                        }
                        val safe = MarkdownLite.isSafeLink(source.url)
                        item.root.isEnabled = safe
                        item.root.isClickable = safe
                        item.root.alpha = if (safe) 1f else 0.6f
                        item.root.contentDescription = source.title.ifBlank { source.url }
                        if (safe) {
                            item.root.setOnClickListener { callbacks.onOpenSource(source) }
                        }
                        binding.sourcesList.addView(item.root)
                    }
                }
                }
            }

            // 正文紧接在过程区之后。思考面板自带下间距；只有前面的搜索过程或来源可见时才需要额外留白。
            val hasEvidenceBeforeAnswer = showToolSteps || searchText != null || showSources
            val answerGap = if (hasEvidenceBeforeAnswer) {
                context.resources.getDimensionPixelSize(R.dimen.message_vertical_gap)
            } else {
                0
            }
            val answerParams = binding.assistantText.layoutParams as LinearLayout.LayoutParams
            if (answerParams.topMargin != answerGap) {
                answerParams.topMargin = answerGap
                binding.assistantText.layoutParams = answerParams
            }

            // 错误横幅
            val showError = message.status == Message.STATUS_ERROR
            binding.errorBanner.isVisible = showError
            if (showError) {
                binding.errorText.text = message.error?.takeIf { it.isNotBlank() } ?: context.getString(R.string.chat_error_unknown)
            }

            // 状态文本
            val statusText: String? = when (message.status) {
                Message.STATUS_STREAMING -> if (content.isBlank() && !hasReasoning && searchText == null && !showToolSteps) {
                    context.getString(R.string.chat_status_thinking)
                } else {
                    null
                }
                Message.STATUS_CANCELLED -> context.getString(R.string.chat_status_cancelled)
                Message.STATUS_INTERRUPTED -> context.getString(R.string.chat_status_interrupted)
                else -> null
            }
            binding.assistantStatus.isVisible = statusText != null
            if (statusText != null) binding.assistantStatus.text = statusText

            // 操作行：复制 + 最后一条消息的重试 / 重新生成
            val visibleActions = !message.isStreaming && (
                content.isNotBlank() ||
                    message.status == Message.STATUS_ERROR ||
                    message.status == Message.STATUS_CANCELLED ||
                    message.status == Message.STATUS_INTERRUPTED
                )
            binding.actionRow.isVisible = visibleActions
            if (visibleActions) {
                binding.btnCopy.isVisible = content.isNotBlank()
                if (content.isNotBlank()) binding.btnCopy.setOnClickListener { callbacks.onCopy(message) }
                val canRegenerate = isLast && message.status == Message.STATUS_DONE
                val canRetry = isLast && message.status != Message.STATUS_DONE
                binding.btnRetry.isVisible = canRegenerate || canRetry
                if (canRegenerate) {
                    binding.btnRetry.text = context.getString(R.string.chat_action_regenerate)
                    binding.btnRetry.contentDescription = context.getString(R.string.chat_action_regenerate)
                    binding.btnRetry.setOnClickListener { callbacks.onRegenerate(message) }
                } else if (canRetry) {
                    binding.btnRetry.text = context.getString(R.string.chat_action_retry)
                    binding.btnRetry.contentDescription = context.getString(R.string.chat_action_retry)
                    binding.btnRetry.setOnClickListener { callbacks.onRetry(message) }
                }
            }
        }
    }

    private fun sourceKey(messageId: Long, index: Int): String = "$messageId:$index"

    companion object {
        private const val TYPE_USER = 0
        private const val TYPE_ASSISTANT = 1
    }
}
