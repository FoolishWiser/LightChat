package com.qingyu.aichat.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

class ApiErrorMapperTest {

    @Test
    fun mapHttp401MentionsKey() {
        val message = ApiErrorMapper.mapHttpError(401, """{"type":"error","error":{"type":"AuthError","message":"Unauthorized"}}""")
        assertTrue(message.contains("Key"))
        assertTrue(message.length <= 160)
    }

    @Test
    fun mapHttp403MentionsGoSubscriptionAndRegion() {
        val message = ApiErrorMapper.mapHttpError(403, null)
        assertTrue(message.contains("Go"))
        assertTrue(message.contains("地区"))
    }

    @Test
    fun mapHttp429MentionsRateLimitOrQuotaAndRetryAfter() {
        val plain = ApiErrorMapper.mapHttpError(429, null)
        assertTrue(plain.contains("频繁") || plain.contains("额度"))
        assertFalse(plain.contains("秒"))
        val withWait = ApiErrorMapper.mapHttpError(429, null, retryAfterSeconds = 30)
        assertTrue(withWait.contains("30 秒"))
        assertEquals(plain, ApiErrorMapper.mapHttpError(429, null, retryAfterSeconds = 0))
        assertEquals(plain, ApiErrorMapper.mapHttpError(429, null, retryAfterSeconds = -5))
    }

    @Test
    fun mapHttp5xxMentionsServiceUnavailableAndCode() {
        for (code in listOf(500, 502, 503, 599)) {
            val message = ApiErrorMapper.mapHttpError(code, "<html>Bad Gateway</html>")
            assertTrue(message.contains("服务暂时不可用"))
            assertTrue(message.contains(code.toString()))
        }
    }

    @Test
    fun mapHttp400ExtractsBriefFromBody() {
        val body = """{"type":"error","error":{"type":"invalid_request_error","message":"max_tokens is too large: 4096"}}"""
        val message = ApiErrorMapper.mapHttpError(400, body)
        assertTrue(message.contains("max_tokens is too large: 4096"))
        assertTrue(message.length <= 160)
        val generic = ApiErrorMapper.mapHttpError(400, "")
        assertTrue(generic.contains("400"))
        assertTrue(generic.isNotBlank())
    }

    @Test
    fun mapHttpErrorNeverIncludesWholeLongBody() {
        val longMessage = "x".repeat(1000) + "TAIL_MARKER"
        val body = """{"error":{"message":"$longMessage"}}"""
        val message = ApiErrorMapper.mapHttpError(400, body)
        assertTrue(message.length <= 160)
        assertFalse(message.contains("TAIL_MARKER"))
        assertFalse(message.contains("x".repeat(200)))
    }

    @Test
    fun mapHttpOtherCodesAreConciseChinese() {
        assertTrue(ApiErrorMapper.mapHttpError(404, null).contains("404"))
        assertTrue(ApiErrorMapper.mapHttpError(405, null).contains("405"))
        val unknown = ApiErrorMapper.mapHttpError(418, """{"message":"teapot"}""")
        assertTrue(unknown.contains("418"))
        assertTrue(unknown.contains("teapot"))
        assertTrue(ApiErrorMapper.mapHttpError(418, null).length <= 160)
    }

    @Test
    fun extractErrorMessageHandlesCommonJsonShapes() {
        assertEquals("Unauthorized", ApiErrorMapper.extractErrorMessage("""{"type":"error","error":{"type":"AuthError","message":"Unauthorized"}}"""))
        assertEquals("Bad request", ApiErrorMapper.extractErrorMessage("""{"error":{"message":"Bad request"}}"""))
        assertEquals("Quota exceeded", ApiErrorMapper.extractErrorMessage("""{"error":"Quota exceeded"}"""))
        assertEquals("top message", ApiErrorMapper.extractErrorMessage("""{"message":"top message"}"""))
        assertEquals("detail text", ApiErrorMapper.extractErrorMessage("""{"detail":"detail text"}"""))
        assertEquals("nested detail", ApiErrorMapper.extractErrorMessage("""{"detail":{"message":"nested detail"}}"""))
        assertEquals("server_error", ApiErrorMapper.extractErrorMessage("""{"error":{"type":"server_error"}}"""))
    }

    @Test
    fun extractErrorMessageHandlesPlainTextAndHtml() {
        assertEquals("502 Bad Gateway", ApiErrorMapper.extractErrorMessage("  <html><body><h1>502 Bad Gateway</h1></body></html> "))
        assertEquals("plain error", ApiErrorMapper.extractErrorMessage("plain error\n"))
        assertEquals("A & B", ApiErrorMapper.extractErrorMessage("<p>A &amp; B</p>"))
        assertEquals("Hello world", ApiErrorMapper.extractErrorMessage("<style>x{}</style><p>Hello <b>world</b></p>"))
        assertTrue(ApiErrorMapper.extractErrorMessage("<p>" + "长".repeat(500) + "</p>")!!.length <= 300)
    }

    @Test
    fun extractErrorMessageReturnsNullForEmptyOrMalformedJson() {
        assertNull(ApiErrorMapper.extractErrorMessage(null))
        assertNull(ApiErrorMapper.extractErrorMessage(""))
        assertNull(ApiErrorMapper.extractErrorMessage("   "))
        assertNull(ApiErrorMapper.extractErrorMessage("{"))
        assertNull(ApiErrorMapper.extractErrorMessage("[]"))
        assertNull(ApiErrorMapper.extractErrorMessage("""{"unrelated":1}"""))
    }

    @Test
    fun mapExceptionDistinguishesTimeoutDnsAndNetwork() {
        val timeout = ApiErrorMapper.mapException(SocketTimeoutException("Read timed out"))
        assertTrue(timeout.contains("超时"))
        val dns = ApiErrorMapper.mapException(UnknownHostException("api.opencode.ai"))
        assertTrue(dns.contains("域名"))
        val connect = ApiErrorMapper.mapException(ConnectException("Connection refused"))
        assertTrue(connect.contains("无法连接服务器"))
        val noRoute = ApiErrorMapper.mapException(NoRouteToHostException("No route to host"))
        assertTrue(noRoute.contains("网络不可用"))
        val ssl = ApiErrorMapper.mapException(SSLException("handshake failed"))
        assertTrue(ssl.contains("安全连接"))
        val generic = ApiErrorMapper.mapException(IOException("something odd"))
        assertTrue(generic.contains("网络异常"))
        for (message in listOf(timeout, dns, connect, noRoute, ssl, generic)) {
            assertTrue(message.isNotBlank())
            assertTrue(message.length <= 160)
        }
    }

    @Test
    fun mapExceptionUsesMessagesForPlainIoExceptions() {
        assertTrue(ApiErrorMapper.mapException(IOException("request timed out")).contains("超时"))
        assertTrue(ApiErrorMapper.mapException(IOException("Unable to resolve host \"api.opencode.ai\"")).contains("域名"))
        assertTrue(ApiErrorMapper.mapException(IOException("network is unreachable")).contains("网络不可用"))
        assertTrue(ApiErrorMapper.mapException(IOException("Canceled")).contains("中断"))
    }

    @Test
    fun apiExceptionCarriesCodeAndUserMessage() {
        val error = ApiException(429, "请求过于频繁或额度已用尽，请稍后重试")
        assertEquals(429, error.code)
        assertNotNull(error.userMessage)
        assertEquals("请求过于频繁或额度已用尽，请稍后重试", error.message)
        assertTrue(error is Exception)
    }
}

