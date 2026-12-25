package com.qingyu.aichat.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException

class PublicUrlPolicyTest {

    private fun ipv4(a: Int, b: Int, c: Int, d: Int): InetAddress =
        InetAddress.getByAddress(byteArrayOf(a.toByte(), b.toByte(), c.toByte(), d.toByte()))

    private fun ipv6(hex: String): InetAddress {
        require(hex.length == 32) { "IPv6 十六进制串必须为 32 位: $hex" }
        val bytes = ByteArray(16) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        return InetAddress.getByAddress(bytes)
    }

    private fun policyReturning(vararg addresses: InetAddress): PublicUrlPolicy =
        PublicUrlPolicy { arrayOf(*addresses) }

    @Test
    fun validateAcceptsStandardPublicUrls() {
        // validate 不应触发 DNS 查询。
        val policy = PublicUrlPolicy { throw AssertionError("validate 不应执行 DNS 解析") }
        val http = policy.validate("http://example.com/")
        assertEquals("http", http.protocol)
        assertEquals("example.com", http.host)
        assertEquals(-1, http.port)

        val httpExplicit = policy.validate("http://example.com:80/a?b=1#c")
        assertEquals(80, httpExplicit.port)
        val https = policy.validate("https://Example.com:443/path")
        assertEquals("https", https.protocol)
        assertEquals(443, https.port)
        assertEquals("Example.com", https.host)

        assertEquals(-1, policy.validate("https://example.com/").port)
        assertEquals("example.com", policy.validate("https://example.com/search?email=a@b.com").host)

        val prefix = "https://example.com/"
        val exactly2000 = prefix + "a".repeat(2000 - prefix.length)
        assertEquals(2000, exactly2000.length)
        assertEquals("example.com", policy.validate(exactly2000).host)
    }

    @Test
    fun validateRejectsInvalidSchemeAndMalformedUrls() {
        val policy = PublicUrlPolicy()
        val rejected = listOf(
            "ftp://example.com/file",
            "file:///etc/passwd",
            "gopher://example.com/",
            "ws://example.com/",
            "javascript:alert(1)",
            "data:text/html,<h1>x</h1>",
            "http:/example.com/",
            "//example.com/",
            "http:///path",
            "http://:80/",
            "https://",
            "not a url",
            "   "
        )
        for (url in rejected) {
            assertThrows("应拒绝非法网址: $url", IllegalArgumentException::class.java) {
                policy.validate(url)
            }
        }
        val schemeError = assertThrows(IllegalArgumentException::class.java) {
            policy.validate("ftp://example.com/")
        }
        assertTrue(schemeError.message.orEmpty().contains("http/https"))
    }

    @Test
    fun validateRejectsUserInfoAndOversizedUrls() {
        val policy = PublicUrlPolicy()
        val withUserInfo = listOf(
            "http://user:pass@example.com/",
            "http://user@example.com/",
            "http://@example.com/",
            "https://example.com@evil.com/",
            "http://example.com\\@127.0.0.1/"
        )
        for (url in withUserInfo) {
            assertThrows("应拒绝带用户信息的网址: $url", IllegalArgumentException::class.java) {
                policy.validate(url)
            }
        }
        val userInfoError = assertThrows(IllegalArgumentException::class.java) {
            policy.validate("http://user@example.com/")
        }
        assertTrue(userInfoError.message.orEmpty().contains("用户信息"))

        val prefix = "https://example.com/"
        val tooLong = prefix + "a".repeat(2001 - prefix.length)
        assertEquals(2001, tooLong.length)
        val longError = assertThrows(IllegalArgumentException::class.java) {
            policy.validate(tooLong)
        }
        assertTrue(longError.message.orEmpty().contains("过长"))
    }

