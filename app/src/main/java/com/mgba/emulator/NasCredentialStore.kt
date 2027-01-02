package com.mgba.emulator

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** 覚えた NAS（SMB）サーバー 1 件分の接続情報。DuoFileManager の LanSavedCredential と同じ形 */
data class NasSavedCredential(
    val username: String,
    val password: String
)

/**
 * NAS のパスワードを、アプリ専用の Android Keystore の AES/GCM 鍵で暗号化して端末に残す。
 * DuoFileManager の LanCredentialStore と同じ作り：鍵は AndroidKeyStore の外に出ず、
 * 平文のパスワードは設定ファイルにもログにも残らない。
 */
class NasCredentialStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(host: String): NasSavedCredential? {
        val key = storageKey(host)
        val encoded = runCatching { prefs.getString(key, null) }.getOrNull() ?: return null
        return runCatching {
            val parts = encoded.split(SEPARATOR, limit = 3)
            require(parts.size == 3 && parts[0] == FORMAT_VERSION)
            val iv = Base64.decode(parts[1], Base64.NO_WRAP)
            val encrypted = Base64.decode(parts[2], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(TAG_LENGTH_BITS, iv))
            val plain = String(cipher.doFinal(encrypted), StandardCharsets.UTF_8)
            val separatorIndex = plain.indexOf('\u0000')
            require(separatorIndex >= 0)
            NasSavedCredential(
                username = plain.substring(0, separatorIndex),
                password = plain.substring(separatorIndex + 1)
            )
        }.getOrElse {
            // 鍵が無効になって復号できない値は、その 1 件だけ捨てる（起動を失敗させない。Duo と同じ）
            prefs.edit().remove(key).apply()
            null
        }
    }

    fun save(host: String, username: String, password: String) {
        val normalizedUser = username.trim()
        if (normalizedUser.isBlank()) {
            remove(host)
            return
        }
        val plain = "$normalizedUser\u0000$password".toByteArray(StandardCharsets.UTF_8)
        val encoded = runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val encrypted = cipher.doFinal(plain)
            listOf(
                FORMAT_VERSION,
                Base64.encodeToString(cipher.iv, Base64.NO_WRAP),
                Base64.encodeToString(encrypted, Base64.NO_WRAP)
            ).joinToString(SEPARATOR)
        }.getOrNull() ?: return
        prefs.edit().putString(storageKey(host), encoded).apply()
    }

    fun remove(host: String) {
        prefs.edit().remove(storageKey(host)).apply()
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    private fun storageKey(host: String): String = "host:" + host.trim().lowercase(Locale.ROOT)

    private companion object {
        const val PREFS_NAME = "nas_credentials_secure"
        const val KEY_ALIAS = "MgbaNasCredentialsV1"
        const val ANDROID_KEY_STORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TAG_LENGTH_BITS = 128
        const val FORMAT_VERSION = "1"
        const val SEPARATOR = ":"
    }
}
