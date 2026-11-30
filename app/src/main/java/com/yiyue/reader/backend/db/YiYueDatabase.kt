package com.yiyue.reader.backend.db

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.yiyue.reader.backend.extractor.SiteRules
import com.yiyue.reader.domain.model.BatchJob
import com.yiyue.reader.domain.model.BatchStatus
import com.yiyue.reader.domain.model.Book
import com.yiyue.reader.domain.model.BookLanguage
import com.yiyue.reader.domain.model.BookStatus
import com.yiyue.reader.domain.model.BookUsage
import com.yiyue.reader.domain.model.Bookmark
import com.yiyue.reader.domain.model.CacheStats
import com.yiyue.reader.domain.model.ChapterContent
import com.yiyue.reader.domain.model.ChapterInfo
import com.yiyue.reader.domain.model.ChapterTranslationState
import com.yiyue.reader.domain.model.ChoiceLink
import com.yiyue.reader.domain.model.ContentBlock
import com.yiyue.reader.domain.model.Gender
import com.yiyue.reader.domain.model.GlossaryCategory
import com.yiyue.reader.domain.model.GlossaryEntry
import com.yiyue.reader.domain.model.TextKind
import com.yiyue.reader.domain.model.UsageStats
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import org.json.JSONArray
import org.json.JSONObject

data class SitePatchRecord(
    val hostname: String,
    val ruleJson: String,
    val reason: String,
    val updatedAt: Long,
)

data class ChapterFetchMeta(
    val bookId: String,
    val chapterIndex: Int,
    val url: String,
    val fetched: Boolean,
)

data class BatchJobRecord(
    val job: BatchJob,
    val chapterIndices: List<Int>,
    val skipTranslated: Boolean,
)

/**
 * 《译阅》本地大容量 SQLite (WAL) 数据库。
 * 无容量上限限制，可轻松缓存数百本长篇外文小说、双语段落、插画地址、词典与站点修复补丁。
 */
