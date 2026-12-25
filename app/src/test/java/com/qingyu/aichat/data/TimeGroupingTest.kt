package com.qingyu.aichat.data

import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimeGroupingTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    private fun millis(year: Int, month: Int, day: Int, hour: Int = 12, minute: Int = 0): Long =
        LocalDateTime.of(year, month, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

    private fun conversation(
        id: String,
        lastUsedAt: Long,
        pinned: Boolean = false
    ): Conversation = Conversation(
        id = id,
        title = id,
        createdAt = lastUsedAt,
        lastUsedAt = lastUsedAt,
        pinned = pinned,
        pinnedAt = if (pinned) lastUsedAt else null,
        modelId = null
    )

    private val now = millis(2026, 12, 21, 15, 0)

    @Test
    fun sameLocalDayIsToday() {
        assertEquals(TimeBucket.TODAY, TimeGrouping.bucket(millis(2026, 12, 21, 0, 0), now, zone))
        assertEquals(TimeBucket.TODAY, TimeGrouping.bucket(now, now, zone))
        assertEquals(TimeBucket.TODAY, TimeGrouping.bucket(millis(2026, 12, 21, 14, 59), now, zone))
    }

    @Test
    fun previousLocalDayIsYesterday() {
        assertEquals(TimeBucket.YESTERDAY, TimeGrouping.bucket(millis(2026, 12, 20, 0, 0), now, zone))
        assertEquals(TimeBucket.YESTERDAY, TimeGrouping.bucket(millis(2026, 12, 20, 23, 59), now, zone))
    }

    @Test
    fun twoToSevenLocalDaysAgoIsWeek() {
        assertEquals(TimeBucket.WEEK, TimeGrouping.bucket(millis(2026, 12, 19, 23, 59), now, zone))
        assertEquals(TimeBucket.WEEK, TimeGrouping.bucket(millis(2026, 12, 19, 0, 0), now, zone))
        assertEquals(TimeBucket.WEEK, TimeGrouping.bucket(millis(2026, 12, 16, 8, 0), now, zone))
        // 恰好 7 个自然日前仍属于 WEEK
        assertEquals(TimeBucket.WEEK, TimeGrouping.bucket(millis(2026, 12, 14, 0, 0), now, zone))
    }

    @Test
    fun eightLocalDaysAgoIsEarlier() {
        assertEquals(TimeBucket.EARLIER, TimeGrouping.bucket(millis(2026, 12, 13, 23, 59), now, zone))
        assertEquals(TimeBucket.EARLIER, TimeGrouping.bucket(millis(2026, 1, 1, 0, 0), now, zone))
    }

    @Test
    fun futureTimestampIsTreatedAsToday() {
        assertEquals(TimeBucket.TODAY, TimeGrouping.bucket(millis(2026, 12, 22, 10, 0), now, zone))
        assertEquals(TimeBucket.TODAY, TimeGrouping.bucket(now + 365L * 24 * 60 * 60 * 1000, now, zone))
    }

    @Test
    fun usesLocalCalendarDayOnwardsNotElapsedHours() {
        // 15:00 往前 16 小时是昨天 23:00：按自然日属于 YESTERDAY。
        val sixteenHoursAgo = now - 16L * 60 * 60 * 1000
        assertEquals(TimeBucket.YESTERDAY, TimeGrouping.bucket(sixteenHoursAgo, now, zone))
    }

    @Test
    fun dayDifferenceDependsOnZone() {
        // 上海时间 2026-12-21 01:00 = UTC 2026-12-20 17:00；
        // 上海时间 2026-12-20 23:30 = UTC 2026-12-20 15:30。
        val nowShanghai = millis(2026, 12, 21, 1, 0)
        val ts = millis(2026, 12, 20, 23, 30)
        assertEquals(TimeBucket.YESTERDAY, TimeGrouping.bucket(ts, nowShanghai, zone))
        assertEquals(TimeBucket.TODAY, TimeGrouping.bucket(ts, nowShanghai, ZoneId.of("UTC")))
    }

    @Test
    fun crossMonthAndYearBoundaries() {
        assertEquals(TimeBucket.YESTERDAY, TimeGrouping.bucket(millis(2025, 12, 31, 23, 59), millis(2026, 1, 1, 8, 0), zone))
        assertEquals(TimeBucket.WEEK, TimeGrouping.bucket(millis(2025, 12, 30, 23, 59), millis(2026, 1, 1, 8, 0), zone))
        assertEquals(TimeBucket.YESTERDAY, TimeGrouping.bucket(millis(2026, 2, 28, 10, 0), millis(2026, 3, 1, 10, 0), zone))
    }

    @Test
    fun naturalDaysAcrossDstTransition() {
        val newYork = ZoneId.of("America/New_York")
        // 美国 2026-03-08 夏令时切换；按自然日计算 3/3 相对 3/10 恰好 7 天。
        val nowNy = LocalDateTime.of(2026, 3, 10, 12, 0).atZone(newYork).toInstant().toEpochMilli()
        val tsNy = LocalDateTime.of(2026, 3, 3, 23, 0).atZone(newYork).toInstant().toEpochMilli()
        assertEquals(TimeBucket.WEEK, TimeGrouping.bucket(tsNy, nowNy, newYork))
    }

    @Test
    fun groupExcludesPinnedAndPreservesInputOrderWithinBucket() {
        val conversations = listOf(
            conversation("old", millis(2026, 12, 10)),
            conversation("pinnedToday", now, pinned = true),
            conversation("today1", millis(2026, 12, 21, 9, 0)),
            conversation("week1", millis(2026, 12, 18, 9, 0)),
            conversation("yesterday1", millis(2026, 12, 20, 9, 0)),
            conversation("today2", millis(2026, 12, 21, 14, 0)),
            conversation("week2", millis(2026, 12, 14, 0, 0)),
            conversation("pinnedOld", millis(2026, 12, 1, 0, 0), pinned = true)
        )
        val grouped = TimeGrouping.group(conversations, now, zone)
        assertEquals(
            listOf(TimeBucket.TODAY, TimeBucket.YESTERDAY, TimeBucket.WEEK, TimeBucket.EARLIER),
            grouped.map { it.first }
        )
        assertEquals(listOf("today1", "today2"), grouped[0].second.map { it.id })
        assertEquals(listOf("yesterday1"), grouped[1].second.map { it.id })
        assertEquals(listOf("week1", "week2"), grouped[2].second.map { it.id })
        assertEquals(listOf("old"), grouped[3].second.map { it.id })
        assertTrue(grouped.flatMap { it.second }.none { it.pinned })
    }

    @Test
    fun groupOmitsEmptyBuckets() {
        val conversations = listOf(
            conversation("earlier", millis(2026, 12, 1, 9, 0)),
            conversation("today", millis(2026, 12, 21, 9, 0))
        )
        val grouped = TimeGrouping.group(conversations, now, zone)
        assertEquals(listOf(TimeBucket.TODAY, TimeBucket.EARLIER), grouped.map { it.first })
        assertEquals(listOf("today"), grouped[0].second.map { it.id })
        assertEquals(listOf("earlier"), grouped[1].second.map { it.id })
    }

    @Test
    fun groupWithOnlyPinnedOrEmptyReturnsEmpty() {
        assertTrue(TimeGrouping.group(emptyList(), now, zone).isEmpty())
        assertTrue(
            TimeGrouping.group(listOf(conversation("p1", now, pinned = true), conversation("p2", 0L, pinned = true)), now, zone).isEmpty()
        )
    }

    @Test
    fun groupBoundarySevenDaysIncludedEightDaysExcluded() {
        val conversations = listOf(
            conversation("seven", millis(2026, 12, 14, 0, 1)),
            conversation("eight", millis(2026, 12, 13, 23, 59))
        )
        val grouped = TimeGrouping.group(conversations, now, zone)
        assertEquals(listOf(TimeBucket.WEEK, TimeBucket.EARLIER), grouped.map { it.first })
        assertEquals(listOf("seven"), grouped[0].second.map { it.id })
        assertEquals(listOf("eight"), grouped[1].second.map { it.id })
    }
}
