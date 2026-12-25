package com.qingyu.aichat.core

import java.util.Locale

/** 从 Base URL 提取用于隔离 API Key 的服务源（scheme + host + 有效端口）。 */
object EndpointOrigin {
    fun of(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        val schemeEnd = trimmed.indexOf("://")
        if (schemeEnd <= 0) return trimmed.lowercase(Locale.ROOT)
        val scheme = trimmed.substring(0, schemeEnd).lowercase(Locale.ROOT)
        val rest = trimmed.substring(schemeEnd + 3)
        val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#')
            .substringAfterLast('@')
        if (authority.isEmpty()) return trimmed.lowercase(Locale.ROOT)
        val defaultPort = when (scheme) {
            "https" -> 443
            "http" -> 80
            else -> -1
        }
        var host = authority
        var port = defaultPort
        if (host.startsWith("[")) {
            val end = host.indexOf(']')
            if (end > 0) {
                val after = host.substring(end + 1)
                if (after.startsWith(":")) port = after.substring(1).toIntOrNull() ?: defaultPort
                host = host.substring(0, end + 1)
            }
        } else {
            val colon = host.lastIndexOf(':')
            if (colon > 0 && host.indexOf(':') == colon) {
                val parsed = host.substring(colon + 1).toIntOrNull()
                if (parsed != null) {
                    port = parsed
                    host = host.substring(0, colon)
                }
            }
        }
        return "$scheme://${host.lowercase(Locale.ROOT)}:$port"
    }
}