    @Test
    fun validateRejectsNonStandardPorts() {
        val policy = PublicUrlPolicy()
        val rejected = listOf(
            "http://example.com:8080/",
            "https://example.com:8443/",
            "http://example.com:443/",
            "https://example.com:80/",
            "http://example.com:0/",
            "https://example.com:8080/"
        )
        for (url in rejected) {
            assertThrows("应拒绝非标准端口: $url", IllegalArgumentException::class.java) {
                policy.validate(url)
            }
        }
        val portError = assertThrows(IllegalArgumentException::class.java) {
            policy.validate("https://example.com:8443/")
        }
        assertTrue(portError.message.orEmpty().contains("端口"))
    }

    @Test
    fun validateRejectsLocalhostNamesAndLoopbackLiterals() {
        val policy = PublicUrlPolicy()
        val rejected = listOf(
            "http://localhost/",
            "http://LOCALHOST/",
            "http://localhost:80/",
            "http://localhost./",
            "http://api.localhost/",
            "https://localhost./path",
            "http://127.0.0.1/",
            "http://127.1.2.3:80/",
            "http://[::1]/",
            "http://2130706433/",
            "http://0x7f000001/",
            "http://0177.0.0.1/"
        )
        for (url in rejected) {
            val error = assertThrows("应拒绝本地/回环地址: $url", IllegalArgumentException::class.java) {
                policy.validate(url)
            }
            assertTrue(error.message.orEmpty().contains("不允许访问内网或本地地址"))
        }
    }

    @Test
    fun resolveAndValidateAcceptsPublicAddressesAndReturnsUrl() {
        var lookedUp: String? = null
        val policy = PublicUrlPolicy { host ->
            lookedUp = host
            arrayOf(
                ipv4(93, 184, 216, 34),
                ipv6("26064700470000000000000000001111")
            )
        }
        val url = policy.resolveAndValidate("https://example.com/page")
        assertEquals("example.com", lookedUp)
        assertEquals("example.com", url.host)
        assertEquals("https", url.protocol)

        val httpPolicy = policyReturning(ipv4(1, 1, 1, 1))
        assertEquals("http://example.org/", httpPolicy.resolveAndValidate("http://example.org/").toString())
    }

    @Test
    fun resolveAndValidateRejectsPrivateLoopbackCgnatAndIpv6SpecialAddresses() {
        val nonPublic = listOf(
            ipv4(127, 0, 0, 1),
            ipv4(10, 0, 0, 5),
            ipv4(172, 16, 0, 1),
            ipv4(172, 31, 255, 254),
            ipv4(192, 168, 1, 10),
            ipv4(100, 64, 0, 1),
            ipv4(100, 127, 255, 254),
            ipv4(169, 254, 1, 1),
            ipv4(0, 0, 0, 0),
            ipv4(0, 1, 2, 3),
            ipv4(192, 0, 0, 8),
            ipv4(192, 0, 2, 1),
            ipv4(198, 18, 0, 1),
            ipv4(198, 19, 255, 254),
            ipv4(198, 51, 100, 7),
            ipv4(203, 0, 113, 9),
            ipv4(224, 0, 0, 1),
            ipv4(239, 255, 255, 255),
            ipv4(240, 0, 0, 1),
            ipv4(255, 255, 255, 255),
            ipv6("0".repeat(32)),
            ipv6("0".repeat(31) + "1"),
            ipv6("fc00" + "0".repeat(28)),
            ipv6("fd12" + "0".repeat(28)),
            ipv6("fe80" + "0".repeat(28)),
            ipv6("fec0" + "0".repeat(28)),
            ipv6("ff02" + "0".repeat(28)),
            ipv6("0".repeat(20) + "ffff" + "7f000001"),
            ipv6("0".repeat(20) + "ffff" + "0a000001"),
            ipv6("0".repeat(24) + "7f000001"),
            ipv6("0".repeat(24) + "0a000001"),
            ipv6("20010db8" + "0".repeat(24))
        )
        for (address in nonPublic) {
            val policy = PublicUrlPolicy { arrayOf(address) }
            val error = assertThrows("应拒绝内网地址 ${address.hostAddress}", IllegalArgumentException::class.java) {
                policy.resolveAndValidate("https://example.com/")
            }
            assertEquals("不允许访问内网或本地地址", error.message)
        }
    }

