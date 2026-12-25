package com.qingyu.aichat.net

import com.qingyu.aichat.data.SearchSource
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.nio.charset.Charset
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.GZIPInputStream
import javax.net.ssl.SSLException

/**
 * 联网搜索客户端：按引擎抓取结果页并清洗；auto 模式按 bing → anysearch → duckduckgo → searxng 依次回退。
 * 只依赖 HttpURLConnection，可在 Android 与 JVM 上运行。
 */
class SearchClient(private val userAgent: String) {

    data class SearchOutcome(val sources: List<SearchSource>, val engine: String, val error: String?)

    private class CancelledException : Exception()

    private data class RawResponse(val code: Int, val body: String)

    /** 执行搜索。engine 为 auto（或空）时自动回退；否则只尝试指定引擎。 */
    fun search(
        query: String,
        engine: String,
        maxResults: Int,
        cancelFlag: AtomicBoolean,
        connectionRef: AtomicReference<HttpURLConnection?>
    ): SearchOutcome {
        val q = query.trim()
        val requested = engine.trim().lowercase(Locale.ROOT).ifEmpty { ENGINE_AUTO }
        if (q.isEmpty()) return SearchOutcome(emptyList(), requested, "搜索关键词为空")
        if (maxResults <= 0) return SearchOutcome(emptyList(), requested, "搜索结果数量无效")
        val chain: List<String> = when (requested) {
            ENGINE_AUTO -> listOf(ENGINE_BING, ENGINE_ANYSEARCH, ENGINE_DUCKDUCKGO, ENGINE_SEARXNG)
            ENGINE_BING, ENGINE_ANYSEARCH, ENGINE_DUCKDUCKGO, ENGINE_SEARXNG -> listOf(requested)
            else -> return SearchOutcome(emptyList(), requested, "不支持的搜索引擎：$requested")
        }
        val failures = ArrayList<String>()
        return try {
            for (name in chain) {
                if (cancelFlag.get()) return cancelled(requested)
                val cleaned = when (name) {
                    ENGINE_BING -> runBing(q, maxResults, cancelFlag, connectionRef, failures)
                    ENGINE_ANYSEARCH -> runAnySearch(q, maxResults, cancelFlag, connectionRef, failures)
                    ENGINE_DUCKDUCKGO -> runDuckDuckGo(q, maxResults, cancelFlag, connectionRef, failures)
                    else -> runSearxng(q, maxResults, cancelFlag, connectionRef, failures)
                }
                if (cleaned.isNotEmpty()) {
                    if (cancelFlag.get()) return cancelled(requested)
                    return SearchOutcome(cleaned, name, null)
                }
            }
            if (cancelFlag.get()) return cancelled(requested)
            val details = failures.joinToString("；")
            val message = if (details.isEmpty()) "联网搜索失败" else clipText("联网搜索失败：$details", 160)
            SearchOutcome(emptyList(), requested, message)
        } catch (e: CancelledException) {
            cancelled(requested)
        } catch (e: Exception) {
            if (cancelFlag.get()) {
                cancelled(requested)
            } else {
                val reason = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                SearchOutcome(emptyList(), requested, clipText("联网搜索失败：$reason", 160))
            }
        }
    }

    private fun cancelled(requested: String): SearchOutcome {
        return SearchOutcome(emptyList(), requested, "搜索已取消")
    }

    private fun runBing(query: String, maxResults: Int, cancelFlag: AtomicBoolean, connectionRef: AtomicReference<HttpURLConnection?>, failures: MutableList<String>): List<SearchSource> {
        val url = "$BING_URL?q=" + urlEncode(query)
        return try {
            val response = execute("GET", url, mapOf("Accept-Language" to ACCEPT_LANGUAGE), null, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS, cancelFlag, connectionRef)
            if (response.code !in 200..299) {
                failures.add("Bing HTTP ${response.code}")
                return emptyList()
            }
            val raw = SearchParsers.parseBing(response.body)
            if (raw.isEmpty()) {
                failures.add("Bing 无结果")
                return emptyList()
            }
            val cleaned = SearchCleaner.clean(query, raw, maxResults)
            if (cleaned.isEmpty()) failures.add("Bing 结果不相关")
            cleaned
        } catch (e: IOException) {
            failures.add("Bing ${ioReason(e)}")
            emptyList()
        }
    }

