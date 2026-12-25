package com.qingyu.aichat.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import java.io.File
import java.security.MessageDigest

/**
 * 安装前校验：包名、versionCode 与签名证书必须和当前正在运行的应用一致，
 * 防止更新缓存被替换成其它应用或不同签名的安装包。
 */
internal object ApkVerifier {

    fun verify(context: Context, apk: File, manifest: UpdateManifest): String? {
        if (!apk.isFile) return "安装包不存在"
        if (apk.length() != manifest.size) return "安装包大小与更新信息不一致"
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            legacySignatureFlag()
        }
        val archive = try {
            pm.getPackageArchiveInfo(apk.absolutePath, flags)
        } catch (e: Exception) {
            null
        } ?: return "安装包无法解析"
        val installed = try {
            pm.getPackageInfo(context.packageName, flags)
        } catch (e: Exception) {
            return "无法读取当前应用信息"
        }
        if (archive.packageName != context.packageName) return "安装包应用标识不匹配"
        if (versionCodeOf(archive) != manifest.versionCode.toLong()) return "安装包版本与更新信息不一致"
        val archiveDigest = signerDigest(archive) ?: return "安装包缺少签名信息"
        val installedDigest = signerDigest(installed) ?: return "当前应用缺少签名信息"
        if (!MessageDigest.isEqual(archiveDigest, installedDigest)) return "安装包签名与当前应用不一致"
        return null
    }

    @Suppress("DEPRECATION")
    private fun legacySignatureFlag(): Int = PackageManager.GET_SIGNATURES

    @Suppress("DEPRECATION")
    private fun versionCodeOf(info: PackageInfo): Long {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()
    }

    @Suppress("DEPRECATION")
    private fun legacySignature(info: PackageInfo): Signature? = info.signatures?.firstOrNull()

    private fun signerDigest(info: PackageInfo): ByteArray? {
        val certificate = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signing = info.signingInfo ?: return null
            val signers = if (signing.hasMultipleSigners()) {
                signing.apkContentsSigners
            } else {
                signing.signingCertificateHistory
            }
            signers?.firstOrNull()
        } else {
            legacySignature(info)
        } ?: return null
        return try {
            MessageDigest.getInstance("SHA-256").digest(certificate.toByteArray())
        } catch (e: Exception) {
            null
        }
    }
}
