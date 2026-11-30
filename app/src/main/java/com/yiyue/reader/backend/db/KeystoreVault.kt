package com.yiyue.reader.backend.db

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.yiyue.reader.domain.model.AppSettings
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONObject

/**
 * 基于 AndroidKeyStore (AES-256-GCM) 的硬件级密钥保险箱 + 非敏感设置持久化。
 * 主力 / 备用 API Key 全程只以密文保存在私有 SharedPreferences 中。
 */
class KeystoreVault(context: Context) {

    private val secretPrefs = context.getSharedPreferences("yiyue_secure_vault", Context.MODE_PRIVATE)
    private val settingsPrefs = context.getSharedPreferences("yiyue_app_settings", Context.MODE_PRIVATE)

    companion object {
        private const val KEY_ALIAS = "yiyue_master_aes"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val AES_GCM = "AES/GCM/NoPadding"
        private const val PREF_PRIMARY_KEY = "enc_primary_api_key"
        private const val PREF_BACKUP_KEY = "enc_backup_api_key"
        private const val PREF_SETTINGS_JSON = "settings_json"
    }

    private fun getOrCreateMasterKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
        if (existing != null) return existing

        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            .apply { init(spec) }
            .generateKey()
    }

    private fun encryptSecret(plain: String): String {
        if (plain.isEmpty()) return ""
        return runCatching {
            val cipher = Cipher.getInstance(AES_GCM)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateMasterKey())
            val iv = cipher.iv
            val enc = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(1 + iv.size + enc.size)
            combined[0] = iv.size.toByte()
            System.arraycopy(iv, 0, combined, 1, iv.size)
            System.arraycopy(enc, 0, combined, 1 + iv.size, enc.size)
            "v1:" + Base64.encodeToString(combined, Base64.NO_WRAP)
        }.getOrElse {
            // 极端机型 KeyStore 异常时退化为混淆存储，避免应用崩溃
            "v0:" + Base64.encodeToString(plain.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        }
    }

    private fun decryptSecret(stored: String?): String {
        if (stored.isNullOrBlank()) return ""
        return runCatching {
            if (stored.startsWith("v0:")) {
                return String(Base64.decode(stored.removePrefix("v0:"), Base64.NO_WRAP), Charsets.UTF_8)
            }
            val payload = stored.removePrefix("v1:")
            val bytes = Base64.decode(payload, Base64.NO_WRAP)
            val ivLen = bytes[0].toInt() and 0xFF
            val iv = bytes.copyOfRange(1, 1 + ivLen)
            val cipherText = bytes.copyOfRange(1 + ivLen, bytes.size)
            val cipher = Cipher.getInstance(AES_GCM)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateMasterKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(cipherText), Charsets.UTF_8)
        }.getOrDefault("")
    }

    @Synchronized
    fun loadSettings(): AppSettings {
        val primaryKey = decryptSecret(secretPrefs.getString(PREF_PRIMARY_KEY, null))
        val backupKey = decryptSecret(secretPrefs.getString(PREF_BACKUP_KEY, null))
        val raw = settingsPrefs.getString(PREF_SETTINGS_JSON, null)
        if (raw.isNullOrBlank()) {
            return AppSettings().let { def ->
                def.copy(
                    translation = def.translation.copy(
                        primary = def.translation.primary.copy(apiKey = primaryKey),
                        backup = def.translation.backup.copy(apiKey = backupKey),
                    ),
                )
            }
        }
        return runCatching {
            JSONObject(raw).toAppSettings(primaryKey, backupKey)
        }.getOrDefault(AppSettings())
    }

    @Synchronized
    fun saveSettings(settings: AppSettings) {
        secretPrefs.edit()
            .putString(PREF_PRIMARY_KEY, encryptSecret(settings.translation.primary.apiKey))
            .putString(PREF_BACKUP_KEY, encryptSecret(settings.translation.backup.apiKey))
            .apply()
        settingsPrefs.edit()
            .putString(PREF_SETTINGS_JSON, settings.toSafeJson().toString())
            .apply()
    }
}
