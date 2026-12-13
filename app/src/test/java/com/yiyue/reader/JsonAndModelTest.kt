package com.yiyue.reader

import com.yiyue.reader.backend.db.choicesToJsonString
import com.yiyue.reader.backend.db.optNullableString
import com.yiyue.reader.backend.db.parseAppSettingsJson
import com.yiyue.reader.backend.db.parseChoices
import com.yiyue.reader.backend.db.parseIntList
import com.yiyue.reader.backend.db.parseStringList
import com.yiyue.reader.backend.db.room.FtsTokenizer
import com.yiyue.reader.backend.db.toAppSettings
import com.yiyue.reader.backend.db.toIntJsonArrayString
import com.yiyue.reader.backend.db.toJsonArrayString
import com.yiyue.reader.backend.db.toSafeJson
import com.yiyue.reader.backend.db.toSafeJsonString
import com.yiyue.reader.domain.model.ApiConfig
import com.yiyue.reader.domain.model.AppSettings
import com.yiyue.reader.domain.model.Book
import com.yiyue.reader.domain.model.BookLanguage
import com.yiyue.reader.domain.model.BookStatus
import com.yiyue.reader.domain.model.BrowserPrefs
import com.yiyue.reader.domain.model.ChapterPreReadResult
import com.yiyue.reader.domain.model.ChoiceLink
import com.yiyue.reader.domain.model.DisplayMode
import com.yiyue.reader.domain.model.GlossaryCategory
import com.yiyue.reader.domain.model.GlossaryScanProgress
import com.yiyue.reader.domain.model.PageMode
import com.yiyue.reader.domain.model.PreReadTermCandidate
import com.yiyue.reader.domain.model.PrivacyPrefs
import com.yiyue.reader.domain.model.ReaderFont
import com.yiyue.reader.domain.model.ReaderThemeMode
import com.yiyue.reader.domain.model.ReadingPrefs
import com.yiyue.reader.domain.model.RenameApplyResult
import com.yiyue.reader.domain.model.RenamePreview
import com.yiyue.reader.domain.model.TranslationPrefs
import com.yiyue.reader.domain.model.TranslationStyle
import com.yiyue.reader.domain.model.WebDavPrefs
import com.yiyue.reader.ui.YiYueRoute
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 核心序列化、隐私脱敏、领域模型与类型安全路由单测。
 */
class JsonAndModelTest {

    @Test
    fun `optNullableString handles JSONObject NULL and blank strings safely`() {
        val obj = JSONObject()
            .put("nullVal", JSONObject.NULL)
            .put("blankVal", "   ")
            .put("realVal", "书卷宋体")

        assertNull(obj.optNullableString("missing"))
        assertNull(obj.optNullableString("nullVal"))
        assertNull(obj.optNullableString("blankVal"))
        assertEquals("书卷宋体", obj.optNullableString("realVal"))
    }

    @Test
    fun `string and int json array helpers round trip and survive malformed input`() {
        val tags = listOf("奇幻", "轻小说", "异世界")
        assertEquals(tags, tags.toJsonArrayString().parseStringList())
        assertEquals(emptyList<String>(), "not-json".parseStringList())
        assertEquals(emptyList<String>(), null.parseStringList())

        val indices = listOf(0, 3, 12, 99)
        assertEquals(indices, indices.toIntJsonArrayString().parseIntList())
        assertEquals(emptyList<Int>(), "{broken}".parseIntList())
    }

    @Test
    fun `choices json serialization preserves optional Chinese translations`() {
        val choices = listOf(
            ChoiceLink(text = "Open the door", textZh = "推开木门", url = "https://example.com/ch2a"),
            ChoiceLink(text = "Run away", textZh = null, url = "https://example.com/ch2b"),
        )
        val restored = choices.choicesToJsonString().parseChoices()
        assertEquals(choices, restored)
    }

