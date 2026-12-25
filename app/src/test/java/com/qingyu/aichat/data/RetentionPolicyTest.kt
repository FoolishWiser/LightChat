package com.qingyu.aichat.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RetentionPolicyTest {

    private fun conv(id: String, lastUsedAt: Long, pinned: Boolean = false): Conversation = Conversation(
        id = id,
        title = id,
        createdAt = lastUsedAt,
        lastUsedAt = lastUsedAt,
        pinned = pinned,
        pinnedAt = if (pinned) lastUsedAt else null,
        modelId = null
    )

    @Test
    fun emptyListReturnsEmpty() {
        assertTrue(RetentionPolicy.selectForDeletion(emptyList(), 3, emptySet()).isEmpty())
    }

    @Test
    fun zeroOrNegativeMaxMeansUnlimited() {
        val conversations = listOf(conv("a", 1), conv("b", 2), conv("c", 3), conv("d", 4))
        assertTrue(RetentionPolicy.selectForDeletion(conversations, 0, emptySet()).isEmpty())
        assertTrue(RetentionPolicy.selectForDeletion(conversations, -1, emptySet()).isEmpty())
        assertTrue(RetentionPolicy.selectForDeletion(conversations, Int.MIN_VALUE, emptySet()).isEmpty())
    }

    @Test
    fun withinLimitDeletesNothing() {
        val conversations = listOf(conv("a", 1), conv("b", 2), conv("c", 3))
        assertTrue(RetentionPolicy.selectForDeletion(conversations, 3, emptySet()).isEmpty())
        assertTrue(RetentionPolicy.selectForDeletion(conversations, 10, emptySet()).isEmpty())
    }

    @Test
    fun deletesOldestUnpinnedFirst() {
        val conversations = listOf(conv("c", 30), conv("a", 10), conv("d", 40), conv("b", 20), conv("e", 50))
        val deleted = RetentionPolicy.selectForDeletion(conversations, 2, emptySet())
        assertEquals(listOf("a", "b", "c"), deleted.map { it.id })
    }

    @Test
    fun pinnedAreNeverDeletedEvenIfOldest() {
        val conversations = listOf(
            conv("p1", 1, pinned = true),
            conv("a", 2),
            conv("p2", 3, pinned = true),
            conv("b", 4),
            conv("c", 5),
            conv("d", 6)
        )
        // 未置顶 4 条，上限 1 => 淘汰最早 3 条未置顶：a, b, c
        val deleted = RetentionPolicy.selectForDeletion(conversations, 1, emptySet())
        assertEquals(listOf("a", "b", "c"), deleted.map { it.id })
        assertTrue(deleted.none { it.pinned })
    }

    @Test
    fun allPinnedDeletesNothing() {
        val conversations = listOf(conv("p1", 1, pinned = true), conv("p2", 2, pinned = true))
        assertTrue(RetentionPolicy.selectForDeletion(conversations, 1, emptySet()).isEmpty())
    }

    @Test
    fun protectedIdsAreSkipped() {
        val conversations = listOf(conv("a", 1), conv("b", 2), conv("c", 3), conv("d", 4), conv("e", 5))
        // 排除受保护的 a 后候选为 b,c,d,e 共 4 条，上限 2 => 淘汰最早的 b、c
        val deleted = RetentionPolicy.selectForDeletion(conversations, 2, setOf("a"))
        assertEquals(listOf("b", "c"), deleted.map { it.id })
    }

    @Test
    fun protectedIdsCanPreventDeletion() {
        val conversations = listOf(conv("a", 1), conv("b", 2), conv("c", 3))
        // 受保护的 a、b 不参与计数；候选只剩 c 共 1 条，上限 1 => 不删
        assertTrue(RetentionPolicy.selectForDeletion(conversations, 1, setOf("a", "b")).isEmpty())
    }

    @Test
    fun equalLastUsedAtBreaksTiesByIdAscending() {
        val conversations = listOf(conv("d", 100), conv("b", 100), conv("c", 100), conv("a", 100))
        val deleted = RetentionPolicy.selectForDeletion(conversations, 1, emptySet())
        assertEquals(listOf("a", "b", "c"), deleted.map { it.id })
    }

    @Test
    fun deletionCountMatchesOverflowWithPinnedAndProtected() {
        val conversations = (1..10).map { conv("c$it", it.toLong()) } + listOf(conv("pinned", 0, pinned = true))
        val deleted = RetentionPolicy.selectForDeletion(conversations, 4, setOf("c1"))
        // 非置顶 10，排除保护 c1 后候选 9，上限 4 => 淘汰 5 条：c2..c6
        assertEquals(listOf("c2", "c3", "c4", "c5", "c6"), deleted.map { it.id })
        assertEquals(5, deleted.size)
    }

    @Test
    fun inputListIsNotModified() {
        val conversations = listOf(conv("b", 2), conv("a", 1), conv("c", 3))
        val snapshot = conversations.toList()
        RetentionPolicy.selectForDeletion(conversations, 1, emptySet())
        assertEquals(snapshot, conversations)
    }
}
