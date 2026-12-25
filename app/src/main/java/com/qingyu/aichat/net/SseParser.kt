package com.qingyu.aichat.net

import java.io.BufferedReader
import java.io.StringReader

/** 一条 SSE 事件：data 为多行 data 字段以换行拼接后的内容，event 为可选事件名。 */
data class SseEvent(val data: String, val event: String? = null)

/**
 * 极简 Server-Sent Events 解析器。
 * 支持多行 data、注释行、event 字段、CRLF / LF / CR、空行分发、EOF 分发剩余数据；
 * 忽略 id / retry 等其它字段；[DONE] 作为普通 data 事件原样返回，由调用方识别。
 */
object SseParser {

    fun parse(reader: BufferedReader, onEvent: (SseEvent) -> Unit, shouldStop: () -> Boolean = { false }) {
        val data = StringBuilder()
        var hasData = false
        var eventName: String? = null

        fun dispatch() {
            if (hasData) {
                onEvent(SseEvent(data.toString(), eventName))
                data.setLength(0)
                hasData = false
            }
            eventName = null
        }

        while (!shouldStop()) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) {
                dispatch()
                continue
            }
            if (line.startsWith(":")) {
                // 注释行（心跳等），忽略。
                continue
            }
            val colon = line.indexOf(':')
            val field: String
            var value: String
            if (colon < 0) {
                field = line
                value = ""
            } else {
                field = line.substring(0, colon)
                value = line.substring(colon + 1)
                if (value.startsWith(" ")) value = value.substring(1)
            }
            when (field) {
                "data" -> {
                    if (hasData) data.append('\n')
                    data.append(value)
                    hasData = true
                }
                "event" -> eventName = value
                else -> {
                    // id / retry / 未知字段：忽略。
                }
            }
        }
        // 流结束或外部停止时：未遇到空行的剩余 data 仍按一条事件分发。
        // 若 shouldStop 已为 true（例如回调识别到 [DONE] 后请求停止），不再分发剩余内容。
        if (!shouldStop()) {
            dispatch()
        }
    }

    fun parseText(text: String): List<SseEvent> {
        val events = ArrayList<SseEvent>()
        parse(BufferedReader(StringReader(text)), onEvent = { events.add(it) })
        return events
    }
}

