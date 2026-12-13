package com.yiyue.reader.backend.db

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.JsonWriter
import com.yiyue.reader.backend.extractor.SiteRules
import com.yiyue.reader.backend.net.YiYueCrashLogger
import com.yiyue.reader.domain.model.BatchJob
import com.yiyue.reader.domain.model.BatchStatus
import com.yiyue.reader.domain.model.Book
import com.yiyue.reader.domain.model.BookLanguage
import com.yiyue.reader.domain.model.BookSearchHit
import com.yiyue.reader.domain.model.BookStatus
import com.yiyue.reader.domain.model.BookUsage
import com.yiyue.reader.domain.model.Bookmark
import com.yiyue.reader.domain.model.CacheStats
import com.yiyue.reader.domain.model.ChapterContent
import com.yiyue.reader.domain.model.ChapterInfo
import com.yiyue.reader.domain.model.ChapterPreReadResult
import com.yiyue.reader.domain.model.ChapterTranslationState
import com.yiyue.reader.domain.model.ChoiceLink
import com.yiyue.reader.domain.model.ContentBlock
import com.yiyue.reader.domain.model.Gender
import com.yiyue.reader.domain.model.GlossaryCategory
import com.yiyue.reader.domain.model.GlossaryEntry
import com.yiyue.reader.domain.model.PreReadTermCandidate
import com.yiyue.reader.domain.model.RenameApplyResult
import com.yiyue.reader.domain.model.RenamePreview
import com.yiyue.reader.domain.model.TextKind
import com.yiyue.reader.domain.model.UsageStats
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.transform
import org.json.JSONArray
import org.json.JSONObject

data class SitePatchRecord(
    val hostname: String,
    val ruleJson: String,
    val reason: String,
    val updatedAt: Long,
    val prevRuleJson: String? = null,
)

data class WebInlineCacheItem(
    val original: String,
    val translation: String,
    val modelName: String?,
    val viaBackup: Boolean,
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
    val nextPos: Int = 0,
)

data class BackupBlockRecord(
    val index: Int,
    val type: String,
    val original: String?,
    val translation: String?,
    val kind: String = "BODY",
    val translatedBy: String? = null,
    val viaBackup: Boolean = false,
    val manuallyEdited: Boolean = false,
    val imageUrl: String? = null,
    val imageCaption: String? = null,
)

/**
 * 《译阅》本地大容量 SQLite (WAL) 数据库。
 * 无容量上限限制，可轻松缓存数百本长篇外文小说、双语段落、插画地址、词典与站点修复补丁。
 */
