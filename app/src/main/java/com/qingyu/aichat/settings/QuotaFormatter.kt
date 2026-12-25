package com.qingyu.aichat.settings

import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** 一次重置时间展示：本地时间与可选的倒计时。 */
data class QuotaResetDisplay(val localTime: String, val countdown: String?)

/** 额度状态解析结果：limited 表示已触达限额，否则 raw 为服务端返回的原始状态。 */
data class QuotaStatus(val limited: Boolean, val raw: String)

/** 额度展示的纯格式化工具，不依赖 Android，方便单元测试。 */
object QuotaFormatter {

    fun formatPercent(value: Double?): String {
        if (value == null || value.isNaN() || value.isInfinite()) return "—"
        val normalized = value.coerceAtLeast(0.0)
        val rounded = (normalized * 10.0).roundToInt() / 10.0
        return if (abs(rounded - rounded.toLong()) < 0.05) {
            rounded.toLong().toString()
        } else {
            String.format(Locale.US, "%.1f", rounded)
        }
    }

    fun progress(value: Double?): Int {
        if (value == null || value.isNaN()) return 0
        return value.coerceIn(0.0, 100.0).roundToInt()
    }

    fun parseInstant(raw: String?): Instant? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        text.toLongOrNull()?.let { number ->
            return if (abs(number) >= 10_000_000_000L) {
                Instant.ofEpochMilli(number)
            } else {
                Instant.ofEpochSecond(number)
            }
        }
        return try {
            OffsetDateTime.parse(text).toInstant()
        } catch (_: Exception) {
            try {
                Instant.parse(text)
            } catch (_: Exception) {
                null
            }
        }
    }

    fun formatReset(
        raw: String?,
        nowMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault()
    ): QuotaResetDisplay? {
        val instant = parseInstant(raw) ?: return null
        val formatter = DateTimeFormatter.ofPattern("MM-dd HH:mm", locale).withZone(zone)
        val local = formatter.format(instant)
        val remaining = instant.toEpochMilli() - nowMs
        val countdown = if (remaining > 0) formatCountdown(remaining) else null
        return QuotaResetDisplay(local, countdown)
    }

    fun formatCountdown(remainingMs: Long): String {
        val totalMinutes = remainingMs / 60_000L
        if (totalMinutes < 1) return "不到 1 分钟"
        val days = totalMinutes / 1_440L
        val hours = (totalMinutes % 1_440L) / 60L
        val minutes = totalMinutes % 60L
        return when {
            days > 0 -> if (hours > 0) "$days 天 $hours 小时" else "$days 天"
            hours > 0 -> if (minutes > 0) "$hours 小时 $minutes 分钟" else "$hours 小时"
            else -> "$minutes 分钟"
        }
    }

    fun formatAllowance(usd: Double): String {
        return String.format(Locale.US, "$%.4f", usd)
    }

    fun formatTimestamp(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        return DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(zone).format(Instant.ofEpochMilli(epochMs))
    }

    fun parseStatus(status: String?): QuotaStatus? {
        val raw = status?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val lower = raw.lowercase(Locale.ROOT)
        if (lower == "ok" || lower == "active" || lower == "normal" || lower == "allowed") return null
        val limited = lower.contains("limit") || lower.contains("exceed") ||
            lower.contains("block") || lower.contains("over") || lower.contains("max")
        return QuotaStatus(limited, raw)
    }
}
