package com.yiyue.reader.backend.db

import android.content.Context
import android.util.JsonWriter
import com.yiyue.reader.backend.db.room.AppSupportDao
import com.yiyue.reader.backend.db.room.AppSupportDataStore
import com.yiyue.reader.backend.db.room.BackupDataStore
import com.yiyue.reader.backend.db.room.BatchJobEntity
import com.yiyue.reader.backend.db.room.BlockEntity
import com.yiyue.reader.backend.db.room.BlockFtsIndexer
import com.yiyue.reader.backend.db.room.BookChapterDao
import com.yiyue.reader.backend.db.room.BookEntity
import com.yiyue.reader.backend.db.room.BookmarkEntity
import com.yiyue.reader.backend.db.room.ChapterEntity
import com.yiyue.reader.backend.db.room.GlossaryDao
import com.yiyue.reader.backend.db.room.GlossaryDataStore
import com.yiyue.reader.backend.db.room.SafeRenameStore
import com.yiyue.reader.backend.db.room.TagEntity
import com.yiyue.reader.backend.db.room.YiYueRoomDatabase
import com.yiyue.reader.backend.extractor.SiteRules
import com.yiyue.reader.backend.net.YiYueCrashLogger
import com.yiyue.reader.domain.contract.AppContainer
import com.yiyue.reader.domain.model.BatchJob
import com.yiyue.reader.domain.model.BatchStatus
import com.yiyue.reader.domain.model.Book
import com.yiyue.reader.domain.model.BookSearchHit
import com.yiyue.reader.domain.model.Bookmark
import com.yiyue.reader.domain.model.CacheStats
import com.yiyue.reader.domain.model.ChapterContent
import com.yiyue.reader.domain.model.ChapterInfo
import com.yiyue.reader.domain.model.ChapterPreReadResult
import com.yiyue.reader.domain.model.ChapterTranslationState
import com.yiyue.reader.domain.model.ChoiceLink
import com.yiyue.reader.domain.model.ContentBlock
import com.yiyue.reader.domain.model.GlossaryEntry
import com.yiyue.reader.domain.model.RenameApplyResult
import com.yiyue.reader.domain.model.RenamePreview
import com.yiyue.reader.domain.model.UsageStats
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
 * 《译阅》Room 持久化核心协调器：
 * - 持有 [YiYueRoomDatabase] 与单一共享 `InvalidationTracker` 变更广播流；
 * - 直接暴露各领域 DAO 与专用 Store（[BackupDataStore] / [GlossaryDataStore] / [AppSupportDataStore] / [SafeRenameStore]），
 *   供各 Repository 直接依赖 Room DAO 读写，同时维护书籍/章节/正文块与 Room FTS4 全文索引强一致。
 */
