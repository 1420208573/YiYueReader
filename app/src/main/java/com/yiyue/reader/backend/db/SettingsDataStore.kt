package com.yiyue.reader.backend.db

import android.content.Context
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.yiyue.reader.backend.net.YiYueCrashLogger
import com.yiyue.reader.domain.model.ApiConfig
import com.yiyue.reader.domain.model.AppSettings
import com.yiyue.reader.domain.model.BrowserPrefs
import com.yiyue.reader.domain.model.DisplayMode
import com.yiyue.reader.domain.model.PageMode
import com.yiyue.reader.domain.model.PrivacyPrefs
import com.yiyue.reader.domain.model.ReaderFont
import com.yiyue.reader.domain.model.ReaderThemeMode
import com.yiyue.reader.domain.model.ReadingPrefs
import com.yiyue.reader.domain.model.TranslationPrefs
import com.yiyue.reader.domain.model.TranslationStyle
import com.yiyue.reader.domain.model.WebDavPrefs
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONObject

/**
 * 基于 AndroidX Preferences DataStore 的类型安全配置存储：
 * - 完全替代历史 SharedPreferences 整包 JSON 读写，所有配置项独立强类型持久化；
 * - 内置 [DataMigration] 自动从旧版 `yiyue_app_settings`（`settings_json`）无损迁移一次，零配置丢失；
 * - 敏感凭据（API Key / WebDAV 密码）仍由 [KeystoreVault] 硬件加密隔离，绝不落盘到 DataStore。
 */