    @Test
    fun `AppSettings toSafeJson strips API keys and restores values with clamping`() {
        val original = AppSettings(
            reading = ReadingPrefs(
                theme = ReaderThemeMode.SEPIA,
                font = ReaderFont.CUSTOM,
                customFontPath = "/data/fonts/kai.ttf",
                customFontName = "楷体",
                fontSizeSp = 21.5f,
                lineHeight = 1.9f,
                paragraphSpacingDp = 18,
                indentFirstLine = false,
                smartPunctuation = true,
                pageMode = PageMode.PAGED,
                volumeKeyPaging = false,
                displayMode = DisplayMode.BILINGUAL,
                keepScreenOn = false,
                dynamicColor = true,
                bookshelfGrid = true,
            ),
            translation = TranslationPrefs(
                primary = ApiConfig("deepseek", "https://api.deepseek.com/v1", "deepseek-chat", "sk-secret-primary"),
                backup = ApiConfig("openrouter", "https://openrouter.ai/api/v1", "gemini-2.5-flash", "sk-secret-backup"),
                backupEnabled = true,
                style = TranslationStyle.LIGHT_NOVEL,
                concurrency = 3,
                chunkSize = 3200,
                stream = false,
                preloadNextChapter = false,
                autoTranslateUpdates = false,
                translateTitles = false,
                preReadIdiomsBeforeTranslate = false,
            ),
            browser = BrowserPrefs(adBlock = false, nightMode = true),
            privacy = PrivacyPrefs(blurInRecents = false),
            webDav = WebDavPrefs(
                serverUrl = "https://dav.jianguoyun.com/dav/",
                username = "sync@example.com",
                password = "secret-webdav-password",
                remoteDir = "YiYueReader",
            ),
        )

        val json = original.toSafeJson()
        val raw = json.toString()
        assertFalse("Primary API key must never leak into safe JSON", raw.contains("sk-secret-primary"))
        assertFalse("Backup API key must never leak into safe JSON", raw.contains("sk-secret-backup"))
        assertFalse("WebDAV password must never leak into safe JSON", raw.contains("secret-webdav-password"))

        val restored = json.toAppSettings(
            primaryKey = "sk-restored-1",
            backupKey = "sk-restored-2",
            webDavPassword = "restored-webdav-pass",
        )
        assertEquals(original.reading, restored.reading)
        assertEquals(original.browser, restored.browser)
        assertEquals(original.privacy, restored.privacy)
        assertEquals("restored-webdav-pass", restored.webDav.password)
        assertEquals("https://dav.jianguoyun.com/dav/", restored.webDav.serverUrl)
        assertEquals("sk-restored-1", restored.translation.primary.apiKey)
        assertEquals("sk-restored-2", restored.translation.backup.apiKey)
        assertEquals(TranslationStyle.LIGHT_NOVEL, restored.translation.style)

        // 越界参数与未知枚举值应安全回退，不得崩溃
        json.getJSONObject("reading").put("theme", "NON_EXISTENT_THEME")
        json.getJSONObject("translation").put("concurrency", 99).put("chunkSize", 50)
        val clamped = json.toAppSettings("", "")
        assertEquals(ReaderThemeMode.AUTO, clamped.reading.theme)
        assertEquals(3, clamped.translation.concurrency)
        assertEquals(500, clamped.translation.chunkSize)
    }

    @Test
    fun `ApiConfig toString never exposes raw API key`() {
        val withKey = ApiConfig(apiKey = "sk-live-1234567890")
        assertTrue(withKey.hasKey)
        assertFalse(withKey.toString().contains("sk-live-1234567890"))
        assertTrue(withKey.toString().contains("apiKey=***"))

        val emptyKey = ApiConfig(apiKey = "")
        assertFalse(emptyKey.hasKey)
        assertTrue(emptyKey.toString().contains("apiKey=)"))
    }

