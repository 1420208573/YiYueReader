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
import org.json.JSONArray
import org.json.JSONObject

/**
 * 安全的 JSON 扩展工具：防止 Android org.json 将 JSONObject.NULL 转成字面量 "null"。
 */
fun JSONObject.optNullableString(key: String): String? {
    if (!has(key) || isNull(key)) return null
    return optString(key, "").takeIf { it.isNotBlank() }
}

fun List<String>.toJsonArrayString(): String {
    val arr = JSONArray()
    forEach { arr.put(it) }
    return arr.toString()
}

fun String?.parseStringList(): List<String> {
    if (this.isNullOrBlank()) return emptyList()
    return runCatching {
        val arr = JSONArray(this)
        buildList {
            for (i in 0 until arr.length()) {
                val item = arr.optString(i, "").trim()
                if (item.isNotEmpty()) add(item)
            }
        }
    }.getOrDefault(emptyList())
}

fun List<Int>.toIntJsonArrayString(): String {
    val arr = JSONArray()
    forEach { arr.put(it) }
    return arr.toString()
}

fun String?.parseIntList(): List<Int> {
    if (this.isNullOrBlank()) return emptyList()
    return runCatching {
        val arr = JSONArray(this)
        buildList {
            for (i in 0 until arr.length()) {
                add(arr.optInt(i))
            }
        }
    }.getOrDefault(emptyList())
}

fun List<ChoiceLink>.choicesToJsonString(): String {
    val arr = JSONArray()
    forEach { c ->
        arr.put(
            JSONObject().apply {
                put("text", c.text)
                if (c.textZh != null) put("textZh", c.textZh) else put("textZh", JSONObject.NULL)
                put("url", c.url)
            },
        )
    }
    return arr.toString()
}

fun String?.parseChoices(): List<ChoiceLink> {
    if (this.isNullOrBlank()) return emptyList()
    return runCatching {
        val arr = JSONArray(this)
        buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val text = obj.optString("text", "").trim()
                val url = obj.optString("url", "").trim()
                if (text.isNotEmpty() && url.isNotEmpty()) {
                    add(ChoiceLink(text = text, textZh = obj.optNullableString("textZh"), url = url))
                }
            }
        }
    }.getOrDefault(emptyList())
}

/**
 * 序列化非敏感设置（API Key 剥离，交由 KeystoreVault 硬件加密存储）。
 */
fun AppSettings.toSafeJson(): JSONObject = JSONObject().apply {
    put(
        "reading",
        JSONObject().apply {
            put("theme", reading.theme.name)
            put("font", reading.font.name)
            put("customFontPath", reading.customFontPath ?: JSONObject.NULL)
            put("customFontName", reading.customFontName ?: JSONObject.NULL)
            put("fontSizeSp", reading.fontSizeSp.toDouble())
            put("lineHeight", reading.lineHeight.toDouble())
            put("paragraphSpacingDp", reading.paragraphSpacingDp)
            put("indentFirstLine", reading.indentFirstLine)
            put("smartPunctuation", reading.smartPunctuation)
            put("pageMode", reading.pageMode.name)
            put("volumeKeyPaging", reading.volumeKeyPaging)
            put("displayMode", reading.displayMode.name)
            put("keepScreenOn", reading.keepScreenOn)
            put("dynamicColor", reading.dynamicColor)
            put("bookshelfGrid", reading.bookshelfGrid)
        },
    )
    put(
        "translation",
        JSONObject().apply {
            put("primary", translation.primary.toSafeJson())
            put("backup", translation.backup.toSafeJson())
            put("backupEnabled", translation.backupEnabled)
            put("style", translation.style.name)
            put("concurrency", translation.concurrency)
            put("chunkSize", translation.chunkSize)
            put("stream", translation.stream)
            put("preloadNextChapter", translation.preloadNextChapter)
            put("autoTranslateUpdates", translation.autoTranslateUpdates)
            put("translateTitles", translation.translateTitles)
            put("preReadIdiomsBeforeTranslate", translation.preReadIdiomsBeforeTranslate)
        },
    )
    put(
        "browser",
        JSONObject().apply {
            put("adBlock", browser.adBlock)
            put("nightMode", browser.nightMode)
        },
    )
    put(
        "privacy",
        JSONObject().apply {
            put("blurInRecents", privacy.blurInRecents)
        },
    )
    put(
        "webDav",
        JSONObject().apply {
            put("serverUrl", webDav.serverUrl)
            put("username", webDav.username)
            put("remoteDir", webDav.remoteDir)
            put("lastSyncAt", webDav.lastSyncAt)
            put("lastSyncSummary", webDav.lastSyncSummary)
        },
    )
}

private fun ApiConfig.toSafeJson(): JSONObject = JSONObject().apply {
    put("providerId", providerId)
    put("baseUrl", baseUrl)
    put("model", model)
}

