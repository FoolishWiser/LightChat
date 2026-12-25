package com.qingyu.aichat.data

import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** 历史会话列表的时间分组。 */
enum class TimeBucket { TODAY, YESTERDAY, WEEK, EARLIER }

/** 按本地自然日把会话分到：今天 / 昨天 / 最近 7 天（除今天与昨天）/ 更早。 */
object TimeGrouping {

    /**
     * 以 [zone] 的本地自然日判断 [timestamp] 相对 [now] 所处的时间桶。
     * 自然日差（今天 - 该日）：<= 0 为今天（含未来时间），1 为昨天，2..7 为最近 7 天，> 7 为更早。
     */
    fun bucket(timestamp: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): TimeBucket {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val date = Instant.ofEpochMilli(timestamp).atZone(zone).toLocalDate()
        val days = ChronoUnit.DAYS.between(date, today)
        return when {
            days <= 0L -> TimeBucket.TODAY
            days == 1L -> TimeBucket.YESTERDAY
            days <= 7L -> TimeBucket.WEEK
            else -> TimeBucket.EARLIER
        }
    }

    /**
     * 只处理非置顶会话（按 lastUsedAt 判断时间桶），桶内保持输入顺序；
     * 返回非空桶，按 TODAY、YESTERDAY、WEEK、EARLIER 的顺序排列。
     */
    fun group(
        conversations: List<Conversation>,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault()
    ): List<Pair<TimeBucket, List<Conversation>>> {
        val byBucket = LinkedHashMap<TimeBucket, MutableList<Conversation>>()
        for (conversation in conversations) {
            if (conversation.pinned) continue
            val bucket = bucket(conversation.lastUsedAt, now, zone)
            byBucket.getOrPut(bucket) { ArrayList() }.add(conversation)
        }
        val result = ArrayList<Pair<TimeBucket, List<Conversation>>>(byBucket.size)
        for (bucket in TimeBucket.entries) {
            val list = byBucket[bucket] ?: continue
            if (list.isNotEmpty()) result.add(bucket to list)
        }
        return result
    }
}
