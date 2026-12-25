package com.qingyu.aichat.update

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class UpdateClientTest {

    private var server: HttpServer? = null
    private var tempRoot: File? = null

    @After
    fun tearDown() {
        try {
            server?.stop(0)
        } catch (_: Exception) {
        }
        tempRoot?.deleteRecursively()
    }

    private fun startServer(handler: (HttpExchange) -> Unit): String {
        val created = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        created.createContext("/") { exchange ->
            try {
                handler(exchange)
            } catch (_: Exception) {
            } finally {
                try {
                    exchange.close()
                } catch (_: Exception) {
                }
            }
        }
        created.start()
        server = created
        return "http://127.0.0.1:${created.address.port}"
    }

    private fun respond(exchange: HttpExchange, code: Int, body: ByteArray, contentType: String = "application/json") {
        exchange.responseHeaders.add("Content-Type", contentType)
        exchange.sendResponseHeaders(code, body.size.toLong())
        exchange.responseBody.use { it.write(body) }
    }

    private fun updateJson(
        apkName: String,
        apkBytes: ByteArray,
        versionCode: Int = 2,
        versionName: String = "1.1.0"
    ): String {
        return """{"schema":1,"versionCode":$versionCode,"versionName":"$versionName","apk":"$apkName","sha256":"${sha256(apkBytes)}","size":${apkBytes.size},"minSdk":26,"notes":"测试更新"}"""
    }

    private fun manifestFor(base: String, apkName: String, apkBytes: ByteArray): UpdateManifest {
        return UpdateManifest(
            versionCode = 2,
            versionName = "1.1.0",
            apkUrl = "$base/lightchat-token/$apkName",
            apkFileName = apkName,
            sha256 = sha256(apkBytes),
            size = apkBytes.size.toLong(),
            minSdk = 26,
            notes = "测试更新"
        )
    }

    private fun sha256(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun newUpdatesDir(): File {
        val root = Files.createTempDirectory("qingyu-update-test").toFile()
        tempRoot = root
        return File(root, "updates")
    }

    private fun updateError(block: () -> Unit): String {
        try {
            block()
        } catch (e: UpdateException) {
            return e.message.orEmpty()
        }
        throw AssertionError("expected UpdateException")
    }

    @Test
    fun fetchManifestParsesJsonFromServer() {
        val apkBytes = byteArrayOf(1, 2, 3)
        val json = updateJson("qingyu-1.1.0-release.apk", apkBytes)
        val base = startServer { exchange ->
            respond(exchange, 200, json.toByteArray(Charsets.UTF_8))
        }
        val manifest = UpdateClient("QingyuChat/1.1.0 (Android; Test)")
            .fetchManifest("$base/lightchat-token/update.json")
        assertEquals(2, manifest.versionCode)
        assertEquals("1.1.0", manifest.versionName)
        assertEquals("$base/lightchat-token/qingyu-1.1.0-release.apk", manifest.apkUrl)
        assertEquals(apkBytes.size.toLong(), manifest.size)
        assertEquals(26, manifest.minSdk)
    }

    @Test
    fun fetchManifestReportsHttpErrorsAndOversizedBody() {
        val base = startServer { exchange ->
            if (exchange.requestURI.path.endsWith("missing.json")) {
                respond(exchange, 404, byteArrayOf())
            } else {
                respond(exchange, 200, ByteArray(70 * 1024) { 'x'.code.toByte() })
            }
        }
        val client = UpdateClient("test-agent")
        try {
            client.fetchManifest("$base/lightchat-token/missing.json")
            throw AssertionError("expected UpdateException")
        } catch (e: UpdateException) {
            assertTrue(e.message!!.contains("404"))
        }
        try {
            client.fetchManifest("$base/lightchat-token/update.json")
            throw AssertionError("expected UpdateException")
        } catch (e: UpdateException) {
            assertTrue(e.message!!.contains("过大"))
        }
    }

    @Test
    fun fetchLatestManifestPrefersPrimaryWhenItAlreadyOffersAnUpdate() {
        val apkBytes = byteArrayOf(4, 5, 6)
        val requested = CopyOnWriteArrayList<String>()
        val base = startServer { exchange ->
            requested.add(exchange.requestURI.path)
            when (exchange.requestURI.path) {
                "/gitee/update.json" -> respond(exchange, 200, updateJson("primary.apk", apkBytes, versionCode = 8, versionName = "1.8.0").toByteArray())
                "/github/update.json" -> respond(exchange, 200, updateJson("mirror.apk", apkBytes, versionCode = 9, versionName = "1.9.0").toByteArray())
                else -> respond(exchange, 404, byteArrayOf())
            }
        }
        val manifest = UpdateClient("test-agent").fetchLatestManifest(
            listOf("$base/gitee/update.json", "$base/github/update.json"), currentVersionCode = 6
        )
        assertEquals(8, manifest.versionCode)
        assertEquals("$base/gitee/primary.apk", manifest.apkUrl)
        assertEquals(listOf("/gitee/update.json"), requested)
    }

    @Test
    fun fetchLatestManifestFallsBackToMirrorWhenPrimaryFailsOrIsOlder() {
        val apkBytes = byteArrayOf(7, 8, 9)
        val base = startServer { exchange ->
            when (exchange.requestURI.path) {
                "/missing/update.json" -> respond(exchange, 404, byteArrayOf())
                "/old/update.json" -> respond(exchange, 200, updateJson("old.apk", apkBytes, versionCode = 5, versionName = "1.3.1").toByteArray())
                "/github/update.json" -> respond(exchange, 200, updateJson("mirror.apk", apkBytes, versionCode = 6, versionName = "1.4.0").toByteArray())
                else -> respond(exchange, 404, byteArrayOf())
            }
        }
        val client = UpdateClient("test-agent")
        val afterMissing = client.fetchLatestManifest(
            listOf("$base/missing/update.json", "$base/github/update.json"), currentVersionCode = 5
        )
        assertEquals(6, afterMissing.versionCode)
        assertEquals("$base/github/mirror.apk", afterMissing.apkUrl)
        val afterOld = client.fetchLatestManifest(
            listOf("$base/old/update.json", "$base/github/update.json"), currentVersionCode = 5
        )
        assertEquals("1.4.0", afterOld.versionName)
        assertEquals("$base/github/mirror.apk", afterOld.apkUrl)
    }

    @Test
    fun fetchLatestManifestReturnsHighestReachableVersionWhenAlreadyUpToDate() {
        val apkBytes = byteArrayOf(1)
        val requested = CopyOnWriteArrayList<String>()
        val base = startServer { exchange ->
            requested.add(exchange.requestURI.path)
            when (exchange.requestURI.path) {
                "/gitee/update.json" -> respond(exchange, 200, updateJson("primary.apk", apkBytes, versionCode = 5, versionName = "1.3.1").toByteArray())
                "/github/update.json" -> respond(exchange, 200, updateJson("mirror.apk", apkBytes, versionCode = 6, versionName = "1.4.0").toByteArray())
                else -> respond(exchange, 404, byteArrayOf())
            }
        }
        val manifest = UpdateClient("test-agent").fetchLatestManifest(
            listOf("$base/gitee/update.json", "$base/github/update.json"), currentVersionCode = 6
        )
        assertEquals(6, manifest.versionCode)
        assertEquals("$base/github/mirror.apk", manifest.apkUrl)
        assertEquals(listOf("/gitee/update.json", "/github/update.json"), requested)
    }

    @Test
    fun fetchLatestManifestSkipsInvalidSourceAndReportsFirstErrorWhenAllFail() {
        val apkBytes = byteArrayOf(2)
        val base = startServer { exchange ->
            when (exchange.requestURI.path) {
                "/invalid/update.json" -> respond(exchange, 200, "not json".toByteArray())
                "/unavailable/update.json" -> respond(exchange, 503, byteArrayOf())
                "/github/update.json" -> respond(exchange, 200, updateJson("mirror.apk", apkBytes, versionCode = 7, versionName = "1.5.0").toByteArray())
                else -> respond(exchange, 404, byteArrayOf())
            }
        }
        val client = UpdateClient("test-agent")
        val recovered = client.fetchLatestManifest(
            listOf("$base/invalid/update.json", "$base/github/update.json"), currentVersionCode = 6
        )
        assertEquals(7, recovered.versionCode)
        assertEquals("更新服务返回 HTTP 503", updateError {
            client.fetchLatestManifest(
                listOf("$base/unavailable/update.json", "$base/missing/update.json"), currentVersionCode = 6
            )
        })
        assertTrue(updateError {
            client.fetchLatestManifest(listOf(" ", ""), currentVersionCode = 6)
        }.contains("未配置"))
    }

    @Test
    fun downloadApkVerifiesSizeAndSha256AndReportsProgress() {
        val apkBytes = ByteArray(200_000) { (it % 251).toByte() }
        val base = startServer { exchange ->
            respond(
                exchange, 200, apkBytes,
                contentType = "application/octet-stream"
            )
        }
        val manifest = manifestFor(base, "qingyu-1.1.0-release.apk", apkBytes)
        val progress = CopyOnWriteArrayList<Pair<Long, Long>>()
        val cancel = AtomicBoolean(false)
        val ref = AtomicReference<HttpURLConnection?>(null)
        val updatesDir = newUpdatesDir()
        val file = UpdateClient("test-agent").downloadApk(manifest, updatesDir, cancel, ref) { done, total ->
            progress.add(done to total)
        }
        assertArrayEquals(apkBytes, file.readBytes())
        assertEquals(manifest.apkFileName, file.name)
        assertFalse(File(updatesDir, manifest.apkFileName + ".part").exists())
        assertEquals(apkBytes.size.toLong(), progress.last().first)
        assertEquals(apkBytes.size.toLong(), progress.last().second)
    }

    @Test
    fun downloadApkRejectsSizeAndChecksumMismatch() {
        val expected = ByteArray(100) { 7 }
        val tampered = ByteArray(100) { 8 }
        val base = startServer { exchange ->
            respond(exchange, 200, tampered, contentType = "application/octet-stream")
        }
        val manifest = manifestFor(base, "qingyu-1.1.0-release.apk", expected)
        val updatesDir = newUpdatesDir()
        try {
            UpdateClient("test-agent").downloadApk(
                manifest, updatesDir, AtomicBoolean(false), AtomicReference<HttpURLConnection?>(null)
            ) { _, _ -> }
            throw AssertionError("expected UpdateException")
        } catch (e: UpdateException) {
            assertTrue(e.message!!.contains("校验"))
        }
        assertFalse(File(updatesDir, manifest.apkFileName).exists())
        assertFalse(File(updatesDir, manifest.apkFileName + ".part").exists())

        val wrongSize = manifest.copy(size = 101L, apkUrl = "$base/lightchat-token/qingyu-1.1.0-release.apk")
        try {
            UpdateClient("test-agent").downloadApk(
                wrongSize, updatesDir, AtomicBoolean(false), AtomicReference<HttpURLConnection?>(null)
            ) { _, _ -> }
            throw AssertionError("expected UpdateException")
        } catch (e: UpdateException) {
            assertTrue(e.message!!.contains("大小"))
        }
    }

    @Test
    fun downloadApkStopsWhenCancelledBeforeStart() {
        val requests = AtomicInteger(0)
        val base = startServer { exchange ->
            requests.incrementAndGet()
            respond(exchange, 200, byteArrayOf(1), contentType = "application/octet-stream")
        }
        val manifest = manifestFor(base, "qingyu-1.1.0-release.apk", byteArrayOf(1))
        val updatesDir = newUpdatesDir()
        try {
            UpdateClient("test-agent").downloadApk(
                manifest, updatesDir, AtomicBoolean(true), AtomicReference<HttpURLConnection?>(null)
            ) { _, _ -> }
            throw AssertionError("expected UpdateCancelledException")
        } catch (e: UpdateCancelledException) {
            // expected
        }
        assertEquals(0, requests.get())
        assertFalse(File(updatesDir, manifest.apkFileName).exists())
    }

    @Test
    fun downloadApkCanBeCancelledWhileStreaming() {
        val apkBytes = ByteArray(256 * 1024) { 9 }
        val base = startServer { exchange ->
            exchange.responseHeaders.add("Content-Type", "application/octet-stream")
            exchange.sendResponseHeaders(200, apkBytes.size.toLong())
            val out = exchange.responseBody
            out.write(apkBytes, 0, 64 * 1024)
            out.flush()
            try {
                Thread.sleep(2_000)
            } catch (_: InterruptedException) {
            }
            try {
                out.write(apkBytes, 64 * 1024, apkBytes.size - 64 * 1024)
            } catch (_: Exception) {
            }
        }
        val manifest = manifestFor(base, "qingyu-1.1.0-release.apk", apkBytes)
        val updatesDir = newUpdatesDir()
        val cancel = AtomicBoolean(false)
        val ref = AtomicReference<HttpURLConnection?>(null)
        val errorRef = AtomicReference<Throwable?>(null)
        val worker = Thread {
            try {
                UpdateClient("test-agent").downloadApk(manifest, updatesDir, cancel, ref) { _, _ -> }
            } catch (e: Throwable) {
                errorRef.set(e)
            }
        }
        worker.start()
        Thread.sleep(250)
        cancel.set(true)
        ref.get()?.disconnect()
        worker.join(4_000)
        assertFalse(worker.isAlive)
        assertTrue(errorRef.get() is UpdateCancelledException)
        assertFalse(File(updatesDir, manifest.apkFileName).exists())
    }

    @Test
    fun downloadApkRetriesTransientNetworkFailureFromScratch() {
        val apkBytes = ByteArray(200_000) { (it % 239).toByte() }
        val requests = AtomicInteger(0)
        val base = startServer { exchange ->
            val index = requests.incrementAndGet()
            exchange.responseHeaders.add("Content-Type", "application/octet-stream")
            exchange.sendResponseHeaders(200, apkBytes.size.toLong())
            val out = exchange.responseBody
            if (index == 1) {
                out.write(apkBytes, 0, 10_000)
                out.flush()
                out.close()
            } else {
                out.write(apkBytes)
                out.flush()
                out.close()
            }
        }
        val manifest = manifestFor(base, "qingyu-1.1.0-release.apk", apkBytes)
        val updatesDir = newUpdatesDir()
        val file = UpdateClient("test-agent").downloadApk(
            manifest, updatesDir, AtomicBoolean(false), AtomicReference<HttpURLConnection?>(null)
        ) { _, _ -> }
        assertTrue(requests.get() >= 2)
        assertArrayEquals(apkBytes, file.readBytes())
    }

    @Test
    fun fetchManifestFollowsRedirectsAndResolvesAgainstFinalUrl() {
        val apkBytes = byteArrayOf(1, 2, 3)
        val json = updateJson("qingyu-1.1.0-release.apk", apkBytes)
        val base = startServer { exchange ->
            when (exchange.requestURI.path) {
                "/lightchat-token/update.json" -> {
                    exchange.responseHeaders.add("Location", "/lightchat-next/update.json")
                    exchange.sendResponseHeaders(302, -1)
                }
                "/lightchat-next/update.json" -> respond(exchange, 200, json.toByteArray(Charsets.UTF_8))
                else -> respond(exchange, 404, byteArrayOf())
            }
        }
        val manifest = UpdateClient("test-agent").fetchManifest("$base/lightchat-token/update.json")
        assertEquals("$base/lightchat-next/qingyu-1.1.0-release.apk", manifest.apkUrl)
    }

    @Test
    fun fetchManifestRejectsBadRedirects() {
        val base = startServer { exchange ->
            when (exchange.requestURI.path) {
                "/loop.json" -> {
                    exchange.responseHeaders.add("Location", "/loop.json")
                    exchange.sendResponseHeaders(302, -1)
                }
                "/unsafe.json" -> {
                    exchange.responseHeaders.add("Location", "http://example.com/update.json")
                    exchange.sendResponseHeaders(302, -1)
                }
                "/missing-location.json" -> exchange.sendResponseHeaders(302, -1)
                else -> respond(exchange, 404, byteArrayOf())
            }
        }
        val client = UpdateClient("test-agent")
        assertTrue(updateError { client.fetchManifest("$base/loop.json") }.contains("重定向次数过多"))
        assertTrue(updateError { client.fetchManifest("$base/unsafe.json") }.contains("重定向地址无效"))
        assertTrue(updateError { client.fetchManifest("$base/missing-location.json") }.contains("缺少目标地址"))
    }

    @Test
    fun downloadApkResumesFromExistingPartUsingRange() {
        val apkBytes = ByteArray(200_000) { (it % 241).toByte() }
        val requests = AtomicInteger(0)
        val sawRange = AtomicBoolean(false)
        val base = startServer { exchange ->
            val index = requests.incrementAndGet()
            val range = exchange.requestHeaders.getFirst("Range")
            if (range != null) sawRange.set(true)
            exchange.responseHeaders.add("Content-Type", "application/octet-stream")
            if (index == 1 && range == null) {
                exchange.sendResponseHeaders(200, apkBytes.size.toLong())
                exchange.responseBody.use { out ->
                    out.write(apkBytes, 0, 60_000)
                    out.flush()
                }
            } else if (range != null) {
                val start = range.removePrefix("bytes=").substringBefore("-").toInt()
                val remaining = apkBytes.size - start
                exchange.responseHeaders.add("Content-Range", "bytes $start-${apkBytes.size - 1}/${apkBytes.size}")
                exchange.sendResponseHeaders(206, remaining.toLong())
                exchange.responseBody.use { out -> out.write(apkBytes, start, remaining) }
            } else {
                respond(exchange, 200, apkBytes, "application/octet-stream")
            }
        }
        val manifest = manifestFor(base, "qingyu-1.1.0-release.apk", apkBytes)
        val updatesDir = newUpdatesDir()
        val progress = CopyOnWriteArrayList<Pair<Long, Long>>()
        val file = UpdateClient("test-agent").downloadApk(
            manifest, updatesDir, AtomicBoolean(false), AtomicReference<HttpURLConnection?>(null)
        ) { done, total -> progress.add(done to total) }
        assertTrue(requests.get() >= 2)
        assertTrue(sawRange.get())
        assertArrayEquals(apkBytes, file.readBytes())
        assertFalse(File(updatesDir, manifest.apkFileName + ".part").exists())
        assertEquals(apkBytes.size.toLong(), progress.last().first)
        assertEquals(apkBytes.size.toLong(), progress.last().second)
    }

    @Test
    fun downloadApkRejectsMismatchedContentRange() {
        val apkBytes = ByteArray(100_000) { 5 }
        val requests = AtomicInteger(0)
        val base = startServer { exchange ->
            val index = requests.incrementAndGet()
            exchange.responseHeaders.add("Content-Type", "application/octet-stream")
            if (index == 1) {
                exchange.sendResponseHeaders(200, apkBytes.size.toLong())
                exchange.responseBody.use { out ->
                    out.write(apkBytes, 0, 10_000)
                    out.flush()
                }
            } else {
                exchange.responseHeaders.add("Content-Range", "bytes 0-${apkBytes.size - 1}/${apkBytes.size}")
                exchange.sendResponseHeaders(206, apkBytes.size.toLong())
                exchange.responseBody.use { out -> out.write(apkBytes) }
            }
        }
        val manifest = manifestFor(base, "qingyu-1.1.0-release.apk", apkBytes)
        val updatesDir = newUpdatesDir()
        val message = updateError {
            UpdateClient("test-agent").downloadApk(
                manifest, updatesDir, AtomicBoolean(false), AtomicReference<HttpURLConnection?>(null)
            ) { _, _ -> }
        }
        assertTrue(message.contains("范围"))
        assertFalse(File(updatesDir, manifest.apkFileName).exists())
        assertFalse(File(updatesDir, manifest.apkFileName + ".part").exists())
    }

    @Test
    fun downloadApkKeepsPartAfterRetriesExhaustedForLaterResume() {
        val apkBytes = ByteArray(100_000) { (it % 233).toByte() }
        val requests = AtomicInteger(0)
        val base = startServer { exchange ->
            val index = requests.incrementAndGet()
            val range = exchange.requestHeaders.getFirst("Range")
            exchange.responseHeaders.add("Content-Type", "application/octet-stream")
            if (index <= 3) {
                exchange.sendResponseHeaders(200, apkBytes.size.toLong())
                exchange.responseBody.use { out ->
                    out.write(apkBytes, 0, 30_000)
                    out.flush()
                }
            } else {
                val start = range?.removePrefix("bytes=")?.substringBefore("-")?.toInt() ?: 0
                val remaining = apkBytes.size - start
                exchange.responseHeaders.add("Content-Range", "bytes $start-${apkBytes.size - 1}/${apkBytes.size}")
                exchange.sendResponseHeaders(206, remaining.toLong())
                exchange.responseBody.use { out -> out.write(apkBytes, start, remaining) }
            }
        }
        val manifest = manifestFor(base, "qingyu-1.1.0-release.apk", apkBytes)
        val updatesDir = newUpdatesDir()
        val part = File(updatesDir, manifest.apkFileName + ".part")
        val firstError = updateError {
            UpdateClient("test-agent").downloadApk(
                manifest, updatesDir, AtomicBoolean(false), AtomicReference<HttpURLConnection?>(null)
            ) { _, _ -> }
        }
        assertTrue(firstError.contains("网络"))
        assertTrue(part.isFile)
        assertEquals(30_000L, part.length())
        val file = UpdateClient("test-agent").downloadApk(
            manifest, updatesDir, AtomicBoolean(false), AtomicReference<HttpURLConnection?>(null)
        ) { _, _ -> }
        assertTrue(requests.get() >= 4)
        assertArrayEquals(apkBytes, file.readBytes())
        assertFalse(part.exists())
    }
}
