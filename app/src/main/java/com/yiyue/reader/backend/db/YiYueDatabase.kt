package com.yiyue.reader.backend.db

import android.content.Context
import android.util.JsonWriter
import com.yiyue.reader.backend.db.room.AppMetaEntity
import com.yiyue.reader.backend.db.room.AppSupportDao
import com.yiyue.reader.backend.db.room.BatchJobEntity
import com.yiyue.reader.backend.db.room.BlockEntity
import com.yiyue.reader.backend.db.room.BookChapterDao
import com.yiyue.reader.backend.db.room.BookEntity
import com.yiyue.reader.backend.db.room.BookmarkEntity
import com.yiyue.reader.backend.db.room.ChapterEntity
import com.yiyue.reader.backend.db.room.ChapterPreReadEntity
import com.yiyue.reader.backend.db.room.GlossaryDao
import com.yiyue.reader.backend.db.room.GlossaryEntity
import com.yiyue.reader.backend.db.room.SafeRenameStore
import com.yiyue.reader.backend.db.room.SitePatchEntity
import com.yiyue.reader.backend.db.room.TagEntity
import com.yiyue.reader.backend.db.room.UsageStatsEntity
import com.yiyue.reader.backend.db.room.WebInlineCacheEntity
import com.yiyue.reader.backend.db.room.YiYueRoomDatabase
import com.yiyue.reader.backend.extractor.SiteRules
import com.yiyue.reader.backend.net.YiYueCrashLogger
import com.yiyue.reader.domain.contract.AppContainer
import com.yiyue.reader.domain.model.BatchJob
import com.yiyue.reader.domain.model.BatchStatus
import com.yiyue.reader.domain.model.Book
import com.yiyue.reader.domain.model.BookSearchHit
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
import com.yiyue.reader.domain.model.UsageStats
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.shareIn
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
    val kind: String,
    val translatedBy: String?,
    val viaBackup: Boolean,
    val manuallyEdited: Boolean,
    val imageUrl: String?,
    val imageCaption: String?,
)

/**
 * 《译阅》Room 持久化外观层：
 * 底层完全由 AndroidX Room（[YiYueRoomDatabase] + 3 个编译期 SQL 校验 DAO + v1..v8 无损迁移器）驱动，
 * 使用 Room [androidx.room.InvalidationTracker] 推送响应式变更流，消除全部手写 SQLiteOpenHelper / Cursor / ContentValues 样板代码。
 */
