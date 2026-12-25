package com.qingyu.aichat.update

import com.qingyu.aichat.net.ApiErrorMapper
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.GZIPInputStream
import javax.net.ssl.SSLHandshakeException

/**
 * 从公开更新源检查更新并下载 APK。仅用 HttpURLConnection，手动跟随有限次重定向（逐跳校验来源策略），
 * 下载过程中校验字节数与 SHA-256；网络中断/不完整时保留已下载的分片并用 Range 续传，最多重试 2 次。
 */
class UpdateClient(private val userAgent: String) {

    fun fetchManifest(manifestUrl: String): UpdateManifest {
        val trimmed = manifestUrl.trim()
        if (trimmed.isEmpty()) throw UpdateException("未配置更新源")
        if (!UpdateUrlPolicy.isAllowed(trimmed)) throw UpdateException("更新源地址无效（必须使用 https）")
        val url = try {
            URL(trimmed)
        } catch (e: Exception) {
            throw UpdateException("更新源地址无效")
        }
        if (url.userInfo != null) throw UpdateException("更新源地址无效")
        val (text, finalUrl) = fetchText(url)
        // 以重定向后的最终地址为基准解析相对 APK 地址，保证同源同目录校验仍然有意义。
        return UpdateManifestParser.parse(text, finalUrl.toString())
    }

    /**
     * 按优先级依次检查更新源，单个源不可用或返回旧版本时继续尝试镜像。
     * 优先返回第一个比当前已安装版本更新的清单；所有源都可达但没有更新时，
     * 返回其中版本号最高的清单。只有全部源都不可用（或清单均无效）时才抛出首个错误。
     */
    fun fetchLatestManifest(manifestUrls: List<String>, currentVersionCode: Int): UpdateManifest {
        val sources = manifestUrls.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (sources.isEmpty()) throw UpdateException("未配置更新源")
        var best: UpdateManifest? = null
        var firstError: UpdateException? = null
        for (source in sources) {
            try {
                val candidate = fetchManifest(source)
                val currentBest = best
                if (currentBest == null || candidate.versionCode > currentBest.versionCode) {
                    best = candidate
                }
                // 已找到一个能升级的清单，不必再请求后续镜像（也避免发布不同步时出现版本回退）。
                if (candidate.versionCode > currentVersionCode) break
            } catch (e: UpdateException) {
                if (firstError == null) firstError = e
            }
        }
        best?.let { return it }
        throw firstError ?: UpdateException("所有更新源均不可用")
    }

    fun downloadApk(
        manifest: UpdateManifest,
        destDir: File,
        cancelFlag: AtomicBoolean,
        connectionRef: AtomicReference<HttpURLConnection?>,
        onProgress: (Long, Long) -> Unit
    ): File {
        if (!UpdateUrlPolicy.isAllowed(manifest.apkUrl)) throw UpdateException("更新包地址无效")
        if (!destDir.exists() && !destDir.mkdirs()) throw UpdateException("无法创建更新缓存目录")
        val canonicalDir = destDir.canonicalFile
        val target = File(canonicalDir, manifest.apkFileName)
        if (target.parentFile?.canonicalFile != canonicalDir) throw UpdateException("更新包文件名无效")
        val part = File(canonicalDir, manifest.apkFileName + ".part")
        if (part.exists() && !part.isFile) part.delete()
        if (part.isFile && part.length() == manifest.size) {
            try {
                verifyDigest(part, manifest)
            } catch (_: UpdateException) {
                part.delete()
            }
            // 校验通过但替换目标失败时保留分片，重试可直接再次校验并提交。
            if (part.isFile) return commitPart(part, target)
        } else if (part.isFile && part.length() > manifest.size) {
            part.delete()
        }
        var lastError: UpdateException? = null
        for (attempt in 0..MAX_DOWNLOAD_RETRIES) {
            if (cancelFlag.get()) {
                part.delete()
                throw UpdateCancelledException()
            }
            val startOffset = if (part.isFile) part.length().coerceAtMost(manifest.size) else 0L
            onProgress(startOffset, manifest.size)
            try {
                downloadOnce(manifest, part, cancelFlag, connectionRef, onProgress)
                verifyDigest(part, manifest)
                return commitPart(part, target)
            } catch (e: UpdateCancelledException) {
                part.delete()
                throw e
            } catch (e: IOException) {
                if (cancelFlag.get()) {
                    part.delete()
                    throw UpdateCancelledException()
                }
                lastError = UpdateException(ApiErrorMapper.mapException(e))
                if (attempt >= MAX_DOWNLOAD_RETRIES || !isRetryableNetworkError(e)) {
                    // 保留分片：用户再次点击重试时可以从断点继续，避免慢速网络反复从头下载。
                    throw lastError
                }
                try {
                    sleepBeforeRetry(attempt, cancelFlag)
                } catch (cancelled: UpdateCancelledException) {
                    part.delete()
                    throw cancelled
                }
            } catch (e: UpdateException) {
                if (isCommitError(e.message)) throw e
                // 续传可能与服务器上的新文件拼接出坏数据：丢掉分片，从零重新下载一次。
                if (startOffset > 0L && attempt < MAX_DOWNLOAD_RETRIES && isResumableMismatch(e.message)) {
                    part.delete()
                    lastError = e
                    continue
                }
                part.delete()
                throw e
            }
        }
        throw lastError ?: UpdateException("下载失败")
    }

