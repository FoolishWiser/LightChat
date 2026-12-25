package com.qingyu.aichat.tools

import java.net.Inet4Address
import java.net.InetAddress
import java.net.MalformedURLException
import java.net.URL
import java.net.UnknownHostException
import java.util.Locale

/**
 * 公开网址校验策略（SSRF 防护）。
 * 仅允许使用标准端口的 http/https 网址，并拒绝解析到内网、回环、链路本地等非公网地址的主机。
 * 纯 Kotlin/JVM 实现，不依赖 Android。
 */
class PublicUrlPolicy(
    private val resolver: (String) -> Array<InetAddress> = { InetAddress.getAllByName(it) }
) {

    /**
     * 对网址做语法与字面量校验，不发起 DNS 查询。
     * 明显指向本机的主机名（localhost）或非公网 IP 字面量会在这里直接拒绝。
     *
     * @throws IllegalArgumentException 网址不合法，消息为中文原因。
     */
    fun validate(rawUrl: String): URL {
        val raw = rawUrl.trim()
        if (raw.isEmpty()) throw IllegalArgumentException("网址不能为空")
        if (raw.length > MAX_URL_LENGTH) throw IllegalArgumentException("网址过长（最多 $MAX_URL_LENGTH 字符）")
        for (ch in raw) {
            if (ch.isWhitespace() || ch.isISOControl()) throw IllegalArgumentException("网址包含非法字符")
        }

        val schemeEnd = raw.indexOf("://")
        if (schemeEnd <= 0) throw IllegalArgumentException("网址格式不正确（缺少 http:// 或 https://）")
        val requestedScheme = raw.substring(0, schemeEnd).lowercase(Locale.ROOT)
        if (requestedScheme != "http" && requestedScheme != "https") {
            throw IllegalArgumentException("仅支持 http/https 网址")
        }

        val url = try {
            URL(raw)
        } catch (e: MalformedURLException) {
            throw IllegalArgumentException("网址格式不正确")
        }

        val protocol = url.protocol.lowercase(Locale.ROOT)
        if (protocol != "http" && protocol != "https") throw IllegalArgumentException("仅支持 http/https 网址")
        if (url.userInfo != null || url.authority?.contains('@') == true) {
            throw IllegalArgumentException("网址不能包含用户信息")
        }

        val host = url.host
        if (host.isNullOrBlank()) throw IllegalArgumentException("网址缺少主机名")
        val authority = url.authority.orEmpty()
        if (authority.endsWith(":")) throw IllegalArgumentException("网址端口格式不正确")

        val port = url.port
        val standardPort = if (protocol == "https") 443 else 80
        if (port != -1 && port != standardPort) {
            throw IllegalArgumentException("仅支持标准端口（http 80 或 https 443）")
        }

        val bareHost = host.removeSurrounding("[", "]")
        if (bareHost.isBlank()) throw IllegalArgumentException("网址缺少主机名")
        if (bareHost.any { it.isWhitespace() || it.isISOControl() || it in HOST_FORBIDDEN_CHARS }) {
            throw IllegalArgumentException("网址主机名不合法")
        }
        if (isLocalhostName(bareHost)) throw IllegalArgumentException("不允许访问内网或本地地址")
        if (isIpLiteral(bareHost)) {
            val address = if (bareHost.contains(':')) {
                try {
                    InetAddress.getByName(bareHost)
                } catch (e: Exception) {
                    throw IllegalArgumentException("网址主机地址不合法")
                }
            } else {
                // 只接受规范的十进制点分 IPv4；八进制、十六进制、省略段等写法含义不统一，
                // 容易被不同网络栈解释成不同地址，一律按内网/本地风险拒绝。
                val canonical = parseCanonicalIpv4(bareHost)
                    ?: throw IllegalArgumentException("不允许访问内网或本地地址")
                InetAddress.getByAddress(canonical)
            }
            if (!isPublicAddress(address)) throw IllegalArgumentException("不允许访问内网或本地地址")
        }
        return url
    }

    /** 判断一个已解析的地址是否属于可公开访问的公网地址。 */
    fun isPublicAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress
        ) {
            return false
        }
        val bytes = address.address
        return when {
            address is Inet4Address -> isPublicIpv4(bytes)
            bytes.size == 4 -> isPublicIpv4(bytes)
            bytes.size == 16 -> isPublicIpv6(bytes)
            else -> false
        }
    }

    /**
     * 语法校验后解析主机的全部地址；任一地址不是公网地址即拒绝。
     *
     * @throws IllegalArgumentException 网址不合法、无法解析，或指向内网/本地地址。
     */
    fun resolveAndValidate(rawUrl: String): URL {
        val url = validate(rawUrl)
        val host = url.host?.takeIf { it.isNotBlank() } ?: throw IllegalArgumentException("网址缺少主机名")
        val lookupHost = host.removeSurrounding("[", "]")
        val addresses: Array<InetAddress> = try {
            resolver(lookupHost)
        } catch (e: UnknownHostException) {
            throw IllegalArgumentException("无法解析域名：$lookupHost")
        } catch (e: SecurityException) {
            throw IllegalArgumentException("无法解析域名：$lookupHost")
        }
        if (addresses.isEmpty()) throw IllegalArgumentException("无法解析域名：$lookupHost")
        for (address in addresses) {
            if (!isPublicAddress(address)) throw IllegalArgumentException("不允许访问内网或本地地址")
        }
        return url
    }

    private fun isLocalhostName(host: String): Boolean {
        val normalized = host.trimEnd('.').lowercase(Locale.ROOT)
        return normalized == "localhost" || normalized.endsWith(".localhost")
    }

    /** 判断去掉方括号后的主机字符串是否为 IP 字面量（含十进制/八进制/十六进制等非标准写法）。 */
    private fun isIpLiteral(host: String): Boolean {
        if (host.contains(':')) return true
        val candidate = host.trimEnd('.')
        if (candidate.isEmpty()) return false
        val parts = candidate.split('.')
        return parts.all { isNumericLabel(it) }
    }

    /** 解析规范十进制点分 IPv4（四段、0..255、无前导零）；不符合时返回 null。 */
    private fun parseCanonicalIpv4(host: String): ByteArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val bytes = ByteArray(4)
        for (i in parts.indices) {
            val part = parts[i]
            if (part.isEmpty() || part.length > 3) return null
            if (!part.all { it in '0'..'9' }) return null
            if (part.length > 1 && part[0] == '0') return null
            val value = part.toIntOrNull() ?: return null
            if (value !in 0..255) return null
            bytes[i] = value.toByte()
        }
        return bytes
    }

    private fun isNumericLabel(label: String): Boolean {
        if (label.isEmpty()) return false
        if (label.all { it.isDigit() }) return true
        if (label.length > 2 && label.startsWith("0x", ignoreCase = true)) {
            return label.substring(2).all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }
        }
        return false
    }

    private fun isPublicIpv4(bytes: ByteArray): Boolean {
        if (bytes.size != 4) return false
        val a0 = bytes[0].toInt() and 0xFF
        val a1 = bytes[1].toInt() and 0xFF
        val a2 = bytes[2].toInt() and 0xFF
        // 0.0.0.0/8（含未指定地址）
        if (a0 == 0) return false
        // 10.0.0.0/8
        if (a0 == 10) return false
        // 100.64.0.0/10（CGNAT）
        if (a0 == 100 && (a1 and 0xC0) == 64) return false
        // 127.0.0.0/8（回环）
        if (a0 == 127) return false
        // 169.254.0.0/16（链路本地）
        if (a0 == 169 && a1 == 254) return false
        // 172.16.0.0/12
        if (a0 == 172 && (a1 and 0xF0) == 16) return false
        // 192.0.0.0/24、192.0.2.0/24（文档）、192.168.0.0/16
        if (a0 == 192 && a1 == 0 && (a2 == 0 || a2 == 2)) return false
        if (a0 == 192 && a1 == 168) return false
        // 198.18.0.0/15（基准测试）
        if (a0 == 198 && (a1 and 0xFE) == 18) return false
        // 198.51.100.0/24、203.0.113.0/24（文档）
        if (a0 == 198 && a1 == 51 && a2 == 100) return false
        if (a0 == 203 && a1 == 0 && a2 == 113) return false
        // 224.0.0.0/4（组播）与 240.0.0.0/4（保留，含 255.255.255.255 广播）
        if ((a0 and 0xF0) == 224 || (a0 and 0xF0) == 240) return false
        return true
    }

    private fun isPublicIpv6(bytes: ByteArray): Boolean {
        if (bytes.size != 16) return false
        fun byteAt(index: Int): Int = bytes[index].toInt() and 0xFF
        fun isZeroRange(from: Int, until: Int): Boolean {
            for (i in from until until) {
                if (byteAt(i) != 0) return false
            }
            return true
        }
        fun lastFour(): ByteArray = byteArrayOf(bytes[12], bytes[13], bytes[14], bytes[15])

        // :: 与 ::1
        if (bytes.all { it == 0.toByte() }) return false
        if (isZeroRange(0, 15) && byteAt(15) == 1) return false
        // fc00::/7（ULA）
        if ((byteAt(0) and 0xFE) == 0xFC) return false
        // fe80::/10（链路本地）
        if (byteAt(0) == 0xFE && (byteAt(1) and 0xC0) == 0x80) return false
        // fec0::/10（站点本地，已废弃）
        if (byteAt(0) == 0xFE && (byteAt(1) and 0xC0) == 0xC0) return false
        // ff00::/8（组播）
        if (byteAt(0) == 0xFF) return false
        // ::ffff:a.b.c.d（IPv4 映射）：按 IPv4 规则判断
        if (isZeroRange(0, 10) && byteAt(10) == 0xFF && byteAt(11) == 0xFF) {
            return isPublicIpv4(lastFour())
        }
        // ::a.b.c.d（IPv4 兼容）：按 IPv4 规则判断
        if (isZeroRange(0, 12)) {
            return isPublicIpv4(lastFour())
        }
        // 2002::/16（6to4）：内嵌的 IPv4 必须为公网地址
        if (byteAt(0) == 0x20 && byteAt(1) == 0x02) {
            return isPublicIpv4(byteArrayOf(bytes[2], bytes[3], bytes[4], bytes[5]))
        }
        // 64:ff9b::/96（NAT64）：内嵌的 IPv4 必须为公网地址
        if (byteAt(0) == 0x00 && byteAt(1) == 0x64 && byteAt(2) == 0xFF && byteAt(3) == 0x9B && isZeroRange(4, 12)) {
            return isPublicIpv4(lastFour())
        }
        // 2001:db8::/32（文档）
        if (byteAt(0) == 0x20 && byteAt(1) == 0x01 && byteAt(2) == 0x0D && byteAt(3) == 0xB8) return false
        // 2001:2::/48（基准测试）
        if (byteAt(0) == 0x20 && byteAt(1) == 0x01 && byteAt(2) == 0x00 && byteAt(3) == 0x02 && isZeroRange(4, 6)) return false
        // 100::/64（仅丢弃）
        if (byteAt(0) == 0x01 && byteAt(1) == 0x00 && isZeroRange(2, 8)) return false
        return true
    }

    private companion object {
        const val MAX_URL_LENGTH = 2000
        const val HOST_FORBIDDEN_CHARS = "/\\?#@[]"
    }
}
