package com.yiyue.reader.backend.sync

import androidx.datastore.preferences.core.mutablePreferencesOf
import com.yiyue.reader.backend.db.BatchJobRecord
import com.yiyue.reader.backend.db.SettingsDataStore.Companion.toAppSettings
import com.yiyue.reader.backend.db.SettingsDataStore.Companion.writeAppSettings
import com.yiyue.reader.backend.db.StoredSecrets
import com.yiyue.reader.backend.db.room.BatchJobEntity
import com.yiyue.reader.backend.db.room.BlockEntity
import com.yiyue.reader.backend.db.room.BookEntity
import com.yiyue.reader.backend.db.room.GlossaryEntity
import com.yiyue.reader.domain.model.ApiConfig
import com.yiyue.reader.domain.model.AppSettings
import com.yiyue.reader.domain.model.BatchJob
import com.yiyue.reader.domain.model.BatchStatus
import com.yiyue.reader.domain.model.Book
import com.yiyue.reader.domain.model.BookLanguage
import com.yiyue.reader.domain.model.BookStatus
import com.yiyue.reader.domain.model.BrowserPrefs
import com.yiyue.reader.domain.model.ContentBlock
import com.yiyue.reader.domain.model.DisplayMode
import com.yiyue.reader.domain.model.Gender
import com.yiyue.reader.domain.model.GlossaryCategory
import com.yiyue.reader.domain.model.GlossaryEntry
import com.yiyue.reader.domain.model.PageMode
import com.yiyue.reader.domain.model.PrivacyPrefs
import com.yiyue.reader.domain.model.ReaderFont
import com.yiyue.reader.domain.model.ReaderThemeMode
import com.yiyue.reader.domain.model.ReadingPrefs
import com.yiyue.reader.domain.model.TextKind
import com.yiyue.reader.domain.model.TranslationPrefs
import com.yiyue.reader.domain.model.TranslationStyle
import com.yiyue.reader.domain.model.WebDavPrefs
import com.yiyue.reader.domain.model.WebDavPresets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Room 实体映射、Preferences DataStore 类型安全持久化（含密钥零落盘校验）与 WebDAV 协议解析单测。
 */
class WebDavAndPersistenceTest {

    @Test
    fun roomEntities_roundTripDomainModelsLosslessly() {
        val book = Book(
            id = "bk-room-1",
            titleZh = "发条档案馆",
            titleOriginal = "Clockwork Archive",
            author = "Ada Vance",
            sourceSite = "www.royalroad.com",
            sourceUrl = "https://www.royalroad.com/fiction/12345",
            coverUrl = "https://example.com/cover.jpg",
            language = BookLanguage.ENGLISH,
            status = BookStatus.SERIALIZING,
            tags = listOf("蒸汽朋克", "悬疑"),
            isPrivate = true,
            totalChapters = 42,
            translatedChapters = 18,
            readingChapterIndex = 12,
            readingParagraphIndex = 7,
            readingChapterTitle = "第 13 章 铜钟",
            readingScrollOffset = 256,
            inShelf = true,
            worldviewNote = "蒸汽与齿轮驱动的近现代港湾世界。",
            hasFreshTranslatedUpdate = true,
            newChapterCount = 3,
            lastReadAt = 1_760_000_000_000L,
        )
        assertEquals(book, BookEntity.fromDomain(book).toDomain())

        val glossary = GlossaryEntry(
            id = "g-1",
            bookId = book.id,
            original = "Aether Core",
            translation = "以太核心",
            category = GlossaryCategory.WORLDVIEW,
            gender = Gender.UNKNOWN,
            note = "工业能源装置",
            autoAdded = true,
        )
        assertEquals(glossary, GlossaryEntity.fromDomain(glossary).toDomain())

        val batchRecord = BatchJobRecord(
            job = BatchJob(
                id = "batch-99",
                bookId = book.id,
                bookTitle = book.displayTitle,
                totalChapters = 5,
                doneChapters = 2,
                failedChapters = 1,
                currentChapterTitle = "Chapter 14",
                status = BatchStatus.PAUSED,
                startedAt = 1_760_000_123_000L,
            ),
            chapterIndices = listOf(10, 11, 12, 13, 14),
            skipTranslated = true,
            nextPos = 3,
        )
        assertEquals(batchRecord, BatchJobEntity.fromRecord(batchRecord).toRecord())

        val textBlk = BlockEntity(
            bookId = book.id,
            chapterIndex = 0,
            blockIndex = 1,
            blockType = "TEXT",
            original = "Hello",
            translation = "你好",
            textKind = TextKind.HEADING.name,
            translatedBy = "deepseek-chat",
            viaBackup = 1,
            manuallyEdited = 1,
            imageUrl = null,
            imageCaption = null,
        ).toContentBlock()
        assertTrue(textBlk is ContentBlock.Text)
        assertEquals(TextKind.HEADING, (textBlk as ContentBlock.Text).kind)
        assertTrue(textBlk.viaBackup && textBlk.manuallyEdited)

        val imgBlk = BlockEntity(
            bookId = book.id,
            chapterIndex = 0,
            blockIndex = 2,
            blockType = "IMAGE",
            original = "",
            translation = null,
            textKind = "BODY",
            translatedBy = null,
            viaBackup = 0,
            manuallyEdited = 0,
            imageUrl = "https://example.com/art.png",
            imageCaption = "插画 1",
        ).toContentBlock()
        assertTrue(imgBlk is ContentBlock.Image)
        assertEquals("https://example.com/art.png", (imgBlk as ContentBlock.Image).url)
    }