class YiYueDatabase(
    private val roomDb: YiYueRoomDatabase,
) {
    constructor(context: Context) : this(YiYueRoomDatabase.create(context))

    private val bookChapterDao: BookChapterDao get() = roomDb.bookChapterDao()
    private val glossaryDao: GlossaryDao get() = roomDb.glossaryDao()
    private val appSupportDao: AppSupportDao get() = roomDb.appSupportDao()
    private val safeRenameStore = SafeRenameStore(roomDb)
    private val webCacheWriteCounter = AtomicInteger(0)

    /**
     * 全局共享的单例 Room 表变更广播流：
     * 避免每个 Compose 订阅或界面重组反复注册/销毁 SQLite TEMP TRIGGER，消除并发启动与快速取消时的 Room 2.8 竞态。
     */
    private val sharedTableInvalidations: SharedFlow<Set<String>> by lazy {
        roomDb.invalidationTracker
            .createFlow(*ALL_OBSERVED_TABLES, emitInitialState = true)
            .catch { err ->
                if (err is CancellationException) throw err
                YiYueCrashLogger.logWarning("YiYueDatabase", "Room 表变更监听异常", err)
            }
            .flowOn(Dispatchers.IO)
            .shareIn(
                scope = AppContainer.appScope,
                started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 1_500L),
                replay = 0,
            )
    }

    companion object {
        const val DB_NAME = YiYueRoomDatabase.DB_NAME
        const val DB_VERSION = 9

        const val T_BOOKS = "books"
        const val T_CHAPTERS = "chapters"
        const val T_BLOCKS = "blocks"
        const val T_TAGS = "tags"
        const val T_GLOSSARY = "glossary"
        const val T_PATCHES = "site_patches"
        const val T_BOOKMARKS = "bookmarks"
        const val T_BATCH = "batch_jobs"
        const val T_USAGE = "usage_stats"
        const val T_WEB_CACHE = "web_inline_cache"
        const val T_PREREAD = "chapter_preread"
        const val T_META = "app_meta"

        private val ALL_OBSERVED_TABLES = arrayOf(
            T_BOOKS,
            T_CHAPTERS,
            T_BLOCKS,
            T_TAGS,
            T_GLOSSARY,
            T_PATCHES,
            T_BOOKMARKS,
            T_BATCH,
            T_USAGE,
            T_WEB_CACHE,
            T_PREREAD,
            T_META,
        )

        const val WEB_INLINE_USAGE_ID = "__web_inline__"
        private const val PRIVATE_BOOK_USAGE_TITLE = "私密书架藏书（已隐身）"
        private const val META_USAGE_SINCE_MS = "usage_since_millis"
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

    /**
     * 将大批量导入/备份恢复包裹在单一 Room 事务中执行；
     * 任一异常自动整库回滚，提交后 Room InvalidationTracker 一次性触发界面刷新。
     */
    fun runInBatchTransaction(block: () -> Unit) {
        roomDb.runInTransaction(block)
    }

    /**
     * 基于单一共享 Room InvalidationTracker 广播流的响应式数据查询：
     * - 首次订阅立即在 IO 线程返回首屏数据，不被触发器同步阻塞；
     * - 后续仅监听目标表（含章节级术语 / 账单起始时间对应的 app_meta）变更，防抖去重推送。
     */
    fun <T> observe(
        vararg tables: String,
        debounceMs: Long = 0L,
        query: (YiYueDatabase) -> T,
    ): Flow<T> {
        val watchSet = buildSet {
            addAll(tables)
            if (T_GLOSSARY in tables || T_USAGE in tables) {
                add(T_META)
            }
        }
        return flow {
            emit(query(this@YiYueDatabase))
            sharedTableInvalidations
                .filter { changed -> changed.any { it in watchSet } }
                .conflate()
                .collect {
                    if (debounceMs > 0L) {
                        delay(debounceMs)
                    }
                    emit(query(this@YiYueDatabase))
                }
        }
            .distinctUntilChanged()
            .flowOn(Dispatchers.IO)
    }

    // ==================== 书籍 ====================

    fun listBooks(): List<Book> = bookChapterDao.listBooks().map { it.toDomain() }

    fun getBook(bookId: String): Book? = bookChapterDao.getBook(bookId)?.toDomain()

    fun findBookBySourceUrl(sourceUrl: String): Book? {
        val (trimmed, withSlash, encodedAt) = urlVariants(sourceUrl)
        return bookChapterDao.findBookBySourceUrlVariants(sourceUrl, trimmed, withSlash, encodedAt)?.toDomain()
    }

    fun findBookByChapterUrl(chapterUrl: String): Pair<Book, Int>? {
        val (trimmed, withSlash, encodedAt) = urlVariants(chapterUrl)
        val ref = bookChapterDao.findChapterByUrlVariants(chapterUrl, trimmed, withSlash, encodedAt) ?: return null
        val book = getBook(ref.bookId) ?: return null
        return book to ref.chapterIndex
    }

    fun upsertBook(book: Book) {
        roomDb.runInTransaction {
            val existingId = bookChapterDao.findBookIdById(book.id) ?: run {
                val (trimmed, withSlash, encodedAt) = urlVariants(book.sourceUrl)
                bookChapterDao.findBookBySourceUrlVariants(book.sourceUrl, trimmed, withSlash, encodedAt)?.id
            }
            if (existingId != null) {
                bookChapterDao.updateBook(BookEntity.fromDomain(book, idOverride = existingId))
            } else {
                bookChapterDao.insertBookIgnore(BookEntity.fromDomain(book))
            }
        }
    }

    /**
     * 备份恢复 / WebDAV 同步专用无损合并书籍：
     * 绝不使用 REPLACE（避免 ON DELETE CASCADE 清空章节与译文）；按 lastReadAt 保留更新的阅读进度。
     */
    fun mergeBookFromBackup(book: Book): String {
        var resolvedId = book.id
        roomDb.runInTransaction {
            val existing = bookChapterDao.getBook(book.id) ?: run {
                val (trimmed, withSlash, encodedAt) = urlVariants(book.sourceUrl)
                bookChapterDao.findBookBySourceUrlVariants(book.sourceUrl, trimmed, withSlash, encodedAt)
            }
            if (existing != null) {
                resolvedId = existing.id
                val found = existing.toDomain()
                val newerRead = book.lastReadAt > found.lastReadAt
                val mergedTitleZh = found.titleZh?.takeIf { it.isNotBlank() } ?: book.titleZh
                val mergedTitleOrig = if (found.titleOriginal.isBlank() && book.titleOriginal.isNotBlank()) {
                    book.titleOriginal
                } else {
                    found.titleOriginal
                }
                val mergedAuthor = if (found.author.isBlank() && book.author.isNotBlank()) book.author else found.author
                val mergedTags = (found.tags + book.tags).distinct()
                val mergedWv = found.worldviewNote?.takeIf { it.isNotBlank() } ?: book.worldviewNote
                val updated = existing.copy(
                    titleZh = mergedTitleZh,
                    titleOriginal = mergedTitleOrig,
                    author = mergedAuthor,
                    tagsJson = mergedTags.toJsonArrayString(),
                    isPrivate = if (found.isPrivate || book.isPrivate) 1 else 0,
                    inShelf = if (found.inShelf || book.inShelf) 1 else 0,
                    worldviewNote = mergedWv?.takeIf { it.isNotBlank() },
                    readingChapterIndex = if (newerRead) book.readingChapterIndex else existing.readingChapterIndex,
                    readingParagraphIndex = if (newerRead) book.readingParagraphIndex else existing.readingParagraphIndex,
                    readingScrollOffset = if (newerRead) book.readingScrollOffset else existing.readingScrollOffset,
                    readingChapterTitle = if (newerRead && book.readingChapterTitle != null) {
                        book.readingChapterTitle
                    } else {
                        existing.readingChapterTitle
                    },
                    lastReadAt = if (newerRead) book.lastReadAt else existing.lastReadAt,
                )
                bookChapterDao.updateBook(updated)
            } else {
                bookChapterDao.insertBookIgnore(
                    BookEntity.fromDomain(
                        book.copy(hasFreshTranslatedUpdate = false, newChapterCount = 0),
                    ),
                )
            }
        }
        return resolvedId
    }

    /**
     * 按章流式导出单本书的全部章节与段落至 JsonWriter（字段与 yiyue_backup_v2 100% 兼容，低峰值内存）。
     */
    fun streamBookChaptersJson(bookId: String, writer: JsonWriter): Int {
        val chapters = bookChapterDao.listChapterEntities(bookId)
        writer.beginArray()
        for (ch in chapters) {
            writer.beginObject()
            writer.name("index").value(ch.chapterIndex.toLong())
            writer.name("titleOriginal").value(ch.titleOriginal)
            if (!ch.titleZh.isNullOrBlank()) {
                writer.name("titleZh").value(ch.titleZh)
            }
            writer.name("url").value(ch.url)
            if (ch.choicesJson.isNotEmpty() && ch.choicesJson != "[]") {
                writer.name("choicesJson").value(ch.choicesJson)
            }
            val fetched = ch.fetched == 1
            writer.name("fetched").value(fetched)
            if (fetched) {
                val blocks = bookChapterDao.listBlocksForChapter(bookId, ch.chapterIndex)
                if (blocks.isNotEmpty()) {
                    writer.name("blocks")
                    writer.beginArray()
                    for (b in blocks) {
                        writer.beginObject()
                        writer.name("i").value(b.blockIndex.toLong())
                        writer.name("t").value(b.blockType)
                        if (b.original.isNotEmpty()) writer.name("o").value(b.original)
                        if (!b.translation.isNullOrEmpty()) writer.name("zh").value(b.translation)
                        if (b.textKind.isNotEmpty() && b.textKind != "BODY") writer.name("k").value(b.textKind)
                        if (!b.translatedBy.isNullOrEmpty()) writer.name("by").value(b.translatedBy)
                        if (b.viaBackup == 1) writer.name("bk").value(true)
                        if (b.manuallyEdited == 1) writer.name("ed").value(true)
                        if (!b.imageUrl.isNullOrEmpty()) writer.name("iu").value(b.imageUrl)
                        if (!b.imageCaption.isNullOrEmpty()) writer.name("ic").value(b.imageCaption)
                        writer.endObject()
                    }
                    writer.endArray()
                }
            }
            writer.endObject()
        }
        writer.endArray()
        return chapters.size
    }

    /**
     * 无损合并单章备份/云同步数据：严格校验原文匹配，保留本地已有译文并补齐缺失译文。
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
        roomDb.runInTransaction {
            val local = bookChapterDao.getChapter(bookId, chapterIndex)
            if (local == null) {
                bookChapterDao.upsertChapter(
                    ChapterEntity(
                        bookId = bookId,
                        chapterIndex = chapterIndex,
                        titleOriginal = titleOrig,
                        titleZh = titleZh?.takeIf { it.isNotBlank() },
                        url = url,
                        choicesJson = choicesJson.ifBlank { "[]" },
                        fetched = if (backupFetched && blocks.isNotEmpty()) 1 else 0,
                    ),
                )
                insertBackupBlockRecords(bookId, chapterIndex, blocks)
            } else {
                val localFetched = local.fetched == 1
                val updatedTitleZh = if (local.titleZh.isNullOrBlank() && !titleZh.isNullOrBlank()) titleZh else local.titleZh
                val updatedChoices = if (choicesJson.isNotBlank() && choicesJson != "[]") choicesJson else local.choicesJson
                val updatedFetched = if (!localFetched && backupFetched && blocks.isNotEmpty()) 1 else local.fetched
                if (updatedTitleZh != local.titleZh || updatedChoices != local.choicesJson || updatedFetched != local.fetched) {
                    bookChapterDao.upsertChapter(
                        local.copy(
                            titleZh = updatedTitleZh,
                            choicesJson = updatedChoices,
                            fetched = updatedFetched,
                        ),
                    )
                }

                if (!localFetched && blocks.isNotEmpty()) {
                    bookChapterDao.deleteBlocksForChapter(bookId, chapterIndex)
                    insertBackupBlockRecords(bookId, chapterIndex, blocks)
                } else if (localFetched && blocks.isNotEmpty()) {
                    val untranslatedByIdx = mutableMapOf<Int, String>()
                    val untranslatedIdxByOrig = mutableMapOf<String, ArrayDeque<Int>>()
                    for (row in bookChapterDao.listUntranslatedBlocksForChapter(bookId, chapterIndex)) {
                        val origTrim = row.original.trim()
                        untranslatedByIdx[row.blockIndex] = origTrim
                        if (origTrim.isNotEmpty()) {
                            untranslatedIdxByOrig.getOrPut(origTrim) { ArrayDeque() }.addLast(row.blockIndex)
                        }
                    }

                    if (untranslatedByIdx.isNotEmpty()) {
                        val fallbackByOrig = mutableListOf<BackupBlockRecord>()
                        for (b in blocks) {
                            if (b.type != "TEXT") continue
                            val zh = b.translation?.takeIf { it.isNotBlank() } ?: continue
                            val backupOrigTrim = (b.original ?: "").trim()
                            val localOrigTrim = untranslatedByIdx[b.index]
                            if (localOrigTrim != null && (localOrigTrim.isEmpty() || localOrigTrim == backupOrigTrim)) {
                                bookChapterDao.saveParagraphTranslation(
                                    bookId = bookId,
                                    chapterIndex = chapterIndex,
                                    blockIndex = b.index,
                                    translation = zh,
                                    modelName = b.translatedBy?.takeIf { it.isNotBlank() },
                                    viaBackup = if (b.viaBackup) 1 else 0,
                                    manuallyEdited = if (b.manuallyEdited) 1 else 0,
                                )
                                untranslatedByIdx.remove(b.index)
                                if (localOrigTrim.isNotEmpty()) {
                                    untranslatedIdxByOrig[localOrigTrim]?.remove(b.index)
                                }
                            } else if (backupOrigTrim.isNotEmpty()) {
                                fallbackByOrig.add(b)
                            }
                        }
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
                                bookChapterDao.saveParagraphTranslation(
                                    bookId = bookId,
                                    chapterIndex = chapterIndex,
                                    blockIndex = matchedIdx,
                                    translation = zh,
                                    modelName = b.translatedBy?.takeIf { it.isNotBlank() },
                                    viaBackup = if (b.viaBackup) 1 else 0,
                                    manuallyEdited = if (b.manuallyEdited) 1 else 0,
                                )
                                untranslatedByIdx.remove(matchedIdx)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun insertBackupBlockRecords(
        bookId: String,
        chapterIndex: Int,
        blocks: List<BackupBlockRecord>,
    ) {
        if (blocks.isEmpty()) return
        bookChapterDao.upsertBlocks(
            blocks.map { b ->
                BlockEntity(
                    bookId = bookId,
                    chapterIndex = chapterIndex,
                    blockIndex = b.index,
                    blockType = b.type.ifBlank { "TEXT" },
                    original = b.original ?: "",
                    translation = b.translation?.takeIf { it.isNotBlank() },
                    textKind = b.kind.ifBlank { "BODY" },
                    translatedBy = b.translatedBy?.takeIf { it.isNotBlank() },
                    viaBackup = if (b.viaBackup) 1 else 0,
                    manuallyEdited = if (b.manuallyEdited) 1 else 0,
                    imageUrl = b.imageUrl?.takeIf { it.isNotBlank() },
                    imageCaption = b.imageCaption?.takeIf { it.isNotBlank() },
                )
            },
        )
    }

    fun updateBookTitleZh(bookId: String, titleZh: String) {
        bookChapterDao.updateBookTitleZh(bookId, titleZh)
    }

    fun updateBookWorldview(bookId: String, worldview: String?) {
        val clean = worldview?.trim()?.takeIf { it.isNotEmpty() }
        bookChapterDao.updateBookWorldview(bookId, clean)
    }

    fun updateBookMetadata(bookId: String, titleOriginal: String, author: String?, clearTitleZh: Boolean) {
        roomDb.runInTransaction {
            bookChapterDao.updateBookTitleOriginal(bookId, titleOriginal)
            if (!author.isNullOrBlank()) {
                bookChapterDao.updateBookAuthor(bookId, author)
            }
            if (clearTitleZh) {
                bookChapterDao.updateBookTitleZh(bookId, null)
            }
        }
    }

    fun renameBookDisplayTitle(bookId: String, newTitle: String) {
        val clean = newTitle.trim().takeIf { it.isNotEmpty() }
        roomDb.runInTransaction {
            bookChapterDao.updateBookTitleZh(bookId, clean)
            val book = bookChapterDao.getBook(bookId)?.toDomain()
            val usageTitle = when {
                book == null -> null
                book.isPrivate -> PRIVATE_BOOK_USAGE_TITLE
                else -> book.displayTitle
            }
            if (!usageTitle.isNullOrBlank()) {
                appSupportDao.updateUsageBookTitle(bookId, usageTitle)
            }
        }
    }

    fun setBookInShelf(bookId: String, inShelf: Boolean) {
        bookChapterDao.setBookInShelf(bookId, if (inShelf) 1 else 0)
    }

    fun setBookPrivate(bookId: String, isPrivate: Boolean) {
        roomDb.runInTransaction {
            bookChapterDao.setBookPrivate(bookId, if (isPrivate) 1 else 0)
            val book = bookChapterDao.getBook(bookId)?.toDomain()
            if (book != null) {
                appSupportDao.updateUsageBookTitle(
                    bookId,
                    if (isPrivate) PRIVATE_BOOK_USAGE_TITLE else book.displayTitle,
                )
            }
        }
    }

    fun setBookTags(bookId: String, tags: List<String>) {
        bookChapterDao.setBookTags(bookId, tags.distinct().toJsonArrayString())
    }

    fun markBookFreshUpdateSeen(bookId: String) {
        bookChapterDao.markBookFreshUpdateSeen(bookId)
    }

    fun updateBookUpdateBadges(bookId: String, addedCount: Int, hasFreshReady: Boolean) {
        val safeAdded = addedCount.coerceAtLeast(0)
        roomDb.runInTransaction {
            val totalChapters = bookChapterDao.countChapters(bookId)
            val current = bookChapterDao.getBook(bookId)
            val currentNew = current?.newChapterCount ?: 0
            val currentHasFresh = current?.hasFreshUpdate == 1
            bookChapterDao.updateBookUpdateBadges(
                bookId = bookId,
                totalChapters = totalChapters,
                newCount = currentNew + safeAdded,
                hasFresh = if (hasFreshReady || currentHasFresh) 1 else 0,
            )
        }
    }

    fun updateReadingProgress(bookId: String, chapterIndex: Int, paragraphIndex: Int, scrollOffset: Int = 0) {
        val chTitle = getChapterMetaTitle(bookId, chapterIndex)
        bookChapterDao.updateReadingProgress(
            bookId = bookId,
            chapterIndex = chapterIndex,
            paragraphIndex = paragraphIndex,
            scrollOffset = scrollOffset.coerceAtLeast(0),
            chapterTitle = chTitle,
            lastReadAt = System.currentTimeMillis(),
        )
    }

    fun deleteBook(bookId: String) {
        roomDb.runInTransaction {
            bookChapterDao.deleteBook(bookId)
            appSupportDao.deleteBatchJobsByBook(bookId)
            appSupportDao.deleteUsageByBook(bookId)
            glossaryDao.deleteMetaLike("$CHAPTER_TERMS_KEY_PREFIX$bookId:%")
        }
    }

    fun recountTranslatedChapters(bookId: String) {
        roomDb.runInTransaction {
            val rows = bookChapterDao.countParagraphsPerChapter(bookId)
            val total = rows.size
            val done = rows.count { it.pTotal > 0 && it.pDone >= it.pTotal }
            if (total > 0) {
                bookChapterDao.updateChapterCounts(bookId, total, done)
            } else {
                bookChapterDao.updateTranslatedChapters(bookId, done)
            }
        }
    }

    // ==================== 章节与段落 ====================

    fun listChapters(bookId: String): List<ChapterInfo> =
        bookChapterDao.listChaptersWithCounts(bookId).map { row ->
            val state = when {
                row.pTotal == 0 || row.pDone == 0 -> ChapterTranslationState.NONE
                row.pDone >= row.pTotal -> ChapterTranslationState.DONE
                else -> ChapterTranslationState.PARTIAL
            }
            ChapterInfo(
                bookId = bookId,
                index = row.chapterIndex,
                titleOriginal = row.titleOriginal,
                titleZh = row.titleZh,
                url = row.url,
                state = state,
                paragraphCount = row.pTotal,
                translatedParagraphs = row.pDone,
            )
        }

    fun listFetchedChapterIndices(bookId: String): Set<Int> =
        LinkedHashSet(bookChapterDao.listFetchedChapterIndices(bookId))

    fun getChapterFetchMeta(bookId: String, chapterIndex: Int): ChapterFetchMeta? {
        val ch = bookChapterDao.getChapter(bookId, chapterIndex) ?: return null
        return ChapterFetchMeta(bookId, chapterIndex, ch.url, ch.fetched == 1)
    }

    fun getChapterMetaTitle(bookId: String, chapterIndex: Int): String? {
        val ch = bookChapterDao.getChapter(bookId, chapterIndex) ?: return null
        return ch.titleZh?.takeIf { it.isNotBlank() } ?: ch.titleOriginal
    }

    fun insertChapterPlaceholders(bookId: String, entries: List<Pair<String, String>>) {
        roomDb.runInTransaction {
            val existing = bookChapterDao.listChapterIndexUrls(bookId)
            val existingUrls = existing.map { SiteRules.cleanUrl(it.url) }.toMutableSet()
            var nextIdx = (existing.maxOfOrNull { it.chapterIndex } ?: -1) + 1
            for ((url, title) in entries) {
                val clean = SiteRules.cleanUrl(url)
                if (!existingUrls.add(clean)) continue
                bookChapterDao.insertChapterIgnore(
                    ChapterEntity(
                        bookId = bookId,
                        chapterIndex = nextIdx++,
                        titleOriginal = title,
                        titleZh = null,
                        url = clean,
                        choicesJson = "[]",
                        fetched = 0,
                    ),
                )
            }
        }
        recountTranslatedChapters(bookId)
    }

    fun findOrAppendChapter(bookId: String, targetUrl: String, fallbackTitle: String): Int {
        val clean = SiteRules.cleanUrl(targetUrl)
        bookChapterDao.listChapterIndexUrls(bookId).firstOrNull { SiteRules.cleanUrl(it.url) == clean }?.let {
            return it.chapterIndex
        }
        var resolvedIndex = -1
        roomDb.runInTransaction {
            val existing = bookChapterDao.listChapterIndexUrls(bookId)
            val hit = existing.firstOrNull { SiteRules.cleanUrl(it.url) == clean }
            if (hit != null) {
                resolvedIndex = hit.chapterIndex
            } else {
                val maxIdx = existing.maxOfOrNull { it.chapterIndex } ?: -1
                val nextIdx = maxIdx + 1
                val rowId = bookChapterDao.insertChapterIgnore(
                    ChapterEntity(
                        bookId = bookId,
                        chapterIndex = nextIdx,
                        titleOriginal = fallbackTitle.ifBlank { "新章节" },
                        titleZh = null,
                        url = clean,
                        choicesJson = "[]",
                        fetched = 0,
                    ),
                )
                if (rowId != -1L) {
                    resolvedIndex = nextIdx
                    val total = bookChapterDao.countChapters(bookId)
                    if (total > 0) {
                        bookChapterDao.updateTotalChapters(bookId, total)
                    }
                } else {
                    resolvedIndex = maxIdx.coerceAtLeast(0)
                }
            }
        }
        return resolvedIndex.coerceAtLeast(0)
    }

    fun realignSingleChapterBookToToc(bookId: String, orderedToc: List<Pair<String, String>>): Int? {
        if (orderedToc.size < 2) return null
        val normalizedToc = orderedToc.map { SiteRules.cleanUrl(it.first) to it.second }.distinctBy { it.first }
        val existing = listChapters(bookId)
        if (existing.size != 1) return null
        val single = existing.first()
        val singleClean = SiteRules.cleanUrl(single.url)
        val newIdx = normalizedToc.indexOfFirst { it.first == singleClean }
        if (newIdx <= 0) return null

        roomDb.runInTransaction {
            val oldIdx = single.index
            val tempIdx = -999
            bookChapterDao.moveChapterIndexAndUrl(bookId, oldIdx, tempIdx, singleClean)
            bookChapterDao.moveBlocksChapterIndex(bookId, oldIdx, tempIdx)

            normalizedToc.forEachIndexed { idx, (url, title) ->
                if (idx == newIdx) {
                    bookChapterDao.moveChapterIndex(bookId, tempIdx, newIdx)
                    bookChapterDao.moveBlocksChapterIndex(bookId, tempIdx, newIdx)
                } else {
                    bookChapterDao.upsertChapter(
                        ChapterEntity(
                            bookId = bookId,
                            chapterIndex = idx,
                            titleOriginal = title,
                            titleZh = null,
                            url = url,
                            choicesJson = "[]",
                            fetched = 0,
                        ),
                    )
                }
            }

            val book = bookChapterDao.getBook(bookId)
            if (book != null && book.readingChapterIndex == oldIdx) {
                bookChapterDao.updateReadingChapterIndex(bookId, newIdx)
            }
        }
        recountTranslatedChapters(bookId)
        return newIdx
    }

    fun saveChapterContent(chapter: ChapterContent, preserveExistingTranslations: Boolean = true) {
        roomDb.runInTransaction {
            val existingByPosAndOrig = mutableMapOf<String, BlockEntity>()
            val existingByOrig = mutableMapOf<String, BlockEntity>()
            var existingTitleZh: String? = null

            if (preserveExistingTranslations) {
                existingTitleZh = bookChapterDao.getChapter(chapter.bookId, chapter.chapterIndex)?.titleZh
                for (blk in bookChapterDao.listTranslatedBlocksForChapter(chapter.bookId, chapter.chapterIndex)) {
                    if (!blk.translation.isNullOrBlank()) {
                        existingByPosAndOrig["${blk.blockIndex}::${blk.original}"] = blk
                        existingByOrig.putIfAbsent(blk.original, blk)
                    }
                }
            }

            bookChapterDao.upsertChapter(
                ChapterEntity(
                    bookId = chapter.bookId,
                    chapterIndex = chapter.chapterIndex,
                    titleOriginal = chapter.titleOriginal,
                    titleZh = chapter.titleZh ?: existingTitleZh,
                    url = chapter.url,
                    choicesJson = chapter.choices.choicesToJsonString(),
                    fetched = 1,
                ),
            )
            bookChapterDao.deleteBlocksForChapter(chapter.bookId, chapter.chapterIndex)

            val entities = chapter.blocks.map { block ->
                when (block) {
                    is ContentBlock.Text -> {
                        val kept = if (block.translation.isNullOrBlank()) {
                            existingByPosAndOrig["${block.index}::${block.original}"] ?: existingByOrig[block.original]
                        } else {
                            null
                        }
                        BlockEntity(
                            bookId = chapter.bookId,
                            chapterIndex = chapter.chapterIndex,
                            blockIndex = block.index,
                            blockType = "TEXT",
                            original = block.original,
                            translation = block.translation ?: kept?.translation,
                            textKind = block.kind.name,
                            translatedBy = block.translatedBy ?: kept?.translatedBy,
                            viaBackup = if (block.viaBackup || kept?.viaBackup == 1) 1 else 0,
                            manuallyEdited = if (block.manuallyEdited || kept?.manuallyEdited == 1) 1 else 0,
                            imageUrl = null,
                            imageCaption = null,
                        )
                    }
                    is ContentBlock.Image -> {
                        BlockEntity(
                            bookId = chapter.bookId,
                            chapterIndex = chapter.chapterIndex,
                            blockIndex = block.index,
                            blockType = "IMAGE",
                            original = "",
                            translation = null,
                            textKind = "BODY",
                            translatedBy = null,
                            viaBackup = 0,
                            manuallyEdited = 0,
                            imageUrl = block.url,
                            imageCaption = block.caption,
                        )
                    }
                }
            }
            bookChapterDao.upsertBlocks(entities)
        }
        recountTranslatedChapters(chapter.bookId)
    }

    fun loadChapterContent(bookId: String, chapterIndex: Int): ChapterContent? {
        val ch = bookChapterDao.getChapter(bookId, chapterIndex) ?: return null
        val blocks = bookChapterDao.listBlocksForChapter(bookId, chapterIndex).map { it.toContentBlock() }
        val totalChapters = bookChapterDao.getBook(bookId)?.totalChapters ?: 1
        return ChapterContent(
            bookId = bookId,
            chapterIndex = chapterIndex,
            titleOriginal = ch.titleOriginal,
            titleZh = ch.titleZh,
            url = ch.url,
            blocks = blocks,
            choices = ch.choicesJson.parseChoices(),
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
        bookChapterDao.saveParagraphTranslation(
            bookId = bookId,
            chapterIndex = chapterIndex,
            blockIndex = paragraphIndex,
            translation = translation,
            modelName = modelName,
            viaBackup = if (viaBackup) 1 else 0,
            manuallyEdited = if (manuallyEdited) 1 else 0,
        )
        if (recountNow) {
            recountTranslatedChapters(bookId)
        }
    }

    fun updateChapterChoices(bookId: String, chapterIndex: Int, choices: List<ChoiceLink>) {
        bookChapterDao.updateChapterChoices(bookId, chapterIndex, choices.choicesToJsonString())
    }

    fun updateChapterTitleZh(bookId: String, chapterIndex: Int, titleZh: String) {
        bookChapterDao.updateChapterTitleZh(bookId, chapterIndex, titleZh)
    }

    // ==================== 标签 ====================

    fun listTags(): List<String> = bookChapterDao.listTagNames()

    fun createTag(name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        bookChapterDao.insertTagIgnore(TagEntity(clean, System.currentTimeMillis()))
    }

    fun deleteTag(name: String) {
        roomDb.runInTransaction {
            bookChapterDao.deleteTag(name)
            for (row in bookChapterDao.listBookTagRows()) {
                val tags = row.tagsJson.parseStringList()
                if (name in tags) {
                    bookChapterDao.setBookTags(row.id, tags.filterNot { it == name }.distinct().toJsonArrayString())
                }
            }
        }
    }

    // ==================== 词典 ====================

    fun listGlossary(bookId: String): List<GlossaryEntry> =
        glossaryDao.listGlossary(bookId).map { it.toDomain() }

    fun listAllPublicGlossaryWithMeta(): List<Triple<GlossaryEntry, String, String>> =
        glossaryDao.listAllPublicGlossaryWithMeta().map { row ->
            val entry = GlossaryEntry(
                id = row.id,
                bookId = row.bookId,
                original = row.original,
                translation = row.translation,
                category = runCatching { GlossaryCategory.valueOf(row.category) }.getOrDefault(GlossaryCategory.CHARACTER),
                gender = row.gender?.let { g -> runCatching { Gender.valueOf(g) }.getOrNull() },
                note = row.note,
                autoAdded = row.autoAdded == 1,
            )
            Triple(entry, row.sourceUrl, row.titleOriginal)
        }

    fun findGlossaryEntry(bookId: String, original: String): GlossaryEntry? =
        glossaryDao.findGlossaryEntry(bookId, original)?.toDomain()

    fun upsertGlossary(entry: GlossaryEntry) {
        roomDb.runInTransaction {
            val existing = glossaryDao.findGlossaryEntry(entry.bookId, entry.original)
            val idToUse = existing?.id ?: entry.id
            glossaryDao.upsertGlossary(GlossaryEntity.fromDomain(entry, idOverride = idToUse))
        }
    }

    fun upsertGlossaryBatch(entries: List<GlossaryEntry>) {
        if (entries.isEmpty()) return
        roomDb.runInTransaction {
            val existingByBook = HashMap<String, MutableMap<String, GlossaryEntry>>()
            val toWrite = mutableListOf<GlossaryEntity>()
            for (entry in entries) {
                val cleanOrig = entry.original.trim()
                val cleanTrans = entry.translation.trim()
                if (cleanOrig.isEmpty() || cleanTrans.isEmpty()) continue
                val existingMap = existingByBook.getOrPut(entry.bookId) {
                    glossaryDao.listGlossary(entry.bookId)
                        .associate { it.original.lowercase() to it.toDomain() }
                        .toMutableMap()
                }
                val lower = cleanOrig.lowercase()
                val prev = existingMap[lower]
                val idToUse = prev?.id ?: entry.id
                val mergedGender = entry.gender ?: prev?.gender
                val mergedNote = entry.note.ifBlank { prev?.note.orEmpty() }
                val merged = entry.copy(
                    id = idToUse,
                    original = cleanOrig,
                    translation = cleanTrans,
                    gender = mergedGender,
                    note = mergedNote,
                )
                toWrite.add(GlossaryEntity.fromDomain(merged))
                existingMap[lower] = merged
            }
            if (toWrite.isNotEmpty()) {
                glossaryDao.upsertGlossaryList(toWrite)
            }
        }
    }

    fun deleteGlossary(entryId: String) {
        glossaryDao.deleteGlossary(entryId)
    }

    // ==================== 仅当前章节生效的临时专业术语 ====================

    fun getChapterScopedTerms(bookId: String, chapterIndex: Int): List<GlossaryEntry> =
        decodeChapterTermsJson(bookId, glossaryDao.getMetaValue(chapterTermsMetaKey(bookId, chapterIndex)))

    fun saveChapterScopedTerms(bookId: String, chapterIndex: Int, newTerms: List<GlossaryEntry>) {
        val validIncoming = newTerms.mapNotNull { t ->
            val orig = t.original.trim()
            val trans = t.translation.trim()
            if (orig.isEmpty() || trans.isEmpty()) null
            else t.copy(bookId = bookId, original = orig, translation = trans, note = t.note.trim())
        }
        if (validIncoming.isEmpty()) return
        val key = chapterTermsMetaKey(bookId, chapterIndex)
        roomDb.runInTransaction {
            val current = decodeChapterTermsJson(bookId, glossaryDao.getMetaValue(key))
            val merged = (validIncoming + current).distinctBy { it.original.lowercase() }
            glossaryDao.upsertMeta(AppMetaEntity(key, encodeChapterTermsJson(merged)))
        }
    }

    fun deleteChapterScopedTerm(bookId: String, chapterIndex: Int, original: String) {
        val cleanOrig = original.trim()
        if (cleanOrig.isEmpty()) return
        val key = chapterTermsMetaKey(bookId, chapterIndex)
        roomDb.runInTransaction {
            val current = decodeChapterTermsJson(bookId, glossaryDao.getMetaValue(key))
            val remaining = current.filterNot { it.original.equals(cleanOrig, ignoreCase = true) }
            if (remaining.isEmpty()) {
                glossaryDao.deleteMeta(key)
            } else {
                glossaryDao.upsertMeta(AppMetaEntity(key, encodeChapterTermsJson(remaining)))
            }
        }
    }

    fun promoteChapterTermToBookGlossary(bookId: String, chapterIndex: Int, entry: GlossaryEntry) {
        val cleanOrig = entry.original.trim()
        val cleanTrans = entry.translation.trim()
        if (cleanOrig.isEmpty() || cleanTrans.isEmpty()) return
        val key = chapterTermsMetaKey(bookId, chapterIndex)
        roomDb.runInTransaction {
            val existing = glossaryDao.findGlossaryEntry(bookId, cleanOrig)?.toDomain()
            val idToUse = existing?.id ?: UUID.randomUUID().toString()
            val merged = GlossaryEntry(
                id = idToUse,
                bookId = bookId,
                original = cleanOrig,
                translation = cleanTrans,
                category = entry.category,
                gender = entry.gender ?: existing?.gender,
                note = entry.note.trim().ifBlank { existing?.note.orEmpty() },
                autoAdded = false,
            )
            glossaryDao.upsertGlossary(GlossaryEntity.fromDomain(merged))

            val current = decodeChapterTermsJson(bookId, glossaryDao.getMetaValue(key))
            val remaining = current.filterNot { it.original.equals(cleanOrig, ignoreCase = true) }
            if (remaining.isEmpty()) {
                glossaryDao.deleteMeta(key)
            } else {
                glossaryDao.upsertMeta(AppMetaEntity(key, encodeChapterTermsJson(remaining)))
            }
        }
    }

    // ==================== 全章预读持久化缓存 ====================

    fun getPreReadCache(bookId: String, chapterIndex: Int): ChapterPreReadResult? {
        val row = glossaryDao.getPreReadCache(bookId, chapterIndex) ?: return null
        return runCatching {
            val arr = JSONArray(row.termsJson)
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
            ChapterPreReadResult(terms = terms, worldviewDelta = row.worldviewDelta)
        }.getOrNull()
    }

    fun savePreReadCache(bookId: String, chapterIndex: Int, result: ChapterPreReadResult) {
        savePreReadCacheBatch(bookId, mapOf(chapterIndex to result))
    }

    fun savePreReadCacheBatch(bookId: String, entries: Map<Int, ChapterPreReadResult>) {
        if (entries.isEmpty()) return
        val now = System.currentTimeMillis()
        val list = entries.map { (chapterIndex, result) ->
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
            ChapterPreReadEntity(
                bookId = bookId,
                chapterIndex = chapterIndex,
                termsJson = arr.toString(),
                worldviewDelta = result.worldviewDelta,
                updatedAt = now,
            )
        }
        glossaryDao.upsertPreReadCacheList(list)
    }

    fun clearPreReadWorldviewDelta(bookId: String) {
        glossaryDao.clearPreReadWorldviewDelta(bookId)
    }

    // ==================== 安全版全书改译名与快照撤销 ====================

    fun matchesOriginalTerm(text: String, term: String): Boolean =
        safeRenameStore.matchesOriginalTerm(text, term)

    fun previewSafeRenameInBook(
        bookId: String,
        original: String,
        oldText: String,
        newText: String,
    ): RenamePreview = safeRenameStore.previewSafeRenameInBook(bookId, original, oldText, newText)

    fun applySafeRenameInBook(
        bookId: String,
        original: String,
        oldText: String,
        newText: String,
    ): RenameApplyResult = safeRenameStore.applySafeRenameInBook(bookId, original, oldText, newText)

    fun undoSafeRename(undoId: String): Int = safeRenameStore.undoSafeRename(undoId)

    fun replaceTranslationTextInBook(bookId: String, oldText: String, newText: String): Int =
        safeRenameStore.replaceTranslationTextInBook(bookId, oldText, newText)

    // ==================== 站点 AI 修复补丁 ====================

    fun getSitePatch(hostname: String): SitePatchRecord? =
        appSupportDao.getSitePatch(hostname.lowercase())?.toRecord()

    fun listSitePatches(): List<SitePatchRecord> =
        appSupportDao.listSitePatches().map { it.toRecord() }

    fun upsertSitePatch(patch: SitePatchRecord) {
        val key = patch.hostname.lowercase()
        roomDb.runInTransaction {
            val existing = appSupportDao.getSitePatch(key)
            val resolvedPrev = when {
                patch.prevRuleJson != null -> patch.prevRuleJson
                existing != null && existing.ruleJson.isNotBlank() && existing.ruleJson != patch.ruleJson -> existing.ruleJson
                else -> existing?.prevRuleJson
            }
            appSupportDao.upsertSitePatch(
                SitePatchEntity(
                    hostname = key,
                    ruleJson = patch.ruleJson,
                    reason = patch.reason,
                    updatedAt = patch.updatedAt,
                    prevRuleJson = resolvedPrev,
                ),
            )
        }
    }

    fun rollbackSitePatch(hostname: String): SitePatchRecord? {
        val key = hostname.lowercase()
        var restored: SitePatchRecord? = null
        roomDb.runInTransaction {
            val existing = appSupportDao.getSitePatch(key)
            val targetRule = existing?.prevRuleJson?.takeIf { it.isNotBlank() }
            if (targetRule != null) {
                val now = System.currentTimeMillis()
                val reason = "已回滚上一版规则"
                val entity = SitePatchEntity(
                    hostname = key,
                    ruleJson = targetRule,
                    reason = reason,
                    updatedAt = now,
                    prevRuleJson = null,
                )
                appSupportDao.upsertSitePatch(entity)
                restored = entity.toRecord()
            } else {
                appSupportDao.deleteSitePatch(key)
            }
        }
        return restored
    }

    fun deleteSitePatch(hostname: String) {
        appSupportDao.deleteSitePatch(hostname.lowercase())
    }

    // ==================== 原网页直译持久缓存 & 未入书架缓存清理 ====================

    private fun hashText(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.trim().toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    private fun maybePruneWebCache(addedCount: Int) {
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
        if (shouldPrune && appSupportDao.countWebInlineCache() > 25_000) {
            appSupportDao.pruneOldestWebInlineCache(2000)
        }
    }

    fun getWebInlineTranslations(urlKey: String): Map<String, Triple<String, String?, Boolean>> {
        val out = mutableMapOf<String, Triple<String, String?, Boolean>>()
        for (row in appSupportDao.listWebInlineByUrlKey(urlKey)) {
            if (row.original.isNotBlank() && row.translation.isNotBlank()) {
                out[row.original] = Triple(row.translation, row.modelName, row.viaBackup == 1)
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
        appSupportDao.upsertWebInline(
            WebInlineCacheEntity(
                urlKey = urlKey,
                origHash = hashText(cleanOrig),
                original = cleanOrig,
                translation = cleanTrans,
                modelName = modelName,
                viaBackup = if (viaBackup) 1 else 0,
                updatedAt = System.currentTimeMillis(),
            ),
        )
        maybePruneWebCache(1)
    }

    fun saveWebInlineTranslationsBatch(urlKey: String, items: List<WebInlineCacheItem>) {
        if (items.isEmpty()) return
        val now = System.currentTimeMillis()
        val entities = items.mapNotNull { item ->
            val cleanOrig = item.original.trim()
            val cleanTrans = item.translation.trim()
            if (cleanOrig.isEmpty() || cleanTrans.isEmpty()) {
                null
            } else {
                WebInlineCacheEntity(
                    urlKey = urlKey,
                    origHash = hashText(cleanOrig),
                    original = cleanOrig,
                    translation = cleanTrans,
                    modelName = item.modelName,
                    viaBackup = if (item.viaBackup) 1 else 0,
                    updatedAt = now,
                )
            }
        }
        if (entities.isEmpty()) return
        roomDb.runInTransaction {
            appSupportDao.upsertWebInlineList(entities)
            maybePruneWebCache(entities.size)
        }
    }

    fun readCacheStats(): CacheStats {
        var shelfBooks = 0
        var shelfTranslatedChapters = 0
        var tempWebBooks = 0
        for (row in bookChapterDao.readShelfBookStats()) {
            if (row.inShelf == 1) {
                shelfBooks += row.bookCount
                shelfTranslatedChapters += row.translatedSum
            } else {
                tempWebBooks += row.bookCount
            }
        }
        val uncollectedBlocks = bookChapterDao.readUncollectedBlockStats()
        val inlineStats = appSupportDao.readWebInlineCacheStats()
        return CacheStats(
            shelfBooks = shelfBooks,
            shelfTranslatedChapters = shelfTranslatedChapters,
            tempWebBooks = tempWebBooks,
            tempWebParagraphs = uncollectedBlocks.rowCount,
            inlineCachedParagraphs = inlineStats.rowCount,
            estimatedTempBytes = (uncollectedBlocks.charSum + inlineStats.charSum) * 2L,
        )
    }

    fun clearUncollectedCache(): Pair<Int, Int> {
        var removedBooks = 0
        var removedInline = 0
        roomDb.runInTransaction {
            appSupportDao.deleteBatchJobsForUncollectedBooks()
            removedBooks = bookChapterDao.deleteUncollectedBooks()
            removedInline = appSupportDao.clearWebInlineCache()
        }
        return removedBooks to removedInline
    }

    // ==================== 书签 ====================

    fun listBookmarks(): List<Bookmark> = appSupportDao.listBookmarks().map { it.toDomain() }

    fun addBookmark(bookmark: Bookmark) {
        appSupportDao.insertBookmarkIgnore(
            BookmarkEntity(bookmark.id, bookmark.title, bookmark.url, bookmark.createdAt),
        )
    }

    fun removeBookmark(url: String) {
        appSupportDao.deleteBookmarkByUrl(url)
    }

    // ==================== 批量任务 ====================

    fun listBatchJobs(): List<BatchJob> = appSupportDao.listBatchJobs().map { it.toRecord().job }

    fun getBatchJobRecord(jobId: String): BatchJobRecord? = appSupportDao.getBatchJob(jobId)?.toRecord()

    fun upsertBatchJob(record: BatchJobRecord) {
        appSupportDao.upsertBatchJob(BatchJobEntity.fromRecord(record))
    }

    fun updateBatchJobProgress(
        jobId: String,
        doneChapters: Int,
        failedChapters: Int,
        currentTitle: String?,
        status: BatchStatus,
        nextPos: Int? = null,
    ) {
        appSupportDao.updateBatchJobProgress(
            jobId = jobId,
            doneChapters = doneChapters,
            failedChapters = failedChapters,
            nextPos = nextPos,
            currentTitle = currentTitle,
            status = status.name,
        )
    }

    fun updateBatchJobProgressIfRunning(
        jobId: String,
        doneChapters: Int,
        failedChapters: Int,
        nextPos: Int,
        currentTitle: String?,
        status: BatchStatus,
    ): Boolean = appSupportDao.updateBatchJobProgressIfStatus(
        jobId = jobId,
        doneChapters = doneChapters,
        failedChapters = failedChapters,
        nextPos = nextPos,
        currentTitle = currentTitle,
        status = status.name,
        expectedStatus = BatchStatus.RUNNING.name,
    ) > 0

    fun deleteBatchJob(jobId: String) {
        appSupportDao.deleteBatchJob(jobId)
    }

    // ==================== 字数与费用账单 ====================

    private fun getOrInitUsageSinceMillis(now: Long = System.currentTimeMillis()): Long {
        glossaryDao.getMetaValue(META_USAGE_SINCE_MS)?.toLongOrNull()?.takeIf { it > 0L }?.let { return it }
        glossaryDao.upsertMeta(AppMetaEntity(META_USAGE_SINCE_MS, now.toString()))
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
        roomDb.runInTransaction {
            getOrInitUsageSinceMillis()
            val bookTitle = if (bookId == WEB_INLINE_USAGE_ID) {
                "逛书网页直译"
            } else {
                val book = bookChapterDao.getBook(bookId)?.toDomain()
                when {
                    book == null -> "未命名书籍"
                    book.isPrivate -> PRIVATE_BOOK_USAGE_TITLE
                    else -> book.displayTitle
                }
            }
            val old = appSupportDao.getUsageForBook(bookId)
            appSupportDao.upsertUsage(
                UsageStatsEntity(
                    bookId = bookId,
                    bookTitle = bookTitle,
                    sourceChars = (old?.sourceChars ?: 0L) + sourceChars,
                    translatedChars = (old?.translatedChars ?: 0L) + translatedChars,
                    inputTokens = (old?.inputTokens ?: 0L) + inputTokens,
                    outputTokens = (old?.outputTokens ?: 0L) + outputTokens,
                    costCny = (old?.costCny ?: 0.0) + costCny,
                ),
            )
        }
    }

    fun readUsageStats(): UsageStats {
        var src = 0L
        var dst = 0L
        var inTok = 0L
        var outTok = 0L
        var cost = 0.0
        val perBook = mutableListOf<BookUsage>()
        for (row in appSupportDao.listUsageWithPrivacy()) {
            val displayTitle = if (row.isPrivate == 1) PRIVATE_BOOK_USAGE_TITLE else row.bookTitle
            src += row.sourceChars
            dst += row.translatedChars
            inTok += row.inputTokens
            outTok += row.outputTokens
            cost += row.costCny
            perBook.add(BookUsage(row.bookId, displayTitle, row.translatedChars, row.costCny))
        }
        val sinceMillis = glossaryDao.getMetaValue(META_USAGE_SINCE_MS)?.toLongOrNull()?.takeIf { it > 0L }
            ?: run {
                var initTs = 0L
                roomDb.runInTransaction { initTs = getOrInitUsageSinceMillis() }
                initTs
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
        val now = System.currentTimeMillis()
        roomDb.runInTransaction {
            appSupportDao.clearAllUsage()
            glossaryDao.upsertMeta(AppMetaEntity(META_USAGE_SINCE_MS, now.toString()))
        }
    }

    // ==================== 全书全文检索 ====================

    fun searchBlocksInBook(bookId: String, query: String, limit: Int = 80): List<BookSearchHit> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val pattern = "%${escapeSqlLike(trimmed)}%"
        val safeLimit = limit.coerceIn(1, 200)
        return bookChapterDao.searchBlocksInBook(bookId, pattern, safeLimit).map { row ->
            val chTitle = row.chTitle?.takeIf { it.isNotBlank() } ?: "第 ${row.chapterIndex + 1} 章"
            val trans = row.translation.orEmpty()
            val matchedTrans = trans.isNotBlank() && trans.contains(trimmed, ignoreCase = true)
            val sourceText = if (matchedTrans) trans else row.original
            BookSearchHit(
                bookId = bookId,
                chapterIndex = row.chapterIndex,
                chapterTitle = chTitle,
                paragraphIndex = row.blockIndex,
                snippet = buildSearchSnippet(sourceText, trimmed),
                matchedInTranslation = matchedTrans,
            )
        }
    }

    private fun urlVariants(rawUrl: String): Triple<String, String, String> {
        val clean = SiteRules.cleanUrl(rawUrl)
        val trimmed = clean.trimEnd('/')
        val withSlash = if (trimmed.isEmpty()) "/" else "$trimmed/"
        val encodedAt = trimmed.replace("@", "%40")
        return Triple(trimmed, withSlash, encodedAt)
    }
}
