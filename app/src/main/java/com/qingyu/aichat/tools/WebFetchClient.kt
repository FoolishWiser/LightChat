package com.qingyu.aichat.tools

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.MalformedURLException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.GZIPInputStream
import javax.net.ssl.SSLException

data class FetchResult(
    val url: String,
    val finalUrl: String,
    val title: String,
    val description: String,
    val text: String
)

class WebFetchException(message: String) : IOException(message)

/**
 * 公开网页读取客户端：手动跟随有限次重定向、校验 SSRF 策略、限制响应大小并交给 [PageExtractor] 提取正文。
 * 只依赖 HttpURLConnection，可在 Android 与 JVM 上运行。
 */
class WebFetchClient(
    private val browserUserAgent: String,
    private val policy: PublicUrlPolicy = PublicUrlPolicy()
) {

    /**
     * 读取网页。取消时抛出 [InterruptedIOException]（消息为“已取消”），其余失败抛出 [WebFetchException]（中文原因）。
     */
    fun fetch(
        url: String,
        cancelFlag: AtomicBoolean,
        connectionRef: AtomicReference<HttpURLConnection?>
    ): FetchResult {
        try {
            return fetchInternal(url, cancelFlag, connectionRef)
        } catch (e: InterruptedIOException) {
            if (cancelFlag.get() || e.message == CANCELLED_MESSAGE) throw InterruptedIOException(CANCELLED_MESSAGE)
            if (e is SocketTimeoutException) throw WebFetchException("网页读取超时")
            throw WebFetchException("网页读取被中断：${detail(e)}")
        } catch (e: WebFetchException) {
            if (cancelFlag.get()) throw InterruptedIOException(CANCELLED_MESSAGE)
            throw e
        } catch (e: IllegalArgumentException) {
            if (cancelFlag.get()) throw InterruptedIOException(CANCELLED_MESSAGE)
            throw WebFetchException(e.message?.takeIf { it.isNotBlank() } ?: "网址无效")
        } catch (e: UnknownHostException) {
            if (cancelFlag.get()) throw InterruptedIOException(CANCELLED_MESSAGE)
            throw WebFetchException("无法解析域名：${detail(e)}")
        } catch (e: SSLException) {
            if (cancelFlag.get()) throw InterruptedIOException(CANCELLED_MESSAGE)
            throw WebFetchException("安全连接失败：${detail(e)}")
        } catch (e: ConnectException) {
            if (cancelFlag.get()) throw InterruptedIOException(CANCELLED_MESSAGE)
            throw WebFetchException("无法连接网站：${detail(e)}")
        } catch (e: IOException) {
            if (cancelFlag.get()) throw InterruptedIOException(CANCELLED_MESSAGE)
            throw WebFetchException("网页读取失败：${detail(e)}")
        } catch (e: RuntimeException) {
            if (cancelFlag.get()) throw InterruptedIOException(CANCELLED_MESSAGE)
            throw WebFetchException("网页读取失败：${detail(e)}")
        }
    }

    private fun fetchInternal(
        rawUrl: String,
        cancelFlag: AtomicBoolean,
        connectionRef: AtomicReference<HttpURLConnection?>
    ): FetchResult {
        checkCancelled(cancelFlag)
        var current: URL = policy.resolveAndValidate(rawUrl)
        checkCancelled(cancelFlag)
        var redirects = 0
        while (true) {
            checkCancelled(cancelFlag)
            val conn = current.openConnection() as? HttpURLConnection
                ?: throw WebFetchException("不支持读取该类型内容")
            connectionRef.set(conn)
            try {
                configure(conn)
                checkCancelled(cancelFlag, conn)
                conn.connect()
                checkCancelled(cancelFlag, conn)
                val code = conn.responseCode
                checkCancelled(cancelFlag, conn)
                if (code in REDIRECT_CODES) {
                    if (redirects >= MAX_REDIRECTS) throw WebFetchException("重定向次数过多")
                    val location = conn.getHeaderField("Location")
                    if (location.isNullOrBlank()) throw WebFetchException("重定向缺少新的地址")
                    checkCancelled(cancelFlag, conn)
                    val next = resolveRedirect(current, location)
                    if (current.protocol.equals("https", ignoreCase = true) &&
                        next.protocol.equals("http", ignoreCase = true)
                    ) {
                        throw WebFetchException("不允许从 https 重定向到 http")
                    }
                    redirects++
                    current = next
                    continue
                }
                if (code !in 200..299) throw WebFetchException("网页读取失败（HTTP $code）")
                val contentType = conn.contentType
                val mime = mainMime(contentType)
                if (mime.isNotEmpty() && mime !in ALLOWED_MIME_TYPES) {
                    throw WebFetchException("不支持读取该类型内容：$mime")
                }
                val bytes = readBody(conn, conn.getHeaderField("Content-Encoding").orEmpty(), cancelFlag)
                checkCancelled(cancelFlag, conn)
                val effectiveContentType: String? = if (mime.isEmpty()) {
                    if (looksLikeHtml(bytes)) {
                        "text/html"
                    } else {
                        throw WebFetchException("不支持读取该类型内容")
                    }
                } else {
                    contentType
                }
                val finalUrl = current.toString()
                val extracted = PageExtractor.extract(bytes, effectiveContentType, finalUrl)
                val title = extracted.title.trim().ifEmpty { current.host?.takeIf { it.isNotBlank() } ?: "" }
                val description = extracted.description.trim().ifEmpty { summarize(extracted.text) }
                return FetchResult(rawUrl, finalUrl, title, description, extracted.text)
            } finally {
                connectionRef.compareAndSet(conn, null)
                conn.disconnect()
            }
        }
    }

    private fun configure(conn: HttpURLConnection) {
        conn.requestMethod = "GET"
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = READ_TIMEOUT_MS
        conn.instanceFollowRedirects = false
        conn.useCaches = false
        conn.setRequestProperty("Accept", ACCEPT_HEADER)
        conn.setRequestProperty("Accept-Language", ACCEPT_LANGUAGE)
        conn.setRequestProperty("User-Agent", browserUserAgent)
        conn.setRequestProperty("Accept-Encoding", "identity")
    }

    private fun resolveRedirect(base: URL, location: String): URL {
        val target = try {
            URL(base, location.trim())
        } catch (e: MalformedURLException) {
            throw WebFetchException("重定向地址无效")
        }
        return try {
            policy.resolveAndValidate(target.toString())
        } catch (e: IllegalArgumentException) {
            throw WebFetchException(e.message?.takeIf { it.isNotBlank() } ?: "重定向地址无效")
        }
    }

    private fun readBody(conn: HttpURLConnection, contentEncoding: String, cancelFlag: AtomicBoolean): ByteArray {
        checkCancelled(cancelFlag, conn)
        val raw: InputStream = conn.inputStream ?: ByteArrayInputStream(ByteArray(0))
        raw.use { rawStream ->
            val input: InputStream = if (contentEncoding.contains("gzip", ignoreCase = true)) {
                GZIPInputStream(rawStream)
            } else {
                rawStream
            }
            input.use { stream ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(READ_BUFFER_SIZE)
                while (true) {
                    checkCancelled(cancelFlag, conn)
                    val read = stream.read(buffer)
                    checkCancelled(cancelFlag, conn)
                    if (read < 0) break
                    if (read == 0) continue
                    if (out.size() + read > MAX_BYTES) throw WebFetchException("网页内容过大（超过 2MB）")
                    out.write(buffer, 0, read)
                }
                return out.toByteArray()
            }
        }
    }

    private fun checkCancelled(cancelFlag: AtomicBoolean, conn: HttpURLConnection? = null) {
        if (cancelFlag.get()) {
            conn?.disconnect()
            throw InterruptedIOException(CANCELLED_MESSAGE)
        }
    }

    private fun mainMime(contentType: String?): String {
        return contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
    }

    private fun summarize(text: String): String {
        val singleLine = WHITESPACE.replace(text, " ").trim()
        if (singleLine.isEmpty()) return ""
        if (singleLine.codePointCount(0, singleLine.length) <= DESCRIPTION_MAX_CODE_POINTS) return singleLine
        val end = singleLine.offsetByCodePoints(0, DESCRIPTION_MAX_CODE_POINTS)
        return singleLine.substring(0, end).trimEnd() + "…"
    }

    private fun looksLikeHtml(bytes: ByteArray): Boolean {
        var index = 0
        if (bytes.size >= 3 && unsigned(bytes[0]) == 0xEF && unsigned(bytes[1]) == 0xBB && unsigned(bytes[2]) == 0xBF) {
            index = 3
        }
        while (index < bytes.size) {
            val value = unsigned(bytes[index])
            if (value == 0x20 || value == 0x09 || value == 0x0A || value == 0x0D || value == 0x0C) {
                index++
                continue
            }
            return value == 0x3C
        }
        return false
    }

    private fun detail(error: Throwable): String {
        val message = error.message?.trim()
        return if (message.isNullOrEmpty()) error.javaClass.simpleName else message
    }

    private fun unsigned(value: Byte): Int = value.toInt() and 0xFF

    private companion object {
        const val CONNECT_TIMEOUT_MS = 15_000
        const val READ_TIMEOUT_MS = 30_000
        const val MAX_REDIRECTS = 3
        const val MAX_BYTES = 2 * 1024 * 1024
        const val READ_BUFFER_SIZE = 8192
        const val DESCRIPTION_MAX_CODE_POINTS = 160
        const val CANCELLED_MESSAGE = "已取消"
        const val ACCEPT_HEADER = "text/html,application/xhtml+xml,text/plain;q=0.9,text/markdown;q=0.8,application/json;q=0.7"
        const val ACCEPT_LANGUAGE = "zh-CN,zh;q=0.9,en;q=0.8"
        val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        val ALLOWED_MIME_TYPES = setOf(
            "text/html", "application/xhtml+xml", "text/plain", "text/markdown", "application/json"
        )
        val WHITESPACE = Regex("\\s+")
    }
}