class YiYueDatabase(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    companion object {
        private const val DB_NAME = "yiyue_reader.db"
        private const val DB_VERSION = 8
        const val WEB_INLINE_USAGE_ID = "__web_inline__"
        private const val PRIVATE_BOOK_USAGE_TITLE = "私密书架书籍"
        private const val META_USAGE_SINCE_MS = "usage_since_ms"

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
        const val T_PREREAD = "pre_read_cache"
        const val T_META = "app_meta"
        private const val CHAPTER_TERMS_KEY_PREFIX = "chapter_terms:"

        internal fun chapterTermsMetaKey(bookId: String, chapterIndex: Int): String =
            "$CHAPTER_TERMS_KEY_PREFIX$bookId:$chapterIndex"

        internal fun encodeChapterTermsJson(terms: List<GlossaryEntry>): String {
            val arr = JSONArray()
            for (t in terms) {
                val orig = t.original.trim()
                val trans = t.translation.trim()
                if (orig.isEmpty() || trans.isEmpty()) continue
                arr.put(
                    JSONObject().apply {
                        put("id", t.id)
                        put("original", orig)
                        put("translation", trans)
                        put("category", t.category.name)
                        if (t.gender != null) put("gender", t.gender.name)
                        if (t.note.isNotBlank()) put("note", t.note.trim())
                    },
                )
            }
            return arr.toString()
        }

        internal fun decodeChapterTermsJson(bookId: String, rawJson: String?): List<GlossaryEntry> {
            if (rawJson.isNullOrBlank()) return emptyList()
            val arr = runCatching { JSONArray(rawJson) }.getOrNull() ?: return emptyList()
            val seen = mutableSetOf<String>()
            return buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val orig = obj.optString("original", "").trim()
                    val trans = obj.optString("translation", "").trim()
                    if (orig.isEmpty() || trans.isEmpty() || !seen.add(orig.lowercase())) continue
                    val cat = runCatching {
                        GlossaryCategory.valueOf(obj.optString("category", GlossaryCategory.WORLDVIEW.name).uppercase())
                    }.getOrDefault(GlossaryCategory.WORLDVIEW)
                    val gender = obj.optNullableString("gender")?.let { g ->
                        runCatching { Gender.valueOf(g.uppercase()) }.getOrNull()
                    }
                    add(
                        GlossaryEntry(
                            id = obj.optString("id", "").ifBlank { "ch-${UUID.randomUUID()}" },
                            bookId = bookId,
                            original = orig,
                            translation = trans,
                            category = cat,
                            gender = gender,
                            note = obj.optString("note", "").trim(),
                            autoAdded = false,
                        ),
                    )
                }
            }
        }

        internal fun escapeSqlLike(raw: String): String =
            raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

        internal fun buildSearchSnippet(text: String, query: String, radius: Int = 36): String {
            val normalized = text.replace(Regex("""\s+"""), " ").trim()
            if (normalized.isEmpty()) return ""
            val q = query.trim()
            if (q.isEmpty()) return normalized.take(radius * 2)
            val idx = normalized.indexOf(q, ignoreCase = true)
            if (idx < 0) return normalized.take(radius * 2)
            val start = (idx - radius).coerceAtLeast(0)
            val end = (idx + q.length + radius).coerceAtMost(normalized.length)
            return buildString {
                if (start > 0) append('…')
                append(normalized.substring(start, end))
                if (end < normalized.length) append('…')
            }
        }
    }

    private data class BlockUndoEntry(
        val chapterIndex: Int,
        val blockIndex: Int,
        val oldTranslation: String,
    )

    private data class ChapterTitleUndoEntry(
        val chapterIndex: Int,
        val oldTitleZh: String,
    )

    private data class WebCacheUndoEntry(
        val urlKey: String,
        val origHash: String,
        val oldTranslation: String,
    )

    private data class RenameUndoSnapshot(
        val undoId: String,
        val bookId: String,
        val blocks: List<BlockUndoEntry>,
        val chapterTitles: List<ChapterTitleUndoEntry>,
        val oldWorldview: String?,
        val worldviewChanged: Boolean,
        val webCacheEntries: List<WebCacheUndoEntry>,
    )

    init {
        setWriteAheadLoggingEnabled(true)
    }

    private val webCacheWriteCounter = AtomicInteger(0)
    private val bulkTransactionDepth = ThreadLocal.withInitial { 0 }
    private val pendingBulkTables = ThreadLocal.withInitial { mutableSetOf<String>() }
    private val renameUndoSnapshots = ConcurrentHashMap<String, RenameUndoSnapshot>()
    private val renameUndoOrder = ArrayDeque<String>()
    private val renameUndoLock = Any()

    private val invalidations = MutableSharedFlow<Set<String>>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    fun notifyChanged(vararg tables: String) {
        if (tables.isEmpty()) return
        if ((bulkTransactionDepth.get() ?: 0) > 0) {
            pendingBulkTables.get()?.addAll(tables)
            return
        }
        invalidations.tryEmit(tables.toSet())
    }

    /**
     * 将大批量导入/备份恢复包裹在单一 SQLite 事务中执行，期间抑制逐条变更广播；
     * 若中途抛出任意异常则自动整库回滚，零半残脏数据。
     */
    fun runInBatchTransaction(block: () -> Unit) {
        val db = writableDatabase
        val prevDepth = bulkTransactionDepth.get() ?: 0
        bulkTransactionDepth.set(prevDepth + 1)
        var committed = false
        db.beginTransaction()
        try {
            block()
            db.setTransactionSuccessful()
            committed = true
        } finally {
            db.endTransaction()
            if (prevDepth == 0) {
                val pending = pendingBulkTables.get()?.toSet().orEmpty()
                pendingBulkTables.remove()
                bulkTransactionDepth.remove()
                if (committed) {
                    val allTables = pending + setOf(
                        T_BOOKS,
                        T_CHAPTERS,
                        T_BLOCKS,
                        T_TAGS,
                        T_GLOSSARY,
                        T_PATCHES,
                        T_BOOKMARKS,
                    )
                    invalidations.tryEmit(allTables)
                }
            } else {
                bulkTransactionDepth.set(prevDepth)
            }
        }
    }

    fun <T> observe(
        vararg tables: String,
        debounceMs: Long = 0L,
        query: (YiYueDatabase) -> T,
    ): Flow<T> {
        val watch = tables.toSet()
        return invalidations
            .filter { changed -> watch.any { it in changed } }
            .conflate()
            .map { false }
            .onStart { emit(true) }
            .transform { isInitial ->
                emit(query(this@YiYueDatabase))
                if (!isInitial && debounceMs > 0L) {
                    delay(debounceMs)
                }
            }
            .distinctUntilChanged()
            .flowOn(Dispatchers.IO)
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
        db.rawQuery("PRAGMA busy_timeout = 5000", null).use { it.moveToFirst() }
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
                updated_at INTEGER NOT NULL,
                prev_rule_json TEXT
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
                next_pos INTEGER NOT NULL DEFAULT 0,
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

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $T_PREREAD (
                book_id TEXT NOT NULL,
                chapter_index INTEGER NOT NULL,
                terms_json TEXT NOT NULL,
                worldview_delta TEXT NOT NULL DEFAULT '',
                updated_at INTEGER NOT NULL,
                PRIMARY KEY (book_id, chapter_index),
                FOREIGN KEY (book_id) REFERENCES $T_BOOKS(id) ON DELETE CASCADE
            )
            """.trimIndent(),
        )

        ensureV8IndexesAndMeta(db)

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

    private fun ensureV8IndexesAndMeta(db: SQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_books_shelf_read ON $T_BOOKS(in_shelf, is_private, last_read_at DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_glossary_book_orig ON $T_GLOSSARY(book_id, original COLLATE NOCASE)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_batch_book ON $T_BATCH(book_id, started_at DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_blocks_book_ch ON $T_BLOCKS(book_id, chapter_index)")
        db.execSQL("CREATE TABLE IF NOT EXISTS $T_META (meta_key TEXT PRIMARY KEY, meta_val TEXT NOT NULL)")
    }

    private fun addColumnIfMissing(db: SQLiteDatabase, table: String, column: String, alterSql: String) {
        var exists = false
        runCatching {
            db.rawQuery("PRAGMA table_info($table)", null).use { c ->
                val nameIdx = c.getColumnIndex("name")
                while (c.moveToNext()) {
                    val colName = if (nameIdx >= 0) c.getString(nameIdx) else c.getString(1)
                    if (colName == column) {
                        exists = true
                        break
                    }
                }
            }
        }.onFailure { err ->
            YiYueCrashLogger.logWarning("YiYueDatabase", "检查表结构 $table.$column 失败", err)
        }
        if (!exists) {
            runCatching { db.execSQL(alterSql) }.onFailure { err ->
                YiYueCrashLogger.logWarning("YiYueDatabase", "升级表结构 $table.$column 失败", err)
            }
        }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            addColumnIfMissing(db, T_BOOKS, "reading_scroll_offset", "ALTER TABLE $T_BOOKS ADD COLUMN reading_scroll_offset INTEGER NOT NULL DEFAULT 0")
            addColumnIfMissing(db, T_BOOKS, "in_shelf", "ALTER TABLE $T_BOOKS ADD COLUMN in_shelf INTEGER NOT NULL DEFAULT 1")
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
            addColumnIfMissing(db, T_BOOKS, "worldview_note", "ALTER TABLE $T_BOOKS ADD COLUMN worldview_note TEXT")
        }
        if (oldVersion < 5) {
            var hasNextPos = false
            db.rawQuery("PRAGMA table_info($T_BATCH)", null).use { c ->
                val nameIdx = c.getColumnIndex("name")
                while (c.moveToNext()) {
                    val colName = if (nameIdx >= 0) c.getString(nameIdx) else c.getString(1)
                    if (colName == "next_pos") {
                        hasNextPos = true
                        break
                    }
                }
            }
            if (!hasNextPos) {
                db.execSQL("ALTER TABLE $T_BATCH ADD COLUMN next_pos INTEGER NOT NULL DEFAULT 0")
            }
            db.execSQL("UPDATE $T_BATCH SET next_pos = done_chapters + failed_chapters WHERE next_pos = 0")
        }
        if (oldVersion < 6) {
            var hasPrevRuleJson = false
            db.rawQuery("PRAGMA table_info($T_PATCHES)", null).use { c ->
                val nameIdx = c.getColumnIndex("name")
                while (c.moveToNext()) {
                    val colName = if (nameIdx >= 0) c.getString(nameIdx) else c.getString(1)
                    if (colName == "prev_rule_json") {
                        hasPrevRuleJson = true
                        break
                    }
                }
            }
            if (!hasPrevRuleJson) {
                db.execSQL("ALTER TABLE $T_PATCHES ADD COLUMN prev_rule_json TEXT")
            }
        }
        if (oldVersion < 7) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS $T_PREREAD (
                    book_id TEXT NOT NULL,
                    chapter_index INTEGER NOT NULL,
                    terms_json TEXT NOT NULL,
                    worldview_delta TEXT NOT NULL DEFAULT '',
                    updated_at INTEGER NOT NULL,
                    PRIMARY KEY (book_id, chapter_index),
                    FOREIGN KEY (book_id) REFERENCES $T_BOOKS(id) ON DELETE CASCADE
                )
                """.trimIndent(),
            )
        }
        if (oldVersion < 8) {
            ensureV8IndexesAndMeta(db)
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
        val db = writableDatabase
        db.beginTransaction()
        try {
            var existingId: String? = null
            db.rawQuery(
                "SELECT id FROM $T_BOOKS WHERE id = ? LIMIT 1",
                arrayOf(book.id),
            ).use { c ->
                if (c.moveToFirst()) existingId = c.getString(0)
            }
            if (existingId == null) {
                val clean = SiteRules.cleanUrl(book.sourceUrl)
                val trimmed = clean.trimEnd('/')
                val withSlash = if (trimmed.isEmpty()) "/" else "$trimmed/"
                val encodedAt = trimmed.replace("@", "%40")
                db.rawQuery(
                    "SELECT id FROM $T_BOOKS WHERE source_url = ? OR source_url = ? OR source_url = ? OR source_url = ? LIMIT 1",
                    arrayOf(book.sourceUrl, trimmed, withSlash, encodedAt),
                ).use { c ->
                    if (c.moveToFirst()) existingId = c.getString(0)
                }
            }

            val valuesWithoutId = ContentValues().apply {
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
            }

            if (existingId != null) {
                db.update(T_BOOKS, valuesWithoutId, "id = ?", arrayOf(existingId))
            } else {
                val valuesWithId = ContentValues(valuesWithoutId).apply {
                    put("id", book.id)
                }
                db.insertWithOnConflict(T_BOOKS, null, valuesWithId, SQLiteDatabase.CONFLICT_IGNORE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        notifyChanged(T_BOOKS)
    }

    /**
     * 备份恢复专用无损合并书籍：
     * 绝不使用 CONFLICT_REPLACE（否则 SQLite 会先删后插并触发 ON DELETE CASCADE 清空已有章节与译文！）。
     */
    fun mergeBookFromBackup(book: Book): String {
        val db = writableDatabase
        var resolvedId = book.id
        db.beginTransaction()
        try {
            var existing: Book? = null
            db.rawQuery(
                "SELECT * FROM $T_BOOKS WHERE id = ? LIMIT 1",
                arrayOf(book.id),
            ).use { c ->
                if (c.moveToFirst()) existing = c.readBook()
            }
            if (existing == null) {
                val clean = SiteRules.cleanUrl(book.sourceUrl)
                val trimmed = clean.trimEnd('/')
                val withSlash = if (trimmed.isEmpty()) "/" else "$trimmed/"
                val encodedAt = trimmed.replace("@", "%40")
                db.rawQuery(
                    "SELECT * FROM $T_BOOKS WHERE source_url = ? OR source_url = ? OR source_url = ? OR source_url = ? LIMIT 1",
                    arrayOf(book.sourceUrl, trimmed, withSlash, encodedAt),
                ).use { c ->
                    if (c.moveToFirst()) existing = c.readBook()
                }
            }

            val found = existing
            if (found != null) {
                resolvedId = found.id
                val newerRead = book.lastReadAt > found.lastReadAt
                db.update(
                    T_BOOKS,
                    ContentValues().apply {
                        val mergedTitleZh = found.titleZh?.takeIf { it.isNotBlank() } ?: book.titleZh
                        if (mergedTitleZh != null) put("title_zh", mergedTitleZh)
                        if (book.titleOriginal.isNotBlank() && found.titleOriginal.isBlank()) {
                            put("title_original", book.titleOriginal)
                        }
                        if (book.author.isNotBlank() && found.author.isBlank()) {
                            put("author", book.author)
                        }
                        put("tags_json", (found.tags + book.tags).distinct().toJsonArrayString())
                        put("is_private", if (found.isPrivate || book.isPrivate) 1 else 0)
                        put("in_shelf", if (found.inShelf || book.inShelf) 1 else 0)
                        val mergedWv = found.worldviewNote?.takeIf { it.isNotBlank() } ?: book.worldviewNote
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
            } else {
                db.insertWithOnConflict(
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
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        notifyChanged(T_BOOKS)
        return resolvedId
    }

    /**
     * 双游标归并流式导出单本书的全部章节与段落至 JsonWriter：
     * 仅执行 2 次 SQL 查询（消除 N+1）且不构建巨型 JSONArray，内存占用恒定 O(1)。
     * 字段格式与 yiyue_backup_v2 100% 兼容，返回导出章节数。
     */
    fun streamBookChaptersJson(bookId: String, writer: JsonWriter): Int {
        val db = readableDatabase
        var chapterCount = 0
        db.rawQuery(
            "SELECT chapter_index, title_original, title_zh, url, choices_json, fetched FROM $T_CHAPTERS WHERE book_id = ? ORDER BY chapter_index ASC",
            arrayOf(bookId),
        ).use { chCursor ->
            db.rawQuery(
                "SELECT chapter_index, block_index, block_type, original, translation, text_kind, translated_by, via_backup, manually_edited, image_url, image_caption FROM $T_BLOCKS WHERE book_id = ? ORDER BY chapter_index ASC, block_index ASC",
                arrayOf(bookId),
            ).use { blkCursor ->
                var hasBlock = blkCursor.moveToFirst()
                writer.beginArray()
                while (chCursor.moveToNext()) {
                    chapterCount++
                    val chIdx = chCursor.getInt(0)
                    val titleOrig = chCursor.getString(1) ?: ""
                    val titleZh = chCursor.getString(2)
                    val url = chCursor.getString(3) ?: ""
                    val choicesJson = chCursor.getString(4)
                    val fetched = chCursor.getInt(5) == 1

                    while (hasBlock && blkCursor.getInt(0) < chIdx) {
                        hasBlock = blkCursor.moveToNext()
                    }

                    writer.beginObject()
                    writer.name("index").value(chIdx.toLong())
                    writer.name("titleOriginal").value(titleOrig)
                    if (!titleZh.isNullOrBlank()) {
                        writer.name("titleZh").value(titleZh)
                    }
                    writer.name("url").value(url)
                    if (!choicesJson.isNullOrEmpty() && choicesJson != "[]") {
                        writer.name("choicesJson").value(choicesJson)
                    }
                    writer.name("fetched").value(fetched)

                    if (fetched && hasBlock && blkCursor.getInt(0) == chIdx) {
                        writer.name("blocks")
                        writer.beginArray()
                        while (hasBlock && blkCursor.getInt(0) == chIdx) {
                            writer.beginObject()
                            writer.name("i").value(blkCursor.getInt(1).toLong())
                            writer.name("t").value(blkCursor.getString(2) ?: "TEXT")
                            val orig = blkCursor.getString(3)
                            if (!orig.isNullOrEmpty()) writer.name("o").value(orig)
                            val zh = blkCursor.getString(4)
                            if (!zh.isNullOrEmpty()) writer.name("zh").value(zh)
                            val kind = blkCursor.getString(5)
                            if (!kind.isNullOrEmpty() && kind != "BODY") writer.name("k").value(kind)
                            val by = blkCursor.getString(6)
                            if (!by.isNullOrEmpty()) writer.name("by").value(by)
                            if (blkCursor.getInt(7) == 1) writer.name("bk").value(true)
                            if (blkCursor.getInt(8) == 1) writer.name("ed").value(true)
                            val iu = blkCursor.getString(9)
                            if (!iu.isNullOrEmpty()) writer.name("iu").value(iu)
                            val ic = blkCursor.getString(10)
                            if (!ic.isNullOrEmpty()) writer.name("ic").value(ic)
                            writer.endObject()
                            hasBlock = blkCursor.moveToNext()
                        }
                        writer.endArray()
                    } else {
                        while (hasBlock && blkCursor.getInt(0) == chIdx) {
                            hasBlock = blkCursor.moveToNext()
                        }
                    }
                    writer.endObject()
                }
                writer.endArray()
            }
        }
        return chapterCount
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

    /**
     * 无损合并单章备份数据（兼容在 runInBatchTransaction 内部调用）。
     * 合并译文到已存在的本地章节时，严格核对 original 原文一致，若位置偏移再按原文精确匹配同章未译块，
     * 绝不将错位段落的译文强塞给另一句原文。
     */
    fun mergeSingleChapterFromBackup(
        bookId: String,
        chapterIndex: Int,
        titleOrig: String,
        titleZh: String?,
        url: String,
        choicesJson: String,
        backupFetched: Boolean,
        blocks: List<BackupBlockRecord>,
    ) {
        if (chapterIndex < 0) return
        val db = writableDatabase
        db.beginTransaction()
        try {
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
                        if (!titleZh.isNullOrBlank()) put("title_zh", titleZh) else putNull("title_zh")
                        put("url", url)
                        put("choices_json", choicesJson.ifBlank { "[]" })
                        put("fetched", if (backupFetched && blocks.isNotEmpty()) 1 else 0)
                    },
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
                insertBackupBlockRecords(db, bookId, chapterIndex, blocks)
            } else {
                val chapterCv = ContentValues().apply {
                    if (localTitleZh.isNullOrBlank() && !titleZh.isNullOrBlank()) put("title_zh", titleZh)
                    if (choicesJson.isNotBlank() && choicesJson != "[]") put("choices_json", choicesJson)
                    if (!localFetched && backupFetched && blocks.isNotEmpty()) put("fetched", 1)
                }
                if (chapterCv.size() > 0) {
                    db.update(
                        T_CHAPTERS,
                        chapterCv,
                        "book_id = ? AND chapter_index = ?",
                        arrayOf(bookId, chapterIndex.toString()),
                    )
                }
                if (!localFetched && blocks.isNotEmpty()) {
                    db.delete(T_BLOCKS, "book_id = ? AND chapter_index = ?", arrayOf(bookId, chapterIndex.toString()))
                    insertBackupBlockRecords(db, bookId, chapterIndex, blocks)
                } else if (localFetched && blocks.isNotEmpty()) {
                    val untranslatedByIdx = mutableMapOf<Int, String>()
                    val untranslatedIdxByOrig = mutableMapOf<String, ArrayDeque<Int>>()
                    db.rawQuery(
                        "SELECT block_index, original FROM $T_BLOCKS WHERE book_id = ? AND chapter_index = ? AND block_type = 'TEXT' AND (translation IS NULL OR translation = '') ORDER BY block_index ASC",
                        arrayOf(bookId, chapterIndex.toString()),
                    ).use { uc ->
                        while (uc.moveToNext()) {
                            val idx = uc.getInt(0)
                            val origTrim = (uc.getString(1) ?: "").trim()
                            untranslatedByIdx[idx] = origTrim
                            if (origTrim.isNotEmpty()) {
                                untranslatedIdxByOrig.getOrPut(origTrim) { ArrayDeque() }.addLast(idx)
                            }
                        }
                    }

                    if (untranslatedByIdx.isNotEmpty()) {
                        val fallbackByOrig = mutableListOf<BackupBlockRecord>()
                        // 第一轮：优先校验同 block_index 的原文是否一致（或本地原文为空）
                        for (b in blocks) {
                            if (b.type != "TEXT") continue
                            val zh = b.translation?.takeIf { it.isNotBlank() } ?: continue
                            val backupOrigTrim = (b.original ?: "").trim()
                            val localOrigTrim = untranslatedByIdx[b.index]
                            if (localOrigTrim != null && (localOrigTrim.isEmpty() || localOrigTrim == backupOrigTrim)) {
                                applyBackupTranslationToBlock(db, bookId, chapterIndex, b.index, zh, b)
                                untranslatedByIdx.remove(b.index)
                                if (localOrigTrim.isNotEmpty()) {
                                    untranslatedIdxByOrig[localOrigTrim]?.remove(b.index)
                                }
                            } else if (backupOrigTrim.isNotEmpty()) {
                                fallbackByOrig.add(b)
                            }
                        }
                        // 第二轮：同位置错位时，按 original 原文精确匹配同章其他未译块
                        for (b in fallbackByOrig) {
                            if (untranslatedByIdx.isEmpty()) break
                            val zh = b.translation?.takeIf { it.isNotBlank() } ?: continue
                            val backupOrigTrim = (b.original ?: "").trim()
                            if (backupOrigTrim.isEmpty()) continue
                            val queue = untranslatedIdxByOrig[backupOrigTrim] ?: continue
                            var matchedIdx: Int? = null
                            while (queue.isNotEmpty()) {
                                val candidate = queue.removeFirst()
                                if (candidate in untranslatedByIdx) {
                                    matchedIdx = candidate
                                    break
                                }
                            }
                            if (matchedIdx != null) {
                                applyBackupTranslationToBlock(db, bookId, chapterIndex, matchedIdx, zh, b)
                                untranslatedByIdx.remove(matchedIdx)
                            }
                        }
                    }
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        notifyChanged(T_CHAPTERS, T_BLOCKS)
    }

    private fun applyBackupTranslationToBlock(
        db: SQLiteDatabase,
        bookId: String,
        chapterIndex: Int,
        blockIndex: Int,
        translation: String,
        record: BackupBlockRecord,
    ) {
        db.update(
            T_BLOCKS,
            ContentValues().apply {
                put("translation", translation)
                record.translatedBy?.takeIf { it.isNotBlank() }?.let { put("translated_by", it) }
                put("via_backup", if (record.viaBackup) 1 else 0)
                put("manually_edited", if (record.manuallyEdited) 1 else 0)
            },
            "book_id = ? AND chapter_index = ? AND block_index = ?",
            arrayOf(bookId, chapterIndex.toString(), blockIndex.toString()),
        )
    }

    private fun insertBackupBlockRecords(
        db: SQLiteDatabase,
        bookId: String,
        chapterIndex: Int,
        blocks: List<BackupBlockRecord>,
    ) {
        for (b in blocks) {
            db.insertWithOnConflict(
                T_BLOCKS,
                null,
                ContentValues().apply {
                    put("book_id", bookId)
                    put("chapter_index", chapterIndex)
                    put("block_index", b.index)
                    put("block_type", b.type.ifBlank { "TEXT" })
                    put("original", b.original ?: "")
                    val zh = b.translation?.takeIf { it.isNotBlank() }
                    if (zh != null) put("translation", zh) else putNull("translation")
                    put("text_kind", b.kind.ifBlank { "BODY" })
                    val by = b.translatedBy?.takeIf { it.isNotBlank() }
                    if (by != null) put("translated_by", by) else putNull("translated_by")
                    put("via_backup", if (b.viaBackup) 1 else 0)
                    put("manually_edited", if (b.manuallyEdited) 1 else 0)
                    val iu = b.imageUrl?.takeIf { it.isNotBlank() }
                    if (iu != null) put("image_url", iu) else putNull("image_url")
                    val ic = b.imageCaption?.takeIf { it.isNotBlank() }
                    if (ic != null) put("image_caption", ic) else putNull("image_caption")
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            )
        }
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
                val blocks = buildList(blocksArr.length()) {
                    for (bIdx in 0 until blocksArr.length()) {
                        val bObj = blocksArr.optJSONObject(bIdx) ?: continue
                        add(
                            BackupBlockRecord(
                                index = bObj.optInt("i", bIdx),
                                type = bObj.optString("t", "TEXT"),
                                original = bObj.optString("o", ""),
                                translation = bObj.optNullableString("zh"),
                                kind = bObj.optString("k", "BODY"),
                                translatedBy = bObj.optNullableString("by"),
                                viaBackup = bObj.optBoolean("bk", false),
                                manuallyEdited = bObj.optBoolean("ed", false),
                                imageUrl = bObj.optNullableString("iu"),
                                imageCaption = bObj.optNullableString("ic"),
                            ),
                        )
                    }
                }
                mergeSingleChapterFromBackup(
                    bookId = bookId,
                    chapterIndex = chapterIndex,
                    titleOrig = titleOrig,
                    titleZh = titleZh,
                    url = url,
                    choicesJson = choicesJson,
                    backupFetched = backupFetched,
                    blocks = blocks,
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        recountTranslatedChapters(bookId)
        notifyChanged(T_BOOKS, T_CHAPTERS, T_BLOCKS)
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
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.update(
                T_BOOKS,
                ContentValues().apply {
                    if (clean.isEmpty()) putNull("title_zh") else put("title_zh", clean)
                },
                "id = ?",
                arrayOf(bookId),
            )
            var book: Book? = null
            db.rawQuery(
                "SELECT * FROM $T_BOOKS WHERE id = ? LIMIT 1",
                arrayOf(bookId),
            ).use { c ->
                if (c.moveToFirst()) book = c.readBook()
            }
            val usageTitle = when {
                book == null -> null
                book!!.isPrivate -> PRIVATE_BOOK_USAGE_TITLE
                else -> book!!.displayTitle
            }
            if (!usageTitle.isNullOrBlank()) {
                db.update(
                    T_USAGE,
                    ContentValues().apply { put("book_title", usageTitle) },
                    "book_id = ?",
                    arrayOf(bookId),
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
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
        notifyChanged(T_BOOKS, T_USAGE)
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

    fun updateBookUpdateBadges(bookId: String, addedCount: Int, hasFreshReady: Boolean) {
        val safeAdded = addedCount.coerceAtLeast(0)
        val db = writableDatabase
        db.beginTransaction()
        try {
            var totalChapters = 0
            db.rawQuery(
                "SELECT COUNT(*) FROM $T_CHAPTERS WHERE book_id = ?",
                arrayOf(bookId),
            ).use { c ->
                if (c.moveToFirst()) totalChapters = c.getInt(0)
            }
            var currentNewCount = 0
            var currentHasFresh = false
            db.rawQuery(
                "SELECT new_chapter_count, has_fresh_update FROM $T_BOOKS WHERE id = ? LIMIT 1",
                arrayOf(bookId),
            ).use { c ->
                if (c.moveToFirst()) {
                    currentNewCount = c.getInt(0)
                    currentHasFresh = c.getInt(1) == 1
                }
            }
            db.update(
                T_BOOKS,
                ContentValues().apply {
                    put("total_chapters", totalChapters)
                    put("new_chapter_count", currentNewCount + safeAdded)
                    put("has_fresh_update", if (hasFreshReady || currentHasFresh) 1 else 0)
                },
                "id = ?",
                arrayOf(bookId),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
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
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete(T_BOOKS, "id = ?", arrayOf(bookId))
            db.delete(T_BATCH, "book_id = ?", arrayOf(bookId))
            db.delete(T_USAGE, "book_id = ?", arrayOf(bookId))
            db.delete(T_META, "meta_key LIKE ?", arrayOf("$CHAPTER_TERMS_KEY_PREFIX$bookId:%"))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        notifyChanged(T_BOOKS, T_CHAPTERS, T_BLOCKS, T_GLOSSARY, T_BATCH, T_USAGE)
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

    fun listFetchedChapterIndices(bookId: String): Set<Int> {
        val out = LinkedHashSet<Int>()
        readableDatabase.rawQuery(
            "SELECT chapter_index FROM $T_CHAPTERS WHERE book_id = ? AND fetched = 1 ORDER BY chapter_index ASC",
            arrayOf(bookId),
        ).use { c ->
            while (c.moveToNext()) out.add(c.getInt(0))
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
        readableDatabase.rawQuery(
            "SELECT chapter_index, url FROM $T_CHAPTERS WHERE book_id = ? ORDER BY chapter_index ASC",
            arrayOf(bookId),
        ).use { c ->
            while (c.moveToNext()) {
                if (SiteRules.cleanUrl(c.getString(1) ?: "") == clean) {
                    return c.getInt(0)
                }
            }
        }

        val db = writableDatabase
        var resolvedIndex = -1
        var inserted = false
        db.beginTransaction()
        try {
            var maxIdx = -1
            db.rawQuery(
                "SELECT chapter_index, url FROM $T_CHAPTERS WHERE book_id = ? ORDER BY chapter_index ASC",
                arrayOf(bookId),
            ).use { c ->
                while (c.moveToNext()) {
                    val idx = c.getInt(0)
                    if (idx > maxIdx) maxIdx = idx
                    if (resolvedIndex < 0 && SiteRules.cleanUrl(c.getString(1) ?: "") == clean) {
                        resolvedIndex = idx
                    }
                }
            }
            if (resolvedIndex < 0) {
                val nextIdx = maxIdx + 1
                val rowId = db.insertWithOnConflict(
                    T_CHAPTERS,
                    null,
                    ContentValues().apply {
                        put("book_id", bookId)
                        put("chapter_index", nextIdx)
                        put("title_original", fallbackTitle.ifBlank { "新章节" })
                        putNull("title_zh")
                        put("url", clean)
                        put("choices_json", "[]")
                        put("fetched", 0)
                    },
                    SQLiteDatabase.CONFLICT_IGNORE,
                )
                if (rowId != -1L) {
                    inserted = true
                    resolvedIndex = nextIdx
                    var total = 0
                    db.rawQuery(
                        "SELECT COUNT(*) FROM $T_CHAPTERS WHERE book_id = ?",
                        arrayOf(bookId),
                    ).use { tc ->
                        if (tc.moveToFirst()) total = tc.getInt(0)
                    }
                    if (total > 0) {
                        db.update(
                            T_BOOKS,
                            ContentValues().apply { put("total_chapters", total) },
                            "id = ?",
                            arrayOf(bookId),
                        )
                    }
                } else {
                    resolvedIndex = maxIdx.coerceAtLeast(0)
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        if (inserted) {
            notifyChanged(T_BOOKS, T_CHAPTERS)
        }
        return resolvedIndex.coerceAtLeast(0)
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

        db.beginTransaction()
        try {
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
        db.beginTransaction()
        try {
            db.delete(T_TAGS, "name = ?", arrayOf(name))
            val toUpdate = mutableListOf<Pair<String, List<String>>>()
            db.rawQuery("SELECT id, tags_json FROM $T_BOOKS", null).use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0)
                    val tags = c.getString(1).parseStringList()
                    if (name in tags) {
                        toUpdate.add(id to tags.filterNot { it == name })
                    }
                }
            }
            for ((id, newTags) in toUpdate) {
                db.update(
                    T_BOOKS,
                    ContentValues().apply { put("tags_json", newTags.distinct().toJsonArrayString()) },
                    "id = ?",
                    arrayOf(id),
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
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
            WHERE b.in_shelf = 1 AND b.is_private = 0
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
        val db = writableDatabase
        db.beginTransaction()
        try {
            var existingId: String? = null
            db.rawQuery(
                "SELECT id FROM $T_GLOSSARY WHERE book_id = ? AND LOWER(original) = LOWER(?) LIMIT 1",
                arrayOf(entry.bookId, entry.original),
            ).use { c ->
                if (c.moveToFirst()) existingId = c.getString(0)
            }
            val idToUse = existingId ?: entry.id
            db.insertWithOnConflict(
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
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        notifyChanged(T_GLOSSARY)
    }

    /** 单事务批量写入词典词条，消除逐条事务 fsync 与多次 UI 重组 */
    fun upsertGlossaryBatch(entries: List<GlossaryEntry>) {
        if (entries.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            val existingByBook = HashMap<String, MutableMap<String, GlossaryEntry>>()
            for (entry in entries) {
                val cleanOrig = entry.original.trim()
                val cleanTrans = entry.translation.trim()
                if (cleanOrig.isEmpty() || cleanTrans.isEmpty()) continue
                val existingMap = existingByBook.getOrPut(entry.bookId) {
                    val map = HashMap<String, GlossaryEntry>()
                    db.rawQuery(
                        "SELECT * FROM $T_GLOSSARY WHERE book_id = ?",
                        arrayOf(entry.bookId),
                    ).use { c ->
                        while (c.moveToNext()) {
                            val row = c.readGlossary()
                            map[row.original.lowercase()] = row
                        }
                    }
                    map
                }
                val lower = cleanOrig.lowercase()
                val prev = existingMap[lower]
                val idToUse = prev?.id ?: entry.id
                val mergedGender = entry.gender ?: prev?.gender
                val mergedNote = entry.note.ifBlank { prev?.note.orEmpty() }
                db.insertWithOnConflict(
                    T_GLOSSARY,
                    null,
                    ContentValues().apply {
                        put("id", idToUse)
                        put("book_id", entry.bookId)
                        put("original", cleanOrig)
                        put("translation", cleanTrans)
                        put("category", entry.category.name)
                        if (mergedGender != null) put("gender", mergedGender.name) else putNull("gender")
                        put("note", mergedNote)
                        put("auto_added", if (entry.autoAdded) 1 else 0)
                    },
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
                existingMap[lower] = entry.copy(
                    id = idToUse,
                    original = cleanOrig,
                    translation = cleanTrans,
                    gender = mergedGender,
                    note = mergedNote,
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        notifyChanged(T_GLOSSARY)
    }

    fun deleteGlossary(entryId: String) {
        writableDatabase.delete(T_GLOSSARY, "id = ?", arrayOf(entryId))
        notifyChanged(T_GLOSSARY)
    }

    // ==================== 仅当前章节生效的临时专业术语（复用 app_meta，保持 DB v8 零迁移兼容） ====================

    fun getChapterScopedTerms(bookId: String, chapterIndex: Int): List<GlossaryEntry> {
        val key = chapterTermsMetaKey(bookId, chapterIndex)
        readableDatabase.rawQuery(
            "SELECT meta_val FROM $T_META WHERE meta_key = ? LIMIT 1",
            arrayOf(key),
        ).use { c ->
            if (!c.moveToFirst()) return emptyList()
            return decodeChapterTermsJson(bookId, c.getString(0))
        }
    }

    fun saveChapterScopedTerms(bookId: String, chapterIndex: Int, newTerms: List<GlossaryEntry>) {
        val validIncoming = newTerms.mapNotNull { t ->
            val orig = t.original.trim()
            val trans = t.translation.trim()
            if (orig.isEmpty() || trans.isEmpty()) null
            else t.copy(bookId = bookId, original = orig, translation = trans, note = t.note.trim())
        }
        if (validIncoming.isEmpty()) return
        val key = chapterTermsMetaKey(bookId, chapterIndex)
        val db = writableDatabase
        db.beginTransaction()
        try {
            val current = db.rawQuery(
                "SELECT meta_val FROM $T_META WHERE meta_key = ? LIMIT 1",
                arrayOf(key),
            ).use { c ->
                if (c.moveToFirst()) decodeChapterTermsJson(bookId, c.getString(0)) else emptyList()
            }
            val merged = (validIncoming + current).distinctBy { it.original.lowercase() }
            db.insertWithOnConflict(
                T_META,
                null,
                ContentValues().apply {
                    put("meta_key", key)
                    put("meta_val", encodeChapterTermsJson(merged))
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        notifyChanged(T_GLOSSARY)
    }

    fun deleteChapterScopedTerm(bookId: String, chapterIndex: Int, original: String) {
        val cleanOrig = original.trim()
        if (cleanOrig.isEmpty()) return
        val key = chapterTermsMetaKey(bookId, chapterIndex)
        val db = writableDatabase
        db.beginTransaction()
        try {
            val current = db.rawQuery(
                "SELECT meta_val FROM $T_META WHERE meta_key = ? LIMIT 1",
                arrayOf(key),
            ).use { c ->
                if (c.moveToFirst()) decodeChapterTermsJson(bookId, c.getString(0)) else emptyList()
            }
            val remaining = current.filterNot { it.original.equals(cleanOrig, ignoreCase = true) }
            if (remaining.isEmpty()) {
                db.delete(T_META, "meta_key = ?", arrayOf(key))
            } else {
                db.insertWithOnConflict(
                    T_META,
                    null,
                    ContentValues().apply {
                        put("meta_key", key)
                        put("meta_val", encodeChapterTermsJson(remaining))
                    },
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        notifyChanged(T_GLOSSARY)
    }

    fun promoteChapterTermToBookGlossary(bookId: String, chapterIndex: Int, entry: GlossaryEntry) {
        val cleanOrig = entry.original.trim()
        val cleanTrans = entry.translation.trim()
        if (cleanOrig.isEmpty() || cleanTrans.isEmpty()) return
        val key = chapterTermsMetaKey(bookId, chapterIndex)
        val db = writableDatabase
        db.beginTransaction()
        try {
            var existingId: String? = null
            var existingGender: Gender? = null
            var existingNote = ""
            db.rawQuery(
                "SELECT id, gender, note FROM $T_GLOSSARY WHERE book_id = ? AND LOWER(original) = LOWER(?) LIMIT 1",
                arrayOf(bookId, cleanOrig),
            ).use { c ->
                if (c.moveToFirst()) {
                    existingId = c.getString(0)
                    existingGender = c.getString(1)?.let { g -> runCatching { Gender.valueOf(g) }.getOrNull() }
                    existingNote = c.getString(2) ?: ""
                }
            }
            val idToUse = existingId ?: UUID.randomUUID().toString()
            val mergedGender = entry.gender ?: existingGender
            val mergedNote = entry.note.trim().ifBlank { existingNote }
            db.insertWithOnConflict(
                T_GLOSSARY,
                null,
                ContentValues().apply {
                    put("id", idToUse)
                    put("book_id", bookId)
                    put("original", cleanOrig)
                    put("translation", cleanTrans)
                    put("category", entry.category.name)
                    if (mergedGender != null) put("gender", mergedGender.name) else putNull("gender")
                    put("note", mergedNote)
                    put("auto_added", 0)
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            )

            val current = db.rawQuery(
                "SELECT meta_val FROM $T_META WHERE meta_key = ? LIMIT 1",
                arrayOf(key),
            ).use { c ->
                if (c.moveToFirst()) decodeChapterTermsJson(bookId, c.getString(0)) else emptyList()
            }
            val remaining = current.filterNot { it.original.equals(cleanOrig, ignoreCase = true) }
            if (remaining.isEmpty()) {
                db.delete(T_META, "meta_key = ?", arrayOf(key))
            } else {
                db.insertWithOnConflict(
                    T_META,
                    null,
                    ContentValues().apply {
                        put("meta_key", key)
                        put("meta_val", encodeChapterTermsJson(remaining))
                    },
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        notifyChanged(T_GLOSSARY)
    }

    // ==================== 全章预读持久化缓存 ====================

    fun getPreReadCache(bookId: String, chapterIndex: Int): ChapterPreReadResult? {
        var termsJson: String? = null
        var worldviewDelta = ""
        readableDatabase.rawQuery(
            "SELECT terms_json, worldview_delta FROM $T_PREREAD WHERE book_id = ? AND chapter_index = ? LIMIT 1",
            arrayOf(bookId, chapterIndex.toString()),
        ).use { c ->
            if (!c.moveToFirst()) return null
            termsJson = c.getString(0)
            worldviewDelta = c.getString(1) ?: ""
        }
        return runCatching {
            val arr = JSONArray(termsJson ?: "[]")
            val terms = buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val orig = obj.optString("original", "").trim()
                    val meaning = obj.optString("contextualMeaning", "").trim()
                    if (orig.isEmpty() || meaning.isEmpty()) continue
                    val cat = runCatching {
                        GlossaryCategory.valueOf(obj.optString("category", "IDIOM").uppercase())
                    }.getOrDefault(GlossaryCategory.IDIOM)
                    add(
                        PreReadTermCandidate(
                            original = orig,
                            contextualMeaning = meaning,
                            literalTrap = obj.optString("literalTrap", ""),
                            explanation = obj.optString("explanation", ""),
                            category = cat,
                            sampleQuote = obj.optString("sampleQuote", ""),
                        ),
                    )
                }
            }
            ChapterPreReadResult(terms = terms, worldviewDelta = worldviewDelta)
        }.getOrNull()
    }

    fun savePreReadCache(bookId: String, chapterIndex: Int, result: ChapterPreReadResult) {
        savePreReadCacheBatch(bookId, mapOf(chapterIndex to result))
    }

    /** 单事务批量写入多章预读覆盖缓存，避免逐章 fsync */
    fun savePreReadCacheBatch(bookId: String, entries: Map<Int, ChapterPreReadResult>) {
        if (entries.isEmpty()) return
        val now = System.currentTimeMillis()
        val db = writableDatabase
        db.beginTransaction()
        try {
            for ((chapterIndex, result) in entries) {
                val arr = JSONArray()
                result.terms.forEach { t ->
                    arr.put(
                        JSONObject().apply {
                            put("original", t.original)
                            put("contextualMeaning", t.contextualMeaning)
                            if (t.literalTrap.isNotEmpty()) put("literalTrap", t.literalTrap)
                            if (t.explanation.isNotEmpty()) put("explanation", t.explanation)
                            put("category", t.category.name)
                            if (t.sampleQuote.isNotEmpty()) put("sampleQuote", t.sampleQuote)
                        },
                    )
                }
                db.insertWithOnConflict(
                    T_PREREAD,
                    null,
                    ContentValues().apply {
                        put("book_id", bookId)
                        put("chapter_index", chapterIndex)
                        put("terms_json", arr.toString())
                        put("worldview_delta", result.worldviewDelta)
                        put("updated_at", now)
                    },
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun clearPreReadWorldviewDelta(bookId: String) {
        writableDatabase.update(
            T_PREREAD,
            ContentValues().apply { put("worldview_delta", "") },
            "book_id = ?",
            arrayOf(bookId),
        )
    }

    // ==================== 安全版全书改译名与快照撤销 ====================

    private fun buildOriginalTermMatcher(term: String): (String) -> Boolean {
        val cleanTerm = term.trim()
        if (cleanTerm.isEmpty()) return { false }
        val isAsciiWord = cleanTerm.all { it.code < 128 } && cleanTerm.any { it.isLetter() }
        if (isAsciiWord) {
            val regex = Regex(
                """(?<![A-Za-z0-9_])${Regex.escape(cleanTerm)}(?:'s|’s|s|es|ed|ing)?(?![A-Za-z0-9_])""",
                RegexOption.IGNORE_CASE,
            )
            return { text -> text.isNotEmpty() && regex.containsMatchIn(text) }
        }
        return { text -> text.isNotEmpty() && text.contains(cleanTerm, ignoreCase = true) }
    }

    fun matchesOriginalTerm(text: String, term: String): Boolean =
        buildOriginalTermMatcher(term)(text)

    private fun buildRenameSnippet(translation: String, oldText: String, newText: String): String {
        val pos = translation.indexOf(oldText)
        if (pos < 0) return ""
        val start = (pos - 14).coerceAtLeast(0)
        val end = (pos + oldText.length + 14).coerceAtMost(translation.length)
        val lead = if (start > 0) "…" else ""
        val tail = if (end < translation.length) "…" else ""
        val beforeSeg = translation.substring(start, end).replace('\n', ' ')
        val afterSeg = beforeSeg.replace(oldText, newText)
        return "$lead$beforeSeg$tail → $lead$afterSeg$tail"
    }

    fun previewSafeRenameInBook(
        bookId: String,
        original: String,
        oldText: String,
        newText: String,
    ): RenamePreview {
        val cleanOrig = original.trim()
        if (cleanOrig.isEmpty() || oldText.isBlank() || newText.isBlank() || oldText == newText) {
            return RenamePreview(
                bookId = bookId,
                original = cleanOrig,
                oldTranslation = oldText,
                newTranslation = newText,
                matchedBlockCount = 0,
                matchedChapterTitleCount = 0,
                worldviewMatched = false,
                skippedNonOriginalCount = 0,
                sampleSnippets = emptyList(),
            )
        }
        val matcher = buildOriginalTermMatcher(cleanOrig)
        val db = readableDatabase
        var matchedBlockCount = 0
        var skippedNonOriginalCount = 0
        val samples = mutableListOf<String>()

        db.rawQuery(
            "SELECT original, translation FROM $T_BLOCKS WHERE book_id = ? AND block_type = 'TEXT' AND translation IS NOT NULL",
            arrayOf(bookId),
        ).use { c ->
            while (c.moveToNext()) {
                val trans = c.getString(1) ?: continue
                if (!trans.contains(oldText)) continue
                val orig = c.getString(0) ?: ""
                if (matcher(orig)) {
                    matchedBlockCount++
                    if (samples.size < 3) {
                        val snippet = buildRenameSnippet(trans, oldText, newText)
                        if (snippet.isNotEmpty()) samples.add(snippet)
                    }
                } else {
                    skippedNonOriginalCount++
                }
            }
        }

        var matchedChapterTitleCount = 0
        db.rawQuery(
            "SELECT title_original, title_zh FROM $T_CHAPTERS WHERE book_id = ? AND title_zh IS NOT NULL",
            arrayOf(bookId),
        ).use { c ->
            while (c.moveToNext()) {
                val titleZh = c.getString(1) ?: continue
                if (!titleZh.contains(oldText)) continue
                val titleOrig = c.getString(0) ?: ""
                if (matcher(titleOrig)) {
                    matchedChapterTitleCount++
                }
            }
        }

        var worldviewMatched = false
        db.rawQuery(
            "SELECT worldview_note FROM $T_BOOKS WHERE id = ? LIMIT 1",
            arrayOf(bookId),
        ).use { c ->
            if (c.moveToFirst()) {
                worldviewMatched = c.getString(0)?.contains(oldText) == true
            }
        }

        return RenamePreview(
            bookId = bookId,
            original = cleanOrig,
            oldTranslation = oldText,
            newTranslation = newText,
            matchedBlockCount = matchedBlockCount,
            matchedChapterTitleCount = matchedChapterTitleCount,
            worldviewMatched = worldviewMatched,
            skippedNonOriginalCount = skippedNonOriginalCount,
            sampleSnippets = samples,
        )
    }

    fun applySafeRenameInBook(
        bookId: String,
        original: String,
        oldText: String,
        newText: String,
    ): RenameApplyResult {
        val cleanOrig = original.trim()
        if (cleanOrig.isEmpty() || oldText.isBlank() || newText.isBlank() || oldText == newText) {
            return RenameApplyResult(
                undoId = null,
                replacedBlocks = 0,
                replacedTitles = 0,
                worldviewUpdated = false,
                skippedNonOriginalCount = 0,
            )
        }
        val matcher = buildOriginalTermMatcher(cleanOrig)
        val db = writableDatabase
        val blockUndos = mutableListOf<BlockUndoEntry>()
        val titleUndos = mutableListOf<ChapterTitleUndoEntry>()
        val webCacheUndos = mutableListOf<WebCacheUndoEntry>()
        var oldWorldview: String? = null
        var worldviewUpdated = false
        var skippedNonOriginalCount = 0

        db.beginTransaction()
        try {
            // 1. 扫描并替换正文安全段落
            val blockUpdates = mutableListOf<Triple<Int, Int, String>>()
            db.rawQuery(
                "SELECT chapter_index, block_index, original, translation FROM $T_BLOCKS WHERE book_id = ? AND block_type = 'TEXT' AND translation IS NOT NULL",
                arrayOf(bookId),
            ).use { c ->
                while (c.moveToNext()) {
                    val trans = c.getString(3) ?: continue
                    if (!trans.contains(oldText)) continue
                    val orig = c.getString(2) ?: ""
                    if (matcher(orig)) {
                        val chIdx = c.getInt(0)
                        val blkIdx = c.getInt(1)
                        blockUndos.add(BlockUndoEntry(chIdx, blkIdx, trans))
                        blockUpdates.add(Triple(chIdx, blkIdx, trans.replace(oldText, newText)))
                    } else {
                        skippedNonOriginalCount++
                    }
                }
            }
            for ((chIdx, blkIdx, updated) in blockUpdates) {
                db.update(
                    T_BLOCKS,
                    ContentValues().apply { put("translation", updated) },
                    "book_id = ? AND chapter_index = ? AND block_index = ?",
                    arrayOf(bookId, chIdx.toString(), blkIdx.toString()),
                )
            }

            // 2. 扫描并替换章节中文标题
            val titleUpdates = mutableListOf<Pair<Int, String>>()
            val chapterUrls = mutableSetOf<String>()
            db.rawQuery(
                "SELECT chapter_index, title_original, title_zh, url FROM $T_CHAPTERS WHERE book_id = ?",
                arrayOf(bookId),
            ).use { c ->
                while (c.moveToNext()) {
                    val rawUrl = c.getString(3)?.takeIf { it.isNotBlank() }
                    if (rawUrl != null) {
                        chapterUrls.add(rawUrl)
                        val cleaned = SiteRules.cleanUrl(rawUrl)
                        if (cleaned.isNotBlank()) chapterUrls.add(cleaned)
                    }
                    val titleZh = c.getString(2) ?: continue
                    if (!titleZh.contains(oldText)) continue
                    val titleOrig = c.getString(1) ?: ""
                    if (matcher(titleOrig)) {
                        val chIdx = c.getInt(0)
                        titleUndos.add(ChapterTitleUndoEntry(chIdx, titleZh))
                        titleUpdates.add(chIdx to titleZh.replace(oldText, newText))
                    }
                }
            }
            for ((chIdx, updatedTitle) in titleUpdates) {
                db.update(
                    T_CHAPTERS,
                    ContentValues().apply { put("title_zh", updatedTitle) },
                    "book_id = ? AND chapter_index = ?",
                    arrayOf(bookId, chIdx.toString()),
                )
            }

            // 3. 扫描并替换本书世界观设定集
            db.rawQuery(
                "SELECT worldview_note FROM $T_BOOKS WHERE id = ? LIMIT 1",
                arrayOf(bookId),
            ).use { c ->
                if (c.moveToFirst()) {
                    val wv = c.getString(0)
                    if (!wv.isNullOrEmpty() && wv.contains(oldText)) {
                        oldWorldview = wv
                        worldviewUpdated = true
                        db.update(
                            T_BOOKS,
                            ContentValues().apply { put("worldview_note", wv.replace(oldText, newText)) },
                            "id = ?",
                            arrayOf(bookId),
                        )
                    }
                }
            }

            // 4. 同步替换该书所属网页直译缓存（核对原文命中）
            if (chapterUrls.isNotEmpty()) {
                val webUpdates = mutableListOf<Triple<String, String, String>>()
                for (chunk in chapterUrls.chunked(400)) {
                    val placeholders = chunk.joinToString(",") { "?" }
                    db.rawQuery(
                        "SELECT url_key, orig_hash, original, translation FROM $T_WEB_CACHE WHERE url_key IN ($placeholders)",
                        chunk.toTypedArray(),
                    ).use { c ->
                        while (c.moveToNext()) {
                            val trans = c.getString(3) ?: continue
                            if (!trans.contains(oldText)) continue
                            val orig = c.getString(2) ?: ""
                            if (matcher(orig)) {
                                val urlKey = c.getString(0)
                                val origHash = c.getString(1)
                                webCacheUndos.add(WebCacheUndoEntry(urlKey, origHash, trans))
                                webUpdates.add(Triple(urlKey, origHash, trans.replace(oldText, newText)))
                            }
                        }
                    }
                }
                for ((urlKey, origHash, updated) in webUpdates) {
                    db.update(
                        T_WEB_CACHE,
                        ContentValues().apply { put("translation", updated) },
                        "url_key = ? AND orig_hash = ?",
                        arrayOf(urlKey, origHash),
                    )
                }
            }

            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }

        val hasAnyChange = blockUndos.isNotEmpty() || titleUndos.isNotEmpty() || worldviewUpdated || webCacheUndos.isNotEmpty()
        val undoId = if (hasAnyChange) {
            val id = UUID.randomUUID().toString()
            val snapshot = RenameUndoSnapshot(
                undoId = id,
                bookId = bookId,
                blocks = blockUndos,
                chapterTitles = titleUndos,
                oldWorldview = oldWorldview,
                worldviewChanged = worldviewUpdated,
                webCacheEntries = webCacheUndos,
            )
            synchronized(renameUndoLock) {
                renameUndoSnapshots[id] = snapshot
                renameUndoOrder.addLast(id)
                while (renameUndoOrder.size > 10) {
                    val oldest = renameUndoOrder.removeFirst()
                    renameUndoSnapshots.remove(oldest)
                }
            }
            notifyChanged(T_BLOCKS, T_CHAPTERS, T_BOOKS, T_WEB_CACHE)
            id
        } else {
            null
        }

        return RenameApplyResult(
            undoId = undoId,
            replacedBlocks = blockUndos.size,
            replacedTitles = titleUndos.size,
            worldviewUpdated = worldviewUpdated,
            skippedNonOriginalCount = skippedNonOriginalCount,
        )
    }

    fun undoSafeRename(undoId: String): Int {
        if (undoId.isBlank()) return 0
        val snapshot = synchronized(renameUndoLock) {
            renameUndoOrder.remove(undoId)
            renameUndoSnapshots.remove(undoId)
        } ?: return 0

        val db = writableDatabase
        var restored = 0
        db.beginTransaction()
        try {
            for (b in snapshot.blocks) {
                restored += db.update(
                    T_BLOCKS,
                    ContentValues().apply { put("translation", b.oldTranslation) },
                    "book_id = ? AND chapter_index = ? AND block_index = ?",
                    arrayOf(snapshot.bookId, b.chapterIndex.toString(), b.blockIndex.toString()),
                )
            }
            for (t in snapshot.chapterTitles) {
                restored += db.update(
                    T_CHAPTERS,
                    ContentValues().apply { put("title_zh", t.oldTitleZh) },
                    "book_id = ? AND chapter_index = ?",
                    arrayOf(snapshot.bookId, t.chapterIndex.toString()),
                )
            }
            if (snapshot.worldviewChanged) {
                restored += db.update(
                    T_BOOKS,
                    ContentValues().apply {
                        if (snapshot.oldWorldview != null) put("worldview_note", snapshot.oldWorldview) else putNull("worldview_note")
                    },
                    "id = ?",
                    arrayOf(snapshot.bookId),
                )
            }
            for (w in snapshot.webCacheEntries) {
                restored += db.update(
                    T_WEB_CACHE,
                    ContentValues().apply { put("translation", w.oldTranslation) },
                    "url_key = ? AND orig_hash = ?",
                    arrayOf(w.urlKey, w.origHash),
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        notifyChanged(T_BLOCKS, T_CHAPTERS, T_BOOKS, T_WEB_CACHE)
        return restored
    }

    fun replaceTranslationTextInBook(bookId: String, oldText: String, newText: String): Int {
        if (oldText.isBlank() || oldText == newText) return 0
        val db = writableDatabase
        var updatedBlocks = 0
        var updatedWebCache = 0
        db.beginTransaction()
        try {
            val targets = mutableListOf<Triple<Int, Int, String>>()
            db.rawQuery(
                "SELECT chapter_index, block_index, translation FROM $T_BLOCKS WHERE book_id = ? AND block_type = 'TEXT' AND translation IS NOT NULL",
                arrayOf(bookId),
            ).use { c ->
                while (c.moveToNext()) {
                    val trans = c.getString(2) ?: continue
                    if (trans.contains(oldText)) {
                        targets.add(Triple(c.getInt(0), c.getInt(1), trans.replace(oldText, newText)))
                    }
                }
            }
            for ((chIdx, blkIdx, updated) in targets) {
                db.update(
                    T_BLOCKS,
                    ContentValues().apply { put("translation", updated) },
                    "book_id = ? AND chapter_index = ? AND block_index = ?",
                    arrayOf(bookId, chIdx.toString(), blkIdx.toString()),
                )
            }
            updatedBlocks = targets.size

            // 同步替换该书所属网页直译缓存表中的旧译名（避免未转义 LIKE 漏洞）
            val chapterUrls = mutableSetOf<String>()
            db.rawQuery("SELECT url FROM $T_CHAPTERS WHERE book_id = ?", arrayOf(bookId)).use { c ->
                while (c.moveToNext()) {
                    val rawUrl = c.getString(0)?.takeIf { it.isNotBlank() } ?: continue
                    chapterUrls.add(rawUrl)
                    val cleaned = SiteRules.cleanUrl(rawUrl)
                    if (cleaned.isNotBlank()) chapterUrls.add(cleaned)
                }
            }
            if (chapterUrls.isNotEmpty()) {
                val webTargets = mutableListOf<Triple<String, String, String>>()
                for (chunk in chapterUrls.chunked(400)) {
                    val placeholders = chunk.joinToString(",") { "?" }
                    db.rawQuery(
                        "SELECT url_key, orig_hash, translation FROM $T_WEB_CACHE WHERE url_key IN ($placeholders)",
                        chunk.toTypedArray(),
                    ).use { c ->
                        while (c.moveToNext()) {
                            val trans = c.getString(2) ?: continue
                            if (trans.contains(oldText)) {
                                webTargets.add(Triple(c.getString(0), c.getString(1), trans.replace(oldText, newText)))
                            }
                        }
                    }
                }
                for ((urlKey, origHash, updated) in webTargets) {
                    db.update(
                        T_WEB_CACHE,
                        ContentValues().apply { put("translation", updated) },
                        "url_key = ? AND orig_hash = ?",
                        arrayOf(urlKey, origHash),
                    )
                }
                updatedWebCache = webTargets.size
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        if (updatedBlocks > 0 || updatedWebCache > 0) {
            notifyChanged(T_BLOCKS, T_WEB_CACHE)
        }
        return updatedBlocks
    }

    // ==================== 站点 AI 修复补丁 ====================

    fun getSitePatch(hostname: String): SitePatchRecord? {
        val key = hostname.lowercase()
        readableDatabase.rawQuery(
            "SELECT hostname, rule_json, reason, updated_at, prev_rule_json FROM $T_PATCHES WHERE hostname = ? LIMIT 1",
            arrayOf(key),
        ).use { c ->
            if (!c.moveToFirst()) return null
            return SitePatchRecord(
                hostname = c.getString(0),
                ruleJson = c.getString(1),
                reason = c.getString(2),
                updatedAt = c.getLong(3),
                prevRuleJson = c.getString(4),
            )
        }
    }

    fun listSitePatches(): List<SitePatchRecord> {
        val out = mutableListOf<SitePatchRecord>()
        readableDatabase.rawQuery(
            "SELECT hostname, rule_json, reason, updated_at, prev_rule_json FROM $T_PATCHES",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    SitePatchRecord(
                        hostname = c.getString(0),
                        ruleJson = c.getString(1),
                        reason = c.getString(2),
                        updatedAt = c.getLong(3),
                        prevRuleJson = c.getString(4),
                    ),
                )
            }
        }
        return out
    }

    fun upsertSitePatch(patch: SitePatchRecord) {
        val key = patch.hostname.lowercase()
        val db = writableDatabase
        db.beginTransaction()
        try {
            var existingRuleJson: String? = null
            var existingPrevRuleJson: String? = null
            db.rawQuery(
                "SELECT rule_json, prev_rule_json FROM $T_PATCHES WHERE hostname = ? LIMIT 1",
                arrayOf(key),
            ).use { c ->
                if (c.moveToFirst()) {
                    existingRuleJson = c.getString(0)
                    existingPrevRuleJson = c.getString(1)
                }
            }
            val resolvedPrev = when {
                patch.prevRuleJson != null -> patch.prevRuleJson
                !existingRuleJson.isNullOrBlank() && existingRuleJson != patch.ruleJson -> existingRuleJson
                else -> existingPrevRuleJson
            }
            db.insertWithOnConflict(
                T_PATCHES,
                null,
                ContentValues().apply {
                    put("hostname", key)
                    put("rule_json", patch.ruleJson)
                    put("reason", patch.reason)
                    put("updated_at", patch.updatedAt)
                    if (resolvedPrev != null) put("prev_rule_json", resolvedPrev) else putNull("prev_rule_json")
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        notifyChanged(T_PATCHES)
    }

    fun rollbackSitePatch(hostname: String): SitePatchRecord? {
        val key = hostname.lowercase()
        val db = writableDatabase
        var restored: SitePatchRecord? = null
        db.beginTransaction()
        try {
            var prevRuleJson: String? = null
            db.rawQuery(
                "SELECT prev_rule_json FROM $T_PATCHES WHERE hostname = ? LIMIT 1",
                arrayOf(key),
            ).use { c ->
                if (c.moveToFirst()) {
                    prevRuleJson = c.getString(0)
                }
            }
            val targetRule = prevRuleJson?.takeIf { it.isNotBlank() }
            if (targetRule != null) {
                val now = System.currentTimeMillis()
                val reason = "已回滚上一版规则"
                db.update(
                    T_PATCHES,
                    ContentValues().apply {
                        put("rule_json", targetRule)
                        putNull("prev_rule_json")
                        put("reason", reason)
                        put("updated_at", now)
                    },
                    "hostname = ?",
                    arrayOf(key),
                )
                restored = SitePatchRecord(
                    hostname = key,
                    ruleJson = targetRule,
                    reason = reason,
                    updatedAt = now,
                    prevRuleJson = null,
                )
            } else {
                db.delete(T_PATCHES, "hostname = ?", arrayOf(key))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        notifyChanged(T_PATCHES)
        return restored
    }

    fun deleteSitePatch(hostname: String) {
        writableDatabase.delete(T_PATCHES, "hostname = ?", arrayOf(hostname.lowercase()))
        notifyChanged(T_PATCHES)
    }

    // ==================== 原网页直译持久缓存 & 未入书架缓存清理 ====================

    private fun hashText(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.trim().toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    private fun maybePruneWebCache(db: SQLiteDatabase, addedCount: Int) {
        if (addedCount <= 0) return
        var shouldPrune = false
        while (true) {
            val prev = webCacheWriteCounter.get()
            val next = prev + addedCount
            if (next >= 50) {
                if (webCacheWriteCounter.compareAndSet(prev, next % 50)) {
                    shouldPrune = true
                    break
                }
            } else {
                if (webCacheWriteCounter.compareAndSet(prev, next)) {
                    break
                }
            }
        }
        if (!shouldPrune) return
        // 控制直译缓存上限，避免长期浏览无限膨胀
        db.rawQuery("SELECT COUNT(*) FROM $T_WEB_CACHE", null).use { c ->
            if (c.moveToFirst() && c.getInt(0) > 25_000) {
                db.execSQL(
                    "DELETE FROM $T_WEB_CACHE WHERE rowid IN (SELECT rowid FROM $T_WEB_CACHE ORDER BY updated_at ASC LIMIT 2000)",
                )
            }
        }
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
        maybePruneWebCache(db, 1)
        notifyChanged(T_WEB_CACHE)
    }

    fun saveWebInlineTranslationsBatch(urlKey: String, items: List<WebInlineCacheItem>) {
        if (items.isEmpty()) return
        val db = writableDatabase
        var savedCount = 0
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            for (item in items) {
                val cleanOrig = item.original.trim()
                val cleanTrans = item.translation.trim()
                if (cleanOrig.isEmpty() || cleanTrans.isEmpty()) continue
                db.insertWithOnConflict(
                    T_WEB_CACHE,
                    null,
                    ContentValues().apply {
                        put("url_key", urlKey)
                        put("orig_hash", hashText(cleanOrig))
                        put("original", cleanOrig)
                        put("translation", cleanTrans)
                        if (item.modelName != null) put("model_name", item.modelName) else putNull("model_name")
                        put("via_backup", if (item.viaBackup) 1 else 0)
                        put("updated_at", now)
                    },
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
                savedCount++
            }
            if (savedCount > 0) {
                maybePruneWebCache(db, savedCount)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        if (savedCount > 0) {
            notifyChanged(T_WEB_CACHE)
        }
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
                put("next_pos", record.nextPos)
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
        nextPos: Int? = null,
    ) {
        writableDatabase.update(
            T_BATCH,
            ContentValues().apply {
                put("done_chapters", doneChapters)
                put("failed_chapters", failedChapters)
                if (nextPos != null) put("next_pos", nextPos)
                if (currentTitle != null) put("current_chapter_title", currentTitle) else putNull("current_chapter_title")
                put("status", status.name)
            },
            "id = ?",
            arrayOf(jobId),
        )
        notifyChanged(T_BATCH)
    }

    fun updateBatchJobProgressIfRunning(
        jobId: String,
        doneChapters: Int,
        failedChapters: Int,
        nextPos: Int,
        currentTitle: String?,
        status: BatchStatus,
    ): Boolean {
        val cv = ContentValues().apply {
            put("done_chapters", doneChapters)
            put("failed_chapters", failedChapters)
            put("next_pos", nextPos)
            if (currentTitle != null) put("current_chapter_title", currentTitle) else putNull("current_chapter_title")
            put("status", status.name)
        }
        val rows = writableDatabase.update(
            T_BATCH,
            cv,
            "id = ? AND status = ?",
            arrayOf(jobId, BatchStatus.RUNNING.name),
        )
        if (rows > 0) {
            notifyChanged(T_BATCH)
            return true
        }
        return false
    }

    fun deleteBatchJob(jobId: String) {
        writableDatabase.delete(T_BATCH, "id = ?", arrayOf(jobId))
        notifyChanged(T_BATCH)
    }

    // ==================== 字数与费用账单 ====================

    private fun getOrInitUsageSinceMillis(db: SQLiteDatabase, now: Long = System.currentTimeMillis()): Long {
        db.rawQuery(
            "SELECT meta_val FROM $T_META WHERE meta_key = ? LIMIT 1",
            arrayOf(META_USAGE_SINCE_MS),
        ).use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.toLongOrNull()?.takeIf { it > 0L }?.let { return it }
            }
        }
        db.insertWithOnConflict(
            T_META,
            null,
            ContentValues().apply {
                put("meta_key", META_USAGE_SINCE_MS)
                put("meta_val", now.toString())
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
        return now
    }

    fun recordUsage(
        bookId: String,
        sourceChars: Long,
        translatedChars: Long,
        inputTokens: Long,
        outputTokens: Long,
        costCny: Double,
    ) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            getOrInitUsageSinceMillis(db)
            val bookTitle = if (bookId == WEB_INLINE_USAGE_ID) {
                "逛书网页直译"
            } else {
                var title: String? = null
                db.rawQuery(
                    "SELECT * FROM $T_BOOKS WHERE id = ? LIMIT 1",
                    arrayOf(bookId),
                ).use { c ->
                    if (c.moveToFirst()) {
                        val book = c.readBook()
                        title = if (book.isPrivate) PRIVATE_BOOK_USAGE_TITLE else book.displayTitle
                    }
                }
                title ?: "未命名书籍"
            }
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
        var persistedSinceMs: Long? = null
        val rdb = readableDatabase
        rdb.rawQuery(
            "SELECT meta_val FROM $T_META WHERE meta_key = ? LIMIT 1",
            arrayOf(META_USAGE_SINCE_MS),
        ).use { c ->
            if (c.moveToFirst()) {
                persistedSinceMs = c.getString(0)?.toLongOrNull()?.takeIf { it > 0L }
            }
        }
        rdb.rawQuery(
            """
            SELECT u.book_id, u.book_title, u.source_chars, u.translated_chars, u.input_tokens, u.output_tokens, u.cost_cny, COALESCE(b.is_private, 0)
            FROM $T_USAGE u
            LEFT JOIN $T_BOOKS b ON b.id = u.book_id
            ORDER BY u.translated_chars DESC
            """.trimIndent(),
            null,
        ).use { c ->
            while (c.moveToNext()) {
                val bId = c.getString(0)
                val rawTitle = c.getString(1)
                val bSrc = c.getLong(2)
                val bDst = c.getLong(3)
                val bIn = c.getLong(4)
                val bOut = c.getLong(5)
                val bCost = c.getDouble(6)
                val isPrivate = c.getInt(7) == 1
                val displayTitle = if (isPrivate) PRIVATE_BOOK_USAGE_TITLE else rawTitle
                src += bSrc
                dst += bDst
                inTok += bIn
                outTok += bOut
                cost += bCost
                perBook.add(BookUsage(bId, displayTitle, bDst, bCost))
            }
        }
        val sinceMillis = persistedSinceMs ?: run {
            val wdb = writableDatabase
            wdb.beginTransaction()
            try {
                val initialized = getOrInitUsageSinceMillis(wdb)
                wdb.setTransactionSuccessful()
                initialized
            } finally {
                wdb.endTransaction()
            }
        }
        return UsageStats(
            sourceChars = src,
            translatedChars = dst,
            inputTokens = inTok,
            outputTokens = outTok,
            estimatedCostCny = cost,
            perBook = perBook,
            sinceMillis = sinceMillis,
        )
    }

    fun resetUsageStats() {
        val db = writableDatabase
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            db.delete(T_USAGE, null, null)
            db.insertWithOnConflict(
                T_META,
                null,
                ContentValues().apply {
                    put("meta_key", META_USAGE_SINCE_MS)
                    put("meta_val", now.toString())
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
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
        val nextPosIdx = getColumnIndex("next_pos")
        val nextPos = if (nextPosIdx >= 0) getInt(nextPosIdx) else (job.doneChapters + job.failedChapters)
        return BatchJobRecord(
            job = job,
            chapterIndices = getString(getColumnIndexOrThrow("indices_json")).parseIntList(),
            skipTranslated = getInt(getColumnIndexOrThrow("skip_translated")) == 1,
            nextPos = nextPos,
        )
    }

    /**
     * 全书全文检索：同时在已缓存章节的译文与外文原文中按关键字匹配，按章节与段落正序返回带上下文摘录的结果。
     */
    fun searchBlocksInBook(bookId: String, query: String, limit: Int = 80): List<BookSearchHit> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val pattern = "%${escapeSqlLike(trimmed)}%"
        val safeLimit = limit.coerceIn(1, 200)
        val db = readableDatabase
        val hits = mutableListOf<BookSearchHit>()
        db.rawQuery(
            """
            SELECT b.chapter_index, b.block_index, b.original, b.translation,
                   COALESCE(NULLIF(c.title_zh, ''), c.title_original) AS ch_title
            FROM $T_BLOCKS b
            JOIN $T_CHAPTERS c ON b.book_id = c.book_id AND b.chapter_index = c.chapter_index
            WHERE b.book_id = ? AND b.block_type = 'TEXT'
              AND (b.translation LIKE ? ESCAPE '\' OR b.original LIKE ? ESCAPE '\')
            ORDER BY b.chapter_index ASC, b.block_index ASC
            LIMIT ?
            """.trimIndent(),
            arrayOf(bookId, pattern, pattern, safeLimit.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                val chIdx = c.getInt(0)
                val blkIdx = c.getInt(1)
                val orig = c.getString(2).orEmpty()
                val trans = c.getString(3).orEmpty()
                val chTitle = c.getString(4)?.takeIf { it.isNotBlank() } ?: "第 ${chIdx + 1} 章"
                val matchedTrans = trans.isNotBlank() && trans.contains(trimmed, ignoreCase = true)
                val sourceText = if (matchedTrans) trans else orig
                hits.add(
                    BookSearchHit(
                        bookId = bookId,
                        chapterIndex = chIdx,
                        chapterTitle = chTitle,
                        paragraphIndex = blkIdx,
                        snippet = buildSearchSnippet(sourceText, trimmed),
                        matchedInTranslation = matchedTrans,
                    ),
                )
            }
        }
        return hits
    }
}