    @Test
    fun `domain model computed properties behave consistently`() {
        val book = Book(
            id = "b1",
            titleZh = "  ",
            titleOriginal = "Mother of Learning",
            author = "nobody103",
            sourceSite = "www.royalroad.com",
            sourceUrl = "https://www.royalroad.com/fiction/21220",
            language = BookLanguage.ENGLISH,
            status = BookStatus.COMPLETED,
            tags = listOf("时间循环"),
            isPrivate = false,
            totalChapters = 100,
            translatedChapters = 25,
            readingChapterIndex = 5,
            readingParagraphIndex = 2,
            readingChapterTitle = null,
        )
        assertEquals("Mother of Learning", book.displayTitle)
        assertEquals(0.25f, book.translatedFraction, 0.0001f)
        assertEquals(0f, book.copy(totalChapters = 0).translatedFraction, 0.0001f)
        assertEquals(1f, book.copy(translatedChapters = 150).translatedFraction, 0.0001f)

        val preview = RenamePreview(
            bookId = "b1",
            original = "Zorian",
            oldTranslation = "佐里安",
            newTranslation = "卓里安",
            matchedBlockCount = 42,
            matchedChapterTitleCount = 3,
            worldviewMatched = true,
            skippedNonOriginalCount = 2,
        )
        assertEquals(46, preview.totalHits)

        val applied = RenameApplyResult("u1", 42, 3, true, 2)
        assertEquals(46, applied.totalReplaced)

        assertTrue(ChapterPreReadResult().isEmpty)
        val term = PreReadTermCandidate(
            original = "break a leg",
            contextualMeaning = "祝演出成功",
            literalTrap = "摔断腿",
            explanation = "剧场祝福俚语",
        )
        assertFalse(ChapterPreReadResult(terms = listOf(term)).isEmpty)
        assertEquals("语境/口吻：剧场祝福俚语；勿直译为：摔断腿", term.buildNote())
        assertEquals("专业术语", GlossaryCategory.WORLDVIEW.label)
        assertTrue(GlossaryCategory.WORLDVIEW.defaultsToChapterScope)
        val progress = GlossaryScanProgress(stage = "AI 分析中", detail = "已接收 120 字", completedSteps = 1, totalSteps = 3)
        assertEquals("AI 分析中", progress.stage)
    }

    @Test
    fun `type-safe navigation routes serialize and deserialize cleanly`() {
        val readerRoute = YiYueRoute.Reader(bookId = "book/with?special&chars=1", chapterIndex = 42)
        val encoded = Json.encodeToString(readerRoute)
        val decoded = Json.decodeFromString<YiYueRoute.Reader>(encoded)
        assertEquals(readerRoute, decoded)
        assertEquals(-1, decoded.targetParagraph)

        val readerWithPara = YiYueRoute.Reader(bookId = "book-9", chapterIndex = 7, targetParagraph = 15)
        assertEquals(readerWithPara, Json.decodeFromString<YiYueRoute.Reader>(Json.encodeToString(readerWithPara)))

        val glossaryRoute = YiYueRoute.Glossary(bookId = "book-123")
        assertEquals(glossaryRoute, Json.decodeFromString<YiYueRoute.Glossary>(Json.encodeToString(glossaryRoute)))
    }

    @Test
    fun `FtsTokenizer segments CJK characters and sanitizes FTS4 operators safely`() {
        assertEquals("hello star 你 好 星 辰", FtsTokenizer.tokenizeForIndex("Hello, Star! 你好，星辰"))
        assertEquals("lv99 の 異 世 界", FtsTokenizer.tokenizeForIndex("LV99の異世界"))

        val zhQuery = FtsTokenizer.buildMatchQuery("book-1", "星辰之剑")
        assertTrue(zhQuery != null && zhQuery.contains("\"星 辰 之 剑\""))
        assertTrue(zhQuery!!.startsWith("book_token:bk_"))

        val mixedQuery = FtsTokenizer.buildMatchQuery("book-1", "LV99 魔剑")
        assertTrue(mixedQuery != null && mixedQuery.contains("lv99*") && mixedQuery.contains("\"魔 剑\""))

        // FTS4 大写运算符输入必须被安全转小写，避免查询语法崩溃
        val opQuery = FtsTokenizer.buildMatchQuery("book-1", "OR NOT NEAR")
        assertTrue(opQuery != null && opQuery.contains("or*") && opQuery.contains("not*") && opQuery.contains("near*"))

        // 纯标点查询返回 null 以触发 LIKE 兜底
        assertNull(FtsTokenizer.buildMatchQuery("book-1", "——...！？"))
    }

    @Test
    fun `kotlinx serialization AppSettings round trip works directly without org json`() {
        val original = AppSettings(
            reading = ReadingPrefs(theme = ReaderThemeMode.DARK, fontSizeSp = 20f, bookshelfGrid = true),
        )
        val encoded = original.toSafeJsonString()
        val restored = encoded.parseAppSettingsJson(primaryKey = "sk-direct", backupKey = "sk-bak")
        assertEquals(ReaderThemeMode.DARK, restored.reading.theme)
        assertEquals(20f, restored.reading.fontSizeSp)
        assertTrue(restored.reading.bookshelfGrid)
        assertEquals("sk-direct", restored.translation.primary.apiKey)
    }
}
