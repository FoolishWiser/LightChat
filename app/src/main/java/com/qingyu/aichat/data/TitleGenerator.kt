package com.qingyu.aichat.data

/** 由首条用户消息生成会话标题：压缩空白、去首尾，并按码点截断到约 24 个码点。 */
object TitleGenerator {

    /** 标题最多保留的码点数（超出时在截断后追加省略号）。 */
    const val MAX_CODE_POINTS = 24

    private val WHITESPACE = Regex("[\\s\\p{Z}]+")

    fun from(text: String, hasImages: Boolean): String {
        val normalized = WHITESPACE.replace(text, " ").trim()
        if (normalized.isEmpty()) {
            return if (hasImages) "图片对话" else "新对话"
        }
        if (normalized.codePointCount(0, normalized.length) <= MAX_CODE_POINTS) {
            return normalized
        }
        val endIndex = normalized.offsetByCodePoints(0, MAX_CODE_POINTS)
        return normalized.substring(0, endIndex).trimEnd() + "…"
    }
}