class SettingsDataStore(
    private val dataStore: DataStore<Preferences>,
) {
    constructor(context: Context) : this(createDataStore(context.applicationContext))

    suspend fun readSettings(secrets: StoredSecrets): AppSettings {
        val prefs = dataStore.data
            .catch { err ->
                if (err is IOException) {
                    YiYueCrashLogger.logWarning("SettingsDataStore", "读取 DataStore 失败，回退默认配置", err)
                    emit(emptyPreferences())
                } else {
                    throw err
                }
            }
            .first()
        return prefs.toAppSettings(secrets)
    }

    fun observeSettings(secretsProvider: () -> StoredSecrets): Flow<AppSettings> =
        dataStore.data
            .catch { err ->
                if (err is IOException) {
                    YiYueCrashLogger.logWarning("SettingsDataStore", "监听 DataStore 失败，回退默认配置", err)
                    emit(emptyPreferences())
                } else {
                    throw err
                }
            }
            .map { prefs -> prefs.toAppSettings(secretsProvider()) }

    suspend fun saveSettings(settings: AppSettings) {
        dataStore.edit { prefs ->
            prefs.writeAppSettings(settings)
        }
    }

    companion object {
        private const val DATASTORE_NAME = "yiyue_settings"
        private const val LEGACY_PREFS_NAME = "yiyue_app_settings"
        private const val LEGACY_KEY_SETTINGS_JSON = "settings_json"

        // ReadingPrefs
        private val KEY_THEME = stringPreferencesKey("reading_theme")
        private val KEY_FONT = stringPreferencesKey("reading_font")
        private val KEY_CUSTOM_FONT_PATH = stringPreferencesKey("reading_custom_font_path")
        private val KEY_CUSTOM_FONT_NAME = stringPreferencesKey("reading_custom_font_name")
        private val KEY_FONT_SIZE_SP = floatPreferencesKey("reading_font_size_sp")
        private val KEY_LINE_HEIGHT = floatPreferencesKey("reading_line_height")
        private val KEY_PARAGRAPH_SPACING_DP = intPreferencesKey("reading_paragraph_spacing_dp")
        private val KEY_INDENT_FIRST_LINE = booleanPreferencesKey("reading_indent_first_line")
        private val KEY_SMART_PUNCTUATION = booleanPreferencesKey("reading_smart_punctuation")
        private val KEY_PAGE_MODE = stringPreferencesKey("reading_page_mode")
        private val KEY_VOLUME_KEY_PAGING = booleanPreferencesKey("reading_volume_key_paging")
        private val KEY_DISPLAY_MODE = stringPreferencesKey("reading_display_mode")
        private val KEY_KEEP_SCREEN_ON = booleanPreferencesKey("reading_keep_screen_on")
        private val KEY_DYNAMIC_COLOR = booleanPreferencesKey("reading_dynamic_color")
        private val KEY_BOOKSHELF_GRID = booleanPreferencesKey("reading_bookshelf_grid")

        // TranslationPrefs (不含 API Key)
        private val KEY_PRIMARY_PROVIDER = stringPreferencesKey("trans_primary_provider")
        private val KEY_PRIMARY_BASE_URL = stringPreferencesKey("trans_primary_base_url")
        private val KEY_PRIMARY_MODEL = stringPreferencesKey("trans_primary_model")
        private val KEY_BACKUP_PROVIDER = stringPreferencesKey("trans_backup_provider")
        private val KEY_BACKUP_BASE_URL = stringPreferencesKey("trans_backup_base_url")
        private val KEY_BACKUP_MODEL = stringPreferencesKey("trans_backup_model")
        private val KEY_BACKUP_ENABLED = booleanPreferencesKey("trans_backup_enabled")
        private val KEY_STYLE = stringPreferencesKey("trans_style")
        private val KEY_CONCURRENCY = intPreferencesKey("trans_concurrency")
        private val KEY_CHUNK_SIZE = intPreferencesKey("trans_chunk_size")
        private val KEY_STREAM = booleanPreferencesKey("trans_stream")
        private val KEY_PRELOAD_NEXT = booleanPreferencesKey("trans_preload_next")
        private val KEY_AUTO_TRANSLATE_UPDATES = booleanPreferencesKey("trans_auto_translate_updates")
        private val KEY_TRANSLATE_TITLES = booleanPreferencesKey("trans_translate_titles")
        private val KEY_PREREAD_IDIOMS = booleanPreferencesKey("trans_preread_idioms")

        // BrowserPrefs
        private val KEY_BROWSER_AD_BLOCK = booleanPreferencesKey("browser_ad_block")
        private val KEY_BROWSER_NIGHT_MODE = booleanPreferencesKey("browser_night_mode")

        // PrivacyPrefs
        private val KEY_PRIVACY_BLUR_RECENTS = booleanPreferencesKey("privacy_blur_in_recents")

        // WebDavPrefs (不含密码)
        private val KEY_WEBDAV_SERVER_URL = stringPreferencesKey("webdav_server_url")
        private val KEY_WEBDAV_USERNAME = stringPreferencesKey("webdav_username")
        private val KEY_WEBDAV_REMOTE_DIR = stringPreferencesKey("webdav_remote_dir")
        private val KEY_WEBDAV_LAST_SYNC_AT = longPreferencesKey("webdav_last_sync_at")
        private val KEY_WEBDAV_LAST_SYNC_SUMMARY = stringPreferencesKey("webdav_last_sync_summary")

        private fun createDataStore(appContext: Context): DataStore<Preferences> =
            PreferenceDataStoreFactory.create(
                corruptionHandler = ReplaceFileCorruptionHandler { err ->
                    YiYueCrashLogger.logWarning("SettingsDataStore", "DataStore 文件损坏，已自动重建默认配置", err)
                    emptyPreferences()
                },
                migrations = listOf(legacySharedPrefsMigration(appContext)),
                scope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
                produceFile = { appContext.preferencesDataStoreFile(DATASTORE_NAME) },
            )

        /** 一次性无损迁移旧版 SharedPreferences(yiyue_app_settings.settings_json) 至 DataStore */
        private fun legacySharedPrefsMigration(appContext: Context): DataMigration<Preferences> =
            object : DataMigration<Preferences> {
                override suspend fun shouldMigrate(currentData: Preferences): Boolean {
                    val legacy = appContext.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
                    return !legacy.getString(LEGACY_KEY_SETTINGS_JSON, null).isNullOrBlank()
                }

                override suspend fun migrate(currentData: Preferences): Preferences {
                    val legacy = appContext.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
                    val raw = legacy.getString(LEGACY_KEY_SETTINGS_JSON, null) ?: return currentData
                    val parsed = runCatching { JSONObject(raw).toAppSettings("", "", "") }
                        .onFailure { err ->
                            YiYueCrashLogger.logWarning("SettingsDataStore", "解析旧版配置 JSON 失败，使用默认配置", err)
                        }
                        .getOrNull() ?: return currentData
                    val mutable = currentData.toMutablePreferences()
                    mutable.writeAppSettings(parsed)
                    return mutable.toPreferences()
                }

                override suspend fun cleanUp() {
                    val legacy = appContext.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
                    legacy.edit().remove(LEGACY_KEY_SETTINGS_JSON).apply()
                }
            }

        internal fun Preferences.toAppSettings(secrets: StoredSecrets): AppSettings {
            val def = AppSettings()
            val reading = ReadingPrefs(
                theme = enumOrDefault(this[KEY_THEME], def.reading.theme),
                font = enumOrDefault(this[KEY_FONT], def.reading.font),
                customFontPath = this[KEY_CUSTOM_FONT_PATH]?.takeIf { it.isNotBlank() },
                customFontName = this[KEY_CUSTOM_FONT_NAME]?.takeIf { it.isNotBlank() },
                fontSizeSp = this[KEY_FONT_SIZE_SP] ?: def.reading.fontSizeSp,
                lineHeight = this[KEY_LINE_HEIGHT] ?: def.reading.lineHeight,
                paragraphSpacingDp = this[KEY_PARAGRAPH_SPACING_DP] ?: def.reading.paragraphSpacingDp,
                indentFirstLine = this[KEY_INDENT_FIRST_LINE] ?: def.reading.indentFirstLine,
                smartPunctuation = this[KEY_SMART_PUNCTUATION] ?: def.reading.smartPunctuation,
                pageMode = enumOrDefault(this[KEY_PAGE_MODE], def.reading.pageMode),
                volumeKeyPaging = this[KEY_VOLUME_KEY_PAGING] ?: def.reading.volumeKeyPaging,
                displayMode = enumOrDefault(this[KEY_DISPLAY_MODE], def.reading.displayMode),
                keepScreenOn = this[KEY_KEEP_SCREEN_ON] ?: def.reading.keepScreenOn,
                dynamicColor = this[KEY_DYNAMIC_COLOR] ?: def.reading.dynamicColor,
                bookshelfGrid = this[KEY_BOOKSHELF_GRID] ?: def.reading.bookshelfGrid,
            )
            val translation = TranslationPrefs(
                primary = ApiConfig(
                    providerId = this[KEY_PRIMARY_PROVIDER] ?: def.translation.primary.providerId,
                    baseUrl = this[KEY_PRIMARY_BASE_URL] ?: def.translation.primary.baseUrl,
                    model = this[KEY_PRIMARY_MODEL] ?: def.translation.primary.model,
                    apiKey = secrets.primaryApiKey,
                ),
                backup = ApiConfig(
                    providerId = this[KEY_BACKUP_PROVIDER] ?: def.translation.backup.providerId,
                    baseUrl = this[KEY_BACKUP_BASE_URL] ?: def.translation.backup.baseUrl,
                    model = this[KEY_BACKUP_MODEL] ?: def.translation.backup.model,
                    apiKey = secrets.backupApiKey,
                ),
                backupEnabled = this[KEY_BACKUP_ENABLED] ?: def.translation.backupEnabled,
                style = enumOrDefault(this[KEY_STYLE], def.translation.style),
                concurrency = (this[KEY_CONCURRENCY] ?: def.translation.concurrency).coerceIn(1, 3),
                chunkSize = (this[KEY_CHUNK_SIZE] ?: def.translation.chunkSize).coerceIn(500, 6000),
                stream = this[KEY_STREAM] ?: def.translation.stream,
                preloadNextChapter = this[KEY_PRELOAD_NEXT] ?: def.translation.preloadNextChapter,
                autoTranslateUpdates = this[KEY_AUTO_TRANSLATE_UPDATES] ?: def.translation.autoTranslateUpdates,
                translateTitles = this[KEY_TRANSLATE_TITLES] ?: def.translation.translateTitles,
                preReadIdiomsBeforeTranslate = this[KEY_PREREAD_IDIOMS] ?: def.translation.preReadIdiomsBeforeTranslate,
            )
            val browser = BrowserPrefs(
                adBlock = this[KEY_BROWSER_AD_BLOCK] ?: def.browser.adBlock,
                nightMode = this[KEY_BROWSER_NIGHT_MODE] ?: def.browser.nightMode,
            )
            val privacy = PrivacyPrefs(
                blurInRecents = this[KEY_PRIVACY_BLUR_RECENTS] ?: def.privacy.blurInRecents,
            )
            val webDav = WebDavPrefs(
                serverUrl = this[KEY_WEBDAV_SERVER_URL] ?: def.webDav.serverUrl,
                username = this[KEY_WEBDAV_USERNAME] ?: def.webDav.username,
                password = secrets.webDavPassword,
                remoteDir = (this[KEY_WEBDAV_REMOTE_DIR] ?: def.webDav.remoteDir).ifBlank { def.webDav.remoteDir },
                lastSyncAt = this[KEY_WEBDAV_LAST_SYNC_AT] ?: def.webDav.lastSyncAt,
                lastSyncSummary = this[KEY_WEBDAV_LAST_SYNC_SUMMARY] ?: def.webDav.lastSyncSummary,
            )
            return AppSettings(
                reading = reading,
                translation = translation,
                browser = browser,
                privacy = privacy,
                webDav = webDav,
            )
        }

        internal fun MutablePreferences.writeAppSettings(settings: AppSettings) {
            val r = settings.reading
            this[KEY_THEME] = r.theme.name
            this[KEY_FONT] = r.font.name
            if (r.customFontPath.isNullOrBlank()) remove(KEY_CUSTOM_FONT_PATH) else this[KEY_CUSTOM_FONT_PATH] = r.customFontPath
            if (r.customFontName.isNullOrBlank()) remove(KEY_CUSTOM_FONT_NAME) else this[KEY_CUSTOM_FONT_NAME] = r.customFontName
            this[KEY_FONT_SIZE_SP] = r.fontSizeSp
            this[KEY_LINE_HEIGHT] = r.lineHeight
            this[KEY_PARAGRAPH_SPACING_DP] = r.paragraphSpacingDp
            this[KEY_INDENT_FIRST_LINE] = r.indentFirstLine
            this[KEY_SMART_PUNCTUATION] = r.smartPunctuation
            this[KEY_PAGE_MODE] = r.pageMode.name
            this[KEY_VOLUME_KEY_PAGING] = r.volumeKeyPaging
            this[KEY_DISPLAY_MODE] = r.displayMode.name
            this[KEY_KEEP_SCREEN_ON] = r.keepScreenOn
            this[KEY_DYNAMIC_COLOR] = r.dynamicColor
            this[KEY_BOOKSHELF_GRID] = r.bookshelfGrid

            val t = settings.translation
            this[KEY_PRIMARY_PROVIDER] = t.primary.providerId
            this[KEY_PRIMARY_BASE_URL] = t.primary.baseUrl
            this[KEY_PRIMARY_MODEL] = t.primary.model
            this[KEY_BACKUP_PROVIDER] = t.backup.providerId
            this[KEY_BACKUP_BASE_URL] = t.backup.baseUrl
            this[KEY_BACKUP_MODEL] = t.backup.model
            this[KEY_BACKUP_ENABLED] = t.backupEnabled
            this[KEY_STYLE] = t.style.name
            this[KEY_CONCURRENCY] = t.concurrency.coerceIn(1, 3)
            this[KEY_CHUNK_SIZE] = t.chunkSize.coerceIn(500, 6000)
            this[KEY_STREAM] = t.stream
            this[KEY_PRELOAD_NEXT] = t.preloadNextChapter
            this[KEY_AUTO_TRANSLATE_UPDATES] = t.autoTranslateUpdates
            this[KEY_TRANSLATE_TITLES] = t.translateTitles
            this[KEY_PREREAD_IDIOMS] = t.preReadIdiomsBeforeTranslate

            this[KEY_BROWSER_AD_BLOCK] = settings.browser.adBlock
            this[KEY_BROWSER_NIGHT_MODE] = settings.browser.nightMode
            this[KEY_PRIVACY_BLUR_RECENTS] = settings.privacy.blurInRecents

            val w = settings.webDav
            this[KEY_WEBDAV_SERVER_URL] = w.serverUrl
            this[KEY_WEBDAV_USERNAME] = w.username
            this[KEY_WEBDAV_REMOTE_DIR] = w.remoteDir.ifBlank { "YiYueReader" }
            this[KEY_WEBDAV_LAST_SYNC_AT] = w.lastSyncAt
            this[KEY_WEBDAV_LAST_SYNC_SUMMARY] = w.lastSyncSummary
        }

        private inline fun <reified E : Enum<E>> enumOrDefault(name: String?, default: E): E {
            if (name.isNullOrBlank()) return default
            return runCatching { enumValueOf<E>(name) }.getOrDefault(default)
        }
    }
}
