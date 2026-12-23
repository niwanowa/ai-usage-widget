package io.github.niwanowa.aiusage

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import java.time.Instant
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class Settings(val url: String, val key: String)

/** 設定は Keystore の鍵で暗号化して保存する。使用量は秘密ではないのでそのまま保存する */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("store", Context.MODE_PRIVATE)

    var settings: Settings?
        get() {
            val url = decrypt(prefs.getString("url", null)) ?: return null
            val key = decrypt(prefs.getString("key", null)) ?: return null
            return Settings(url, key)
        }
        set(value) = save {
            // 接続先が変わったら、前の値を残さない
            clear()
            if (value != null) {
                putString("url", encrypt(value.url))
                putString("key", encrypt(value.key))
            }
        }

    val usage: Usage?
        get() = prefs.getString("usage", null)?.let { runCatching { parseUsage(it) }.getOrNull() }

    val fetchedAt: Instant?
        get() = prefs.getLong("fetchedAt", 0).takeIf { it > 0 }?.let(Instant::ofEpochMilli)

    val result: FetchResult
        get() = FetchResult.entries.find { it.name == prefs.getString("result", null) } ?: FetchResult.OK

    fun saveUsage(json: String, at: Instant) = save {
        putString("usage", json)
        putLong("fetchedAt", at.toEpochMilli())
        putString("result", FetchResult.OK.name)
    }

    fun saveFailure(result: FetchResult) = save { putString("result", result.name) }

    private fun save(change: SharedPreferences.Editor.() -> Unit) {
        prefs.edit().apply(change).commit()
    }
}

private const val KEY_ALIAS = "settings"
private const val TRANSFORMATION = "AES/GCM/NoPadding"
private const val IV_BYTES = 12

private fun secretKey(): SecretKey {
    val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (keyStore.getKey(KEY_ALIAS, null) as SecretKey?)?.let { return it }
    val spec = KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)
        .build()
    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
        init(spec)
        generateKey()
    }
}

private fun encrypt(text: String): String {
    val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, secretKey()) }
    return Base64.encodeToString(cipher.iv + cipher.doFinal(text.toByteArray()), Base64.NO_WRAP)
}

/** 復号できなければ未設定と同じに扱い、入れ直してもらう */
private fun decrypt(saved: String?): String? {
    if (saved == null) return null
    return try {
        val bytes = Base64.decode(saved, Base64.NO_WRAP)
        val spec = GCMParameterSpec(128, bytes, 0, IV_BYTES)
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.DECRYPT_MODE, secretKey(), spec) }
        String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES))
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: ProviderException) {
        null
    }
}