    private fun runAnySearch(query: String, maxResults: Int, cancelFlag: AtomicBoolean, connectionRef: AtomicReference<HttpURLConnection?>, failures: MutableList<String>): List<SearchSource> {
        return try {
            val payload = JSONObject().put("query", query).put("max_results", maxResults).toString().toByteArray(Charsets.UTF_8)
            val headers = mapOf("Content-Type" to "application/json", "Accept" to "application/json")
            val response = execute("POST", ANYSEARCH_URL, headers, payload, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS, cancelFlag, connectionRef)
            if (response.code !in 200..299) {
                failures.add("AnySearch HTTP ${response.code}")
                return emptyList()
            }
            val raw = SearchParsers.parseAnySearch(response.body)
            if (raw.isEmpty()) {
                failures.add("AnySearch 无结果")
                return emptyList()
            }
            val cleaned = SearchCleaner.clean(query, raw, maxResults)
            if (cleaned.isEmpty()) failures.add("AnySearch 结果不相关")
            cleaned
        } catch (e: IOException) {
            failures.add("AnySearch ${ioReason(e)}")
            emptyList()
        }
    }

    private fun runDuckDuckGo(query: String, maxResults: Int, cancelFlag: AtomicBoolean, connectionRef: AtomicReference<HttpURLConnection?>, failures: MutableList<String>): List<SearchSource> {
        val url = "$DDG_URL?q=" + urlEncode(query)
        return try {
            val response = execute("GET", url, mapOf("Accept-Language" to ACCEPT_LANGUAGE), null, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS, cancelFlag, connectionRef)
            if (response.code !in 200..299) {
                failures.add("DuckDuckGo HTTP ${response.code}")
                return emptyList()
            }
            val raw = SearchParsers.parseDuckDuckGoLite(response.body)
            if (raw.isEmpty()) {
                failures.add("DuckDuckGo 无结果")
                return emptyList()
            }
            val cleaned = SearchCleaner.clean(query, raw, maxResults)
            if (cleaned.isEmpty()) failures.add("DuckDuckGo 结果不相关")
            cleaned
        } catch (e: IOException) {
            failures.add("DuckDuckGo ${ioReason(e)}")
            emptyList()
        }
    }

    private fun runSearxng(query: String, maxResults: Int, cancelFlag: AtomicBoolean, connectionRef: AtomicReference<HttpURLConnection?>, failures: MutableList<String>): List<SearchSource> {
        var lastFailure = "无可用实例"
        for (instance in SEARXNG_INSTANCES) {
            if (cancelFlag.get()) throw CancelledException()
            val url = "$instance/search?q=" + urlEncode(query) + "&format=json"
            try {
                val response = execute("GET", url, mapOf("Accept" to "application/json"), null, SEARXNG_TIMEOUT_MS, SEARXNG_TIMEOUT_MS, cancelFlag, connectionRef)
                if (response.code !in 200..299) {
                    lastFailure = "HTTP ${response.code}"
                    continue
                }
                val raw = SearchParsers.parseSearxng(response.body)
                if (raw.isEmpty()) {
                    lastFailure = "无结果"
                    continue
                }
                val cleaned = SearchCleaner.clean(query, raw, maxResults)
                if (cleaned.isNotEmpty()) return cleaned
                lastFailure = "结果不相关"
            } catch (e: IOException) {
                lastFailure = ioReason(e)
            }
        }
        failures.add("SearXNG 全部实例失败（$lastFailure）")
        return emptyList()
    }

