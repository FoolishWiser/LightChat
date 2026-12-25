package com.qingyu.aichat.settings

import java.time.ZoneOffset
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuotaFormatterTest {

    @Test
    fun formatsPercentAndProgressSafely() {
        assertEquals("—", QuotaFormatter.formatPercent(null))
        assertEquals("—", QuotaFormatter.formatPercent(Double.NaN))
        assertEquals("0", QuotaFormatter.formatPercent(-3.0))
        assertEquals("7", QuotaFormatter.formatPercent(7.0))
        assertEquals("42.5", QuotaFormatter.formatPercent(42.54))
        assertEquals("100", QuotaFormatter.formatPercent(100.0))
        assertEquals(0, QuotaFormatter.progress(null))
        assertEquals(0, QuotaFormatter.progress(-5.0))
        assertEquals(100, QuotaFormatter.progress(150.0))
        assertEquals(43, QuotaFormatter.progress(42.6))
    }

    @Test
    fun parsesIsoAndEpochResetTimes() {
        val iso = QuotaFormatter.parseInstant("2026-11-21T15:00:00.000Z")
        assertNotNull(iso)
        assertEquals(1795273200000L, iso!!.toEpochMilli())
        assertEquals(iso, QuotaFormatter.parseInstant("1795273200"))
        assertEquals(iso, QuotaFormatter.parseInstant("1795273200000"))
        assertEquals(iso, QuotaFormatter.parseInstant("2026-11-21T15:00:00Z"))
        assertNull(QuotaFormatter.parseInstant(""))
        assertNull(QuotaFormatter.parseInstant("not-a-date"))
    }

    @Test
    fun formatsResetLocalTimeAndCountdown() {
        val reset = "2026-11-21T15:00:00.000Z"
        val now = 1795273200000L - 3_600_000L
        val display = QuotaFormatter.formatReset(reset, now, ZoneOffset.UTC, Locale.US)
        assertNotNull(display)
        assertEquals("11-21 15:00", display!!.localTime)
        assertEquals("1 小时", display.countdown)
        val past = QuotaFormatter.formatReset(reset, 1795273200001L, ZoneOffset.UTC, Locale.US)
        assertNotNull(past)
        assertNull(past!!.countdown)
        assertNull(QuotaFormatter.formatReset("bad", now))
    }

    @Test
    fun formatsCountdownAndAllowance() {
        assertEquals("不到 1 分钟", QuotaFormatter.formatCountdown(30_000L))
        assertEquals("1 分钟", QuotaFormatter.formatCountdown(60_000L))
        assertEquals("1 小时", QuotaFormatter.formatCountdown(3_600_000L))
        assertEquals("1 小时 5 分钟", QuotaFormatter.formatCountdown(3_900_000L))
        assertEquals("2 天", QuotaFormatter.formatCountdown(2 * 24 * 3_600_000L))
        assertEquals("2 天 3 小时", QuotaFormatter.formatCountdown(2 * 24 * 3_600_000L + 3 * 3_600_000L))
        assertEquals("\$0.0012", QuotaFormatter.formatAllowance(0.0012))
    }

    @Test
    fun parsesQuotaStatuses() {
        assertNull(QuotaFormatter.parseStatus(null))
        assertNull(QuotaFormatter.parseStatus("ok"))
        assertNull(QuotaFormatter.parseStatus("active"))
        val limited = QuotaFormatter.parseStatus("rate-limited")
        assertNotNull(limited)
        assertTrue(limited!!.limited)
        assertEquals("rate-limited", limited.raw)
        val other = QuotaFormatter.parseStatus("degraded")
        assertNotNull(other)
        assertFalse(other!!.limited)
        assertEquals("degraded", other.raw)
    }
}
