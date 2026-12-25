package com.qingyu.aichat.data

/** 发送给聊天模型的一条消息。role 为 user / assistant；imagePaths 仅在有图片被保留时非空。 */
data class PromptMessage(
    val role: String,
    val text: String,
    val imagePaths: List<String> = emptyList()
)

/** 把会话历史装配为模型上下文（纯 Kotlin，可 JVM 单测）。 */
object ContextBuilder {
    const val MAX_TOKENS = 32000
    const val RESERVE_OUTPUT_TOKENS = 4096
    const val MAX_IMAGES = 4
    const val MAX_CURRENT_CHARS = 24000

    /** 每张实际保留的图片按约 1000 token 计入预算（偏保守，防止视觉请求超出上下文）。 */
    const val IMAGE_TOKEN_COST = 1000

    private const val PLACEHOLDER = "[图片]"

    /**
     * 粗略估算 token 数：CJK 字符 1/字，ASCII 0.25/字符，其他（非 ASCII 且非 CJK）0.5/字符，向上取整。
     * 以 1/4 token 为整数单位计算，避免浮点误差。
     */
    fun estimateTokens(text: String): Int {
        if (text.isEmpty()) return 0
        var cjk = 0
        var ascii = 0
        var other = 0
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            when {
                isCjk(codePoint) -> cjk++
                codePoint < 0x80 -> ascii++
                else -> other++
            }
            index += Character.charCount(codePoint)
        }
        val quarterUnits = cjk * 4 + ascii + other * 2
        return (quarterUnits + 3) / 4
    }

    /**
     * 组装上下文：
     * - 只保留 user 与 assistant，按时间（createdAt，其次 id）升序输出；
     * - 跳过非 done 或内容为空的 assistant；user 全部作为候选（是否装入由预算决定）；
     * - 历史 token 预算 = maxTokens - reserveOutput - systemPromptTokens；
     * - 当前消息（最后一条 user）必留，文本按码点截到 [MAX_CURRENT_CHARS]；
     * - 其余消息从最新往前按预算尽量装入（装不下则跳过该条，继续尝试更早的消息）；
     * - [maxHistoryMessages] 大于 0 时限制选中条目总数（含当前消息），默认 0 表示不限；
     * - 图片仅在视觉模型下保留，最多 [maxImages] 张（从新到旧分配）；未保留的图片在文本末尾追加 "\\n[图片]" 占位；
     * - 不发送 reasoning，assistant 只发送 content。
     */
    fun build(
        history: List<Message>,
        attachments: Map<Long, List<Attachment>>,
        supportsVision: Boolean,
        systemPromptTokens: Int = 0,
        maxTokens: Int = MAX_TOKENS,
        reserveOutput: Int = RESERVE_OUTPUT_TOKENS,
        maxImages: Int = MAX_IMAGES,
        maxHistoryMessages: Int = 0
    ): List<PromptMessage> {
        if (history.isEmpty()) return emptyList()

        val ordered: List<Message> = history
            .filter { it.isUser || it.isAssistant }
            .sortedWith(compareBy<Message> { it.createdAt }.thenBy { it.id })

        val candidates: List<Message> = ordered.filter { message ->
            message.isUser || (message.status == Message.STATUS_DONE && message.content.isNotBlank())
        }
        if (candidates.isEmpty()) return emptyList()

        val currentIndex = candidates.indexOfLast { it.isUser }
        val budget = maxTokens - reserveOutput - systemPromptTokens

        // 估算每条候选消息的 token 占用：文本与占位按字数估算；
        // 视觉模型下再按可能保留的图片数（不超过 maxImages）每张加 IMAGE_TOKEN_COST，
        // 避免只按占位文本计费导致带图上下文悄悄超出预算。
        val imageSlots = if (supportsVision) maxImages.coerceAtLeast(0) else 0
        val tokenCosts = IntArray(candidates.size) { index ->
            val message = candidates[index]
            val text = if (index == currentIndex) truncateCodePoints(message.content, MAX_CURRENT_CHARS) else message.content
            val imageCount = if (message.isUser) attachments[message.id].orEmpty().size else 0
            val imageTokens = minOf(imageCount, imageSlots) * IMAGE_TOKEN_COST
            estimateTokens(withPlaceholders(text, imageCount)) + imageTokens
        }

        // 从最新往前装：当前（最后一条 user）必留；其余按预算尽量装入。
        val selected = BooleanArray(candidates.size)
        var usedTokens = 0
        var selectedCount = 0
        if (currentIndex >= 0) {
            selected[currentIndex] = true
            usedTokens += tokenCosts[currentIndex]
            selectedCount++
        }
        val limit = maxHistoryMessages
        for (index in candidates.indices.reversed()) {
            if (limit > 0 && selectedCount >= limit) break
            if (index == currentIndex) continue
            val cost = tokenCosts[index]
            if (usedTokens + cost <= budget) {
                selected[index] = true
                usedTokens += cost
                selectedCount++
            }
        }

        // 图片从新到旧分配：仅视觉模型，且总数不超过 maxImages。
        val keepCounts = IntArray(candidates.size)
        var remainingImages = if (supportsVision) maxImages.coerceAtLeast(0) else 0
        for (index in candidates.indices.reversed()) {
            if (!selected[index]) continue
            val message = candidates[index]
            if (!message.isUser) continue
            val count = attachments[message.id].orEmpty().size
            val keep = minOf(count, remainingImages)
            keepCounts[index] = keep
            remainingImages -= keep
        }

        val result = ArrayList<PromptMessage>(candidates.size)
        for (index in candidates.indices) {
            if (!selected[index]) continue
            val message = candidates[index]
            val baseText = if (index == currentIndex) truncateCodePoints(message.content, MAX_CURRENT_CHARS) else message.content
            if (message.isUser) {
                val messageAttachments = attachments[message.id].orEmpty()
                val keep = keepCounts[index]
                val text = withPlaceholders(baseText, messageAttachments.size - keep)
                result.add(
                    PromptMessage(
                        role = Message.ROLE_USER,
                        text = text,
                        imagePaths = messageAttachments.take(keep).map { it.path }
                    )
                )
            } else {
                result.add(PromptMessage(role = Message.ROLE_ASSISTANT, text = message.content))
            }
        }
        return result
    }

    /** 在文本末尾为未保留的图片追加占位：每个占位前加换行；文本为空时首占位不带前导换行。 */
    private fun withPlaceholders(text: String, placeholderCount: Int): String {
        if (placeholderCount <= 0) return text
        val builder = StringBuilder(text.length + placeholderCount * (PLACEHOLDER.length + 1))
        if (text.isNotEmpty()) builder.append(text)
        repeat(placeholderCount) {
            if (builder.isNotEmpty()) builder.append('\n')
            builder.append(PLACEHOLDER)
        }
        return builder.toString()
    }

    /** 按码点截断，不拆开代理对。 */
    private fun truncateCodePoints(text: String, maxCodePoints: Int): String {
        if (maxCodePoints <= 0) return ""
        if (text.length <= maxCodePoints) return text
        if (text.codePointCount(0, text.length) <= maxCodePoints) return text
        return text.substring(0, text.offsetByCodePoints(0, maxCodePoints))
    }

    private fun isCjk(codePoint: Int): Boolean =
        codePoint in 0x3000..0x303F || // CJK 标点
            codePoint in 0x3040..0x30FF || // 日文假名
            codePoint in 0x3400..0x4DBF || // CJK 扩展 A
            codePoint in 0x4E00..0x9FFF || // CJK 统一表意文字
            codePoint in 0xAC00..0xD7AF || // 韩文音节
            codePoint in 0xF900..0xFAFF || // CJK 兼容表意文字
            codePoint in 0xFF00..0xFFEF || // 全角形式
            codePoint in 0x20000..0x2EBEF // CJK 扩展 B-F
}
