package com.qingyu.aichat.settings

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * API Key 的安全存储：
 * - 优先用 Android Keystore 中别名 qingyu_api_key 的 AES/GCM 密钥加密，密文以 base64(iv + ciphertext) 存入
 *   SharedPreferences("qingyu_secrets")；
 * - Keystore 不可用或保存失败时回退为应用私有明文存储，并在 StoreResult.encrypted=false 与 message 中明确说明；
 * - getApiKey 解密失败返回空串且不崩溃；API Key 不写日志、不写数据库。
 */
class SecretStore(context: Context) {

    data class StoreResult(val saved: Boolean, val encrypted: Boolean, val message: String?)

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 读取 API Key；未保存返回空串，解密失败也返回空串且不抛异常。 */
    fun getApiKey(): String {
        val plain = prefs.getString(KEY_PLAINTEXT, null)
        if (!plain.isNullOrEmpty()) return plain
        val encrypted = prefs.getString(KEY_ENCRYPTED, null)
        if (encrypted.isNullOrEmpty()) return ""
        return try {
            decrypt(encrypted)
        } catch (_: Exception) {
            ""
        } catch (_: OutOfMemoryError) {
            ""
        }
    }

    /**
     * 保存 API Key；空字符串（或仅空白）表示清除。
     * 优先返回 encrypted=true；Keystore 失败时回退私有明文并返回 encrypted=false 与明确提示。
     */
    fun saveApiKey(key: String): StoreResult {
        val normalized = key.trim()
        if (normalized.isEmpty()) {
            clearApiKey()
            return StoreResult(saved = true, encrypted = false, message = null)
        }
        return try {
            val payload = encrypt(normalized)
            val committed = prefs.edit()
                .putString(KEY_ENCRYPTED, payload)
                .remove(KEY_PLAINTEXT)
                .commit()
            if (committed) {
                StoreResult(saved = true, encrypted = true, message = null)
            } else {
                StoreResult(saved = false, encrypted = false, message = "API Key 保存失败（本地存储不可写），请重试。")
            }
        } catch (_: Exception) {
            savePlaintextFallback(normalized)
        } catch (_: OutOfMemoryError) {
            savePlaintextFallback(normalized)
        }
    }

    private fun savePlaintextFallback(key: String): StoreResult {
        return try {
            val committed = prefs.edit()
                .putString(KEY_PLAINTEXT, key)
                .remove(KEY_ENCRYPTED)
                .commit()
            if (committed) {
                StoreResult(
                    saved = true,
                    encrypted = false,
                    message = "系统安全存储不可用，API Key 已以明文保存在应用私有存储中；建议在设备解锁/Keystore 可用后重新保存，或先清除。"
                )
            } else {
                StoreResult(saved = false, encrypted = false, message = "API Key 保存失败（本地存储不可写），请重试。")
            }
        } catch (_: Exception) {
            StoreResult(saved = false, encrypted = false, message = "API Key 保存失败，请重试。")
        }
    }

    /** 清除 API Key（密文/明文与 Keystore 别名一并清理）。 */
    fun clearApiKey() {
        prefs.edit().remove(KEY_ENCRYPTED).remove(KEY_PLAINTEXT).commit()
        try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(KEY_ALIAS)) keyStore.deleteEntry(KEY_ALIAS)
        } catch (_: Exception) {
            // 删除 Keystore 条目失败不影响清除逻辑
        }
    }

    /** 当前是否正在使用明文回退存储（Keystore 不可用时的降级状态）。 */
    fun isUsingPlaintextFallback(): Boolean {
        return !prefs.getString(KEY_PLAINTEXT, null).isNullOrEmpty()
    }

    // ---------- Keystore AES/GCM ----------

    private fun encrypt(plain: String): String {
        val key = getOrCreateSecretKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + ciphertext.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(ciphertext, 0, combined, iv.size, ciphertext.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): String {
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        if (combined.size <= IV_SIZE) throw IllegalArgumentException("加密数据格式无效")
        val iv = combined.copyOfRange(0, IV_SIZE)
        val ciphertext = combined.copyOfRange(IV_SIZE, combined.size)
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val entry = keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
            ?: throw IllegalStateException("Keystore 中缺少 API Key 加密密钥")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, entry.secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getEntry(KEY_ALIAS, null)
        if (existing is KeyStore.SecretKeyEntry) return existing.secretKey
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    private companion object {
        const val PREFS_NAME = "qingyu_secrets"
        const val KEY_ENCRYPTED = "api_key_encrypted"
        const val KEY_PLAINTEXT = "api_key_plaintext"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "qingyu_api_key"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
        const val GCM_TAG_BITS = 128
    }
}