    // ---------- 内部实现 ----------

    private fun fetchText(initialUrl: URL): Pair<String, URL> {
        var current = initialUrl
        var redirects = 0
        while (true) {
            val conn = open(current, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS, "application/json")
            try {
                val code = conn.responseCode
                if (code in REDIRECT_CODES) {
                    val location = conn.getHeaderField("Location")
                    if (location.isNullOrBlank()) throw UpdateException("更新服务重定向缺少目标地址（HTTP $code）")
                    if (redirects >= MAX_REDIRECTS) throw UpdateException("更新源重定向次数过多")
                    current = resolveRedirect(current, location)
                    redirects++
                    continue
                }
                if (code !in 200..299) {
                    val message = if (code == 404) "更新信息不存在（HTTP 404）" else "更新服务返回 HTTP $code"
                    throw UpdateException(message)
                }
                val raw = conn.inputStream
                val stream = if (conn.contentEncoding?.contains("gzip", ignoreCase = true) == true) GZIPInputStream(raw) else raw
                val bytes = stream.use { readLimited(it, MAX_MANIFEST_BYTES) }
                return String(bytes, StandardCharsets.UTF_8) to current
            } catch (e: UpdateException) {
                throw e
            } catch (e: IOException) {
                throw UpdateException(ApiErrorMapper.mapException(e))
            } finally {
                try {
                    conn.disconnect()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun downloadOnce(
        manifest: UpdateManifest,
        part: File,
        cancelFlag: AtomicBoolean,
        connectionRef: AtomicReference<HttpURLConnection?>,
        onProgress: (Long, Long) -> Unit
    ) {
        var current = URL(manifest.apkUrl)
        var redirects = 0
        var offset = if (part.isFile) part.length() else 0L
        if (offset > manifest.size) {
            part.delete()
            offset = 0L
        }
        while (true) {
            if (cancelFlag.get()) throw UpdateCancelledException()
            val conn = open(current, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS, "application/octet-stream")
            if (offset > 0L) conn.setRequestProperty("Range", "bytes=$offset-")
            connectionRef.set(conn)
            try {
                val code = conn.responseCode
                if (code in REDIRECT_CODES) {
                    val location = conn.getHeaderField("Location")
                    if (location.isNullOrBlank()) throw UpdateException("更新服务重定向缺少目标地址（HTTP $code）")
                    if (redirects >= MAX_REDIRECTS) throw UpdateException("更新包重定向次数过多")
                    current = resolveRedirect(current, location)
                    redirects++
                    continue
                }
                if (code == 416 && offset > 0L) {
                    // 分片已失效（例如服务器文件变短），从头重下一次。
                    part.delete()
                    offset = 0L
                    continue
                }
                if (code !in 200..299) {
                    val message = if (code == 404) "安装包不存在（HTTP 404）" else "更新服务返回 HTTP $code"
                    throw UpdateException(message)
                }
                if (cancelFlag.get()) throw UpdateCancelledException()
                val append: Boolean
                val baseOffset: Long
                if (code == 206) {
                    val range = parseContentRange(conn.getHeaderField("Content-Range"))
                        ?: throw UpdateException("安装包范围响应无效")
                    if (range.start != offset) throw UpdateException("安装包范围与请求不一致")
                    if (range.total != null && range.total != manifest.size) {
                        throw UpdateException("安装包大小与更新信息不一致")
                    }
                    if (range.end >= manifest.size) throw UpdateException("安装包大小与更新信息不一致")
                    append = offset > 0L
                    baseOffset = offset
                } else {
                    val announced = conn.contentLengthLong
                    if (announced > 0 && announced != manifest.size) {
                        throw UpdateException("安装包大小与更新信息不一致")
                    }
                    append = false
                    baseOffset = 0L
                }
                if (cancelFlag.get()) throw UpdateCancelledException()
                onProgress(baseOffset, manifest.size)
                var total = baseOffset
                var lastReport = baseOffset
                conn.inputStream.use { stream ->
                    FileOutputStream(part, append).use { out ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            if (cancelFlag.get()) throw UpdateCancelledException()
                            val read = stream.read(buffer)
                            if (read < 0) break
                            total += read
                            if (total > manifest.size) throw UpdateException("安装包大小与更新信息不一致")
                            out.write(buffer, 0, read)
                            if (total - lastReport >= 64L * 1024L || total == manifest.size) {
                                lastReport = total
                                onProgress(total, manifest.size)
                            }
                        }
                    }
                }
                onProgress(total, manifest.size)
                if (total != manifest.size) throw IOException("安装包下载不完整")
                return
            } catch (e: UpdateCancelledException) {
                throw e
            } catch (e: UpdateException) {
                throw e
            } catch (e: IOException) {
                if (cancelFlag.get()) throw UpdateCancelledException()
                throw e
            } catch (e: Exception) {
                if (cancelFlag.get()) throw UpdateCancelledException()
                throw UpdateException("下载失败：" + (e.message?.takeIf { it.isNotBlank() } ?: "请稍后重试"))
            } finally {
                connectionRef.compareAndSet(conn, null)
                try {
                    conn.disconnect()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun parseContentRange(value: String?): ContentRange? {
        val match = CONTENT_RANGE_PATTERN.matchEntire(value?.trim().orEmpty()) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        val totalText = match.groupValues[3]
        val total = if (totalText == "*") null else totalText.toLongOrNull() ?: return null
        if (end < start) return null
        return ContentRange(start, end, total)
    }

    private fun resolveRedirect(base: URL, location: String): URL {
        val next = try {
            URL(base, location.trim())
        } catch (_: Exception) {
            throw UpdateException("重定向地址无效")
        }
        if (next.userInfo != null || !UpdateUrlPolicy.isAllowed(next.toString())) {
            throw UpdateException("重定向地址无效（必须使用 https）")
        }
        if (base.protocol.equals("https", ignoreCase = true) && !next.protocol.equals("https", ignoreCase = true)) {
            throw UpdateException("不允许从 https 重定向到 http")
        }
        return next
    }

    private fun commitPart(part: File, target: File): File {
        if (target.exists() && !target.delete()) throw UpdateException("无法替换旧的更新包")
        if (!part.renameTo(target)) throw UpdateException("无法保存更新包")
        return target
    }

    private fun verifyDigest(file: File, manifest: UpdateManifest) {
        if (!file.isFile) throw UpdateException("更新包不存在")
        if (file.length() != manifest.size) throw UpdateException("安装包大小与更新信息不一致")
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        if (!hex(digest.digest()).equals(manifest.sha256, ignoreCase = true)) {
            throw UpdateException("安装包校验失败，请重试")
        }
    }

    private fun open(url: URL, connectTimeoutMs: Int, readTimeoutMs: Int, accept: String): HttpURLConnection {
        val conn = url.openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        conn.connectTimeout = connectTimeoutMs
        conn.readTimeout = readTimeoutMs
        conn.useCaches = false
        conn.instanceFollowRedirects = false
        conn.setRequestProperty("Accept-Encoding", "identity")
        conn.setRequestProperty("Accept", accept)
        conn.setRequestProperty("User-Agent", userAgent)
        return conn
    }

    private fun readLimited(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (total + read > maxBytes) throw UpdateException("更新信息过大")
            out.write(buffer, 0, read)
            total += read
        }
        return out.toByteArray()
    }

    private fun sleepBeforeRetry(attempt: Int, cancelFlag: AtomicBoolean) {
        var remaining = 600L * (attempt + 1)
        while (remaining > 0) {
            if (cancelFlag.get()) throw UpdateCancelledException()
            val chunk = minOf(remaining, 50L)
            try {
                Thread.sleep(chunk)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw UpdateCancelledException()
            }
            remaining -= chunk
        }
        if (cancelFlag.get()) throw UpdateCancelledException()
    }

    private fun isRetryableNetworkError(e: IOException): Boolean = e !is SSLHandshakeException

    private fun isResumableMismatch(message: String?): Boolean {
        return message == "安装包校验失败，请重试" || message == "安装包大小与更新信息不一致"
    }

    private fun isCommitError(message: String?): Boolean {
        return message == "无法替换旧的更新包" || message == "无法保存更新包"
    }

    private fun hex(bytes: ByteArray): String {
        val builder = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val value = b.toInt() and 0xff
            builder.append(HEX[value ushr 4]).append(HEX[value and 0x0f])
        }
        return builder.toString()
    }

    private data class ContentRange(val start: Long, val end: Long, val total: Long?)

    private companion object {
        const val MAX_DOWNLOAD_RETRIES = 2
        const val MAX_REDIRECTS = 5
        const val MAX_MANIFEST_BYTES = 64 * 1024
        const val CONNECT_TIMEOUT_MS = 15_000
        const val READ_TIMEOUT_MS = 30_000
        const val HEX = "0123456789abcdef"
        val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        val CONTENT_RANGE_PATTERN = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""")
    }
}