fun JSONObject.toAppSettings(
    primaryKey: String,
    backupKey: String,
    webDavPassword: String = "",
): AppSettings {
    val def = AppSettings()
    val r = optJSONObject("reading")
    val t = optJSONObject("translation")
    val b = optJSONObject("browser")
    val p = optJSONObject("privacy")
    val w = optJSONObject("webDav")

    val reading = if (r == null) def.reading else ReadingPrefs(
        theme = enumOrDefault(r.optString("theme"), def.reading.theme),
        font = enumOrDefault(r.optString("font"), def.reading.font),
        customFontPath = r.optNullableString("customFontPath"),
        customFontName = r.optNullableString("customFontName"),
        fontSizeSp = r.optDouble("fontSizeSp", def.reading.fontSizeSp.toDouble()).toFloat(),
        lineHeight = r.optDouble("lineHeight", def.reading.lineHeight.toDouble()).toFloat(),
        paragraphSpacingDp = r.optInt("paragraphSpacingDp", def.reading.paragraphSpacingDp),
        indentFirstLine = r.optBoolean("indentFirstLine", def.reading.indentFirstLine),
        smartPunctuation = r.optBoolean("smartPunctuation", def.reading.smartPunctuation),
        pageMode = enumOrDefault(r.optString("pageMode"), def.reading.pageMode),
        volumeKeyPaging = r.optBoolean("volumeKeyPaging", def.reading.volumeKeyPaging),
        displayMode = enumOrDefault(r.optString("displayMode"), def.reading.displayMode),
        keepScreenOn = r.optBoolean("keepScreenOn", def.reading.keepScreenOn),
        dynamicColor = r.optBoolean("dynamicColor", def.reading.dynamicColor),
        bookshelfGrid = r.optBoolean("bookshelfGrid", def.reading.bookshelfGrid),
    )

    val pObj = t?.optJSONObject("primary")
    val bObj = t?.optJSONObject("backup")
    val translation = if (t == null) def.translation else TranslationPrefs(
        primary = ApiConfig(
            providerId = pObj?.optString("providerId", def.translation.primary.providerId) ?: def.translation.primary.providerId,
            baseUrl = pObj?.optString("baseUrl", def.translation.primary.baseUrl) ?: def.translation.primary.baseUrl,
            model = pObj?.optString("model", def.translation.primary.model) ?: def.translation.primary.model,
            apiKey = primaryKey,
        ),
        backup = ApiConfig(
            providerId = bObj?.optString("providerId", def.translation.backup.providerId) ?: def.translation.backup.providerId,
            baseUrl = bObj?.optString("baseUrl", def.translation.backup.baseUrl) ?: def.translation.backup.baseUrl,
            model = bObj?.optString("model", def.translation.backup.model) ?: def.translation.backup.model,
            apiKey = backupKey,
        ),
        backupEnabled = t.optBoolean("backupEnabled", def.translation.backupEnabled),
        style = enumOrDefault(t.optString("style"), def.translation.style),
        concurrency = t.optInt("concurrency", def.translation.concurrency).coerceIn(1, 3),
        chunkSize = t.optInt("chunkSize", def.translation.chunkSize).coerceIn(500, 6000),
        stream = t.optBoolean("stream", def.translation.stream),
        preloadNextChapter = t.optBoolean("preloadNextChapter", def.translation.preloadNextChapter),
        autoTranslateUpdates = t.optBoolean("autoTranslateUpdates", def.translation.autoTranslateUpdates),
        translateTitles = t.optBoolean("translateTitles", def.translation.translateTitles),
        preReadIdiomsBeforeTranslate = t.optBoolean("preReadIdiomsBeforeTranslate", def.translation.preReadIdiomsBeforeTranslate),
    )

    val browser = if (b == null) def.browser else BrowserPrefs(
        adBlock = b.optBoolean("adBlock", def.browser.adBlock),
        nightMode = b.optBoolean("nightMode", def.browser.nightMode),
    )
    val privacy = if (p == null) def.privacy else PrivacyPrefs(
        blurInRecents = p.optBoolean("blurInRecents", def.privacy.blurInRecents),
    )
    val webDav = if (w == null) {
        def.webDav.copy(password = webDavPassword)
    } else {
        WebDavPrefs(
            serverUrl = w.optString("serverUrl", def.webDav.serverUrl),
            username = w.optString("username", def.webDav.username),
            password = webDavPassword,
            remoteDir = w.optString("remoteDir", def.webDav.remoteDir).ifBlank { def.webDav.remoteDir },
            lastSyncAt = w.optLong("lastSyncAt", def.webDav.lastSyncAt),
            lastSyncSummary = w.optString("lastSyncSummary", def.webDav.lastSyncSummary),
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

private inline fun <reified E : Enum<E>> enumOrDefault(name: String?, default: E): E {
    if (name.isNullOrBlank()) return default
    return runCatching { enumValueOf<E>(name) }.getOrDefault(default)
}
