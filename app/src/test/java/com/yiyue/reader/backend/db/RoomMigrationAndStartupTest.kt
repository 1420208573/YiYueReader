package com.yiyue.reader.backend.db

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.yiyue.reader.backend.db.room.YiYueRoomDatabase
import com.yiyue.reader.backend.extractor.NovelExtractorService
import com.yiyue.reader.backend.translator.LlmHttpClient
import com.yiyue.reader.domain.contract.SettingsRepository
import com.yiyue.reader.domain.model.ApiConfig
import com.yiyue.reader.domain.model.AppSettings
import com.yiyue.reader.domain.model.Book
import com.yiyue.reader.domain.model.BookLanguage
import com.yiyue.reader.domain.model.BookStatus
import com.yiyue.reader.domain.model.CacheStats
import com.yiyue.reader.domain.model.ChapterContent
import com.yiyue.reader.domain.model.ConnectionTestResult
import com.yiyue.reader.domain.model.ContentBlock
import com.yiyue.reader.domain.model.ReaderThemeMode
import com.yiyue.reader.domain.model.ReadingPrefs
import com.yiyue.reader.domain.model.TextKind
import com.yiyue.reader.domain.model.UsageStats
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 端到端数据库迁移与启动回归测试（Robolectric 真实 Android SQLite + Room 2.8.5 + DataStore 1.2.0）：
 * 严格按照历史版本 v1.0（v1）、v1.2.0（v3）与 v1.8.0（v8）原生 SQLiteOpenHelper 的真实表名
 * （content_blocks / usage_ledger / web_trans_cache / pre_read_cache / usage_since_ms）构建旧库，
 * 验证全量 12 张表无损迁移至 Room v9、并发与频繁取消观察流以及 SharedPreferences -> DataStore 迁移。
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

    /** 100% 还原 v1.2.0（DB v3）真实 SQLite 表名与列结构 */
    private fun seedLegacyV3Database(context: Context) {
        deleteExistingDb(context)
        val helper = object : SQLiteOpenHelper(context, YiYueRoomDatabase.DB_NAME, null, 3) {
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
                    CREATE TABLE content_blocks (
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
                    CREATE TABLE usage_ledger (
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
                    CREATE TABLE web_trans_cache (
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
                db.execSQL("CREATE INDEX idx_web_cache_ts ON web_trans_cache(updated_at)")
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
                db.execSQL(
                    """
                    INSERT INTO chapters (book_id, chapter_index, title_original, title_zh, url, choices_json, fetched)
                    VALUES ('bk-v3-1', 0, 'Prologue', '序章', 'https://archiveofourown.org/works/12345/chapters/1', '[]', 1)
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    INSERT INTO content_blocks (book_id, chapter_index, block_index, block_type, original, translation, text_kind, translated_by, via_backup, manually_edited, image_url, image_caption)
                    VALUES ('bk-v3-1', 0, 0, 'TEXT', 'Old paragraph', '旧版译文段落', 'BODY', 'gpt-4o-mini', 0, 1, NULL, NULL)
                    """.trimIndent(),
                )
                db.execSQL("INSERT INTO tags (name, created_at) VALUES ('已完结', 1000)")
                db.execSQL("INSERT INTO batch_jobs (id, book_id, book_title, indices_json, skip_translated, total_chapters, done_chapters, failed_chapters, current_chapter_title, status, started_at) VALUES ('job-v3', 'bk-v3-1', '旧版老书', '[0,1,2]', 1, 3, 2, 0, '第3章', 'PAUSED', 1000)")
                db.execSQL("INSERT INTO usage_ledger (book_id, book_title, source_chars, translated_chars, input_tokens, output_tokens, cost_cny) VALUES ('bk-v3-1', '旧版老书', 600, 320, 150, 90, 0.005)")
            }

            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        helper.writableDatabase.close()
        helper.close()
    }

    /** 100% 还原 v1.8.0（DB v8，commit 607d287）真实 SQLite 表名、索引与列结构 */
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
                    CREATE TABLE content_blocks (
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
                    CREATE TABLE usage_ledger (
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
                    CREATE TABLE web_trans_cache (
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
                db.execSQL("CREATE INDEX idx_web_cache_ts ON web_trans_cache(updated_at)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS pre_read_cache (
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
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_blocks_book_ch ON content_blocks(book_id, chapter_index)")
                db.execSQL("CREATE TABLE IF NOT EXISTS app_meta (meta_key TEXT PRIMARY KEY, meta_val TEXT NOT NULL)")

                // 写入全部 12 张真实业务表的样本数据（含网页书籍 + 私密本地导入书籍）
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
                    INSERT INTO content_blocks (book_id, chapter_index, block_index, block_type, original, translation, text_kind, translated_by, via_backup, manually_edited, image_url, image_caption)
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
                db.execSQL("INSERT INTO usage_ledger (book_id, book_title, source_chars, translated_chars, input_tokens, output_tokens, cost_cny) VALUES ('bk-v8-1', '遗失的星图', 1000, 500, 300, 200, 0.01)")
                db.execSQL("INSERT INTO web_trans_cache (url_key, orig_hash, original, translation, model_name, via_backup, updated_at) VALUES ('u1', 'h1', 'orig', 'trans', 'm1', 0, 1000)")
                db.execSQL("INSERT INTO pre_read_cache (book_id, chapter_index, terms_json, worldview_delta, updated_at) VALUES ('bk-v8-1', 0, '[]', 'delta', 1000)")
                db.execSQL("INSERT INTO app_meta (meta_key, meta_val) VALUES ('usage_since_ms', '1760000000000')")
                db.execSQL(
                    """
                    INSERT INTO app_meta (meta_key, meta_val)
                    VALUES ('chapter_terms:bk-v8-1:0', '[{"id":"ct-1","original":"Aether","translation":"以太","category":"WORLDVIEW"}]')
                    """.trimIndent(),
                )
            }

            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        helper.writableDatabase.close()
        helper.close()
    }

    /** 构造极简早期 v1 库（缺失多张后期新增表与列），验证不会发生 no such table / no such column */
    private fun seedMinimalLegacyV1Database(context: Context) {
        deleteExistingDb(context)
        val helper = object : SQLiteOpenHelper(context, YiYueRoomDatabase.DB_NAME, null, 1) {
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
                        last_read_at INTEGER NOT NULL DEFAULT 0
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    INSERT INTO books (
                        id, title_zh, title_original, author, source_site, source_url, cover_url,
                        language, status, tags_json, is_private, total_chapters, translated_chapters,
                        reading_chapter_index, reading_paragraph_index, last_read_at
                    ) VALUES (
                        'bk-v1-1', '初代书架藏书', 'First Gen Book', 'Pioneer', 'syosetu.com',
                        'https://ncode.syosetu.com/n0001aa/', NULL, 'JAPANESE', 'SERIALIZING',
                        '[]', 0, 1, 0, 0, 0, 1740000000000
                    )
                    """.trimIndent(),
                )
            }

            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        helper.writableDatabase.close()
        helper.close()
    }

    @Test
    fun upgradeFromLegacyV8_preservesAllTwelveTablesAndSurvivesRapidObserverChurn() = runBlocking {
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

            // 1. books
            assertEquals(2, books.size)
            val webBook = books.first { it.id == "bk-v8-1" }
            assertEquals("遗失的星图", webBook.titleZh)
            assertEquals("星海蒸汽朋克世界观", webBook.worldviewNote)
            assertEquals(120, webBook.readingScrollOffset)
            assertTrue(books.first { it.id == "bk-v8-local" }.isPrivate)
            // 2. tags & 3. batch_jobs
            assertTrue("连载中" in tags)
            assertEquals(1, jobs.size)

            withContext(Dispatchers.IO) {
                // 4. chapters & 5. blocks (原 content_blocks)
                val chapter = db.loadChapterContent("bk-v8-1", 0)
                assertEquals("第一章", chapter?.titleZh)
                assertEquals(1, chapter?.blocks?.size)
                val firstBlock = chapter?.blocks?.first() as ContentBlock.Text
                assertEquals("Hello star", firstBlock.original)
                assertEquals("你好，星辰", firstBlock.translation)
                assertEquals("deepseek-chat", firstBlock.translatedBy)

                // 6. glossary
                val glossary = db.listGlossary("bk-v8-1")
                assertEquals(1, glossary.size)
                assertEquals("星图", glossary[0].translation)

                // 7. bookmarks & 8. site_patches
                assertEquals(1, db.listBookmarks().size)
                assertEquals(1, db.listSitePatches().size)

                // 9. usage_stats (原 usage_ledger) + 12. app_meta (usage_since_ms -> usage_since_millis)
                val usage = db.readUsageStats()
                assertEquals(1000L, usage.sourceChars)
                assertEquals(500L, usage.translatedChars)
                assertEquals(1760000000000L, usage.sinceMillis)

                // 10. web_inline_cache (原 web_trans_cache)
                val webCache = db.getWebInlineTranslations("u1")
                assertEquals("trans", webCache["orig"]?.first)
                assertEquals("m1", webCache["orig"]?.second)

                // 11. chapter_preread (原 pre_read_cache)
                val preread = db.getPreReadCache("bk-v8-1", 0)
                assertEquals("delta", preread?.worldviewDelta)

                // 12. app_meta 章节级术语
                val chTerms = db.getChapterScopedTerms("bk-v8-1", 0)
                assertEquals(1, chTerms.size)
                assertEquals("以太", chTerms[0].translation)

                // 确认 4 张历史旧名表已被干净移除，不留冗余脏表
                val rawDb = roomDb.openHelper.readableDatabase
                listOf("content_blocks", "usage_ledger", "web_trans_cache", "pre_read_cache").forEach { oldName ->
                    val stillExists = rawDb.query(
                        "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?",
                        arrayOf(oldName),
                    ).use { it.moveToFirst() }
                    assertFalse("Legacy table $oldName should be dropped after migration", stillExists)
                }

                // 确认 v8 -> v9 -> v10 级联迁移已自动建立并回填 Room FTS4 倒排索引
                val zhFtsHits = db.searchBlocksInBook("bk-v8-1", "星辰")
                assertEquals(1, zhFtsHits.size)
                assertTrue(zhFtsHits[0].matchedInTranslation)
                val enFtsHits = db.searchBlocksInBook("bk-v8-1", "Hello")
                assertEquals(1, enFtsHits.size)
                assertFalse(enFtsHits[0].matchedInTranslation)
            }
        } finally {
            roomDb.close()
            deleteExistingDb(ctx)
        }
    }

    @Test
    fun upgradeFromLegacyV3_addsMissingTablesColumnsAndPreservesBooksAndBlocks() = runBlocking {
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

            withContext(Dispatchers.IO) {
                val chapter = db.loadChapterContent("bk-v3-1", 0)
                assertEquals(1, chapter?.blocks?.size)
                assertEquals("旧版译文段落", (chapter?.blocks?.first() as ContentBlock.Text).translation)

                val usage = db.readUsageStats()
                assertEquals(600L, usage.sourceChars)
                assertEquals(320L, usage.translatedChars)

                // 确认旧版缺失的 next_pos 已按 done+failed 自动回填
                val rec = db.getBatchJobRecord("job-v3")
                assertEquals(2, rec?.nextPos)
            }
        } finally {
            roomDb.close()
            deleteExistingDb(ctx)
        }
    }

    @Test
    fun upgradeFromMinimalLegacyV1_missingOptionalTablesAndColumnsDoesNotCrash() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        seedMinimalLegacyV1Database(ctx)

        val roomDb = YiYueRoomDatabase.create(ctx)
        try {
            val db = YiYueDatabase(roomDb)
            val books = withTimeout(10_000L) {
                db.observe(YiYueDatabase.T_BOOKS) { it.listBooks() }.first()
            }
            assertEquals(1, books.size)
            assertEquals("初代书架藏书", books[0].titleZh)
            assertTrue(books[0].inShelf)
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
    fun upgradeFromRoomV9ToV10_createsAndBackfillsFts4Index() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        deleteExistingDb(ctx)
        val helper = object : SQLiteOpenHelper(ctx, YiYueRoomDatabase.DB_NAME, null, 9) {
            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE `books` (
                        `id` TEXT NOT NULL, `title_zh` TEXT, `title_original` TEXT NOT NULL,
                        `author` TEXT NOT NULL, `source_site` TEXT NOT NULL, `source_url` TEXT NOT NULL,
                        `cover_url` TEXT, `language` TEXT NOT NULL, `status` TEXT NOT NULL,
                        `tags_json` TEXT NOT NULL, `is_private` INTEGER NOT NULL, `total_chapters` INTEGER NOT NULL,
                        `translated_chapters` INTEGER NOT NULL, `reading_chapter_index` INTEGER NOT NULL,
                        `reading_paragraph_index` INTEGER NOT NULL, `reading_scroll_offset` INTEGER NOT NULL,
                        `in_shelf` INTEGER NOT NULL, `worldview_note` TEXT, `reading_chapter_title` TEXT,
                        `has_fresh_update` INTEGER NOT NULL, `new_chapter_count` INTEGER NOT NULL,
                        `last_read_at` INTEGER NOT NULL, PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE UNIQUE INDEX `idx_books_source_url` ON `books` (`source_url`)")
                db.execSQL("CREATE INDEX `idx_books_shelf_read` ON `books` (`in_shelf` ASC, `is_private` ASC, `last_read_at` DESC)")
                db.execSQL(
                    """
                    CREATE TABLE `chapters` (
                        `book_id` TEXT NOT NULL, `chapter_index` INTEGER NOT NULL, `title_original` TEXT NOT NULL,
                        `title_zh` TEXT, `url` TEXT NOT NULL, `choices_json` TEXT NOT NULL, `fetched` INTEGER NOT NULL,
                        PRIMARY KEY(`book_id`, `chapter_index`),
                        FOREIGN KEY(`book_id`) REFERENCES `books`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX `idx_chapters_url` ON `chapters` (`url`)")
                db.execSQL(
                    """
                    CREATE TABLE `blocks` (
                        `book_id` TEXT NOT NULL, `chapter_index` INTEGER NOT NULL, `block_index` INTEGER NOT NULL,
                        `block_type` TEXT NOT NULL, `original` TEXT NOT NULL, `translation` TEXT,
                        `text_kind` TEXT NOT NULL, `translated_by` TEXT, `via_backup` INTEGER NOT NULL,
                        `manually_edited` INTEGER NOT NULL, `image_url` TEXT, `image_caption` TEXT,
                        PRIMARY KEY(`book_id`, `chapter_index`, `block_index`),
                        FOREIGN KEY(`book_id`) REFERENCES `books`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX `idx_blocks_book_ch` ON `blocks` (`book_id`, `chapter_index`)")
                db.execSQL("CREATE TABLE `tags` (`name` TEXT NOT NULL, `created_at` INTEGER NOT NULL, PRIMARY KEY(`name`))")
                db.execSQL(
                    """
                    CREATE TABLE `glossary` (
                        `id` TEXT NOT NULL, `book_id` TEXT NOT NULL, `original` TEXT NOT NULL,
                        `translation` TEXT NOT NULL, `category` TEXT NOT NULL, `gender` TEXT,
                        `note` TEXT NOT NULL, `auto_added` INTEGER NOT NULL, PRIMARY KEY(`id`),
                        FOREIGN KEY(`book_id`) REFERENCES `books`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX `idx_glossary_book` ON `glossary` (`book_id`)")
                db.execSQL("CREATE INDEX `idx_glossary_book_orig` ON `glossary` (`book_id`, `original`)")
                db.execSQL("CREATE TABLE `site_patches` (`hostname` TEXT NOT NULL, `rule_json` TEXT NOT NULL, `reason` TEXT NOT NULL, `updated_at` INTEGER NOT NULL, `prev_rule_json` TEXT, PRIMARY KEY(`hostname`))")
                db.execSQL("CREATE TABLE `bookmarks` (`id` TEXT NOT NULL, `title` TEXT NOT NULL, `url` TEXT NOT NULL, `created_at` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                db.execSQL("CREATE UNIQUE INDEX `idx_bookmarks_url` ON `bookmarks` (`url`)")
                db.execSQL("CREATE TABLE `batch_jobs` (`id` TEXT NOT NULL, `book_id` TEXT NOT NULL, `book_title` TEXT NOT NULL, `indices_json` TEXT NOT NULL, `skip_translated` INTEGER NOT NULL, `total_chapters` INTEGER NOT NULL, `done_chapters` INTEGER NOT NULL, `failed_chapters` INTEGER NOT NULL, `next_pos` INTEGER NOT NULL, `current_chapter_title` TEXT, `status` TEXT NOT NULL, `started_at` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                db.execSQL("CREATE INDEX `idx_batch_book` ON `batch_jobs` (`book_id` ASC, `started_at` DESC)")
                db.execSQL("CREATE TABLE `usage_stats` (`book_id` TEXT NOT NULL, `book_title` TEXT NOT NULL, `source_chars` INTEGER NOT NULL, `translated_chars` INTEGER NOT NULL, `input_tokens` INTEGER NOT NULL, `output_tokens` INTEGER NOT NULL, `cost_cny` REAL NOT NULL, PRIMARY KEY(`book_id`))")
                db.execSQL("CREATE TABLE `web_inline_cache` (`url_key` TEXT NOT NULL, `orig_hash` TEXT NOT NULL, `original` TEXT NOT NULL, `translation` TEXT NOT NULL, `model_name` TEXT, `via_backup` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`url_key`, `orig_hash`))")
                db.execSQL("CREATE INDEX `idx_web_cache_ts` ON `web_inline_cache` (`updated_at`)")
                db.execSQL(
                    """
                    CREATE TABLE `chapter_preread` (
                        `book_id` TEXT NOT NULL, `chapter_index` INTEGER NOT NULL, `terms_json` TEXT NOT NULL,
                        `worldview_delta` TEXT NOT NULL, `updated_at` INTEGER NOT NULL,
                        PRIMARY KEY(`book_id`, `chapter_index`),
                        FOREIGN KEY(`book_id`) REFERENCES `books`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE TABLE `app_meta` (`meta_key` TEXT NOT NULL, `meta_val` TEXT NOT NULL, PRIMARY KEY(`meta_key`))")

                db.execSQL(
                    """
                    INSERT INTO books VALUES (
                        'bk-v9-1', '星海编年史', 'Starlight Chronicle', 'Author', 'example.com',
                        'https://example.com/starlight', NULL, 'ENGLISH', 'SERIALIZING', '[]',
                        0, 1, 1, 0, 0, 0, 1, NULL, NULL, 0, 0, 1761000000000
                    )
                    """.trimIndent(),
                )
                db.execSQL("INSERT INTO chapters VALUES ('bk-v9-1', 0, 'Ch 1', '第一章', 'https://example.com/starlight/1', '[]', 1)")
                db.execSQL(
                    """
                    INSERT INTO blocks VALUES (
                        'bk-v9-1', 0, 0, 'TEXT', 'Allen drew the Clockwork Blade in 異世界.',
                        '艾伦在异世界拔出了发条星辰之剑。', 'BODY', 'deepseek-chat', 0, 0, NULL, NULL
                    )
                    """.trimIndent(),
                )
            }

            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        helper.writableDatabase.close()
        helper.close()

        val roomDb = YiYueRoomDatabase.create(ctx)
        try {
            val db = YiYueDatabase(roomDb)
            withContext(Dispatchers.IO) {
                // 验证中文任意位置子串、日文汉字子串与英文词元均能通过 FTS4 倒排索引秒出结果
                assertEquals(1, db.searchBlocksInBook("bk-v9-1", "星辰之剑").size)
                assertEquals(1, db.searchBlocksInBook("bk-v9-1", "異世界").size)
                assertEquals(1, db.searchBlocksInBook("bk-v9-1", "Clockwork Blade").size)
                assertEquals(0, db.searchBlocksInBook("bk-v9-1", "不存在的词").size)
            }
        } finally {
            roomDb.close()
            deleteExistingDb(ctx)
        }
    }

    @Test
    fun fts4Search_staysInSyncAcrossSaveTranslateRenameUndoAndDelete() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        deleteExistingDb(ctx)

        val roomDb = YiYueRoomDatabase.create(ctx)
        try {
            val db = YiYueDatabase(roomDb)
            withContext(Dispatchers.IO) {
                db.upsertBook(
                    Book(
                        id = "bk-fts-1",
                        titleZh = "魔导纪元",
                        titleOriginal = "Arcane Era",
                        author = "Tester",
                        sourceSite = "example.com",
                        sourceUrl = "https://example.com/arcane",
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
                db.saveChapterContent(
                    ChapterContent(
                        bookId = "bk-fts-1",
                        chapterIndex = 0,
                        titleOriginal = "Chapter 1",
                        titleZh = "第一章",
                        url = "https://example.com/arcane/1",
                        blocks = listOf(
                            ContentBlock.Text(
                                index = 0,
                                original = "Zorian reached LV99 —— the ancient gate opened.",
                                translation = null,
                                kind = TextKind.BODY,
                            ),
                        ),
                        hasPrev = false,
                        hasNext = false,
                    ),
                    preserveExistingTranslations = false,
                )

                // 原文词元 & 纯标点兜底 & 特殊 FTS 运算符字符安全校验
                assertEquals(1, db.searchBlocksInBook("bk-fts-1", "Zorian").size)
                assertEquals(1, db.searchBlocksInBook("bk-fts-1", "LV99").size)
                assertEquals(1, db.searchBlocksInBook("bk-fts-1", "——").size)
                assertEquals(0, db.searchBlocksInBook("bk-fts-1", "OR NOT NEAR \"\"''; --").size)

                // 单段译文落库后 FTS4 立即生效
                db.saveParagraphTranslation(
                    bookId = "bk-fts-1",
                    chapterIndex = 0,
                    paragraphIndex = 0,
                    translation = "佐里安升至 LV99 魔剑阶位——古老大门轰然开启。",
                    modelName = "deepseek-chat",
                    viaBackup = false,
                    manuallyEdited = false,
                )
                assertEquals(1, db.searchBlocksInBook("bk-fts-1", "佐里安").size)
                assertEquals(1, db.searchBlocksInBook("bk-fts-1", "LV99 魔剑").size)

                // 全书安全改译名后 FTS4 同步更新，撤销后恢复原词可搜
                val applied = db.applySafeRenameInBook("bk-fts-1", "Zorian", "佐里安", "卓里安")
                assertEquals(1, applied.replacedBlocks)
                assertEquals(1, db.searchBlocksInBook("bk-fts-1", "卓里安").size)
                assertEquals(0, db.searchBlocksInBook("bk-fts-1", "佐里安").size)

                val restoredCount = db.undoSafeRename(applied.undoId!!)
                assertTrue(restoredCount > 0)
                assertEquals(1, db.searchBlocksInBook("bk-fts-1", "佐里安").size)
                assertEquals(0, db.searchBlocksInBook("bk-fts-1", "卓里安").size)

                // 删书同步清理 blocks_fts，零残留索引行
                db.deleteBook("bk-fts-1")
                val ftsLeft = roomDb.openHelper.readableDatabase.query(
                    "SELECT COUNT(*) FROM blocks_fts WHERE book_id = ?",
                    arrayOf("bk-fts-1"),
                ).use { c -> if (c.moveToFirst()) c.getInt(0) else -1 }
                assertEquals(0, ftsLeft)
            }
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

    private fun stubSettingsRepository(): SettingsRepository = object : SettingsRepository {
        private val state = MutableStateFlow(AppSettings())
        override val settings: StateFlow<AppSettings> = state
        override val isUsingFallbackKeyStorage: StateFlow<Boolean> = MutableStateFlow(false)
        override suspend fun update(transform: (AppSettings) -> AppSettings) {
            state.value = transform(state.value)
        }
        override suspend fun fetchModels(config: ApiConfig): List<String> = emptyList()
        override suspend fun testConnection(config: ApiConfig): ConnectionTestResult =
            ConnectionTestResult(ok = true, latencyMs = 1L, message = "ok")
        override fun observeUsage(): Flow<UsageStats> = emptyFlow()
        override suspend fun resetUsage() = Unit
        override fun observeCacheStats(): Flow<CacheStats> = emptyFlow()
        override suspend fun clearUncollectedCache(): String = ""
        override suspend fun exportShareable(target: Uri): String = ""
        override suspend fun exportFullBackup(target: Uri): String = ""
        override suspend fun importBackup(source: Uri): String = ""
    }

    @Test
    fun chapterReopenAndRefetch_preserveTranslationsAndDiscoverDirectoryToc() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        deleteExistingDb(ctx)
        val roomDb = YiYueRoomDatabase.create(ctx)
        val ch1Hits = AtomicInteger(0)
        val ch2Hits = AtomicInteger(0)
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val indexHtml = """
            <!DOCTYPE html>
            <html>
            <head>
              <title>Embarrassing Emily</title>
              <link rel="next" href="EmbarrassingEmily1.html"/>
              <meta name="dcterms.creator" content="Mudak"/>
            </head>
            <body>
              <nav class="arrows"><a href="EmbarrassingEmily1.html"> →</a></nav>
              <article id="mcstories">
                <h3 class="title">Embarrassing Emily</h3>
                <table class="index" id="index">
                  <tr><td><a href="EmbarrassingEmily1.html">Days 1-2</a></td></tr>
                  <tr><td><a href="EmbarrassingEmily2.html">Day 3</a></td></tr>
                </table>
              </article>
            </body>
            </html>
        """.trimIndent()
        val ch1Html = """
            <!DOCTYPE html>
            <html>
            <head>
              <title>Embarrassing Emily (1 of 2)</title>
              <link rel="contents" href="index.html"/>
              <link rel="next" href="EmbarrassingEmily2.html"/>
              <meta name="dcterms.creator" content="Mudak"/>
            </head>
            <body>
              <nav class="story"><a href="index.html">Story: Embarrassing Emily</a></nav>
              <nav class="chapter">1 of 2<a href="EmbarrassingEmily2.html"> →</a></nav>
              <article id="mcstories">
                <h3 class="title">Embarrassing Emily</h3>
                <p>Emily hurried across the quad toward the research laboratory before dawn.</p>
                <p>The professor greeted her at the entrance and handed over a thick folder.</p>
                <p>She opened the door and stepped inside the quiet testing room.</p>
                <p>Every monitor along the curved wall glowed softly in the morning dimness.</p>
              </article>
            </body>
            </html>
        """.trimIndent()
        val ch2Html = """
            <!DOCTYPE html>
            <html>
            <head>
              <title>Embarrassing Emily (2 of 2)</title>
              <link rel="contents" href="index.html"/>
              <link rel="prev" href="EmbarrassingEmily1.html"/>
              <meta name="dcterms.creator" content="Mudak"/>
            </head>
            <body>
              <nav class="story"><a href="index.html">Story: Embarrassing Emily</a></nav>
              <nav class="chapter"><a href="EmbarrassingEmily1.html">← </a>2 of 2</nav>
              <article id="mcstories">
                <h3 class="title">Embarrassing Emily</h3>
                <p>The receptionist nodded pleasantly from behind the oak counter and said, “Yes. And you are?”</p>
                <p>“Emily. … Emily Fountainbleu. I have an appointment with the campus advisor this morning.”</p>
                <p>“Just a moment.”</p>
                <p>Emily paced slowly around the quiet waiting area, clutching her notebook tightly against her chest.</p>
                <p>A minute later the campus officer strode into the hall and smiled warmly, “I was hoping to see you today.”</p>
              </article>
            </body>
            </html>
        """.trimIndent()

        val serverThread = Thread {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                runCatching {
                    socket.use { s ->
                        val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                        val requestLine = reader.readLine().orEmpty()
                        while (true) {
                            val header = reader.readLine()
                            if (header.isNullOrEmpty()) break
                        }
                        val path = requestLine.split(' ').getOrNull(1)?.substringBefore('?').orEmpty()
                        val html: String? = when (path) {
                            "/EmbarrassingEmily", "/EmbarrassingEmily/", "/EmbarrassingEmily/index.html" -> indexHtml
                            "/EmbarrassingEmily/EmbarrassingEmily1.html" -> {
                                ch1Hits.incrementAndGet()
                                ch1Html
                            }
                            "/EmbarrassingEmily/EmbarrassingEmily2.html" -> {
                                ch2Hits.incrementAndGet()
                                ch2Html
                            }
                            else -> null
                        }
                        val out = s.getOutputStream()
                        if (html != null) {
                            val body = html.toByteArray(Charsets.UTF_8)
                            val respHeader = "HTTP/1.1 200 OK\r\n" +
                                "Content-Type: text/html; charset=utf-8\r\n" +
                                "Content-Length: ${body.size}\r\n" +
                                "Connection: close\r\n\r\n"
                            out.write(respHeader.toByteArray(Charsets.US_ASCII))
                            out.write(body)
                        } else {
                            out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                        }
                        out.flush()
                    }
                }
            }
        }.apply { isDaemon = true; start() }

        try {
            val base = "http://127.0.0.1:${server.localPort}"
            val ch1Url = "$base/EmbarrassingEmily/EmbarrassingEmily1.html"
            val ch2Url = "$base/EmbarrassingEmily/EmbarrassingEmily2.html"
            val indexUrl = "$base/EmbarrassingEmily/index.html"
            val db = YiYueDatabase(roomDb)
            val extractor = NovelExtractorService(db, stubSettingsRepository(), LlmHttpClient())
            val readerRepo = SqlReaderRepository(db) { extractor }

            withContext(Dispatchers.IO) {
                // 1. 从第一章 URL 入库：自动发现完整 2 章目录与真实章名（Days 1-2 / Day 3）
                val (book, currentIdx) = extractor.discoverAndSaveBook(ch1Url)
                assertEquals(0, currentIdx)
                assertEquals("$base/EmbarrassingEmily", book.sourceUrl)
                assertEquals("Mudak", book.author)
                val chapters = db.listChapters(book.id)
                assertEquals(2, chapters.size)
                assertEquals("Days 1-2", chapters[0].titleOriginal)
                assertEquals(ch1Url, chapters[0].url)
                assertEquals("Day 3", chapters[1].titleOriginal)
                assertEquals(ch2Url, chapters[1].url)

                // 2. 打开包含 “Just a moment.” 对白的第二章并保存全部译文与中文标题
                val ch2Loaded = readerRepo.loadChapter(book.id, 1)
                assertEquals("Day 3", ch2Loaded.titleOriginal)
                assertEquals(1, ch2Hits.get())
                val ch2TextBlocks = ch2Loaded.blocks.filterIsInstance<ContentBlock.Text>()
                assertTrue(ch2TextBlocks.size >= 4)
                ch2TextBlocks.forEach { blk ->
                    db.saveParagraphTranslation(
                        bookId = book.id,
                        chapterIndex = 1,
                        paragraphIndex = blk.index,
                        translation = "译文-${blk.index}",
                        modelName = "test-model",
                        viaBackup = false,
                        manuallyEdited = false,
                    )
                }
                db.updateChapterTitleZh(book.id, 1, "第三天")

                // 3. 退出再点进第二章：不误判为坏缓存、不触发多余重抓、完整显示所有译文与中文标题
                val reopened = readerRepo.loadChapter(book.id, 1)
                assertEquals(1, ch2Hits.get())
                assertEquals("第三天", reopened.titleZh)
                val reopenedText = reopened.blocks.filterIsInstance<ContentBlock.Text>()
                assertTrue(reopenedText.all { !it.translation.isNullOrBlank() })

                // 4. 手动重抓第二章：fetchAndSaveChapter 必须回读数据库合并后的保留译文，绝不返回空译文壳
                val refetched = readerRepo.refetchChapter(book.id, 1)
                assertEquals(2, ch2Hits.get())
                assertEquals("第三天", refetched.titleZh)
                val refetchedText = refetched.blocks.filterIsInstance<ContentBlock.Text>()
                assertTrue(refetchedText.all { !it.translation.isNullOrBlank() })

                // 5. 从目录页 index.html 直接导入新书：不清空目录，不把 index.html 当正文
                db.deleteBook(book.id)
                val (fromIndexBook, idxFromToc) = extractor.discoverAndSaveBook(indexUrl)
                assertEquals(0, idxFromToc)
                val fromIndexChapters = db.listChapters(fromIndexBook.id)
                assertEquals(2, fromIndexChapters.size)
                assertEquals(ch1Url, fromIndexChapters[0].url)
                assertEquals(ch2Url, fromIndexChapters[1].url)
                assertFalse(db.getChapterFetchMeta(fromIndexBook.id, 0)!!.fetched)

                // 6. 旧版遗留单章书自愈（sourceUrl = EmbarrassingEmily1.html，仅 1 章）：自动补全第二章并规范化 sourceUrl
                db.deleteBook(fromIndexBook.id)
                val legacyBookId = "bk-legacy-emily"
                db.upsertBook(
                    Book(
                        id = legacyBookId,
                        titleZh = null,
                        titleOriginal = "Embarrassing Emily",
                        author = "mcstories.com",
                        sourceSite = "127.0.0.1",
                        sourceUrl = ch1Url,
                        language = BookLanguage.ENGLISH,
                        status = BookStatus.SERIALIZING,
                        tags = emptyList(),
                        isPrivate = false,
                        totalChapters = 1,
                        translatedChapters = 0,
                        readingChapterIndex = 0,
                        readingParagraphIndex = 0,
                        readingChapterTitle = "Embarrassing Emily",
                        inShelf = true,
                    ),
                )
                db.insertChapterPlaceholders(legacyBookId, listOf(ch1Url to "Embarrassing Emily"))
                val healed = extractor.healBookIfNeeded(legacyBookId)
                assertTrue(healed)
                assertEquals("$base/EmbarrassingEmily", db.getBook(legacyBookId)!!.sourceUrl)
                val healedChapters = db.listChapters(legacyBookId)
                assertEquals(2, healedChapters.size)
                assertEquals(ch2Url, healedChapters[1].url)
                assertEquals("Day 3", healedChapters[1].titleOriginal)
            }
        } finally {
            runCatching { server.close() }
            runCatching { serverThread.join(1_000L) }
            roomDb.close()
            deleteExistingDb(ctx)
        }
    }
}