class YiYueDatabase(
    internal val roomDb: YiYueRoomDatabase,
) {
    constructor(context: Context) : this(YiYueRoomDatabase.create(context))

    val bookChapterDao: BookChapterDao get() = roomDb.bookChapterDao()
    val glossaryDao: GlossaryDao get() = roomDb.glossaryDao()
    val appSupportDao: AppSupportDao get() = roomDb.appSupportDao()

    val backupStore = BackupDataStore(roomDb)
    val glossaryStore = GlossaryDataStore(roomDb)
    val supportStore = AppSupportDataStore(roomDb)
    val safeRenameStore = SafeRenameStore(roomDb)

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
        const val DB_VERSION = 10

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

        internal fun chapterTermsMetaKey(bookId: String, chapterIndex: Int): String =
            GlossaryDataStore.chapterTermsMetaKey(bookId, chapterIndex)

        internal fun encodeChapterTermsJson(terms: List<GlossaryEntry>): String =
            GlossaryDataStore.encodeChapterTermsJson(terms)

        internal fun decodeChapterTermsJson(bookId: String, rawJson: String?): List<GlossaryEntry> =
            GlossaryDataStore.decodeChapterTermsJson(bookId, rawJson)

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

    /** 将大批量导入/备份恢复包裹在单一 Room 事务中执行。 */
    fun runInBatchTransaction(block: () -> Unit) {
        roomDb.runInTransaction(block)
    }

    /** 基于单一共享 Room InvalidationTracker 广播流的响应式数据查询。 */
    fun <T> observe(
        vararg tables: String,
        debounceMs: Long = 0L,
        query: (YiYueDatabase) -> T,
    ): Flow<T> = observeTables(*tables, debounceMs = debounceMs) { query(this) }

    /** 供直接依赖 Room DAO 的仓储层复用的表变更响应式流。 */
    fun <T> observeTables(
        vararg tables: String,
        debounceMs: Long = 0L,
        query: () -> T,
    ): Flow<T> {
        val watchSet = buildSet {
            addAll(tables)
            if (T_GLOSSARY in tables || T_USAGE in tables) {
                add(T_META)
            }
        }
        return flow {
            emit(query())
            sharedTableInvalidations
                .filter { changed -> changed.any { it in watchSet } }
                .conflate()
                .collect {
                    if (debounceMs > 0L) {
                        delay(debounceMs)
                    }
                    emit(query())
                }
        }
            .distinctUntilChanged()
            .flowOn(Dispatchers.IO)
    }

    // ==================== 书籍与阅读进度 ====================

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

    fun updateBookTitleZh(bookId: String, titleZh: String) {
        bookChapterDao.updateBookTitleZh(bookId, titleZh)
    }

    fun updateBookWorldview(bookId: String, worldview: String?) {
        bookChapterDao.updateBookWorldview(bookId, worldview?.trim()?.takeIf { it.isNotEmpty() })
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

    fun updateBookSourceUrlIfAvailable(bookId: String, newSourceUrl: String): Boolean {
        val clean = SiteRules.cleanUrl(newSourceUrl)
        if (clean.isBlank()) return false
        var updated = false
        roomDb.runInTransaction {
            val current = bookChapterDao.getBook(bookId) ?: return@runInTransaction
            if (SiteRules.cleanUrl(current.sourceUrl) == clean) return@runInTransaction
            val (trimmed, withSlash, encodedAt) = urlVariants(clean)
            val conflict = bookChapterDao.findBookBySourceUrlVariants(clean, trimmed, withSlash, encodedAt)
            if (conflict == null || conflict.id == bookId) {
                updated = bookChapterDao.updateBookSourceUrl(bookId, clean) > 0
            }
        }
        return updated
    }

    fun renameBookDisplayTitle(bookId: String, newTitle: String) {
        val clean = newTitle.trim().takeIf { it.isNotEmpty() }
        roomDb.runInTransaction {
            bookChapterDao.updateBookTitleZh(bookId, clean)
            val book = bookChapterDao.getBook(bookId)?.toDomain()
            val usageTitle = when {
                book == null -> null
                book.isPrivate -> AppSupportDataStore.PRIVATE_BOOK_USAGE_TITLE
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
                    if (isPrivate) AppSupportDataStore.PRIVATE_BOOK_USAGE_TITLE else book.displayTitle,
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
            BlockFtsIndexer.deleteBook(bookChapterDao, bookId)
            bookChapterDao.deleteBook(bookId)
            appSupportDao.deleteBatchJobsByBook(bookId)
            appSupportDao.deleteUsageByBook(bookId)
            glossaryStore.deleteChapterTermsForBook(bookId)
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

    // ==================== 章节、段落块与 FTS4 索引同步 ====================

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
            BlockFtsIndexer.deleteChapter(bookChapterDao, bookId, oldIdx)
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
            BlockFtsIndexer.reindexChapter(bookChapterDao, bookId, newIdx, bookChapterDao.listBlocksForChapter(bookId, newIdx))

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
            val existingChoiceZhByUrl = mutableMapOf<String, String>()

            if (preserveExistingTranslations) {
                val existingChapter = bookChapterDao.getChapter(chapter.bookId, chapter.chapterIndex)
                existingTitleZh = existingChapter?.titleZh
                existingChapter?.choicesJson?.parseChoices()?.forEach { choice ->
                    val zh = choice.textZh?.takeIf { it.isNotBlank() }
                    if (zh != null) {
                        existingChoiceZhByUrl[SiteRules.cleanUrl(choice.url)] = zh
                    }
                }
                for (blk in bookChapterDao.listTranslatedBlocksForChapter(chapter.bookId, chapter.chapterIndex)) {
                    if (!blk.translation.isNullOrBlank()) {
                        existingByPosAndOrig["${blk.blockIndex}::${blk.original}"] = blk
                        existingByOrig.putIfAbsent(blk.original, blk)
                    }
                }
            }

            val mergedChoices = chapter.choices.map { choice ->
                if (!choice.textZh.isNullOrBlank()) {
                    choice
                } else {
                    val keptZh = existingChoiceZhByUrl[SiteRules.cleanUrl(choice.url)]
                    if (keptZh != null) choice.copy(textZh = keptZh) else choice
                }
            }

            bookChapterDao.upsertChapter(
                ChapterEntity(
                    bookId = chapter.bookId,
                    chapterIndex = chapter.chapterIndex,
                    titleOriginal = chapter.titleOriginal,
                    titleZh = chapter.titleZh ?: existingTitleZh,
                    url = chapter.url,
                    choicesJson = mergedChoices.choicesToJsonString(),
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
            runCatching {
                BlockFtsIndexer.reindexChapter(bookChapterDao, chapter.bookId, chapter.chapterIndex, entities)
            }.onFailure { err ->
                YiYueCrashLogger.logWarning("YiYueDatabase", "FTS 章节索引同步失败（正文与译文已安全保存）", err)
            }
        }
        recountTranslatedChapters(chapter.bookId)
    }

    fun loadChapterContent(bookId: String, chapterIndex: Int): ChapterContent? {
        val ch = bookChapterDao.getChapter(bookId, chapterIndex) ?: return null
        val blocks = bookChapterDao.listBlocksForChapter(bookId, chapterIndex).map { it.toContentBlock() }
        val totalChapters = maxOf(
            bookChapterDao.getBook(bookId)?.totalChapters ?: 1,
            bookChapterDao.countChapters(bookId),
        )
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
        roomDb.runInTransaction {
            bookChapterDao.saveParagraphTranslation(
                bookId = bookId,
                chapterIndex = chapterIndex,
                blockIndex = paragraphIndex,
                translation = translation,
                modelName = modelName,
                viaBackup = if (viaBackup) 1 else 0,
                manuallyEdited = if (manuallyEdited) 1 else 0,
            )
            runCatching {
                BlockFtsIndexer.reindexBlockFromDb(bookChapterDao, bookId, chapterIndex, paragraphIndex)
            }.onFailure { err ->
                YiYueCrashLogger.logWarning("YiYueDatabase", "FTS 段落索引同步失败（译文已安全保存）", err)
            }
        }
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

    // ==================== 委托至各专业 Store（兼容既有调用点） ====================

    fun mergeBookFromBackup(book: Book): String = backupStore.mergeBookFromBackup(book)

    fun streamBookChaptersJson(bookId: String, writer: JsonWriter): Int =
        backupStore.streamBookChaptersJson(bookId, writer)

    fun mergeSingleChapterFromBackup(
        bookId: String,
        chapterIndex: Int,
        titleOrig: String,
        titleZh: String?,
        url: String,
        choicesJson: String,
        backupFetched: Boolean,
        blocks: List<BackupBlockRecord>,
    ) = backupStore.mergeSingleChapterFromBackup(
        bookId, chapterIndex, titleOrig, titleZh, url, choicesJson, backupFetched, blocks,
    )

    fun listGlossary(bookId: String): List<GlossaryEntry> = glossaryStore.listGlossary(bookId)

    fun listAllPublicGlossaryWithMeta(): List<Triple<GlossaryEntry, String, String>> =
        glossaryStore.listAllPublicGlossaryWithMeta()

    fun findGlossaryEntry(bookId: String, original: String): GlossaryEntry? =
        glossaryStore.findGlossaryEntry(bookId, original)

    fun upsertGlossary(entry: GlossaryEntry) = glossaryStore.upsertGlossary(entry)

    fun upsertGlossaryBatch(entries: List<GlossaryEntry>) = glossaryStore.upsertGlossaryBatch(entries)

    fun deleteGlossary(entryId: String) = glossaryStore.deleteGlossary(entryId)

    fun getChapterScopedTerms(bookId: String, chapterIndex: Int): List<GlossaryEntry> =
        glossaryStore.getChapterScopedTerms(bookId, chapterIndex)

    fun saveChapterScopedTerms(bookId: String, chapterIndex: Int, newTerms: List<GlossaryEntry>) =
        glossaryStore.saveChapterScopedTerms(bookId, chapterIndex, newTerms)

    fun deleteChapterScopedTerm(bookId: String, chapterIndex: Int, original: String) =
        glossaryStore.deleteChapterScopedTerm(bookId, chapterIndex, original)

    fun promoteChapterTermToBookGlossary(bookId: String, chapterIndex: Int, entry: GlossaryEntry) =
        glossaryStore.promoteChapterTermToBookGlossary(bookId, chapterIndex, entry)

    fun getPreReadCache(bookId: String, chapterIndex: Int): ChapterPreReadResult? =
        glossaryStore.getPreReadCache(bookId, chapterIndex)

    fun savePreReadCache(bookId: String, chapterIndex: Int, result: ChapterPreReadResult) =
        glossaryStore.savePreReadCache(bookId, chapterIndex, result)

    fun savePreReadCacheBatch(bookId: String, entries: Map<Int, ChapterPreReadResult>) =
        glossaryStore.savePreReadCacheBatch(bookId, entries)

    fun clearPreReadWorldviewDelta(bookId: String) = glossaryStore.clearPreReadWorldviewDelta(bookId)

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

    fun getSitePatch(hostname: String): SitePatchRecord? = supportStore.getSitePatch(hostname)

    fun listSitePatches(): List<SitePatchRecord> = supportStore.listSitePatches()

    fun upsertSitePatch(patch: SitePatchRecord) = supportStore.upsertSitePatch(patch)

    fun rollbackSitePatch(hostname: String): SitePatchRecord? = supportStore.rollbackSitePatch(hostname)

    fun deleteSitePatch(hostname: String) = supportStore.deleteSitePatch(hostname)

    fun getWebInlineTranslations(urlKey: String): Map<String, Triple<String, String?, Boolean>> =
        supportStore.getWebInlineTranslations(urlKey)

    fun saveWebInlineTranslation(
        urlKey: String,
        original: String,
        translation: String,
        modelName: String?,
        viaBackup: Boolean,
    ) = supportStore.saveWebInlineTranslation(urlKey, original, translation, modelName, viaBackup)

    fun saveWebInlineTranslationsBatch(urlKey: String, items: List<WebInlineCacheItem>) =
        supportStore.saveWebInlineTranslationsBatch(urlKey, items)

    fun readCacheStats(): CacheStats = supportStore.readCacheStats()

    fun clearUncollectedCache(): Pair<Int, Int> = supportStore.clearUncollectedCache()

    fun listBookmarks(): List<Bookmark> = appSupportDao.listBookmarks().map { it.toDomain() }

    fun addBookmark(bookmark: Bookmark) {
        appSupportDao.insertBookmarkIgnore(
            BookmarkEntity(bookmark.id, bookmark.title, bookmark.url, bookmark.createdAt),
        )
    }

    fun removeBookmark(url: String) {
        appSupportDao.deleteBookmarkByUrl(url)
    }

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

    fun recordUsage(
        bookId: String,
        sourceChars: Long,
        translatedChars: Long,
        inputTokens: Long,
        outputTokens: Long,
        costCny: Double,
    ) = supportStore.recordUsage(bookId, sourceChars, translatedChars, inputTokens, outputTokens, costCny)

    fun readUsageStats(): UsageStats = supportStore.readUsageStats()

    fun resetUsageStats() = supportStore.resetUsageStats()

    // ==================== 全书全文检索（Room FTS4 倒排索引） ====================

    fun searchBlocksInBook(bookId: String, query: String, limit: Int = 80): List<BookSearchHit> =
        BlockFtsIndexer.searchInBook(bookChapterDao, bookId, query, limit)

    private fun urlVariants(rawUrl: String): Triple<String, String, String> {
        val clean = SiteRules.cleanUrl(rawUrl)
        val trimmed = clean.trimEnd('/')
        val withSlash = if (trimmed.isEmpty()) "/" else "$trimmed/"
        val encodedAt = trimmed.replace("@", "%40")
        return Triple(trimmed, withSlash, encodedAt)
    }
}
