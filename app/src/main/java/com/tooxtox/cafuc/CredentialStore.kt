package com.tooxtox.cafuc

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 账号密码本地加密存储：AES-256-GCM，密钥在 Android Keystore 中生成且不可导出。
 * 等价于 EncryptedSharedPreferences 的保护级别，但不引入第三方依赖。
 * 明文只在内存中短暂存在，绝不写入磁盘、绝不发往学校以外的服务器。
 */
class CredentialStore(context: Context) {
    private val prefs = context.getSharedPreferences("credentials_enc", Context.MODE_PRIVATE)

    fun hasCredentials(): Boolean = prefs.contains(KEY_USER) && prefs.contains(KEY_PASS)

    fun save(username: String, password: String) {
        prefs.edit()
            .putString(KEY_USER, encrypt(username))
            .putString(KEY_PASS, encrypt(password))
            .apply()
    }

    fun username(): String? = prefs.getString(KEY_USER, null)?.let { decrypt(it) }
    fun password(): String? = prefs.getString(KEY_PASS, null)?.let { decrypt(it) }

    fun clear() {
        prefs.edit().clear().apply()
        try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (ks.containsAlias(ALIAS)) ks.deleteEntry(ALIAS)
        } catch (_: Exception) { /* 忽略 */ }
    }

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val iv = cipher.iv
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(ct, Base64.NO_WRAP)
    }

    private fun decrypt(stored: String): String? = try {
        val parts = stored.split(":")
        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val ct = Base64.decode(parts[1], Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
        String(cipher.doFinal(ct), Charsets.UTF_8)
    } catch (_: Exception) {
        null
    }

    companion object {
        private const val ALIAS = "cafuc_credential_key"
        private const val KEY_USER = "u"
        private const val KEY_PASS = "p"
    }
}