    @Test
    fun resolveAndValidateRejectsWhenAnyResolvedAddressIsNonPublic() {
        val mixedPolicy = PublicUrlPolicy { arrayOf(ipv4(8, 8, 8, 8), ipv4(10, 0, 0, 1)) }
        val error = assertThrows(IllegalArgumentException::class.java) {
            mixedPolicy.resolveAndValidate("https://mixed.example/")
        }
        assertEquals("不允许访问内网或本地地址", error.message)

        val reversePolicy = PublicUrlPolicy { arrayOf(ipv4(192, 168, 1, 1), ipv4(1, 1, 1, 1)) }
        val reverseError = assertThrows(IllegalArgumentException::class.java) {
            reversePolicy.resolveAndValidate("https://mixed.example/")
        }
        assertEquals("不允许访问内网或本地地址", reverseError.message)
    }

    @Test
    fun resolveAndValidateRejectsEmptyAndUnresolvableHosts() {
        val emptyPolicy = PublicUrlPolicy { emptyArray() }
        val emptyError = assertThrows(IllegalArgumentException::class.java) {
            emptyPolicy.resolveAndValidate("https://example.com/")
        }
        assertTrue(emptyError.message.orEmpty().contains("无法解析"))

        val failingPolicy = PublicUrlPolicy { throw UnknownHostException("example.invalid") }
        val failingError = assertThrows(IllegalArgumentException::class.java) {
            failingPolicy.resolveAndValidate("https://example.invalid/")
        }
        assertTrue(failingError.message.orEmpty().contains("无法解析"))

        // 语法错误应在 DNS 解析之前被拒绝。
        val shouldNotResolve = PublicUrlPolicy { throw AssertionError("不应执行 DNS 解析") }
        assertThrows(IllegalArgumentException::class.java) {
            shouldNotResolve.resolveAndValidate("ftp://example.com/")
        }
    }

    @Test
    fun isPublicAddressAllowsOnlyGlobalUnicastRanges() {
        val policy = PublicUrlPolicy()
        val allowed = listOf(
            ipv4(1, 1, 1, 1),
            ipv4(8, 8, 8, 8),
            ipv4(9, 9, 9, 9),
            ipv4(93, 184, 216, 34),
            ipv4(100, 63, 255, 255),
            ipv4(100, 128, 0, 0),
            ipv4(172, 15, 255, 255),
            ipv4(172, 32, 0, 0),
            ipv4(192, 167, 255, 255),
            ipv4(192, 169, 0, 0),
            ipv4(198, 17, 255, 255),
            ipv4(198, 20, 0, 0),
            ipv4(223, 255, 255, 255),
            ipv6("26064700470000000000000000001111"),
            ipv6("20014860486000000000000000008888"),
            ipv6("2a0014504001081c000000000000200e"),
            ipv6("0".repeat(20) + "ffff" + "08080808"),
            ipv6("0".repeat(24) + "08080808")
        )
        for (address in allowed) {
            assertTrue("应允许公网地址 ${address.hostAddress}", policy.isPublicAddress(address))
        }
        assertFalse(policy.isPublicAddress(ipv4(10, 0, 0, 1)))
        assertFalse(policy.isPublicAddress(ipv4(100, 64, 0, 1)))
        assertFalse(policy.isPublicAddress(ipv4(172, 16, 0, 1)))
        assertFalse(policy.isPublicAddress(ipv4(192, 168, 1, 1)))
        assertFalse(policy.isPublicAddress(ipv4(224, 0, 0, 1)))
        assertFalse(policy.isPublicAddress(ipv6("fc00" + "0".repeat(28))))
        assertFalse(policy.isPublicAddress(ipv6("fe80" + "0".repeat(28))))
        assertFalse(policy.isPublicAddress(ipv6("0".repeat(20) + "ffff" + "7f000001")))
        assertFalse(policy.isPublicAddress(ipv6("20010db8" + "0".repeat(24))))
    }
}
