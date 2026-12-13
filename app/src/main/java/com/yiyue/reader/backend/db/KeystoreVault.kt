package com.yiyue.reader.backend.db

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.yiyue.reader.backend.net.YiYueCrashLogger
import com.yiyue.reader.domain.model.AppSettings
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/**
 * 基于 AndroidKeyStore (AES-256-GCM) 的硬件级密钥保险箱 + 非敏感设置持久化。
 * 主力 / 备用 API Key 全程只以密文保存在私有 SharedPreferences 中。
 */
class KeystoreVault(context: Context) {

    private val secretPrefs = context.getSharedPreferences("yiyue_secure_vault", Context.MODE_PRIVATE)
    private val settingsPrefs = context.getSharedPreferences("yiyue_app_settings", Context.MODE_PRIVATE)

    @Volatile
    private var primaryDecryptFailed = false

    @Volatile
    private var backupDecryptFailed = false

    private val _isUsingFallbackStorage = MutableStateFlow(false)
    /** 当前是否存在因硬件 Keystore 异常而退化为 v0 本地混淆存储的 API Key，供设置页明确告警 */
    val isUsingFallbackStorage: StateFlow<Boolean> = _isUsingFallbackStorage.asStateFlow()

    private fun refreshFallbackState() {
        val p = secretPrefs.getString(PREF_PRIMARY_KEY, null)
        val b = secretPrefs.getString(PREF_BACKUP_KEY, null)
        _isUsingFallbackStorage.value = p?.startsWith("v0:") == true || b?.startsWith("v0:") == true
    }

    private sealed interface DecryptResult {
        data object Empty : DecryptResult
        data class Success(val plain: String) : DecryptResult
        data object Failed : DecryptResult
    }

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

    private fun resetMasterKey() {
        runCatching {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (ks.containsAlias(KEY_ALIAS)) {
                ks.deleteEntry(KEY_ALIAS)
            }
        }
    }

    private fun encryptWithKeystore(plain: String): String {
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateMasterKey())
        val iv = cipher.iv
        val enc = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(1 + iv.size + enc.size)
        combined[0] = iv.size.toByte()
        System.arraycopy(iv, 0, combined, 1, iv.size)
        System.arraycopy(enc, 0, combined, 1 + iv.size, enc.size)
        return "v1:" + Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    /**
     * 加密明文密钥。
     * 返回 null 表示加密失败且磁盘已有 v1: 密文，调用方应跳过覆盖以防降级为 v0: 明文。
     */
    private fun encryptSecret(plain: String, existingStored: String?, hasAnyV1Ciphertext: Boolean): String? {
        if (plain.isEmpty()) return ""
        val firstTry = runCatching { encryptWithKeystore(plain) }
        if (firstTry.isSuccess) return firstTry.getOrThrow()

        // 仅在磁盘上没有任何 v1: 密文依赖旧主密钥时才重置主密钥，避免误毁另一把密钥的密文
        if (!hasAnyV1Ciphertext) {
            resetMasterKey()
        }
        val secondTry = runCatching { encryptWithKeystore(plain) }
        if (secondTry.isSuccess) return secondTry.getOrThrow()

        // 仍失败且磁盘已有 v1: 密文时，绝不用 v0: 明文覆盖
        if (existingStored?.startsWith("v1:") == true) {
            YiYueCrashLogger.logWarning("KeystoreVault", "硬件密钥加密失败，保留既有 v1 密文不覆盖", secondTry.exceptionOrNull())
            return null
        }
        // 极端机型且无历史 v1 密文时退化为本地私有混淆存储，并向设置页暴露告警横幅
        YiYueCrashLogger.logWarning("KeystoreVault", "硬件 Keystore 不可用，API Key 降级保存于应用私有存储（v0）", secondTry.exceptionOrNull())
        return "v0:" + Base64.encodeToString(plain.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
    }

    private fun decryptSecret(stored: String?): DecryptResult {
        if (stored.isNullOrBlank()) return DecryptResult.Empty
        return runCatching {
            if (stored.startsWith("v0:")) {
                val plain = String(Base64.decode(stored.removePrefix("v0:"), Base64.NO_WRAP), Charsets.UTF_8)
                return DecryptResult.Success(plain)
            }
            if (!stored.startsWith("v1:")) {
                return DecryptResult.Failed
            }
            val payload = stored.removePrefix("v1:")
            val bytes = Base64.decode(payload, Base64.NO_WRAP)
            if (bytes.isEmpty()) return DecryptResult.Failed
            val ivLen = bytes[0].toInt() and 0xFF
            if (ivLen <= 0 || bytes.size <= 1 + ivLen) return DecryptResult.Failed
            val iv = bytes.copyOfRange(1, 1 + ivLen)
            val cipherText = bytes.copyOfRange(1 + ivLen, bytes.size)
            val cipher = Cipher.getInstance(AES_GCM)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateMasterKey(), GCMParameterSpec(128, iv))
            DecryptResult.Success(String(cipher.doFinal(cipherText), Charsets.UTF_8))
        }.getOrElse { err ->
            YiYueCrashLogger.logWarning("KeystoreVault", "Keystore 解密失败，跳过覆盖以保护原密文", err)
            DecryptResult.Failed
        }
    }