    private fun execute(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: ByteArray?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        cancelFlag: AtomicBoolean,
        connectionRef: AtomicReference<HttpURLConnection?>
    ): RawResponse {
        if (cancelFlag.get()) throw CancelledException()
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = connectTimeoutMs
        conn.readTimeout = readTimeoutMs
        conn.useCaches = false
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", userAgent)
        conn.setRequestProperty("Accept-Encoding", "identity")
        for ((key, value) in headers) conn.setRequestProperty(key, value)
        if (body != null) {
            conn.doOutput = true
            conn.doInput = true
            conn.setFixedLengthStreamingMode(body.size)
        }
        connectionRef.set(conn)
        try {
            if (cancelFlag.get()) throw CancelledException()
            if (body != null) {
                conn.outputStream.use { it.write(body) }
            }
            if (cancelFlag.get()) throw CancelledException()
            val code = conn.responseCode
            val text = if (code in 200..299) {
                conn.inputStream.use { readText(it, conn.contentEncoding, conn.contentType) }
            } else {
                try {
                    val stream = conn.errorStream
                    if (stream != null) stream.use { readText(it, conn.contentEncoding, conn.contentType) } else ""
                } catch (e: IOException) {
                    ""
                }
            }
            if (cancelFlag.get()) throw CancelledException()
            return RawResponse(code, text)
        } catch (e: IOException) {
            if (cancelFlag.get()) throw CancelledException() else throw e
        } finally {
            connectionRef.compareAndSet(conn, null)
            try {
                conn.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    private fun readText(stream: InputStream, contentEncoding: String?, contentType: String?): String {
        val input = if (contentEncoding?.contains("gzip", ignoreCase = true) == true) GZIPInputStream(stream) else stream
        val charset = charsetOf(contentType)
        val out = ByteArrayOutputStream()
        input.use { source ->
            val buffer = ByteArray(8192)
            var total = 0
            while (total < MAX_BODY_BYTES) {
                val read = source.read(buffer)
                if (read < 0) break
                val take = minOf(read, MAX_BODY_BYTES - total)
                out.write(buffer, 0, take)
                total += take
                if (take < read) break
            }
        }
        return String(out.toByteArray(), charset)
    }

    private fun charsetOf(contentType: String?): Charset {
        if (contentType != null) {
            val match = CHARSET.find(contentType)
            if (match != null) {
                val name = match.groupValues[1].trim().trim('"')
                try {
                    return Charset.forName(name)
                } catch (e: Exception) {
                    // fall through to UTF-8
                }
            }
        }
        return Charsets.UTF_8
    }

    private fun urlEncode(value: String): String {
        return URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    }

    private fun ioReason(e: IOException): String {
        return when (e) {
            is SocketTimeoutException -> "超时"
            is UnknownHostException -> "域名解析失败"
            is ConnectException -> "无法连接"
            is SSLException -> "TLS 握手失败"
            else -> "网络错误"
        }
    }

    private companion object {
        const val ENGINE_AUTO = "auto"
        const val ENGINE_BING = "bing"
        const val ENGINE_ANYSEARCH = "anysearch"
        const val ENGINE_DUCKDUCKGO = "duckduckgo"
        const val ENGINE_SEARXNG = "searxng"

        const val BING_URL = "https://www.bing.com/search"
        const val ANYSEARCH_URL = "https://api.anysearch.com/v1/search"
        const val DDG_URL = "https://lite.duckduckgo.com/lite/"
        const val ACCEPT_LANGUAGE = "zh-CN,zh;q=0.9,en;q=0.8"

        const val CONNECT_TIMEOUT_MS = 4000
        const val READ_TIMEOUT_MS = 8000
        const val SEARXNG_TIMEOUT_MS = 4000
        const val MAX_BODY_BYTES = 2 * 1024 * 1024

        val SEARXNG_INSTANCES = listOf(
            "https://opnxng.com",
            "https://priv.au",
            "https://searx.be",
            "https://searx.tiekoetter.com",
            "https://search.inetol.net",
            "https://paulgo.io"
        )

        val CHARSET = Regex("""charset\s*=\s*"?([^"\s;]+)""", RegexOption.IGNORE_CASE)
    }
}

