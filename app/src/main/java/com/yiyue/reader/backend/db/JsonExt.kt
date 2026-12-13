package com.yiyue.reader.backend.db

import com.yiyue.reader.domain.model.ApiConfig
import com.yiyue.reader.domain.model.AppSettings
import com.yiyue.reader.domain.model.BrowserPrefs
import com.yiyue.reader.domain.model.ChoiceLink
import com.yiyue.reader.domain.model.DisplayMode
import com.yiyue.reader.domain.model.PageMode
import com.yiyue.reader.domain.model.PrivacyPrefs
import com.yiyue.reader.domain.model.ReaderFont
import com.yiyue.reader.domain.model.ReaderThemeMode
import com.yiyue.reader.domain.model.ReadingPrefs
import com.yiyue.reader.domain.model.TranslationPrefs
import com.yiyue.reader.domain.model.TranslationStyle
import com.yiyue.reader.domain.model.WebDavPrefs
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import org.json.JSONObject

/**
 * 全应用统一的 `kotlinx.serialization` JSON 配置实例。
 */
@OptIn(ExperimentalSerializationApi::class)
object AppJson {
    val lenient: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        encodeDefaults = true
        explicitNulls = false
    }

    val compact: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        encodeDefaults = false
        explicitNulls = false
    }

    val fullWithNulls: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        encodeDefaults = true
        explicitNulls = true
    }
}

// ==================== kotlinx.serialization JsonElement 容错扩展 ====================

fun JsonElement?.asJsonObjectOrNull(): JsonObject? = this as? JsonObject

fun JsonElement?.asJsonArrayOrNull(): JsonArray? = this as? JsonArray

fun JsonElement?.asStringOrNull(): String? {
    val p = this as? JsonPrimitive ?: return null
    if (p is JsonNull) return null
    return p.content
}

fun JsonObject.optStr(key: String, default: String = ""): String =
    this[key].asStringOrNull() ?: default

fun JsonObject.optBlankableStr(key: String): String? =
    this[key].asStringOrNull()?.takeIf { it.isNotBlank() }

fun JsonObject.optIntVal(key: String, default: Int = 0): Int =
    (this[key] as? JsonPrimitive)?.intOrNull ?: default

fun JsonObject.optLongVal(key: String, default: Long = 0L): Long =
    (this[key] as? JsonPrimitive)?.longOrNull ?: default

fun JsonObject.optDoubleVal(key: String, default: Double = 0.0): Double =
    (this[key] as? JsonPrimitive)?.doubleOrNull ?: default

fun JsonObject.optBoolVal(key: String, default: Boolean = false): Boolean {
    val p = this[key] as? JsonPrimitive ?: return default
    p.booleanOrNull?.let { return it }
    return when (p.content.trim().lowercase()) {
        "true", "1" -> true
        "false", "0" -> false
        else -> default
    }
}

fun JsonObject.optObj(key: String): JsonObject? = this[key] as? JsonObject

fun JsonObject.optArr(key: String): JsonArray? = this[key] as? JsonArray

// ==================== 兼容旧单测的安全 org.json 扩展 ====================

/**
 * 安全的 JSON 扩展工具：防止 Android org.json 将 JSONObject.NULL 转成字面量 "null"。
 */
fun JSONObject.optNullableString(key: String): String? {
    if (!has(key) || isNull(key)) return null
    return optString(key, "").takeIf { it.isNotBlank() }
}

// ==================== 基础列表 / 分支选项序列化（基于 kotlinx.serialization） ====================

fun List<String>.toJsonArrayString(): String = AppJson.compact.encodeToString(this)

fun String?.parseStringList(): List<String> {
    if (this.isNullOrBlank()) return emptyList()
    return runCatching {
        AppJson.lenient.decodeFromString<List<String>>(this)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    }.getOrDefault(emptyList())
}

fun List<Int>.toIntJsonArrayString(): String = AppJson.compact.encodeToString(this)

fun String?.parseIntList(): List<Int> {
    if (this.isNullOrBlank()) return emptyList()
    return runCatching {
        AppJson.lenient.decodeFromString<List<Int>>(this)
    }.getOrDefault(emptyList())
}

@Serializable
private data class ChoiceLinkDto(
    val text: String = "",
    val textZh: String? = null,
    val url: String = "",
)

fun List<ChoiceLink>.choicesToJsonString(): String =
    AppJson.fullWithNulls.encodeToString(
        map { ChoiceLinkDto(text = it.text, textZh = it.textZh, url = it.url) },
    )

fun String?.parseChoices(): List<ChoiceLink> {
    if (this.isNullOrBlank()) return emptyList()
    return runCatching {
        AppJson.lenient.decodeFromString<List<ChoiceLinkDto>>(this).mapNotNull { item ->
            val text = item.text.trim()
            val url = item.url.trim()
            if (text.isNotEmpty() && url.isNotEmpty()) {
                ChoiceLink(text = text, textZh = item.textZh?.takeIf { it.isNotBlank() }, url = url)
            } else {
                null
            }
        }
    }.getOrDefault(emptyList())
}

