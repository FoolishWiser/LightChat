package com.qingyu.aichat.data

/** 会话自动保留策略：置顶会话永不参与清理，未置顶会话按最近使用时间保留最近的一部分。 */
object RetentionPolicy {

    /**
     * 选出需要删除的会话。
     *
     * - 置顶会话永不删除；
     * - [maxNonPinned] <= 0 表示不限，返回空列表；
     * - [protectedIds] 中的会话不删除；
     * - 按 lastUsedAt 升序（同值按 id 升序）淘汰未置顶且未受保护的会话；
     * - 返回数量 = max(0, 候选数 - maxNonPinned)，不超过 未置顶数 - maxNonPinned。
     */
    fun selectForDeletion(
        conversations: List<Conversation>,
        maxNonPinned: Int,
        protectedIds: Set<String>
    ): List<Conversation> {
        if (maxNonPinned <= 0) return emptyList()
        val candidates = conversations.filter { !it.pinned && it.id !in protectedIds }
        val overflow = candidates.size - maxNonPinned
        if (overflow <= 0) return emptyList()
        return candidates
            .sortedWith(compareBy<Conversation> { it.lastUsedAt }.thenBy { it.id })
            .take(overflow)
    }
}
