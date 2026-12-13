package com.yiyue.reader.backend.db

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.test.core.app.ApplicationProvider
import com.yiyue.reader.backend.db.room.YiYueRoomDatabase
import com.yiyue.reader.domain.model.AppSettings
import com.yiyue.reader.domain.model.Book
import com.yiyue.reader.domain.model.BookLanguage
import com.yiyue.reader.domain.model.BookStatus
import com.yiyue.reader.domain.model.ReaderThemeMode
import com.yiyue.reader.domain.model.ReadingPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 端到端数据库迁移与启动回归测试（Robolectric 真实 Android SQLite + Room 2.8.5 + DataStore 1.2.0）：
 * 完整覆盖老版本 v3（v1.2.0）与 v8（v1.8.0）SQLiteOpenHelper 数据库升级至 Room v9、
 * 并发及频繁取消/重建的响应式观察流、实时写入推送以及旧版 SharedPreferences 迁移至 DataStore。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RoomMigrationAndStartupTest {

    private fun deleteExistingDb(context: Context) {
        val dbFile = context.getDatabasePath(YiYueRoomDatabase.DB_NAME)
        dbFile.delete()
        context.getDatabasePath("${YiYueRoomDatabase.DB_NAME}-wal").delete()
        context.getDatabasePath("${YiYueRoomDatabase.DB_NAME}-shm").delete()
        context.getDatabasePath("${YiYueRoomDatabase.DB_NAME}-journal").delete()
    }

    private fun seedLegacyV3Database(context: Context) {
        deleteExistingDb(context)
        val helper = object : SQLiteOpenHelper(context, YiYueRoomDatabase.DB_NAME, null, 3) {
            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE books (
                        id TEXT PRIMARY KEY,
                        title_zh TEXT,
                        title_original TEXT NOT NULL,
                        author TEXT NOT NULL,
                        source_site TEXT NOT NULL,
                        source_url TEXT NOT NULL UNIQUE,
                        cover_url TEXT,
                        language TEXT NOT NULL,
                        status TEXT NOT NULL,
                        tags_json TEXT NOT NULL,
                        is_private INTEGER NOT NULL DEFAULT 0,
                        total_chapters INTEGER NOT NULL DEFAULT 0,
                        translated_chapters INTEGER NOT NULL DEFAULT 0,
                        reading_chapter_index INTEGER NOT NULL DEFAULT 0,
                        reading_paragraph_index INTEGER NOT NULL DEFAULT 0,
                        reading_scroll_offset INTEGER NOT NULL DEFAULT 0,
                        in_shelf INTEGER NOT NULL DEFAULT 1,
                        reading_chapter_title TEXT,
                        has_fresh_update INTEGER NOT NULL DEFAULT 0,
                        new_chapter_count INTEGER NOT NULL DEFAULT 0,
                        last_read_at INTEGER NOT NULL DEFAULT 0
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE chapters (
                        book_id TEXT NOT NULL,
                        chapter_index INTEGER NOT NULL,
                        title_original TEXT NOT NULL,
                        title_zh TEXT,
                        url TEXT NOT NULL,
                        choices_json TEXT NOT NULL DEFAULT '[]',
                        fetched INTEGER NOT NULL DEFAULT 0,
                        PRIMARY KEY (book_id, chapter_index),
                        FOREIGN KEY (book_id) REFERENCES books(id) ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX idx_chapters_url ON chapters(url)")
                db.execSQL(
                    """
                    CREATE TABLE blocks (
                        book_id TEXT NOT NULL,
                        chapter_index INTEGER NOT NULL,
                        block_index INTEGER NOT NULL,
                        block_type TEXT NOT NULL,
                        original TEXT NOT NULL DEFAULT '',
                        translation TEXT,
                        text_kind TEXT NOT NULL DEFAULT 'BODY',
                        translated_by TEXT,
                        via_backup INTEGER NOT NULL DEFAULT 0,
                        manually_edited INTEGER NOT NULL DEFAULT 0,
                        image_url TEXT,
                        image_caption TEXT,
                        PRIMARY KEY (book_id, chapter_index, block_index),
                        FOREIGN KEY (book_id) REFERENCES books(id) ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE TABLE tags (name TEXT PRIMARY KEY, created_at INTEGER NOT NULL)")
                db.execSQL(
                    """
                    CREATE TABLE glossary (
                        id TEXT PRIMARY KEY,
                        book_id TEXT NOT NULL,
                        original TEXT NOT NULL,
                        translation TEXT NOT NULL,
                        category TEXT NOT NULL,
                        gender TEXT,
                        note TEXT NOT NULL DEFAULT '',
                        auto_added INTEGER NOT NULL DEFAULT 0,
                        FOREIGN KEY (book_id) REFERENCES books(id) ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE site_patches (
                        hostname TEXT PRIMARY KEY,
                        rule_json TEXT NOT NULL,
                        reason TEXT NOT NULL DEFAULT '',
                        updated_at INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE bookmarks (
                        id TEXT PRIMARY KEY,
                        title TEXT NOT NULL,
                        url TEXT NOT NULL UNIQUE,
                        created_at INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE batch_jobs (
                        id TEXT PRIMARY KEY,
                        book_id TEXT NOT NULL,
                        book_title TEXT NOT NULL,
                        indices_json TEXT NOT NULL,
                        skip_translated INTEGER NOT NULL DEFAULT 1,
                        total_chapters INTEGER NOT NULL,
                        done_chapters INTEGER NOT NULL DEFAULT 0,
                        failed_chapters INTEGER NOT NULL DEFAULT 0,
                        current_chapter_title TEXT,
                        status TEXT NOT NULL,
                        started_at INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE usage_stats (
                        book_id TEXT PRIMARY KEY,
                        book_title TEXT NOT NULL,
                        source_chars INTEGER NOT NULL DEFAULT 0,
                        translated_chars INTEGER NOT NULL DEFAULT 0,
                        input_tokens INTEGER NOT NULL DEFAULT 0,
                        output_tokens INTEGER NOT NULL DEFAULT 0,
                        cost_cny REAL NOT NULL DEFAULT 0.0
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE web_inline_cache (
                        url_key TEXT NOT NULL,
                        orig_hash TEXT NOT NULL,
                        original TEXT NOT NULL,
                        translation TEXT NOT NULL,
                        model_name TEXT,
                        via_backup INTEGER NOT NULL DEFAULT 0,
                        updated_at INTEGER NOT NULL,
                        PRIMARY KEY (url_key, orig_hash)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    INSERT INTO books (
                        id, title_zh, title_original, author, source_site, source_url, cover_url,
                        language, status, tags_json, is_private, total_chapters, translated_chapters,
                        reading_chapter_index, reading_paragraph_index, reading_scroll_offset, in_shelf,
                        reading_chapter_title, has_fresh_update, new_chapter_count, last_read_at
                    ) VALUES (
                        'bk-v3-1', '旧版老书', 'Legacy Novel', 'Author', 'archiveofourown.org',
                        'https://archiveofourown.org/works/12345', NULL, 'ENGLISH', 'COMPLETED',
                        '["已完结"]', 0, 5, 5, 4, 2, 0, 1, '第 5 章', 0, 0, 1750000000000
                    )
                    """.trimIndent(),
                )
                db.execSQL("INSERT INTO tags (name, created_at) VALUES ('已完结', 1000)")
                db.execSQL("INSERT INTO batch_jobs (id, book_id, book_title, indices_json, skip_translated, total_chapters, done_chapters, failed_chapters, current_chapter_title, status, started_at) VALUES ('job-v3', 'bk-v3-1', '旧版老书', '[0,1,2]', 1, 3, 2, 0, '第3章', 'PAUSED', 1000)")
            }

            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        helper.writableDatabase.close()
        helper.close()
    }

    private fun seedLegacyV8Database(context: Context) {
        deleteExistingDb(context)
        val helper = object : SQLiteOpenHelper(context, YiYueRoomDatabase.DB_NAME, null, 8) {
            override fun onConfigure(db: SQLiteDatabase) {
                super.onConfigure(db)
                db.setForeignKeyConstraintsEnabled(true)
            }

            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE books (
                        id TEXT PRIMARY KEY,
                        title_zh TEXT,
                        title_original TEXT NOT NULL,
                        author TEXT NOT NULL,
                        source_site TEXT NOT NULL,
                        source_url TEXT NOT NULL UNIQUE,
                        cover_url TEXT,
                        language TEXT NOT NULL,
                        status TEXT NOT NULL,
                        tags_json TEXT NOT NULL,
                        is_private INTEGER NOT NULL DEFAULT 0,
                        total_chapters INTEGER NOT NULL DEFAULT 0,
                        translated_chapters INTEGER NOT NULL DEFAULT 0,
                        reading_chapter_index INTEGER NOT NULL DEFAULT 0,
                        reading_paragraph_index INTEGER NOT NULL DEFAULT 0,
                        reading_scroll_offset INTEGER NOT NULL DEFAULT 0,
                        in_shelf INTEGER NOT NULL DEFAULT 1,
                        worldview_note TEXT,
                        reading_chapter_title TEXT,
                        has_fresh_update INTEGER NOT NULL DEFAULT 0,
                        new_chapter_count INTEGER NOT NULL DEFAULT 0,
                        last_read_at INTEGER NOT NULL DEFAULT 0
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE chapters (
                        book_id TEXT NOT NULL,
                        chapter_index INTEGER NOT NULL,
                        title_original TEXT NOT NULL,
                        title_zh TEXT,
                        url TEXT NOT NULL,
                        choices_json TEXT NOT NULL DEFAULT '[]',
                        fetched INTEGER NOT NULL DEFAULT 0,
                        PRIMARY KEY (book_id, chapter_index),
                        FOREIGN KEY (book_id) REFERENCES books(id) ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX idx_chapters_url ON chapters(url)")
                db.execSQL(
                    """
                    CREATE TABLE blocks (
                        book_id TEXT NOT NULL,
                        chapter_index INTEGER NOT NULL,
                        block_index INTEGER NOT NULL,
                        block_type TEXT NOT NULL,
                        original TEXT NOT NULL DEFAULT '',
                        translation TEXT,
                        text_kind TEXT NOT NULL DEFAULT 'BODY',
                        translated_by TEXT,
                        via_backup INTEGER NOT NULL DEFAULT 0,
                        manually_edited INTEGER NOT NULL DEFAULT 0,
                        image_url TEXT,
                        image_caption TEXT,
                        PRIMARY KEY (book_id, chapter_index, block_index),
                        FOREIGN KEY (book_id) REFERENCES books(id) ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE TABLE tags (name TEXT PRIMARY KEY, created_at INTEGER NOT NULL)")
                db.execSQL(
                    """
                    CREATE TABLE glossary (
                        id TEXT PRIMARY KEY,
                        book_id TEXT NOT NULL,
                        original TEXT NOT NULL,
                        translation TEXT NOT NULL,
                        category TEXT NOT NULL,
                        gender TEXT,
                        note TEXT NOT NULL DEFAULT '',
                        auto_added INTEGER NOT NULL DEFAULT 0,
                        FOREIGN KEY (book_id) REFERENCES books(id) ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX idx_glossary_book ON glossary(book_id)")
                db.execSQL(
                    """
                    CREATE TABLE site_patches (
                        hostname TEXT PRIMARY KEY,
                        rule_json TEXT NOT NULL,
                        reason TEXT NOT NULL DEFAULT '',
                        updated_at INTEGER NOT NULL,
                        prev_rule_json TEXT
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE bookmarks (
                        id TEXT PRIMARY KEY,
                        title TEXT NOT NULL,
                        url TEXT NOT NULL UNIQUE,
                        created_at INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE batch_jobs (
                        id TEXT PRIMARY KEY,
                        book_id TEXT NOT NULL,
                        book_title TEXT NOT NULL,
                        indices_json TEXT NOT NULL,
                        skip_translated INTEGER NOT NULL DEFAULT 1,
                        total_chapters INTEGER NOT NULL,
                        done_chapters INTEGER NOT NULL DEFAULT 0,
                        failed_chapters INTEGER NOT NULL DEFAULT 0,
                        next_pos INTEGER NOT NULL DEFAULT 0,
                        current_chapter_title TEXT,
                        status TEXT NOT NULL,
                        started_at INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE usage_stats (
                        book_id TEXT PRIMARY KEY,
                        book_title TEXT NOT NULL,
                        source_chars INTEGER NOT NULL DEFAULT 0,
                        translated_chars INTEGER NOT NULL DEFAULT 0,
                        input_tokens INTEGER NOT NULL DEFAULT 0,
                        output_tokens INTEGER NOT NULL DEFAULT 0,
                        cost_cny REAL NOT NULL DEFAULT 0.0
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE web_inline_cache (
                        url_key TEXT NOT NULL,
                        orig_hash TEXT NOT NULL,
                        original TEXT NOT NULL,
                        translation TEXT NOT NULL,
                        model_name TEXT,
                        via_backup INTEGER NOT NULL DEFAULT 0,
                        updated_at INTEGER NOT NULL,
                        PRIMARY KEY (url_key, orig_hash)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX idx_web_cache_ts ON web_inline_cache(updated_at)")
                db.execSQL(
                    """
                    CREATE TABLE chapter_preread (
                        book_id TEXT NOT NULL,
                        chapter_index INTEGER NOT NULL,
                        terms_json TEXT NOT NULL,
                        worldview_delta TEXT NOT NULL DEFAULT '',
                        updated_at INTEGER NOT NULL,
                        PRIMARY KEY (book_id, chapter_index),
                        FOREIGN KEY (book_id) REFERENCES books(id) ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_books_shelf_read ON books(in_shelf, is_private, last_read_at DESC)")
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_glossary_book_orig ON glossary(book_id, original COLLATE NOCASE)")
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_batch_book ON batch_jobs(book_id, started_at DESC)")
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_blocks_book_ch ON blocks(book_id, chapter_index)")
                db.execSQL("CREATE TABLE IF NOT EXISTS app_meta (meta_key TEXT PRIMARY KEY, meta_val TEXT NOT NULL)")

                // 写入真实书架样本数据（含网页书籍 + 本地导入 EPUB 书籍）
                db.execSQL(
                    """
                    INSERT INTO books (
                        id, title_zh, title_original, author, source_site, source_url, cover_url,
                        language, status, tags_json, is_private, total_chapters, translated_chapters,
                        reading_chapter_index, reading_paragraph_index, reading_scroll_offset, in_shelf,
                        worldview_note, reading_chapter_title, has_fresh_update, new_chapter_count, last_read_at
                    ) VALUES (
                        'bk-v8-1', '遗失的星图', 'The Lost Star Chart', 'A. Writer', 'www.royalroad.com',
                        'https://www.royalroad.com/fiction/99999', NULL, 'ENGLISH', 'SERIALIZING',
                        '["连载中","英文同人"]', 0, 10, 3, 2, 5, 120, 1,
                        '星海蒸汽朋克世界观', '第 3 章 钟楼', 0, 0, 1760000000000
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    INSERT INTO books (
                        id, title_zh, title_original, author, source_site, source_url, cover_url,
                        language, status, tags_json, is_private, total_chapters, translated_chapters,
                        reading_chapter_index, reading_paragraph_index, reading_scroll_offset, in_shelf,
                        worldview_note, reading_chapter_title, has_fresh_update, new_chapter_count, last_read_at
                    ) VALUES (
                        'bk-v8-local', NULL, 'Local Book.epub', 'Local Author', '本地导入',
                        'local://epub/abc123', NULL, 'JAPANESE', 'COMPLETED',
                        '[]', 1, 2, 0, 0, 0, 0, 1,
                        NULL, NULL, 0, 0, 1760000000500
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    INSERT INTO chapters (book_id, chapter_index, title_original, title_zh, url, choices_json, fetched)
                    VALUES ('bk-v8-1', 0, 'Chapter 1', '第一章', 'https://www.royalroad.com/fiction/99999/ch1', '[]', 1)
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    INSERT INTO blocks (book_id, chapter_index, block_index, block_type, original, translation, text_kind, translated_by, via_backup, manually_edited, image_url, image_caption)
                    VALUES ('bk-v8-1', 0, 0, 'TEXT', 'Hello star', '你好，星辰', 'BODY', 'deepseek-chat', 0, 0, NULL, NULL)
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    INSERT INTO glossary (id, book_id, original, translation, category, gender, note, auto_added)
                    VALUES ('g-1', 'bk-v8-1', 'Star Chart', '星图', 'WORLDVIEW', NULL, '核心神器', 0)
                    """.trimIndent(),
                )
                db.execSQL("INSERT INTO tags (name, created_at) VALUES ('连载中', 1000)")
                db.execSQL("INSERT INTO bookmarks (id, title, url, created_at) VALUES ('bm-1', 'RR', 'https://www.royalroad.com', 1000)")
                db.execSQL("INSERT INTO site_patches (hostname, rule_json, reason, updated_at, prev_rule_json) VALUES ('example.com', '{}', 'fix', 1000, NULL)")
                db.execSQL("INSERT INTO batch_jobs (id, book_id, book_title, indices_json, skip_translated, total_chapters, done_chapters, failed_chapters, next_pos, current_chapter_title, status, started_at) VALUES ('job-1', 'bk-v8-1', '遗失的星图', '[0,1]', 1, 2, 1, 0, 1, '第2章', 'PAUSED', 1000)")
                db.execSQL("INSERT INTO usage_stats (book_id, book_title, source_chars, translated_chars, input_tokens, output_tokens, cost_cny) VALUES ('bk-v8-1', '遗失的星图', 1000, 500, 300, 200, 0.01)")
                db.execSQL("INSERT INTO web_inline_cache (url_key, orig_hash, original, translation, model_name, via_backup, updated_at) VALUES ('u1', 'h1', 'orig', 'trans', 'm1', 0, 1000)")
                db.execSQL("INSERT INTO chapter_preread (book_id, chapter_index, terms_json, worldview_delta, updated_at) VALUES ('bk-v8-1', 0, '[]', 'delta', 1000)")
                db.execSQL("INSERT INTO app_meta (meta_key, meta_val) VALUES ('usage_since_millis', '1760000000000')")
            }

            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        helper.writableDatabase.close()
        helper.close()
    }

    @Test
    fun upgradeFromLegacyV8_preservesAllBooksAndSurvivesRapidObserverChurn() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        seedLegacyV8Database(ctx)

        val roomDb = YiYueRoomDatabase.create(ctx)
        try {
            val db = YiYueDatabase(roomDb)

            // 模拟 Compose 首屏快速重组取消与并发订阅压力
            withTimeout(15_000L) {
                repeat(20) {
                    val job = launch(Dispatchers.IO) {
                        db.observe(YiYueDatabase.T_BOOKS) { it.listBooks() }.collect { }
                    }
                    delay(5L)
                    job.cancel()
                }
            }

            val results = withTimeout(10_000L) {
                listOf(
                    async(Dispatchers.IO) { db.observe(YiYueDatabase.T_BOOKS) { it.listBooks() }.first() },
                    async(Dispatchers.IO) { db.observe(YiYueDatabase.T_TAGS) { it.listTags() }.first() },
                    async(Dispatchers.IO) { db.observe(YiYueDatabase.T_BATCH) { it.listBatchJobs() }.first() },
                ).awaitAll()
            }

            @Suppress("UNCHECKED_CAST")
            val books = results[0] as List<Book>
            @Suppress("UNCHECKED_CAST")
            val tags = results[1] as List<String>
            @Suppress("UNCHECKED_CAST")
            val jobs = results[2] as List<com.yiyue.reader.domain.model.BatchJob>

            assertEquals(2, books.size)
            val webBook = books.first { it.id == "bk-v8-1" }
            assertEquals("遗失的星图", webBook.titleZh)
            assertEquals("星海蒸汽朋克世界观", webBook.worldviewNote)
            assertTrue("连载中" in tags)
            assertEquals(1, jobs.size)

            withContext(Dispatchers.IO) {
                val chapter = db.loadChapterContent("bk-v8-1", 0)
                assertEquals(1, chapter?.blocks?.size)
                assertEquals(1, db.listGlossary("bk-v8-1").size)
                assertEquals(1, db.listBookmarks().size)
                assertEquals(1, db.listSitePatches().size)
            }
        } finally {
            roomDb.close()
            deleteExistingDb(ctx)
        }
    }

    @Test
    fun upgradeFromLegacyV3_addsMissingTablesColumnsAndPreservesBooks() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        seedLegacyV3Database(ctx)

        val roomDb = YiYueRoomDatabase.create(ctx)
        try {
            val db = YiYueDatabase(roomDb)
            val books = withTimeout(10_000L) {
                db.observe(YiYueDatabase.T_BOOKS) { it.listBooks() }.first()
            }
            assertEquals(1, books.size)
            assertEquals("旧版老书", books[0].titleZh)

            // 确认旧版缺失的 next_pos 已按 done+failed 自动回填
            val rec = withContext(Dispatchers.IO) { db.getBatchJobRecord("job-v3") }
            assertEquals(2, rec?.nextPos)
        } finally {
            roomDb.close()
            deleteExistingDb(ctx)
        }
    }

    @Test
    fun freshInstall_createsRoomV9WithDefaultTagsAndLiveInvalidation() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        deleteExistingDb(ctx)

        val roomDb = YiYueRoomDatabase.create(ctx)
        try {
            val db = YiYueDatabase(roomDb)
            val tags = withTimeout(10_000L) {
                db.observe(YiYueDatabase.T_TAGS) { it.listTags() }.first()
            }
            assertTrue(tags.containsAll(listOf("连载中", "已完结", "英文同人", "日轻")))

            // 先持续订阅 observe(T_BOOKS)，随后后台写入一本新书，验证共享 InvalidationTracker 实时推送
            val observedDeferred = async(Dispatchers.IO) {
                db.observe(YiYueDatabase.T_BOOKS) { it.listBooks() }
                    .first { it.any { b -> b.id == "bk-live-1" } }
            }
            delay(150L)
            withContext(Dispatchers.IO) {
                db.upsertBook(
                    Book(
                        id = "bk-live-1",
                        titleZh = "实时测试",
                        titleOriginal = "Live Test",
                        author = "Tester",
                        sourceSite = "example.com",
                        sourceUrl = "https://example.com/book/1",
                        language = BookLanguage.ENGLISH,
                        status = BookStatus.SERIALIZING,
                        tags = emptyList(),
                        isPrivate = false,
                        totalChapters = 1,
                        translatedChapters = 0,
                        readingChapterIndex = 0,
                        readingParagraphIndex = 0,
                        readingChapterTitle = null,
                        inShelf = true,
                    ),
                )
            }
            val observedBooks = withTimeout(10_000L) { observedDeferred.await() }
            assertEquals(1, observedBooks.size)
        } finally {
            roomDb.close()
            deleteExistingDb(ctx)
        }
    }

    @Test
    fun settingsDataStore_migratesLegacySharedPrefsJsonLosslessly() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val legacyPrefs = ctx.getSharedPreferences("yiyue_app_settings", Context.MODE_PRIVATE)
        val expected = AppSettings(
            reading = ReadingPrefs(
                theme = ReaderThemeMode.SEPIA,
                fontSizeSp = 21f,
                bookshelfGrid = true,
            ),
        )
        legacyPrefs.edit().putString("settings_json", expected.toSafeJson().toString()).commit()

        val ds = SettingsDataStore(ctx)
        val restored = withTimeout(10_000L) {
            ds.readSettings(StoredSecrets(primaryApiKey = "sk-test"))
        }
        assertEquals(ReaderThemeMode.SEPIA, restored.reading.theme)
        assertEquals(21f, restored.reading.fontSizeSp)
        assertTrue(restored.reading.bookshelfGrid)
        assertEquals("sk-test", restored.translation.primary.apiKey)
    }
}