// ==================== AppSettings 安全序列化（基于 kotlinx.serialization） ====================

@Serializable
private data class SafeApiConfigDto(
    val providerId: String? = null,
    val baseUrl: String? = null,
    val model: String? = null,
)

@Serializable
private data class SafeReadingPrefsDto(
    val theme: String? = null,
    val font: String? = null,
    val customFontPath: String? = null,
    val customFontName: String? = null,
    val fontSizeSp: Double? = null,
    val lineHeight: Double? = null,
    val paragraphSpacingDp: Int? = null,
    val indentFirstLine: Boolean? = null,
    val smartPunctuation: Boolean? = null,
    val pageMode: String? = null,
    val volumeKeyPaging: Boolean? = null,
    val displayMode: String? = null,
    val keepScreenOn: Boolean? = null,
    val dynamicColor: Boolean? = null,
    val bookshelfGrid: Boolean? = null,
)

@Serializable
private data class SafeTranslationPrefsDto(
    val primary: SafeApiConfigDto? = null,
    val backup: SafeApiConfigDto? = null,
    val backupEnabled: Boolean? = null,
    val style: String? = null,
    val concurrency: Int? = null,
    val chunkSize: Int? = null,
    val stream: Boolean? = null,
    val preloadNextChapter: Boolean? = null,
    val autoTranslateUpdates: Boolean? = null,
    val translateTitles: Boolean? = null,
    val preReadIdiomsBeforeTranslate: Boolean? = null,
)

@Serializable
private data class SafeBrowserPrefsDto(
    val adBlock: Boolean? = null,
    val nightMode: Boolean? = null,
)

@Serializable
private data class SafePrivacyPrefsDto(
    val blurInRecents: Boolean? = null,
)

@Serializable
private data class SafeWebDavPrefsDto(
    val serverUrl: String? = null,
    val username: String? = null,
    val remoteDir: String? = null,
    val lastSyncAt: Long? = null,
    val lastSyncSummary: String? = null,
)

@Serializable
private data class SafeAppSettingsDto(
    val reading: SafeReadingPrefsDto? = null,
    val translation: SafeTranslationPrefsDto? = null,
    val browser: SafeBrowserPrefsDto? = null,
    val privacy: SafePrivacyPrefsDto? = null,
    val webDav: SafeWebDavPrefsDto? = null,
)

/**
 * 序列化非敏感设置（API Key 与 WebDAV 密码自动剥离，交由 KeystoreVault 硬件加密存储）。
 */
fun AppSettings.toSafeJsonString(): String {
    val dto = SafeAppSettingsDto(
        reading = SafeReadingPrefsDto(
            theme = reading.theme.name,
            font = reading.font.name,
            customFontPath = reading.customFontPath,
            customFontName = reading.customFontName,
            fontSizeSp = reading.fontSizeSp.toDouble(),
            lineHeight = reading.lineHeight.toDouble(),
            paragraphSpacingDp = reading.paragraphSpacingDp,
            indentFirstLine = reading.indentFirstLine,
            smartPunctuation = reading.smartPunctuation,
            pageMode = reading.pageMode.name,
            volumeKeyPaging = reading.volumeKeyPaging,
            displayMode = reading.displayMode.name,
            keepScreenOn = reading.keepScreenOn,
            dynamicColor = reading.dynamicColor,
            bookshelfGrid = reading.bookshelfGrid,
        ),
        translation = SafeTranslationPrefsDto(
            primary = SafeApiConfigDto(
                providerId = translation.primary.providerId,
                baseUrl = translation.primary.baseUrl,
                model = translation.primary.model,
            ),
            backup = SafeApiConfigDto(
                providerId = translation.backup.providerId,
                baseUrl = translation.backup.baseUrl,
                model = translation.backup.model,
            ),
            backupEnabled = translation.backupEnabled,
            style = translation.style.name,
            concurrency = translation.concurrency,
            chunkSize = translation.chunkSize,
            stream = translation.stream,
            preloadNextChapter = translation.preloadNextChapter,
            autoTranslateUpdates = translation.autoTranslateUpdates,
            translateTitles = translation.translateTitles,
            preReadIdiomsBeforeTranslate = translation.preReadIdiomsBeforeTranslate,
        ),
        browser = SafeBrowserPrefsDto(
            adBlock = browser.adBlock,
            nightMode = browser.nightMode,
        ),
        privacy = SafePrivacyPrefsDto(
            blurInRecents = privacy.blurInRecents,
        ),
        webDav = SafeWebDavPrefsDto(
            serverUrl = webDav.serverUrl,
            username = webDav.username,
            remoteDir = webDav.remoteDir,
            lastSyncAt = webDav.lastSyncAt,
            lastSyncSummary = webDav.lastSyncSummary,
        ),
    )
    return AppJson.fullWithNulls.encodeToString(dto)
}