    @Synchronized
    fun loadSettings(): AppSettings {
        val primaryRes = decryptSecret(secretPrefs.getString(PREF_PRIMARY_KEY, null))
        val backupRes = decryptSecret(secretPrefs.getString(PREF_BACKUP_KEY, null))
        primaryDecryptFailed = primaryRes is DecryptResult.Failed
        backupDecryptFailed = backupRes is DecryptResult.Failed
        refreshFallbackState()
        val primaryKey = (primaryRes as? DecryptResult.Success)?.plain.orEmpty()
        val backupKey = (backupRes as? DecryptResult.Success)?.plain.orEmpty()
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
        }.getOrElse {
            AppSettings().let { def ->
                def.copy(
                    translation = def.translation.copy(
                        primary = def.translation.primary.copy(apiKey = primaryKey),
                        backup = def.translation.backup.copy(apiKey = backupKey),
                    ),
                )
            }
        }
    }

    @Synchronized
    fun saveSettings(settings: AppSettings) {
        val primaryKey = settings.translation.primary.apiKey
        val backupKey = settings.translation.backup.apiKey
        val editor = secretPrefs.edit()
        var secretChanged = false

        val existingPrimary = secretPrefs.getString(PREF_PRIMARY_KEY, null)
        val existingBackup = secretPrefs.getString(PREF_BACKUP_KEY, null)
        val hasAnyV1 = existingPrimary?.startsWith("v1:") == true || existingBackup?.startsWith("v1:") == true

        if (primaryDecryptFailed && primaryKey.isEmpty()) {
            // 上次解密失败且未重新输入非空 Key：跳过覆盖，保护磁盘原密文
        } else {
            val encrypted = encryptSecret(primaryKey, existingPrimary, hasAnyV1)
            if (encrypted != null) {
                editor.putString(PREF_PRIMARY_KEY, encrypted)
                secretChanged = true
                if (primaryKey.isNotEmpty()) {
                    primaryDecryptFailed = false
                }
            }
        }

        if (backupDecryptFailed && backupKey.isEmpty()) {
            // 上次解密失败且未重新输入非空 Key：跳过覆盖，保护磁盘原密文
        } else {
            val encrypted = encryptSecret(backupKey, existingBackup, hasAnyV1)
            if (encrypted != null) {
                editor.putString(PREF_BACKUP_KEY, encrypted)
                secretChanged = true
                if (backupKey.isNotEmpty()) {
                    backupDecryptFailed = false
                }
            }
        }

        if (secretChanged) {
            editor.apply()
            refreshFallbackState()
        }
        settingsPrefs.edit()
            .putString(PREF_SETTINGS_JSON, settings.toSafeJson().toString())
            .apply()
    }
}