    @Test
    fun settingsDataStore_roundTripsAllPrefsAndNeverPersistsSecrets() {
        val original = AppSettings(
            reading = ReadingPrefs(
                theme = ReaderThemeMode.OLED,
                font = ReaderFont.CUSTOM,
                customFontPath = "/data/user/0/com.yiyue.reader/files/fonts/song.ttf",
                customFontName = "思源宋体",
                fontSizeSp = 20.5f,
                lineHeight = 1.95f,
                paragraphSpacingDp = 16,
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
                primary = ApiConfig("deepseek", "https://api.deepseek.com/v1", "deepseek-chat", "sk-top-secret-primary"),
                backup = ApiConfig("openrouter", "https://openrouter.ai/api/v1", "google/gemini-2.5-flash", "sk-top-secret-backup"),
                backupEnabled = false,
                style = TranslationStyle.WEB_NOVEL,
                concurrency = 3,
                chunkSize = 2600,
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
                username = "reader@example.com",
                password = "app-secret-password-999",
                remoteDir = "YiYueCloud",
                lastSyncAt = 1_760_001_000_000L,
                lastSyncSummary = "双向同步完成",
            ),
        )

        val prefs = mutablePreferencesOf()
        prefs.writeAppSettings(original)

        // 严禁任何密钥或密码落入 DataStore 明文偏好
        val serializedValues = prefs.asMap().values.joinToString("|") { it.toString() }
        assertFalse(serializedValues.contains("sk-top-secret-primary"))
        assertFalse(serializedValues.contains("sk-top-secret-backup"))
        assertFalse(serializedValues.contains("app-secret-password-999"))

        val restored = prefs.toPreferences().toAppSettings(
            StoredSecrets(
                primaryApiKey = "sk-top-secret-primary",
                backupApiKey = "sk-top-secret-backup",
                webDavPassword = "app-secret-password-999",
            ),
        )
        assertEquals(original, restored)
    }

    @Test
    fun webDavClient_normalizesUrlsSanitizesDirAndParsesMultistatusXml() {
        assertEquals("https://dav.jianguoyun.com/dav/", WebDavClient.normalizeServerUrl("dav.jianguoyun.com/dav"))
        assertEquals("http://192.168.1.10:5244/dav/", WebDavClient.normalizeServerUrl("http://192.168.1.10:5244/dav/"))
        assertEquals("YiYueReader", WebDavClient.sanitizeRemoteDir(" /../../ "))
        assertEquals("Books/YiYue", WebDavClient.sanitizeRemoteDir("/Books/../YiYue/"))
        assertEquals(
            "https://dav.jianguoyun.com/dav/My%20Books/yiyue-sync-latest.json.gz",
            WebDavClient.buildFileUrl("https://dav.jianguoyun.com/dav/", "My Books", "yiyue-sync-latest.json.gz"),
        )

        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>/dav/YiYueReader/</D:href>
                <D:propstat>
                  <D:prop>
                    <D:resourcetype><D:collection/></D:resourcetype>
                  </D:prop>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/YiYueReader/yiyue-backup-20261210.json.gz</D:href>
                <D:propstat>
                  <D:prop>
                    <D:getcontentlength>42100</D:getcontentlength>
                    <D:getlastmodified>Thu, 10 Dec 2026 08:15:00 GMT</D:getlastmodified>
                  </D:prop>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/YiYueReader/yiyue-sync-latest.json.gz</D:href>
                <D:propstat>
                  <D:prop>
                    <D:getcontentlength>55800</D:getcontentlength>
                    <D:getlastmodified>Sat, 12 Dec 2026 14:30:00 GMT</D:getlastmodified>
                  </D:prop>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/YiYueReader/readme.txt</D:href>
                <D:propstat>
                  <D:prop>
                    <D:getcontentlength>128</D:getcontentlength>
                  </D:prop>
                </D:propstat>
              </D:response>
            </D:multistatus>
        """.trimIndent()

        val snapshots = WebDavClient.parsePropfindSnapshots(xml)
        assertEquals(2, snapshots.size)
        assertEquals("yiyue-sync-latest.json.gz", snapshots[0].fileName)
        assertEquals(55800L, snapshots[0].sizeBytes)
        assertTrue(snapshots[0].lastModifiedMillis > snapshots[1].lastModifiedMillis)
        assertEquals("yiyue-backup-20261210.json.gz", snapshots[1].fileName)

        // WebDavPrefs.toString() 脱敏校验与预设匹配
        val prefs = WebDavPrefs(
            serverUrl = "https://dav.jianguoyun.com/dav/",
            username = "u@example.com",
            password = "secret-dav-password",
        )
        assertTrue(prefs.isConfigured)
        assertFalse(prefs.toString().contains("secret-dav-password"))
        assertEquals("jianguoyun", WebDavPresets.matchByUrl(prefs.serverUrl).id)
        assertEquals("custom", WebDavPresets.matchByUrl("https://nas.local/webdav/").id)
    }
}