fun String.parseAppSettingsJson(
    primaryKey: String,
    backupKey: String,
    webDavPassword: String = "",
): AppSettings {
    val def = AppSettings()
    val dto = AppJson.lenient.decodeFromString<SafeAppSettingsDto>(this)
    val r = dto.reading
    val t = dto.translation
    val b = dto.browser
    val p = dto.privacy
    val w = dto.webDav

    val reading = if (r == null) def.reading else ReadingPrefs(
        theme = enumOrDefault(r.theme, def.reading.theme),
        font = enumOrDefault(r.font, def.reading.font),
        customFontPath = r.customFontPath?.takeIf { it.isNotBlank() },
        customFontName = r.customFontName?.takeIf { it.isNotBlank() },
        fontSizeSp = (r.fontSizeSp ?: def.reading.fontSizeSp.toDouble()).toFloat(),
        lineHeight = (r.lineHeight ?: def.reading.lineHeight.toDouble()).toFloat(),
        paragraphSpacingDp = r.paragraphSpacingDp ?: def.reading.paragraphSpacingDp,
        indentFirstLine = r.indentFirstLine ?: def.reading.indentFirstLine,
        smartPunctuation = r.smartPunctuation ?: def.reading.smartPunctuation,
        pageMode = enumOrDefault(r.pageMode, def.reading.pageMode),
        volumeKeyPaging = r.volumeKeyPaging ?: def.reading.volumeKeyPaging,
        displayMode = enumOrDefault(r.displayMode, def.reading.displayMode),
        keepScreenOn = r.keepScreenOn ?: def.reading.keepScreenOn,
        dynamicColor = r.dynamicColor ?: def.reading.dynamicColor,
        bookshelfGrid = r.bookshelfGrid ?: def.reading.bookshelfGrid,
    )

    val pObj = t?.primary
    val bObj = t?.backup
    val translation = if (t == null) def.translation else TranslationPrefs(
        primary = ApiConfig(
            providerId = pObj?.providerId ?: def.translation.primary.providerId,
            baseUrl = pObj?.baseUrl ?: def.translation.primary.baseUrl,
            model = pObj?.model ?: def.translation.primary.model,
            apiKey = primaryKey,
        ),
        backup = ApiConfig(
            providerId = bObj?.providerId ?: def.translation.backup.providerId,
            baseUrl = bObj?.baseUrl ?: def.translation.backup.baseUrl,
            model = bObj?.model ?: def.translation.backup.model,
            apiKey = backupKey,
        ),
        backupEnabled = t.backupEnabled ?: def.translation.backupEnabled,
        style = enumOrDefault(t.style, def.translation.style),
        concurrency = (t.concurrency ?: def.translation.concurrency).coerceIn(1, 3),
        chunkSize = (t.chunkSize ?: def.translation.chunkSize).coerceIn(500, 6000),
        stream = t.stream ?: def.translation.stream,
        preloadNextChapter = t.preloadNextChapter ?: def.translation.preloadNextChapter,
        autoTranslateUpdates = t.autoTranslateUpdates ?: def.translation.autoTranslateUpdates,
        translateTitles = t.translateTitles ?: def.translation.translateTitles,
        preReadIdiomsBeforeTranslate = t.preReadIdiomsBeforeTranslate ?: def.translation.preReadIdiomsBeforeTranslate,
    )

    val browser = if (b == null) def.browser else BrowserPrefs(
        adBlock = b.adBlock ?: def.browser.adBlock,
        nightMode = b.nightMode ?: def.browser.nightMode,
    )
    val privacy = if (p == null) def.privacy else PrivacyPrefs(
        blurInRecents = p.blurInRecents ?: def.privacy.blurInRecents,
    )
    val webDav = if (w == null) {
        def.webDav.copy(password = webDavPassword)
    } else {
        WebDavPrefs(
            serverUrl = w.serverUrl ?: def.webDav.serverUrl,
            username = w.username ?: def.webDav.username,
            password = webDavPassword,
            remoteDir = (w.remoteDir ?: def.webDav.remoteDir).ifBlank { def.webDav.remoteDir },
            lastSyncAt = w.lastSyncAt ?: def.webDav.lastSyncAt,
            lastSyncSummary = w.lastSyncSummary ?: def.webDav.lastSyncSummary,
        )
    }
    return AppSettings(
        reading = reading,
        translation = translation,
        browser = browser,
        privacy = privacy,
        webDav = webDav,
    )
}

/** 兼容入口：转由 kotlinx.serialization 输出标准 JSON 字符串后构造 JSONObject。 */
fun AppSettings.toSafeJson(): JSONObject = JSONObject(toSafeJsonString())

/** 兼容入口：委托给 kotlinx.serialization 解析并执行枚举回退与范围钳制。 */
fun JSONObject.toAppSettings(
    primaryKey: String,
    backupKey: String,
    webDavPassword: String = "",
): AppSettings = toString().parseAppSettingsJson(primaryKey, backupKey, webDavPassword)

private inline fun <reified E : Enum<E>> enumOrDefault(name: String?, default: E): E {
    if (name.isNullOrBlank()) return default
    return runCatching { enumValueOf<E>(name) }.getOrDefault(default)
}