class YiYueDatabase(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    companion object {
        private const val DB_NAME = "yiyue_reader.db"
        private const val DB_VERSION = 4
        const val WEB_INLINE_USAGE_ID = "__web_inline__"

        const val T_BOOKS = "books"
        const val T_CHAPTERS = "chapters"
        const val T_BLOCKS = "content_blocks"
        const val T_TAGS = "tags"
        const val T_GLOSSARY = "glossary"
        const val T_PATCHES = "site_patches"
        const val T_BOOKMARKS = "bookmarks"
        const val T_BATCH = "batch_jobs"
        const val T_USAGE = "usage_ledger"
        const val T_WEB_CACHE = "web_trans_cache"
    }

    init {
        setWriteAheadLoggingEnabled(true)
    }

    private val invalidations = MutableSharedFlow<Set<String>>(extraBufferCapacity = 64)

    fun notifyChanged(vararg tables: String) {
        if (tables.isNotEmpty()) {
            invalidations.tryEmit(tables.toSet())
        }
    }

    fun <T> observe(vararg tables: String, query: (YiYueDatabase) -> T): Flow<T> {
        val watch = tables.toSet()
        return invalidations
            .filter { changed -> watch.any { it in changed } }
            .onStart { emit(watch) }
            .map { query(this) }
            .distinctUntilChanged()
            .flowOn(Dispatchers.IO)
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $T_BOOKS (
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
            CREATE TABLE $T_CHAPTERS (
                book_id TEXT NOT NULL,
                chapter_index INTEGER NOT NULL,
                title_original TEXT NOT NULL,
                title_zh TEXT,
                url TEXT NOT NULL,
                choices_json TEXT NOT NULL DEFAULT '[]',
                fetched INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (book_id, chapter_index),
                FOREIGN KEY (book_id) REFERENCES $T_BOOKS(id) ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX idx_chapters_url ON $T_CHAPTERS(url)")

        db.execSQL(
            """
            CREATE TABLE $T_BLOCKS (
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
                FOREIGN KEY (book_id) REFERENCES $T_BOOKS(id) ON DELETE CASCADE
            )
            """.trimIndent(),
        )

        db.execSQL(
            """
            CREATE TABLE $T_TAGS (
                name TEXT PRIMARY KEY,
                created_at INTEGER NOT NULL
            )
            """.trimIndent(),
        )

        db.execSQL(
            """
            CREATE TABLE $T_GLOSSARY (
                id TEXT PRIMARY KEY,
                book_id TEXT NOT NULL,
                original TEXT NOT NULL,
                translation TEXT NOT NULL,
                category TEXT NOT NULL,
                gender TEXT,
                note TEXT NOT NULL DEFAULT '',
                auto_added INTEGER NOT NULL DEFAULT 0,
                FOREIGN KEY (book_id) REFERENCES $T_BOOKS(id) ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX idx_glossary_book ON $T_GLOSSARY(book_id)")

        db.execSQL(
            """
            CREATE TABLE $T_PATCHES (
                hostname TEXT PRIMARY KEY,
                rule_json TEXT NOT NULL,
                reason TEXT NOT NULL DEFAULT '',
                updated_at INTEGER NOT NULL
            )
            """.trimIndent(),
        )

        db.execSQL(
            """
            CREATE TABLE $T_BOOKMARKS (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                url TEXT NOT NULL UNIQUE,
                created_at INTEGER NOT NULL
            )
            """.trimIndent(),
        )

        db.execSQL(
            """
            CREATE TABLE $T_BATCH (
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
            CREATE TABLE $T_USAGE (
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
            CREATE TABLE $T_WEB_CACHE (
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
        db.execSQL("CREATE INDEX idx_web_cache_ts ON $T_WEB_CACHE(updated_at)")

        // 预设常用分类标签（不预置任何书籍或敏感网站书签）
        val now = System.currentTimeMillis()
        listOf("连载中", "已完结", "英文同人", "日轻").forEachIndexed { idx, tag ->
            db.insert(
                T_TAGS,
                null,
                ContentValues().apply {
                    put("name", tag)
                    put("created_at", now + idx)
                },
            )
        }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            runCatching { db.execSQL("ALTER TABLE $T_BOOKS ADD COLUMN reading_scroll_offset INTEGER NOT NULL DEFAULT 0") }
            runCatching { db.execSQL("ALTER TABLE $T_BOOKS ADD COLUMN in_shelf INTEGER NOT NULL DEFAULT 1") }
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS $T_WEB_CACHE (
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
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_web_cache_ts ON $T_WEB_CACHE(updated_at)")
        }
        if (oldVersion < 3) {
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_chapters_url ON $T_CHAPTERS(url)")
        }
        if (oldVersion < 4) {
            runCatching { db.execSQL("ALTER TABLE $T_BOOKS ADD COLUMN worldview_note TEXT") }
        }
    }

    // ==================== 书籍 ====================

    fun listBooks(): List<Book> {
        val out = mutableListOf<Book>()
        readableDatabase.rawQuery(
            "SELECT * FROM $T_BOOKS ORDER BY last_read_at DESC",
            null,
        ).use { c ->
            while (c.moveToNext()) out.add(c.readBook())
        }
        return out
    }

    fun getBook(bookId: String): Book? {
        readableDatabase.rawQuery(
            "SELECT * FROM $T_BOOKS WHERE id = ? LIMIT 1",
            arrayOf(bookId),
        ).use { c ->
            return if (c.moveToFirst()) c.readBook() else null
        }
    }

    fun findBookBySourceUrl(sourceUrl: String): Book? {
        val clean = SiteRules.cleanUrl(sourceUrl)
        val trimmed = clean.trimEnd('/')
        val withSlash = if (trimmed.isEmpty()) "/" else "$trimmed/"
        val encodedAt = trimmed.replace("@", "%40")
        readableDatabase.rawQuery(
            "SELECT * FROM $T_BOOKS WHERE source_url = ? OR source_url = ? OR source_url = ? OR source_url = ? LIMIT 1",
            arrayOf(sourceUrl, trimmed, withSlash, encodedAt),
        ).use { c ->
            return if (c.moveToFirst()) c.readBook() else null
        }
    }

    fun findBookByChapterUrl(chapterUrl: String): Pair<Book, Int>? {
        val clean = SiteRules.cleanUrl(chapterUrl)
        val trimmed = clean.trimEnd('/')
        val withSlash = if (trimmed.isEmpty()) "/" else "$trimmed/"
        val encodedAt = trimmed.replace("@", "%40")
        readableDatabase.rawQuery(
            "SELECT book_id, chapter_index FROM $T_CHAPTERS WHERE url = ? OR url = ? OR url = ? OR url = ? LIMIT 1",
            arrayOf(chapterUrl, trimmed, withSlash, encodedAt),
        ).use { c ->
            if (!c.moveToFirst()) return null
            val bId = c.getString(0)
            val idx = c.getInt(1)
            val book = getBook(bId) ?: return null
            return book to idx
        }
    }

    fun upsertBook(book: Book) {
        writableDatabase.insertWithOnConflict(
            T_BOOKS,
            null,
            ContentValues().apply {
                put("id", book.id)
                if (book.titleZh != null) put("title_zh", book.titleZh) else putNull("title_zh")
                put("title_original", book.titleOriginal)
                put("author", book.author)
                put("source_site", book.sourceSite)
                put("source_url", book.sourceUrl)
                if (book.coverUrl != null) put("cover_url", book.coverUrl) else putNull("cover_url")
                put("language", book.language.name)
                put("status", book.status.name)
                put("tags_json", book.tags.toJsonArrayString())
                put("is_private", if (book.isPrivate) 1 else 0)
                put("total_chapters", book.totalChapters)
                put("translated_chapters", book.translatedChapters)
                put("reading_chapter_index", book.readingChapterIndex)
                put("reading_paragraph_index", book.readingParagraphIndex)
                put("reading_scroll_offset", book.readingScrollOffset)
                put("in_shelf", if (book.inShelf) 1 else 0)
                if (!book.worldviewNote.isNullOrBlank()) put("worldview_note", book.worldviewNote) else putNull("worldview_note")
                if (book.readingChapterTitle != null) put("reading_chapter_title", book.readingChapterTitle) else putNull("reading_chapter_title")
                put("has_fresh_update", if (book.hasFreshTranslatedUpdate) 1 else 0)
                put("new_chapter_count", book.newChapterCount)
                put("last_read_at", book.lastReadAt)
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
        notifyChanged(T_BOOKS)
    }

    /**
     * 备份恢复专用无损合并书籍：
     * 绝不使用 CONFLICT_REPLACE（否则 SQLite 会先删后插并触发 ON DELETE CASCADE 清空已有章节与译文！）。
     */
    fun mergeBookFromBackup(book: Book): String {
        val existing = getBook(book.id) ?: findBookBySourceUrl(book.sourceUrl)
        if (existing != null) {
            val resolvedId = existing.id
            val newerRead = book.lastReadAt > existing.lastReadAt
            writableDatabase.update(
                T_BOOKS,
                ContentValues().apply {
                    val mergedTitleZh = existing.titleZh?.takeIf { it.isNotBlank() } ?: book.titleZh
                    if (mergedTitleZh != null) put("title_zh", mergedTitleZh)
                    if (book.titleOriginal.isNotBlank() && existing.titleOriginal.isBlank()) {
                        put("title_original", book.titleOriginal)
                    }
                    if (book.author.isNotBlank() && existing.author.isBlank()) {
                        put("author", book.author)
                    }
                    put("tags_json", (existing.tags + book.tags).distinct().toJsonArrayString())
                    put("is_private", if (existing.isPrivate || book.isPrivate) 1 else 0)
                    put("in_shelf", if (existing.inShelf || book.inShelf) 1 else 0)
                    val mergedWv = existing.worldviewNote?.takeIf { it.isNotBlank() } ?: book.worldviewNote
                    if (!mergedWv.isNullOrBlank()) put("worldview_note", mergedWv)
                    if (newerRead) {
                        put("reading_chapter_index", book.readingChapterIndex)
                        put("reading_paragraph_index", book.readingParagraphIndex)
                        put("reading_scroll_offset", book.readingScrollOffset)
                        if (book.readingChapterTitle != null) put("reading_chapter_title", book.readingChapterTitle)
                        put("last_read_at", book.lastReadAt)
                    }
                },
                "id = ?",
                arrayOf(resolvedId),
            )
            notifyChanged(T_BOOKS)
            return resolvedId
        }

        writableDatabase.insertWithOnConflict(
            T_BOOKS,
            null,
            ContentValues().apply {
                put("id", book.id)
                if (book.titleZh != null) put("title_zh", book.titleZh) else putNull("title_zh")
                put("title_original", book.titleOriginal)
                put("author", book.author)
                put("source_site", book.sourceSite)
                put("source_url", book.sourceUrl)
                if (book.coverUrl != null) put("cover_url", book.coverUrl) else putNull("cover_url")
                put("language", book.language.name)
                put("status", book.status.name)
                put("tags_json", book.tags.toJsonArrayString())
                put("is_private", if (book.isPrivate) 1 else 0)
                put("total_chapters", book.totalChapters)
                put("translated_chapters", book.translatedChapters)
                put("reading_chapter_index", book.readingChapterIndex)
                put("reading_paragraph_index", book.readingParagraphIndex)
                put("reading_scroll_offset", book.readingScrollOffset)
                put("in_shelf", if (book.inShelf) 1 else 0)
                if (!book.worldviewNote.isNullOrBlank()) put("worldview_note", book.worldviewNote) else putNull("worldview_note")
                if (book.readingChapterTitle != null) put("reading_chapter_title", book.readingChapterTitle) else putNull("reading_chapter_title")
                put("has_fresh_update", 0)
                put("new_chapter_count", 0)
                put("last_read_at", book.lastReadAt)
            },
            SQLiteDatabase.CONFLICT_IGNORE,
        )
        notifyChanged(T_BOOKS)
        return book.id
    }

    /** 导出单本书的全部章节目录、互动选项及已抓取/已翻译段落 */
    fun exportBookChaptersJson(bookId: String): JSONArray {
        val db = readableDatabase
        val chaptersArr = JSONArray()
        db.rawQuery(
            "SELECT chapter_index, title_original, title_zh, url, choices_json, fetched FROM $T_CHAPTERS WHERE book_id = ? ORDER BY chapter_index ASC",
            arrayOf(bookId),
        ).use { c ->
            while (c.moveToNext()) {
                val chIdx = c.getInt(0)
                val fetched = c.getInt(5) == 1
                val blocksArr = JSONArray()
                if (fetched) {
                    db.rawQuery(
                        "SELECT block_index, block_type, original, translation, text_kind, translated_by, via_backup, manually_edited, image_url, image_caption FROM $T_BLOCKS WHERE book_id = ? AND chapter_index = ? ORDER BY block_index ASC",
                        arrayOf(bookId, chIdx.toString()),
                    ).use { bc ->
                        while (bc.moveToNext()) {
                            blocksArr.put(
                                JSONObject().apply {
                                    put("i", bc.getInt(0))
                                    put("t", bc.getString(1))
                                    val orig = bc.getString(2)
                                    if (!orig.isNullOrEmpty()) put("o", orig)
                                    val zh = bc.getString(3)
                                    if (!zh.isNullOrEmpty()) put("zh", zh)
                                    val kind = bc.getString(4)
                                    if (kind != "BODY") put("k", kind)
                                    bc.getString(5)?.let { put("by", it) }
                                    if (bc.getInt(6) == 1) put("bk", true)
                                    if (bc.getInt(7) == 1) put("ed", true)
                                    bc.getString(8)?.let { put("iu", it) }
                                    bc.getString(9)?.let { put("ic", it) }
                                },
                            )
                        }
                    }
                }
                chaptersArr.put(
                    JSONObject().apply {
                        put("index", chIdx)
                        put("titleOriginal", c.getString(1))
                        c.getString(2)?.takeIf { it.isNotBlank() }?.let { put("titleZh", it) }
                        put("url", c.getString(3))
                        val choicesJson = c.getString(4)
                        if (choicesJson != null && choicesJson != "[]") put("choicesJson", choicesJson)
                        put("fetched", fetched)
                        if (blocksArr.length() > 0) put("blocks", blocksArr)
                    },
                )
            }
        }
        return chaptersArr
    }

    /** 恢复备份时无损合并章节目录与已翻译段落（保留本地已有译文，补齐缺失章节和译文） */
    fun mergeBookChaptersFromBackup(bookId: String, chaptersArr: JSONArray) {
        if (chaptersArr.length() == 0) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (cIdx in 0 until chaptersArr.length()) {
                val chObj = chaptersArr.optJSONObject(cIdx) ?: continue
                val chapterIndex = chObj.optInt("index", -1)
                if (chapterIndex < 0) continue
                val titleOrig = chObj.optString("titleOriginal", "Chapter ${chapterIndex + 1}")
                val titleZh = chObj.optNullableString("titleZh")
                val url = chObj.optString("url", "")
                val choicesJson = chObj.optString("choicesJson", "[]")
                val backupFetched = chObj.optBoolean("fetched", false)
                val blocksArr = chObj.optJSONArray("blocks") ?: JSONArray()

                var localExists = false
                var localFetched = false
                var localTitleZh: String? = null
                db.rawQuery(
                    "SELECT fetched, title_zh FROM $T_CHAPTERS WHERE book_id = ? AND chapter_index = ? LIMIT 1",
                    arrayOf(bookId, chapterIndex.toString()),
                ).use { lc ->
                    if (lc.moveToFirst()) {
                        localExists = true
                        localFetched = lc.getInt(0) == 1
                        localTitleZh = lc.getString(1)
                    }
                }

                if (!localExists) {
                    db.insertWithOnConflict(
                        T_CHAPTERS,
                        null,
                        ContentValues().apply {
                            put("book_id", bookId)
                            put("chapter_index", chapterIndex)
                            put("title_original", titleOrig)
                            if (titleZh != null) put("title_zh", titleZh) else putNull("title_zh")
                            put("url", url)
                            put("choices_json", choicesJson)
                            put("fetched", if (backupFetched && blocksArr.length() > 0) 1 else 0)
                        },
                        SQLiteDatabase.CONFLICT_REPLACE,
                    )
                    insertBackupBlocks(db, bookId, chapterIndex, blocksArr)
                } else {
                    db.update(
                        T_CHAPTERS,
                        ContentValues().apply {
                            if (localTitleZh.isNullOrBlank() && !titleZh.isNullOrBlank()) put("title_zh", titleZh)
                            if (choicesJson != "[]") put("choices_json", choicesJson)
                            if (!localFetched && backupFetched && blocksArr.length() > 0) put("fetched", 1)
                        },
                        "book_id = ? AND chapter_index = ?",
                        arrayOf(bookId, chapterIndex.toString()),
                    )
                    if (!localFetched && blocksArr.length() > 0) {
                        db.delete(T_BLOCKS, "book_id = ? AND chapter_index = ?", arrayOf(bookId, chapterIndex.toString()))
                        insertBackupBlocks(db, bookId, chapterIndex, blocksArr)
                    } else if (localFetched && blocksArr.length() > 0) {
                        // 本地已抓过正文：仅为本地尚未翻译的段落补入备份中的译文
                        val untranslatedByIdx = mutableMapOf<Int, String>()
                        db.rawQuery(
                            "SELECT block_index, original FROM $T_BLOCKS WHERE book_id = ? AND chapter_index = ? AND block_type = 'TEXT' AND (translation IS NULL OR translation = '')",
                            arrayOf(bookId, chapterIndex.toString()),
                        ).use { uc ->
                            while (uc.moveToNext()) untranslatedByIdx[uc.getInt(0)] = uc.getString(1) ?: ""
                        }
                        if (untranslatedByIdx.isNotEmpty()) {
                            for (bIdx in 0 until blocksArr.length()) {
                                val bObj = blocksArr.optJSONObject(bIdx) ?: continue
                                val zh = bObj.optNullableString("zh") ?: continue
                                val idx = bObj.optInt("i", -1)
                                if (idx in untranslatedByIdx) {
                                    db.update(
                                        T_BLOCKS,
                                        ContentValues().apply {
                                            put("translation", zh)
                                            bObj.optNullableString("by")?.let { put("translated_by", it) }
                                            put("via_backup", if (bObj.optBoolean("bk", false)) 1 else 0)
                                            put("manually_edited", if (bObj.optBoolean("ed", false)) 1 else 0)
                                        },
                                        "book_id = ? AND chapter_index = ? AND block_index = ?",
                                        arrayOf(bookId, chapterIndex.toString(), idx.toString()),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        recountTranslatedChapters(bookId)
        notifyChanged(T_BOOKS, T_CHAPTERS, T_BLOCKS)
    }

    private fun insertBackupBlocks(db: SQLiteDatabase, bookId: String, chapterIndex: Int, blocksArr: JSONArray) {
        for (bIdx in 0 until blocksArr.length()) {
            val bObj = blocksArr.optJSONObject(bIdx) ?: continue
            val blockIndex = bObj.optInt("i", bIdx)
            val blockType = bObj.optString("t", "TEXT")
            db.insertWithOnConflict(
                T_BLOCKS,
                null,
                ContentValues().apply {
                    put("book_id", bookId)
                    put("chapter_index", chapterIndex)
                    put("block_index", blockIndex)
                    put("block_type", blockType)
                    put("original", bObj.optString("o", ""))
                    val zh = bObj.optNullableString("zh")
                    if (zh != null) put("translation", zh) else putNull("translation")
                    put("text_kind", bObj.optString("k", "BODY"))
                    val by = bObj.optNullableString("by")
                    if (by != null) put("translated_by", by) else putNull("translated_by")
                    put("via_backup", if (bObj.optBoolean("bk", false)) 1 else 0)
                    put("manually_edited", if (bObj.optBoolean("ed", false)) 1 else 0)
                    val iu = bObj.optNullableString("iu")
                    if (iu != null) put("image_url", iu) else putNull("image_url")
                    val ic = bObj.optNullableString("ic")
                    if (ic != null) put("image_caption", ic) else putNull("image_caption")
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            )
        }
    }

    fun updateBookTitleZh(bookId: String, titleZh: String) {
        writableDatabase.update(
            T_BOOKS,
            ContentValues().apply { put("title_zh", titleZh) },
            "id = ?",
            arrayOf(bookId),
        )
        notifyChanged(T_BOOKS)
    }

    fun updateBookWorldview(bookId: String, worldview: String?) {
        val clean = worldview?.trim().orEmpty()
        writableDatabase.update(
            T_BOOKS,
            ContentValues().apply {
                if (clean.isEmpty()) putNull("worldview_note") else put("worldview_note", clean)
            },
            "id = ?",
            arrayOf(bookId),
        )
        notifyChanged(T_BOOKS)
    }

    fun updateBookMetadata(bookId: String, titleOriginal: String, author: String?, clearTitleZh: Boolean) {
        writableDatabase.update(
            T_BOOKS,
            ContentValues().apply {
                put("title_original", titleOriginal)
                if (!author.isNullOrBlank()) put("author", author)
                if (clearTitleZh) putNull("title_zh")
            },
            "id = ?",
            arrayOf(bookId),
        )
        notifyChanged(T_BOOKS)
    }

    fun renameBookDisplayTitle(bookId: String, newTitle: String) {
        val clean = newTitle.trim()
        writableDatabase.update(
            T_BOOKS,
            ContentValues().apply {
                if (clean.isEmpty()) putNull("title_zh") else put("title_zh", clean)
            },
            "id = ?",
            arrayOf(bookId),
        )
        val displayTitle = getBook(bookId)?.displayTitle
        if (!displayTitle.isNullOrBlank()) {
            writableDatabase.update(
                T_USAGE,
                ContentValues().apply { put("book_title", displayTitle) },
                "book_id = ?",
                arrayOf(bookId),
            )
        }
        notifyChanged(T_BOOKS, T_USAGE)
    }

    fun setBookInShelf(bookId: String, inShelf: Boolean) {
        writableDatabase.update(
            T_BOOKS,
            ContentValues().apply { put("in_shelf", if (inShelf) 1 else 0) },
            "id = ?",
            arrayOf(bookId),
        )
        notifyChanged(T_BOOKS)
    }

    fun setBookPrivate(bookId: String, isPrivate: Boolean) {
        writableDatabase.update(
            T_BOOKS,
            ContentValues().apply { put("is_private", if (isPrivate) 1 else 0) },
            "id = ?",
            arrayOf(bookId),
        )
        notifyChanged(T_BOOKS)
    }

    fun setBookTags(bookId: String, tags: List<String>) {
        writableDatabase.update(
            T_BOOKS,
            ContentValues().apply { put("tags_json", tags.distinct().toJsonArrayString()) },
            "id = ?",
            arrayOf(bookId),
        )
        notifyChanged(T_BOOKS)
    }

    fun markBookFreshUpdateSeen(bookId: String) {
        writableDatabase.update(
            T_BOOKS,
            ContentValues().apply {
                put("has_fresh_update", 0)
                put("new_chapter_count", 0)
            },
            "id = ?",
            arrayOf(bookId),
        )
        notifyChanged(T_BOOKS)
    }

    fun updateReadingProgress(bookId: String, chapterIndex: Int, paragraphIndex: Int, scrollOffset: Int = 0) {
        val chTitle = getChapterMetaTitle(bookId, chapterIndex)
        writableDatabase.update(
            T_BOOKS,
            ContentValues().apply {
                put("reading_chapter_index", chapterIndex)
                put("reading_paragraph_index", paragraphIndex)
                put("reading_scroll_offset", scrollOffset.coerceAtLeast(0))
                if (chTitle != null) put("reading_chapter_title", chTitle)
                put("last_read_at", System.currentTimeMillis())
            },
            "id = ?",
            arrayOf(bookId),
        )
        notifyChanged(T_BOOKS)
    }

    fun deleteBook(bookId: String) {
        writableDatabase.delete(T_BOOKS, "id = ?", arrayOf(bookId))
        writableDatabase.delete(T_BATCH, "book_id = ?", arrayOf(bookId))
        notifyChanged(T_BOOKS, T_CHAPTERS, T_BLOCKS, T_GLOSSARY, T_BATCH)
    }

    fun recountTranslatedChapters(bookId: String) {
        val db = writableDatabase
        var total = 0
        var done = 0
        db.rawQuery(
            """
            SELECT c.chapter_index,
                   SUM(CASE WHEN b.block_type='TEXT' AND b.text_kind!='DIVIDER' THEN 1 ELSE 0 END) AS p_total,
                   SUM(CASE WHEN b.block_type='TEXT' AND b.text_kind!='DIVIDER' AND b.translation IS NOT NULL AND b.translation!='' THEN 1 ELSE 0 END) AS p_done
            FROM $T_CHAPTERS c
            LEFT JOIN $T_BLOCKS b ON b.book_id = c.book_id AND b.chapter_index = c.chapter_index
            WHERE c.book_id = ?
            GROUP BY c.chapter_index
            """.trimIndent(),
            arrayOf(bookId),
        ).use { c ->
            while (c.moveToNext()) {
                total++
                val pTotal = c.getInt(1)
                val pDone = c.getInt(2)
                if (pTotal > 0 && pDone >= pTotal) done++
            }
        }
        db.update(
            T_BOOKS,
            ContentValues().apply {
                if (total > 0) put("total_chapters", total)
                put("translated_chapters", done)
            },
            "id = ?",
            arrayOf(bookId),
        )
        notifyChanged(T_BOOKS, T_CHAPTERS)
    }

    // ==================== 章节与段落 ====================

    fun listChapters(bookId: String): List<ChapterInfo> {
        val out = mutableListOf<ChapterInfo>()
        readableDatabase.rawQuery(
            """
            SELECT c.chapter_index, c.title_original, c.title_zh, c.url, c.fetched,
                   SUM(CASE WHEN b.block_type='TEXT' AND b.text_kind!='DIVIDER' THEN 1 ELSE 0 END) AS p_total,
                   SUM(CASE WHEN b.block_type='TEXT' AND b.text_kind!='DIVIDER' AND b.translation IS NOT NULL AND b.translation!='' THEN 1 ELSE 0 END) AS p_done
            FROM $T_CHAPTERS c
            LEFT JOIN $T_BLOCKS b ON b.book_id = c.book_id AND b.chapter_index = c.chapter_index
            WHERE c.book_id = ?
            GROUP BY c.chapter_index
            ORDER BY c.chapter_index ASC
            """.trimIndent(),
            arrayOf(bookId),
        ).use { c ->
            while (c.moveToNext()) {
                val pTotal = c.getInt(5)
                val pDone = c.getInt(6)
                val state = when {
                    pTotal == 0 || pDone == 0 -> ChapterTranslationState.NONE
                    pDone >= pTotal -> ChapterTranslationState.DONE
                    else -> ChapterTranslationState.PARTIAL
                }
                out.add(
                    ChapterInfo(
                        bookId = bookId,
                        index = c.getInt(0),
                        titleOriginal = c.getString(1),
                        titleZh = c.getString(2),
                        url = c.getString(3),
                        state = state,
                        paragraphCount = pTotal,
                        translatedParagraphs = pDone,
                    ),
                )
            }
        }
        return out
    }

    fun getChapterFetchMeta(bookId: String, chapterIndex: Int): ChapterFetchMeta? {
        readableDatabase.rawQuery(
            "SELECT url, fetched FROM $T_CHAPTERS WHERE book_id = ? AND chapter_index = ? LIMIT 1",
            arrayOf(bookId, chapterIndex.toString()),
        ).use { c ->
            if (!c.moveToFirst()) return null
            return ChapterFetchMeta(bookId, chapterIndex, c.getString(0), c.getInt(1) == 1)
        }
    }

    fun getChapterMetaTitle(bookId: String, chapterIndex: Int): String? {
        readableDatabase.rawQuery(
            "SELECT title_zh, title_original FROM $T_CHAPTERS WHERE book_id = ? AND chapter_index = ? LIMIT 1",
            arrayOf(bookId, chapterIndex.toString()),
        ).use { c ->
            if (!c.moveToFirst()) return null
            return c.getString(0)?.takeIf { it.isNotBlank() } ?: c.getString(1)
        }
    }

    fun insertChapterPlaceholders(bookId: String, entries: List<Pair<String, String>>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val existingUrls = mutableSetOf<String>()
            var maxIdx = -1
            db.rawQuery(
                "SELECT chapter_index, url FROM $T_CHAPTERS WHERE book_id = ?",
                arrayOf(bookId),
            ).use { c ->
                while (c.moveToNext()) {
                    maxIdx = maxOf(maxIdx, c.getInt(0))
                    existingUrls.add(SiteRules.cleanUrl(c.getString(1)))
                }
            }
            var nextIdx = maxIdx + 1
            for ((url, title) in entries) {
                val clean = SiteRules.cleanUrl(url)
                if (clean in existingUrls) continue
                existingUrls.add(clean)
                db.insertWithOnConflict(
                    T_CHAPTERS,
                    null,
                    ContentValues().apply {
                        put("book_id", bookId)
                        put("chapter_index", nextIdx++)
                        put("title_original", title)
                        putNull("title_zh")
                        put("url", clean)
                        put("choices_json", "[]")
                        put("fetched", 0)
                    },
                    SQLiteDatabase.CONFLICT_IGNORE,
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        recountTranslatedChapters(bookId)
    }

    fun findOrAppendChapter(bookId: String, targetUrl: String, fallbackTitle: String): Int {
        val clean = SiteRules.cleanUrl(targetUrl)
        val existing = listChapters(bookId).firstOrNull { SiteRules.cleanUrl(it.url) == clean }
        if (existing != null) return existing.index
        insertChapterPlaceholders(bookId, listOf(clean to fallbackTitle.ifBlank { "新章节" }))
        return listChapters(bookId).firstOrNull { SiteRules.cleanUrl(it.url) == clean }?.index
            ?: (listChapters(bookId).size - 1).coerceAtLeast(0)
    }

    /**
     * 当旧书原本只有 1 章（或错位单章，如 v1.0.0 仅抓了第 4 章作为第 0 章），
     * 获取完整目录后无损将该章正文及已译段落迁移到其真实章节序号。
     */
    fun realignSingleChapterBookToToc(bookId: String, orderedToc: List<Pair<String, String>>): Int? {
        if (orderedToc.size < 2) return null
        val normalizedToc = orderedToc.map { SiteRules.cleanUrl(it.first) to it.second }.distinctBy { it.first }
        val existing = listChapters(bookId)
        if (existing.size != 1) return null
        val single = existing.first()
        val singleClean = SiteRules.cleanUrl(single.url)
        val newIdx = normalizedToc.indexOfFirst { it.first == singleClean }
        if (newIdx <= 0) return null

        val db = writableDatabase
        db.beginTransaction()
        try {
            val oldIdx = single.index
            val tempIdx = -999
            db.execSQL(
                "UPDATE $T_CHAPTERS SET chapter_index = ?, url = ? WHERE book_id = ? AND chapter_index = ?",
                arrayOf(tempIdx.toString(), singleClean, bookId, oldIdx.toString()),
            )
            db.execSQL(
                "UPDATE $T_BLOCKS SET chapter_index = ? WHERE book_id = ? AND chapter_index = ?",
                arrayOf(tempIdx.toString(), bookId, oldIdx.toString()),
            )

            normalizedToc.forEachIndexed { idx, (url, title) ->
                if (idx == newIdx) {
                    db.execSQL(
                        "UPDATE $T_CHAPTERS SET chapter_index = ? WHERE book_id = ? AND chapter_index = ?",
                        arrayOf(newIdx.toString(), bookId, tempIdx.toString()),
                    )
                    db.execSQL(
                        "UPDATE $T_BLOCKS SET chapter_index = ? WHERE book_id = ? AND chapter_index = ?",
                        arrayOf(newIdx.toString(), bookId, tempIdx.toString()),
                    )
                } else {
                    db.insertWithOnConflict(
                        T_CHAPTERS,
                        null,
                        ContentValues().apply {
                            put("book_id", bookId)
                            put("chapter_index", idx)
                            put("title_original", title)
                            putNull("title_zh")
                            put("url", url)
                            put("choices_json", "[]")
                            put("fetched", 0)
                        },
                        SQLiteDatabase.CONFLICT_REPLACE,
                    )
                }
            }

            val book = getBook(bookId)
            if (book != null && book.readingChapterIndex == oldIdx) {
                db.update(
                    T_BOOKS,
                    ContentValues().apply { put("reading_chapter_index", newIdx) },
                    "id = ?",
                    arrayOf(bookId),
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        recountTranslatedChapters(bookId)
        notifyChanged(T_BOOKS, T_CHAPTERS, T_BLOCKS)
        return newIdx
    }

    fun saveChapterContent(chapter: ChapterContent, preserveExistingTranslations: Boolean = true) {
        val db = writableDatabase
        val existingByPosAndOrig = mutableMapOf<String, ContentBlock.Text>()
        val existingByOrig = mutableMapOf<String, ContentBlock.Text>()
        var existingTitleZh: String? = null
        if (preserveExistingTranslations) {
            db.rawQuery(
                "SELECT title_zh FROM $T_CHAPTERS WHERE book_id = ? AND chapter_index = ?",
                arrayOf(chapter.bookId, chapter.chapterIndex.toString()),
            ).use { c ->
                if (c.moveToFirst()) existingTitleZh = c.getString(0)
            }
            db.rawQuery(
                "SELECT block_index, original, translation, translated_by, via_backup, manually_edited FROM $T_BLOCKS WHERE book_id = ? AND chapter_index = ? AND block_type = 'TEXT' AND translation IS NOT NULL",
                arrayOf(chapter.bookId, chapter.chapterIndex.toString()),
            ).use { c ->
                while (c.moveToNext()) {
                    val blkIdx = c.getInt(0)
                    val orig = c.getString(1)
                    val trans = c.getString(2)
                    if (!trans.isNullOrBlank()) {
                        val saved = ContentBlock.Text(
                            index = blkIdx,
                            original = orig,
                            translation = trans,
                            translatedBy = c.getString(3),
                            viaBackup = c.getInt(4) == 1,
                            manuallyEdited = c.getInt(5) == 1,
                        )
                        existingByPosAndOrig["$blkIdx::$orig"] = saved
                        existingByOrig.putIfAbsent(orig, saved)
                    }
                }
            }
        }

        db.beginTransaction()
        try {
            db.insertWithOnConflict(
                T_CHAPTERS,
                null,
                ContentValues().apply {
                    put("book_id", chapter.bookId)
                    put("chapter_index", chapter.chapterIndex)
                    put("title_original", chapter.titleOriginal)
                    val titleZh = chapter.titleZh ?: existingTitleZh
                    if (titleZh != null) put("title_zh", titleZh) else putNull("title_zh")
                    put("url", chapter.url)
                    put("choices_json", chapter.choices.choicesToJsonString())
                    put("fetched", 1)
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            )
            db.delete(
                T_BLOCKS,
                "book_id = ? AND chapter_index = ?",
                arrayOf(chapter.bookId, chapter.chapterIndex.toString()),
            )
            for (block in chapter.blocks) {
                when (block) {
                    is ContentBlock.Text -> {
                        val kept = if (block.translation.isNullOrBlank()) {
                            existingByPosAndOrig["${block.index}::${block.original}"] ?: existingByOrig[block.original]
                        } else {
                            null
                        }
                        db.insertWithOnConflict(
                            T_BLOCKS,
                            null,
                            ContentValues().apply {
                                put("book_id", chapter.bookId)
                                put("chapter_index", chapter.chapterIndex)
                                put("block_index", block.index)
                                put("block_type", "TEXT")
                                put("original", block.original)
                                val trans = block.translation ?: kept?.translation
                                if (trans != null) put("translation", trans) else putNull("translation")
                                put("text_kind", block.kind.name)
                                val by = block.translatedBy ?: kept?.translatedBy
                                if (by != null) put("translated_by", by) else putNull("translated_by")
                                put("via_backup", if (block.viaBackup || kept?.viaBackup == true) 1 else 0)
                                put("manually_edited", if (block.manuallyEdited || kept?.manuallyEdited == true) 1 else 0)
                                putNull("image_url")
                                putNull("image_caption")
                            },
                            SQLiteDatabase.CONFLICT_REPLACE,
                        )
                    }
                    is ContentBlock.Image -> {
                        db.insertWithOnConflict(
                            T_BLOCKS,
                            null,
                            ContentValues().apply {
                                put("book_id", chapter.bookId)
                                put("chapter_index", chapter.chapterIndex)
                                put("block_index", block.index)
                                put("block_type", "IMAGE")
                                put("original", "")
                                putNull("translation")
                                put("text_kind", TextKind.BODY.name)
                                putNull("translated_by")
                                put("via_backup", 0)
                                put("manually_edited", 0)
                                put("image_url", block.url)
                                if (block.caption != null) put("image_caption", block.caption) else putNull("image_caption")
                            },
                            SQLiteDatabase.CONFLICT_REPLACE,
                        )
                    }
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        recountTranslatedChapters(chapter.bookId)
    }

    fun loadChapterContent(bookId: String, chapterIndex: Int): ChapterContent? {
        val db = readableDatabase
        var titleOriginal = "Chapter ${chapterIndex + 1}"
        var titleZh: String? = null
        var url = ""
        var choices: List<ChoiceLink> = emptyList()
        var found = false

        db.rawQuery(
            "SELECT title_original, title_zh, url, choices_json FROM $T_CHAPTERS WHERE book_id = ? AND chapter_index = ? LIMIT 1",
            arrayOf(bookId, chapterIndex.toString()),
        ).use { c ->
            if (c.moveToFirst()) {
                found = true
                titleOriginal = c.getString(0)
                titleZh = c.getString(1)
                url = c.getString(2)
                choices = c.getString(3).parseChoices()
            }
        }
        if (!found) return null

        val blocks = mutableListOf<ContentBlock>()
        db.rawQuery(
            "SELECT block_index, block_type, original, translation, text_kind, translated_by, via_backup, manually_edited, image_url, image_caption FROM $T_BLOCKS WHERE book_id = ? AND chapter_index = ? ORDER BY block_index ASC",
            arrayOf(bookId, chapterIndex.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                val idx = c.getInt(0)
                val type = c.getString(1)
                if (type == "IMAGE") {
                    blocks.add(
                        ContentBlock.Image(
                            index = idx,
                            url = c.getString(8) ?: "",
                            caption = c.getString(9),
                        ),
                    )
                } else {
                    val kind = runCatching { TextKind.valueOf(c.getString(4)) }.getOrDefault(TextKind.BODY)
                    blocks.add(
                        ContentBlock.Text(
                            index = idx,
                            original = c.getString(2),
                            translation = c.getString(3),
                            kind = kind,
                            translatedBy = c.getString(5),
                            viaBackup = c.getInt(6) == 1,
                            manuallyEdited = c.getInt(7) == 1,
                        ),
                    )
                }
            }
        }

        val totalChapters = getBook(bookId)?.totalChapters ?: 1
        return ChapterContent(
            bookId = bookId,
            chapterIndex = chapterIndex,
            titleOriginal = titleOriginal,
            titleZh = titleZh,
            url = url,
            blocks = blocks,
            choices = choices,
            hasPrev = chapterIndex > 0,
            hasNext = chapterIndex < totalChapters - 1,
        )
    }

    fun saveParagraphTranslation(
        bookId: String,
        chapterIndex: Int,
        paragraphIndex: Int,
        translation: String,
        modelName: String?,
        viaBackup: Boolean,
        manuallyEdited: Boolean,
        recountNow: Boolean = true,
    ) {
        writableDatabase.update(
            T_BLOCKS,
            ContentValues().apply {
                put("translation", translation)
                if (modelName != null) put("translated_by", modelName)
                put("via_backup", if (viaBackup) 1 else 0)
                put("manually_edited", if (manuallyEdited) 1 else 0)
            },
            "book_id = ? AND chapter_index = ? AND block_index = ?",
            arrayOf(bookId, chapterIndex.toString(), paragraphIndex.toString()),
        )
        if (recountNow) {
            recountTranslatedChapters(bookId)
        } else {
            notifyChanged(T_BLOCKS)
        }
    }

    fun updateChapterChoices(bookId: String, chapterIndex: Int, choices: List<ChoiceLink>) {
        writableDatabase.update(
            T_CHAPTERS,
            ContentValues().apply { put("choices_json", choices.choicesToJsonString()) },
            "book_id = ? AND chapter_index = ?",
            arrayOf(bookId, chapterIndex.toString()),
        )
        notifyChanged(T_CHAPTERS)
    }

    fun updateChapterTitleZh(bookId: String, chapterIndex: Int, titleZh: String) {
        writableDatabase.update(
            T_CHAPTERS,
            ContentValues().apply { put("title_zh", titleZh) },
            "book_id = ? AND chapter_index = ?",
            arrayOf(bookId, chapterIndex.toString()),
        )
        notifyChanged(T_CHAPTERS, T_BOOKS)
    }

    // ==================== 标签 ====================

    fun listTags(): List<String> {
        val out = mutableListOf<String>()
        readableDatabase.rawQuery("SELECT name FROM $T_TAGS ORDER BY created_at ASC", null).use { c ->
            while (c.moveToNext()) out.add(c.getString(0))
        }
        return out
    }

    fun createTag(name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        writableDatabase.insertWithOnConflict(
            T_TAGS,
            null,
            ContentValues().apply {
                put("name", clean)
                put("created_at", System.currentTimeMillis())
            },
            SQLiteDatabase.CONFLICT_IGNORE,
        )
        notifyChanged(T_TAGS)
    }

    fun deleteTag(name: String) {
        val db = writableDatabase
        db.delete(T_TAGS, "name = ?", arrayOf(name))
        val books = listBooks()
        for (book in books) {
            if (name in book.tags) {
                setBookTags(book.id, book.tags.filterNot { it == name })
            }
        }
        notifyChanged(T_TAGS, T_BOOKS)
    }

    // ==================== 词典 ====================

    fun listGlossary(bookId: String): List<GlossaryEntry> {
        val out = mutableListOf<GlossaryEntry>()
        readableDatabase.rawQuery(
            "SELECT * FROM $T_GLOSSARY WHERE book_id = ? ORDER BY rowid ASC",
            arrayOf(bookId),
        ).use { c ->
            while (c.moveToNext()) out.add(c.readGlossary())
        }
        return out
    }

    fun listAllPublicGlossaryWithMeta(): List<Triple<GlossaryEntry, String, String>> {
        val out = mutableListOf<Triple<GlossaryEntry, String, String>>()
        readableDatabase.rawQuery(
            """
            SELECT g.*, b.source_url, b.title_original FROM $T_GLOSSARY g
            INNER JOIN $T_BOOKS b ON b.id = g.book_id
            WHERE b.is_private = 0
            ORDER BY g.rowid ASC
            """.trimIndent(),
            null,
        ).use { c ->
            while (c.moveToNext()) {
                val entry = c.readGlossary()
                val srcUrl = c.getString(c.getColumnIndexOrThrow("source_url")) ?: ""
                val origTitle = c.getString(c.getColumnIndexOrThrow("title_original")) ?: ""
                out.add(Triple(entry, srcUrl, origTitle))
            }
        }
        return out
    }

    fun findGlossaryEntry(bookId: String, original: String): GlossaryEntry? {
        readableDatabase.rawQuery(
            "SELECT * FROM $T_GLOSSARY WHERE book_id = ? AND LOWER(original) = LOWER(?) LIMIT 1",
            arrayOf(bookId, original),
        ).use { c ->
            return if (c.moveToFirst()) c.readGlossary() else null
        }
    }

    fun upsertGlossary(entry: GlossaryEntry) {
        val existing = findGlossaryEntry(entry.bookId, entry.original)
        val idToUse = existing?.id ?: entry.id
        writableDatabase.insertWithOnConflict(
            T_GLOSSARY,
            null,
            ContentValues().apply {
                put("id", idToUse)
                put("book_id", entry.bookId)
                put("original", entry.original)
                put("translation", entry.translation)
                put("category", entry.category.name)
                if (entry.gender != null) put("gender", entry.gender.name) else putNull("gender")
                put("note", entry.note)
                put("auto_added", if (entry.autoAdded) 1 else 0)
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
        notifyChanged(T_GLOSSARY)
    }

    fun deleteGlossary(entryId: String) {
        writableDatabase.delete(T_GLOSSARY, "id = ?", arrayOf(entryId))
        notifyChanged(T_GLOSSARY)
    }

    fun replaceTranslationTextInBook(bookId: String, oldText: String, newText: String): Int {
        if (oldText.isBlank() || oldText == newText) return 0
        val db = writableDatabase
        val targets = mutableListOf<Triple<Int, Int, String>>()
        db.rawQuery(
            "SELECT chapter_index, block_index, translation FROM $T_BLOCKS WHERE book_id = ? AND block_type = 'TEXT' AND translation LIKE ?",
            arrayOf(bookId, "%$oldText%"),
        ).use { c ->
            while (c.moveToNext()) {
                val trans = c.getString(2) ?: continue
                if (trans.contains(oldText)) {
                    targets.add(Triple(c.getInt(0), c.getInt(1), trans.replace(oldText, newText)))
                }
            }
        }
        if (targets.isEmpty()) return 0
        db.beginTransaction()
        try {
            for ((chIdx, blkIdx, updated) in targets) {
                db.update(
                    T_BLOCKS,
                    ContentValues().apply { put("translation", updated) },
                    "book_id = ? AND chapter_index = ? AND block_index = ?",
                    arrayOf(bookId, chIdx.toString(), blkIdx.toString()),
                )
            }
            // 同步替换该书所属网页直译缓存表中的旧译名，保持直译与精读一致
            db.execSQL(
                """
                UPDATE $T_WEB_CACHE
                SET translation = REPLACE(translation, ?, ?)
                WHERE url_key IN (SELECT url FROM $T_CHAPTERS WHERE book_id = ?)
                  AND translation LIKE ?
                """.trimIndent(),
                arrayOf(oldText, newText, bookId, "%$oldText%"),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        notifyChanged(T_BLOCKS)
        return targets.size
    }

    // ==================== 站点 AI 修复补丁 ====================

    fun getSitePatch(hostname: String): SitePatchRecord? {
        readableDatabase.rawQuery(
            "SELECT hostname, rule_json, reason, updated_at FROM $T_PATCHES WHERE LOWER(hostname) = LOWER(?) LIMIT 1",
            arrayOf(hostname),
        ).use { c ->
            if (!c.moveToFirst()) return null
            return SitePatchRecord(c.getString(0), c.getString(1), c.getString(2), c.getLong(3))
        }
    }

    fun listSitePatches(): List<SitePatchRecord> {
        val out = mutableListOf<SitePatchRecord>()
        readableDatabase.rawQuery("SELECT hostname, rule_json, reason, updated_at FROM $T_PATCHES", null).use { c ->
            while (c.moveToNext()) {
                out.add(SitePatchRecord(c.getString(0), c.getString(1), c.getString(2), c.getLong(3)))
            }
        }
        return out
    }

    fun upsertSitePatch(patch: SitePatchRecord) {
        writableDatabase.insertWithOnConflict(
            T_PATCHES,
            null,
            ContentValues().apply {
                put("hostname", patch.hostname.lowercase())
                put("rule_json", patch.ruleJson)
                put("reason", patch.reason)
                put("updated_at", patch.updatedAt)
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
        notifyChanged(T_PATCHES)
    }

    fun deleteSitePatch(hostname: String) {
        writableDatabase.delete(T_PATCHES, "LOWER(hostname) = LOWER(?)", arrayOf(hostname))
        notifyChanged(T_PATCHES)
    }

    // ==================== 原网页直译持久缓存 & 未入书架缓存清理 ====================

    private fun hashText(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.trim().toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    fun getWebInlineTranslations(urlKey: String): Map<String, Triple<String, String?, Boolean>> {
        val out = mutableMapOf<String, Triple<String, String?, Boolean>>()
        readableDatabase.rawQuery(
            "SELECT original, translation, model_name, via_backup FROM $T_WEB_CACHE WHERE url_key = ?",
            arrayOf(urlKey),
        ).use { c ->
            while (c.moveToNext()) {
                val orig = c.getString(0)
                val trans = c.getString(1)
                if (orig.isNotBlank() && trans.isNotBlank()) {
                    out[orig] = Triple(trans, c.getString(2), c.getInt(3) == 1)
                }
            }
        }
        return out
    }

    fun saveWebInlineTranslation(
        urlKey: String,
        original: String,
        translation: String,
        modelName: String?,
        viaBackup: Boolean,
    ) {
        val cleanOrig = original.trim()
        val cleanTrans = translation.trim()
        if (cleanOrig.isEmpty() || cleanTrans.isEmpty()) return
        val db = writableDatabase
        db.insertWithOnConflict(
            T_WEB_CACHE,
            null,
            ContentValues().apply {
                put("url_key", urlKey)
                put("orig_hash", hashText(cleanOrig))
                put("original", cleanOrig)
                put("translation", cleanTrans)
                if (modelName != null) put("model_name", modelName) else putNull("model_name")
                put("via_backup", if (viaBackup) 1 else 0)
                put("updated_at", System.currentTimeMillis())
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
        // 控制直译缓存上限，避免长期浏览无限膨胀
        db.rawQuery("SELECT COUNT(*) FROM $T_WEB_CACHE", null).use { c ->
            if (c.moveToFirst() && c.getInt(0) > 25_000) {
                db.execSQL(
                    "DELETE FROM $T_WEB_CACHE WHERE rowid IN (SELECT rowid FROM $T_WEB_CACHE ORDER BY updated_at ASC LIMIT 2000)",
                )
            }
        }
        notifyChanged(T_WEB_CACHE)
    }

    fun readCacheStats(): CacheStats {
        var shelfBooks = 0
        var shelfTranslatedChapters = 0
        var tempWebBooks = 0
        readableDatabase.rawQuery(
            "SELECT in_shelf, COUNT(*), COALESCE(SUM(translated_chapters), 0) FROM $T_BOOKS GROUP BY in_shelf",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                if (c.getInt(0) == 1) {
                    shelfBooks += c.getInt(1)
                    shelfTranslatedChapters += c.getInt(2)
                } else {
                    tempWebBooks += c.getInt(1)
                }
            }
        }
        var tempParagraphs = 0
        var tempBytes = 0L
        readableDatabase.rawQuery(
            """
            SELECT COUNT(*), COALESCE(SUM(LENGTH(b.original) + LENGTH(COALESCE(b.translation, ''))), 0)
            FROM $T_BLOCKS b
            INNER JOIN $T_BOOKS bk ON bk.id = b.book_id
            WHERE bk.in_shelf = 0
            """.trimIndent(),
            null,
        ).use { c ->
            if (c.moveToFirst()) {
                tempParagraphs = c.getInt(0)
                tempBytes += c.getLong(1) * 2L
            }
        }
        var inlineCount = 0
        readableDatabase.rawQuery(
            "SELECT COUNT(*), COALESCE(SUM(LENGTH(original) + LENGTH(translation)), 0) FROM $T_WEB_CACHE",
            null,
        ).use { c ->
            if (c.moveToFirst()) {
                inlineCount = c.getInt(0)
                tempBytes += c.getLong(1) * 2L
            }
        }
        return CacheStats(
            shelfBooks = shelfBooks,
            shelfTranslatedChapters = shelfTranslatedChapters,
            tempWebBooks = tempWebBooks,
            tempWebParagraphs = tempParagraphs,
            inlineCachedParagraphs = inlineCount,
            estimatedTempBytes = tempBytes,
        )
    }

    fun clearUncollectedCache(): Pair<Int, Int> {
        val db = writableDatabase
        var removedBooks = 0
        var removedInline = 0
        db.beginTransaction()
        try {
            db.execSQL("DELETE FROM $T_BATCH WHERE book_id IN (SELECT id FROM $T_BOOKS WHERE in_shelf = 0)")
            removedBooks = db.delete(T_BOOKS, "in_shelf = 0", null)
            removedInline = db.delete(T_WEB_CACHE, null, null)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        notifyChanged(T_BOOKS, T_CHAPTERS, T_BLOCKS, T_GLOSSARY, T_BATCH, T_WEB_CACHE)
        return removedBooks to removedInline
    }

    // ==================== 书签 ====================

    fun listBookmarks(): List<Bookmark> {
        val out = mutableListOf<Bookmark>()
        readableDatabase.rawQuery("SELECT id, title, url, created_at FROM $T_BOOKMARKS ORDER BY created_at DESC", null).use { c ->
            while (c.moveToNext()) {
                out.add(Bookmark(c.getString(0), c.getString(1), c.getString(2), c.getLong(3)))
            }
        }
        return out
    }

    fun addBookmark(bookmark: Bookmark) {
        writableDatabase.insertWithOnConflict(
            T_BOOKMARKS,
            null,
            ContentValues().apply {
                put("id", bookmark.id)
                put("title", bookmark.title)
                put("url", bookmark.url)
                put("created_at", bookmark.createdAt)
            },
            SQLiteDatabase.CONFLICT_IGNORE,
        )
        notifyChanged(T_BOOKMARKS)
    }

    fun removeBookmark(url: String) {
        writableDatabase.delete(T_BOOKMARKS, "url = ?", arrayOf(url))
        notifyChanged(T_BOOKMARKS)
    }

    // ==================== 批量任务 ====================

    fun listBatchJobs(): List<BatchJob> {
        val out = mutableListOf<BatchJob>()
        readableDatabase.rawQuery("SELECT * FROM $T_BATCH ORDER BY started_at DESC", null).use { c ->
            while (c.moveToNext()) out.add(c.readBatchJob().job)
        }
        return out
    }

    fun getBatchJobRecord(jobId: String): BatchJobRecord? {
        readableDatabase.rawQuery("SELECT * FROM $T_BATCH WHERE id = ? LIMIT 1", arrayOf(jobId)).use { c ->
            return if (c.moveToFirst()) c.readBatchJob() else null
        }
    }

    fun upsertBatchJob(record: BatchJobRecord) {
        writableDatabase.insertWithOnConflict(
            T_BATCH,
            null,
            ContentValues().apply {
                put("id", record.job.id)
                put("book_id", record.job.bookId)
                put("book_title", record.job.bookTitle)
                put("indices_json", record.chapterIndices.toIntJsonArrayString())
                put("skip_translated", if (record.skipTranslated) 1 else 0)
                put("total_chapters", record.job.totalChapters)
                put("done_chapters", record.job.doneChapters)
                put("failed_chapters", record.job.failedChapters)
                if (record.job.currentChapterTitle != null) put("current_chapter_title", record.job.currentChapterTitle) else putNull("current_chapter_title")
                put("status", record.job.status.name)
                put("started_at", record.job.startedAt)
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
        notifyChanged(T_BATCH)
    }

    fun updateBatchJobProgress(
        jobId: String,
        doneChapters: Int,
        failedChapters: Int,
        currentTitle: String?,
        status: BatchStatus,
    ) {
        writableDatabase.update(
            T_BATCH,
            ContentValues().apply {
                put("done_chapters", doneChapters)
                put("failed_chapters", failedChapters)
                if (currentTitle != null) put("current_chapter_title", currentTitle) else putNull("current_chapter_title")
                put("status", status.name)
            },
            "id = ?",
            arrayOf(jobId),
        )
        notifyChanged(T_BATCH)
    }

    fun deleteBatchJob(jobId: String) {
        writableDatabase.delete(T_BATCH, "id = ?", arrayOf(jobId))
        notifyChanged(T_BATCH)
    }

    // ==================== 字数与费用账单 ====================

    fun recordUsage(
        bookId: String,
        sourceChars: Long,
        translatedChars: Long,
        inputTokens: Long,
        outputTokens: Long,
        costCny: Double,
    ) {
        val bookTitle = if (bookId == WEB_INLINE_USAGE_ID) {
            "逛书网页直译"
        } else {
            getBook(bookId)?.displayTitle ?: "未命名书籍"
        }
        val db = writableDatabase
        db.beginTransaction()
        try {
            var oldSrc = 0L
            var oldDst = 0L
            var oldIn = 0L
            var oldOut = 0L
            var oldCost = 0.0
            db.rawQuery(
                "SELECT source_chars, translated_chars, input_tokens, output_tokens, cost_cny FROM $T_USAGE WHERE book_id = ? LIMIT 1",
                arrayOf(bookId),
            ).use { c ->
                if (c.moveToFirst()) {
                    oldSrc = c.getLong(0)
                    oldDst = c.getLong(1)
                    oldIn = c.getLong(2)
                    oldOut = c.getLong(3)
                    oldCost = c.getDouble(4)
                }
            }
            db.insertWithOnConflict(
                T_USAGE,
                null,
                ContentValues().apply {
                    put("book_id", bookId)
                    put("book_title", bookTitle)
                    put("source_chars", oldSrc + sourceChars)
                    put("translated_chars", oldDst + translatedChars)
                    put("input_tokens", oldIn + inputTokens)
                    put("output_tokens", oldOut + outputTokens)
                    put("cost_cny", oldCost + costCny)
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        notifyChanged(T_USAGE)
    }

    fun readUsageStats(): UsageStats {
        var src = 0L
        var dst = 0L
        var inTok = 0L
        var outTok = 0L
        var cost = 0.0
        val perBook = mutableListOf<BookUsage>()
        readableDatabase.rawQuery(
            "SELECT book_id, book_title, source_chars, translated_chars, input_tokens, output_tokens, cost_cny FROM $T_USAGE ORDER BY translated_chars DESC",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                val bSrc = c.getLong(2)
                val bDst = c.getLong(3)
                val bIn = c.getLong(4)
                val bOut = c.getLong(5)
                val bCost = c.getDouble(6)
                src += bSrc
                dst += bDst
                inTok += bIn
                outTok += bOut
                cost += bCost
                perBook.add(BookUsage(c.getString(0), c.getString(1), bDst, bCost))
            }
        }
        return UsageStats(
            sourceChars = src,
            translatedChars = dst,
            inputTokens = inTok,
            outputTokens = outTok,
            estimatedCostCny = cost,
            perBook = perBook,
            sinceMillis = System.currentTimeMillis(),
        )
    }

    fun resetUsageStats() {
        writableDatabase.delete(T_USAGE, null, null)
        notifyChanged(T_USAGE)
    }

    // ==================== Cursor 映射 ====================

    private fun android.database.Cursor.readBook(): Book = Book(
        id = getString(getColumnIndexOrThrow("id")),
        titleZh = getString(getColumnIndexOrThrow("title_zh")),
        titleOriginal = getString(getColumnIndexOrThrow("title_original")),
        author = getString(getColumnIndexOrThrow("author")),
        sourceSite = getString(getColumnIndexOrThrow("source_site")),
        sourceUrl = getString(getColumnIndexOrThrow("source_url")),
        coverUrl = getString(getColumnIndexOrThrow("cover_url")),
        language = runCatching { BookLanguage.valueOf(getString(getColumnIndexOrThrow("language"))) }.getOrDefault(BookLanguage.ENGLISH),
        status = runCatching { BookStatus.valueOf(getString(getColumnIndexOrThrow("status"))) }.getOrDefault(BookStatus.UNKNOWN),
        tags = getString(getColumnIndexOrThrow("tags_json")).parseStringList(),
        isPrivate = getInt(getColumnIndexOrThrow("is_private")) == 1,
        totalChapters = getInt(getColumnIndexOrThrow("total_chapters")),
        translatedChapters = getInt(getColumnIndexOrThrow("translated_chapters")),
        readingChapterIndex = getInt(getColumnIndexOrThrow("reading_chapter_index")),
        readingParagraphIndex = getInt(getColumnIndexOrThrow("reading_paragraph_index")),
        readingChapterTitle = getString(getColumnIndexOrThrow("reading_chapter_title")),
        readingScrollOffset = getColumnIndex("reading_scroll_offset").takeIf { it >= 0 }?.let { getInt(it) } ?: 0,
        inShelf = getColumnIndex("in_shelf").takeIf { it >= 0 }?.let { getInt(it) == 1 } ?: true,
        worldviewNote = getColumnIndex("worldview_note").takeIf { it >= 0 }?.let { getString(it) },
        hasFreshTranslatedUpdate = getInt(getColumnIndexOrThrow("has_fresh_update")) == 1,
        newChapterCount = getInt(getColumnIndexOrThrow("new_chapter_count")),
        lastReadAt = getLong(getColumnIndexOrThrow("last_read_at")),
    )

    private fun android.database.Cursor.readGlossary(): GlossaryEntry = GlossaryEntry(
        id = getString(getColumnIndexOrThrow("id")),
        bookId = getString(getColumnIndexOrThrow("book_id")),
        original = getString(getColumnIndexOrThrow("original")),
        translation = getString(getColumnIndexOrThrow("translation")),
        category = runCatching { GlossaryCategory.valueOf(getString(getColumnIndexOrThrow("category"))) }.getOrDefault(GlossaryCategory.CHARACTER),
        gender = getString(getColumnIndexOrThrow("gender"))?.let { g -> runCatching { Gender.valueOf(g) }.getOrNull() },
        note = getString(getColumnIndexOrThrow("note")),
        autoAdded = getInt(getColumnIndexOrThrow("auto_added")) == 1,
    )

    private fun android.database.Cursor.readBatchJob(): BatchJobRecord {
        val job = BatchJob(
            id = getString(getColumnIndexOrThrow("id")),
            bookId = getString(getColumnIndexOrThrow("book_id")),
            bookTitle = getString(getColumnIndexOrThrow("book_title")),
            totalChapters = getInt(getColumnIndexOrThrow("total_chapters")),
            doneChapters = getInt(getColumnIndexOrThrow("done_chapters")),
            failedChapters = getInt(getColumnIndexOrThrow("failed_chapters")),
            currentChapterTitle = getString(getColumnIndexOrThrow("current_chapter_title")),
            status = runCatching { BatchStatus.valueOf(getString(getColumnIndexOrThrow("status"))) }.getOrDefault(BatchStatus.QUEUED),
            startedAt = getLong(getColumnIndexOrThrow("started_at")),
        )
        return BatchJobRecord(
            job = job,
            chapterIndices = getString(getColumnIndexOrThrow("indices_json")).parseIntList(),
            skipTranslated = getInt(getColumnIndexOrThrow("skip_translated")) == 1,
        )
    }
}
