package com.qingyu.aichat.update

import org.json.JSONObject
import java.net.URL
import java.util.Locale

/** 更新地址策略：仅 https；明文 http 只允许 JVM 单测的本机回环地址。 */
internal object UpdateUrlPolicy {
    fun isAllowed(url: String): Boolean {
        val parsed = try {
            URL(url.trim())
        } catch (e: Exception) {
            return false
        }
        if (parsed.userInfo != null) return false
        if (parsed.protocol.equals("https", ignoreCase = true)) {
            return !parsed.host.isNullOrBlank()
        }
        if (!parsed.protocol.equals("http", ignoreCase = true)) return false
        val host = parsed.host?.lowercase(Locale.US) ?: return false
        return host == "127.0.0.1" || host == "localhost" || host == "::1" || host == "[::1]"
    }
}

/**
 * 解析并校验 update.json。APK 只允许是清单同目录下的 .apk 文件名，
 * 不接受绝对地址、路径穿越或跨域地址，防止更新源被篡改后把安装包指向别处。
 */
object UpdateManifestParser {

    private const val SCHEMA_VERSION = 1
    private const val MAX_APK_BYTES = 100L * 1024L * 1024L
    private const val MAX_NOTES_CHARS = 2000

    private val VERSION_NAME = Regex("^[0-9A-Za-z][0-9A-Za-z._-]{0,31}$")
    private val APK_NAME = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,127}\\.apk$")
    private val SHA256 = Regex("^[0-9a-f]{64}$")

    fun parse(json: String, manifestUrl: String): UpdateManifest {
        val baseUrl = try {
            URL(manifestUrl.trim())
        } catch (e: Exception) {
            throw UpdateException("更新源地址无效")
        }
        if (baseUrl.userInfo != null || !UpdateUrlPolicy.isAllowed(manifestUrl)) {
            throw UpdateException("更新源地址无效（必须使用 https）")
        }
        val root = try {
            JSONObject(json)
        } catch (e: Exception) {
            throw UpdateException("更新信息格式不正确")
        }
        if (root.optInt("schema", -1) != SCHEMA_VERSION) {
            throw UpdateException("更新信息版本不受支持")
        }
        val versionValue = root.opt("versionCode")
        if (versionValue !is Number) throw UpdateException("更新信息缺少版本号")
        val versionCodeLong = versionValue.toLong()
        if (versionCodeLong <= 0L || versionCodeLong > Int.MAX_VALUE) {
            throw UpdateException("更新版本号无效")
        }
        val versionName = root.optString("versionName").trim()
        if (!VERSION_NAME.matches(versionName)) throw UpdateException("更新版本名称无效")

        val apkName = root.optString("apk").trim()
        if (!APK_NAME.matches(apkName) || apkName.contains("..")) {
            throw UpdateException("更新包文件名无效")
        }
        val sha = root.optString("sha256").trim().lowercase(Locale.US)
        if (!SHA256.matches(sha)) throw UpdateException("更新包校验值无效")
        val sizeValue = root.opt("size")
        if (sizeValue !is Number) throw UpdateException("更新信息缺少安装包大小")
        val size = sizeValue.toLong()
        if (size <= 0L || size > MAX_APK_BYTES) throw UpdateException("安装包大小超出允许范围")

        val minSdk = if (root.has("minSdk") && !root.isNull("minSdk")) {
            val value = root.opt("minSdk")
            if (value !is Number) throw UpdateException("最低系统版本无效")
            val parsed = value.toInt()
            if (parsed <= 0 || parsed > 1000) throw UpdateException("最低系统版本无效")
            parsed
        } else {
            null
        }
        val notes = root.optString("notes", "").trim().take(MAX_NOTES_CHARS)

        val resolved = try {
            URL(baseUrl, apkName)
        } catch (e: Exception) {
            throw UpdateException("更新包地址无效")
        }
        val sameOrigin = resolved.protocol.equals(baseUrl.protocol, ignoreCase = true) &&
            resolved.host.equals(baseUrl.host, ignoreCase = true) &&
            resolved.port == baseUrl.port &&
            resolved.userInfo == null
        val directory = baseUrl.path.substringBeforeLast('/', "")
        val sameDirectory = directory.isNotEmpty() && resolved.path == directory + "/" + apkName
        if (!sameOrigin || !sameDirectory || !UpdateUrlPolicy.isAllowed(resolved.toString())) {
            throw UpdateException("更新包地址必须与更新清单位于同一目录")
        }
        return UpdateManifest(
            versionCode = versionCodeLong.toInt(),
            versionName = versionName,
            apkUrl = resolved.toString(),
            apkFileName = apkName,
            sha256 = sha,
            size = size,
            minSdk = minSdk,
            notes = notes
        )
    }
}
