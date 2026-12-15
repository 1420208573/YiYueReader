package com.yiyue.reader.backend.db

import android.content.Context
import android.net.Uri
import com.yiyue.reader.backend.db.room.AppSupportDao
import com.yiyue.reader.backend.db.room.BlockFtsIndexer
import com.yiyue.reader.backend.db.room.BookChapterDao
import com.yiyue.reader.backend.db.room.BookmarkEntity
import com.yiyue.reader.backend.db.room.TagEntity
import com.yiyue.reader.backend.extractor.NovelExtractorService
import com.yiyue.reader.backend.extractor.SiteRules
import com.yiyue.reader.backend.importer.LocalBookImporter
import com.yiyue.reader.backend.translator.RealTranslationEngine
import com.yiyue.reader.domain.contract.AppContainer
import com.yiyue.reader.domain.contract.BookmarkRepository
import com.yiyue.reader.domain.contract.BookshelfRepository
import com.yiyue.reader.domain.contract.ReaderRepository
import com.yiyue.reader.domain.contract.SettingsRepository
import com.yiyue.reader.domain.contract.TranslationEngine
import com.yiyue.reader.domain.model.Book
import com.yiyue.reader.domain.model.BookSearchHit
import com.yiyue.reader.domain.model.BookStatus
import com.yiyue.reader.domain.model.Bookmark
import com.yiyue.reader.domain.model.ChapterContent
import com.yiyue.reader.domain.model.ChapterInfo
import com.yiyue.reader.domain.model.ContentBlock
import com.yiyue.reader.domain.model.TextKind
import com.yiyue.reader.domain.model.UpdateCheckResult
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup

private inline fun <T> runCatchingCancellable(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

internal fun isChapterCacheInvalid(cached: ChapterContent?): Boolean {
    if (cached == null || cached.blocks.isEmpty()) return true
    val hasImages = cached.blocks.any { it is ContentBlock.Image }
    val textBlocks = cached.blocks
        .filterIsInstance<ContentBlock.Text>()
        .filter { it.kind != TextKind.DIVIDER && it.original.isNotBlank() }
    if (textBlocks.isEmpty() && !hasImages) return true
    if (!hasImages && textBlocks.size <= 2 && textBlocks.any {
            it.original.startsWith("章节抓取失败") || it.original == "暂无该章节正文内容。"
        }
    ) {
        return true
    }
    // 含插画或已具备完整正文体量（>= 4 段或 >= 320 有效字符）的章节绝不是年龄验证/安全拦截页，
    // 防止正文中正常对白（如 "Just a moment."、"Access denied"、"Are you over 18?"）误判为坏缓存触发重抓。
    val totalEffChars = textBlocks.sumOf { SiteRules.effectiveTextLength(it.original) }
    if (hasImages || textBlocks.size >= 4 || totalEffChars >= 320.0) {
        return false
    }
    return SiteRules.isAgeGateOrErrorText(cached.titleOriginal) ||
        textBlocks.any { SiteRules.isAgeGateOrErrorText(it.original) }
}

class SqlBookshelfRepository(
    private val context: Context,
    private val db: YiYueDatabase,
    private val settingsProvider: () -> SettingsRepository,
    private val extractorProvider: () -> NovelExtractorService,
    private val translatorProvider: () -> TranslationEngine,
    private val healScope: CoroutineScope = AppContainer.appScope,
    private val bookChapterDao: BookChapterDao = db.bookChapterDao,
) : BookshelfRepository {

    init {
        // 启动后静默自愈旧版本入库的年龄验证污染书名（如「需要年龄验证」）
        healScope.launch {
            runCatchingCancellable {
                val polluted = bookChapterDao.listBooks().map { it.toDomain() }.filter {
                    SiteRules.isAgeGateOrErrorText(it.titleOriginal) || SiteRules.isAgeGateOrErrorText(it.titleZh)
                }
                for (b in polluted) {
                    if (runCatchingCancellable { extractorProvider().healBookIfNeeded(b.id) }.getOrDefault(false)) {
                        (translatorProvider() as? RealTranslationEngine)?.let { engine ->
                            runCatchingCancellable { engine.translateBookTitleIfNeeded(b.id) }
                        }
                    }
                }
            }
        }
    }

    override fun observeBooks(): Flow<List<Book>> =
        db.observeTables(YiYueDatabase.T_BOOKS) { bookChapterDao.listBooks().map { it.toDomain() } }

    override fun observeBook(bookId: String): Flow<Book?> =
        db.observeTables(YiYueDatabase.T_BOOKS) { bookChapterDao.getBook(bookId)?.toDomain() }

    override suspend fun getBookSnapshot(bookId: String): Book? = withContext(Dispatchers.IO) {
        bookChapterDao.getBook(bookId)?.toDomain()
    }

    override fun observeTags(): Flow<List<String>> =
        db.observeTables(YiYueDatabase.T_TAGS) { bookChapterDao.listTagNames() }

    override fun observeChapters(bookId: String): Flow<List<ChapterInfo>> =
        db.observeTables(YiYueDatabase.T_CHAPTERS, YiYueDatabase.T_BLOCKS, debounceMs = 150L) {
            db.listChapters(bookId)
        }

    override suspend fun checkForUpdates(): UpdateCheckResult = withContext(Dispatchers.IO) {
        val books = bookChapterDao.listBooks().map { it.toDomain() }.filter {
            it.inShelf && !it.isPrivate && it.status != BookStatus.COMPLETED
        }
        val extractor = extractorProvider()
        val translator = translatorProvider()
        val autoTranslate = settingsProvider().settings.value.translation.autoTranslateUpdates

        var booksWithUpdates = 0
        var totalNewChapters = 0
        var autoTranslatedCount = 0

        for (book in books) {
            if (!book.sourceUrl.startsWith("http")) continue
            val addedIndices = runCatchingCancellable { extractor.refreshBookChapters(book.id, book.sourceUrl) }
                .getOrDefault(emptyList())
            if (addedIndices.isNotEmpty()) {
                booksWithUpdates++
                totalNewChapters += addedIndices.size
                var hasFreshReady = false

                if (autoTranslate && settingsProvider().settings.value.translation.primary.hasKey) {
                    // 发现新章节后自动把最新几章拉取并提前翻成熟肉
                    for (idx in addedIndices.take(3)) {
                        val meta = db.getChapterFetchMeta(book.id, idx) ?: continue
                        runCatchingCancellable {
                            if (!meta.fetched) {
                                extractor.fetchAndSaveChapter(book.id, idx, meta.url)
                            }
                            translator.translateChapter(book.id, idx, startParagraph = 0, onlyMissing = true)
                                .collect { }
                            autoTranslatedCount++
                            hasFreshReady = true
                        }
                    }
                }

                db.updateBookUpdateBadges(book.id, addedIndices.size, hasFreshReady)
            }
        }

        UpdateCheckResult(
            checkedBooks = books.size,
            booksWithUpdates = booksWithUpdates,
            newChapters = totalNewChapters,
            autoTranslateQueued = autoTranslatedCount,
        )
    }

    override suspend fun setPrivate(bookId: String, private: Boolean) = withContext(Dispatchers.IO) {
        db.setBookPrivate(bookId, private)
    }

    override suspend fun setInShelf(bookId: String, inShelf: Boolean) = withContext(Dispatchers.IO) {
        bookChapterDao.setBookInShelf(bookId, if (inShelf) 1 else 0)
    }

    override suspend fun renameBook(bookId: String, newTitle: String) = withContext(Dispatchers.IO) {
        db.renameBookDisplayTitle(bookId, newTitle)
    }

    override suspend fun recognizeBookTitleWithAi(bookId: String): Pair<String, String> = withContext(Dispatchers.IO) {
        extractorProvider().recognizeBookTitleWithAi(bookId)
    }

    override suspend fun setTags(bookId: String, tags: List<String>) = withContext(Dispatchers.IO) {
        bookChapterDao.setBookTags(bookId, tags.distinct().toJsonArrayString())
    }

    override suspend fun createTag(name: String) = withContext(Dispatchers.IO) {
        val clean = name.trim()
        if (clean.isNotEmpty()) {
            bookChapterDao.insertTagIgnore(TagEntity(clean, System.currentTimeMillis()))
        }
    }

    override suspend fun deleteTag(name: String) = withContext(Dispatchers.IO) {
        db.deleteTag(name)
    }

    override suspend fun removeBook(bookId: String) = withContext(Dispatchers.IO) {
        db.deleteBook(bookId)
    }

    override suspend fun markFreshUpdateSeen(bookId: String) = withContext(Dispatchers.IO) {
        bookChapterDao.markBookFreshUpdateSeen(bookId)
    }

    override suspend fun updateReadingProgress(bookId: String, chapterIndex: Int, paragraphIndex: Int, scrollOffset: Int) =
        withContext(Dispatchers.IO) {
            db.updateReadingProgress(bookId, chapterIndex, paragraphIndex, scrollOffset)
        }

    override suspend fun importLocalBook(uri: Uri): Book = withContext(Dispatchers.IO) {
        LocalBookImporter.importFromUri(context, uri, db)
    }

    override suspend fun searchInBook(bookId: String, query: String, limit: Int): List<BookSearchHit> =
        withContext(Dispatchers.IO) {
            BlockFtsIndexer.searchInBook(bookChapterDao, bookId, query, limit)
        }

    override suspend fun refreshBookCatalog(bookId: String): Int = withContext(Dispatchers.IO) {
        val book = bookChapterDao.getBook(bookId)?.toDomain() ?: return@withContext 0
        val probeUrl = book.sourceUrl.takeIf { it.startsWith("http") }
            ?: db.listChapters(bookId).firstOrNull()?.url?.takeIf { it.startsWith("http") }
            ?: return@withContext 0
        extractorProvider().refreshBookChapters(bookId, probeUrl).size
    }
}

class SqlReaderRepository(
    private val db: YiYueDatabase,
    private val extractorProvider: () -> NovelExtractorService,
) : ReaderRepository {

    private companion object {
        private const val MAX_TRACKED_KEYS = 256
    }

    private val probedTailUrls = ConcurrentHashMap.newKeySet<String>()
    private val healedBookIds = ConcurrentHashMap.newKeySet<String>()

    private fun rememberBounded(set: MutableSet<String>, key: String) {
        synchronized(set) {
            if (key !in set && set.size >= MAX_TRACKED_KEYS) {
                set.clear()
            }
            set.add(key)
        }
    }

    override suspend fun loadChapter(bookId: String, chapterIndex: Int): ChapterContent =
        withContext(Dispatchers.IO) {
            val extractor = extractorProvider()
            var targetIdx = chapterIndex

            // 对旧版单章入库或污染书名的书籍做一次性自愈与目录对齐
            if (bookId !in healedBookIds) {
                val book = db.getBook(bookId)
                val chapters = db.listChapters(bookId)
                var healFailed = false
                if (book != null && (chapters.size <= 1 || SiteRules.isAgeGateOrErrorText(book.titleOriginal))) {
                    val curUrl = chapters.firstOrNull { it.index == targetIdx }?.url
                    val healResult = runCatchingCancellable { extractor.healBookIfNeeded(bookId) }
                    if (healResult.isFailure) {
                        healFailed = true
                    }
                    if (!curUrl.isNullOrBlank()) {
                        val updatedList = db.listChapters(bookId)
                        updatedList.firstOrNull { SiteRules.cleanUrl(it.url) == SiteRules.cleanUrl(curUrl) }?.let {
                            targetIdx = it.index
                        }
                    }
                }
                if (!healFailed) {
                    rememberBounded(healedBookIds, bookId)
                }
            }

            val meta = db.getChapterFetchMeta(bookId, targetIdx)
            val cached = db.loadChapterContent(bookId, targetIdx)
            val cachedLooksInvalid = isChapterCacheInvalid(cached)

            if (meta != null && meta.url.startsWith("http") && (!meta.fetched || cachedLooksInvalid)) {
                runCatchingCancellable {
                    val fetched = extractor.fetchAndSaveChapter(bookId, targetIdx, meta.url)
                    rememberBounded(probedTailUrls, "$bookId:${SiteRules.cleanUrl(meta.url)}")
                    return@withContext fetched
                }.onFailure { err ->
                    if (cached != null && cached.blocks.isNotEmpty() && !cachedLooksInvalid) {
                        return@withContext healGluedBlocksIfNeeded(cached)
                    }
                    return@withContext ChapterContent(
                        bookId = bookId,
                        chapterIndex = targetIdx,
                        titleOriginal = db.getChapterMetaTitle(bookId, targetIdx) ?: "Chapter ${targetIdx + 1}",
                        titleZh = null,
                        url = meta.url,
                        blocks = listOf(
                            ContentBlock.Text(
                                index = 0,
                                original = "章节抓取失败：${err.message ?: "请检查网络或先在内置浏览器通过站点验证后重试"}",
                                translation = "章节抓取失败：${err.message ?: "请检查网络或先在内置浏览器通过站点验证后重试"}",
                                kind = TextKind.BODY,
                            ),
                        ),
                        hasPrev = targetIdx > 0,
                        hasNext = targetIdx < (db.listChapters(bookId).size - 1),
                    )
                }
            }

            val loaded = db.loadChapterContent(bookId, targetIdx)
                ?: return@withContext ChapterContent(
                    bookId = bookId,
                    chapterIndex = targetIdx,
                    titleOriginal = "未找到章节",
                    titleZh = null,
                    url = "",
                    blocks = listOf(
                        ContentBlock.Text(0, "暂无该章节正文内容。", "暂无该章节正文内容。"),
                    ),
                    hasPrev = targetIdx > 0,
                    hasNext = false,
                )

            val content = healGluedBlocksIfNeeded(loaded)

            // 如果当前已在末尾章节且尚未探测过下一章，自动后台探测一次目录/nextUrl 以确保「下一章」可点
            if (!content.hasNext && content.url.startsWith("http")) {
                val probeKey = "$bookId:${SiteRules.cleanUrl(content.url)}"
                if (probeKey !in probedTailUrls) {
                    val sourceUrl = db.getBook(bookId)?.sourceUrl ?: content.url
                    val probeResult = runCatchingCancellable {
                        extractor.refreshBookChapters(bookId, sourceUrl, allowRealign = false)
                    }
                    if (probeResult.isSuccess) {
                        rememberBounded(probedTailUrls, probeKey)
                        return@withContext db.loadChapterContent(bookId, targetIdx) ?: content
                    }
                }
            }

            content
        }

    override suspend fun loadCachedChapter(bookId: String, chapterIndex: Int): ChapterContent? =
        withContext(Dispatchers.IO) {
            db.loadChapterContent(bookId, chapterIndex)
        }

    /** 老缓存无缝自愈：自动拆开旧版本抓成的未翻译粘连段落块，同时 100% 保留已有译文不动 */
    private fun healGluedBlocksIfNeeded(content: ChapterContent): ChapterContent {
        val hasGluedUntranslated = content.blocks.any { blk ->
            blk is ContentBlock.Text &&
                blk.kind == TextKind.BODY &&
                blk.translation.isNullOrBlank() &&
                SiteRules.splitGluedParagraphs(blk.original).size > 1
        }
        if (!hasGluedUntranslated) return content

        val healedBlocks = buildList {
            for (blk in content.blocks) {
                when (blk) {
                    is ContentBlock.Image -> add(blk.copy(index = size))
                    is ContentBlock.Text -> {
                        if (blk.kind == TextKind.BODY && blk.translation.isNullOrBlank()) {
                            val parts = SiteRules.splitGluedParagraphs(blk.original)
                            if (parts.size > 1) {
                                for (part in parts) {
                                    val kind = if (SiteRules.sceneBreakRegex.matches(part)) TextKind.DIVIDER else TextKind.BODY
                                    add(
                                        ContentBlock.Text(
                                            index = size,
                                            original = part,
                                            translation = if (kind == TextKind.DIVIDER) part else null,
                                            kind = kind,
                                        ),
                                    )
                                }
                                continue
                            }
                        }
                        add(blk.copy(index = size))
                    }
                }
            }
        }
        val healed = content.copy(blocks = healedBlocks)
        db.saveChapterContent(healed, preserveExistingTranslations = true)
        return healed
    }

    override suspend fun refetchChapter(bookId: String, chapterIndex: Int): ChapterContent =
        withContext(Dispatchers.IO) {
            val meta = db.getChapterFetchMeta(bookId, chapterIndex)
                ?: return@withContext loadChapter(bookId, chapterIndex)
            if (!meta.url.startsWith("http")) return@withContext loadChapter(bookId, chapterIndex)
            extractorProvider().fetchAndSaveChapter(bookId, chapterIndex, meta.url)
        }

    override suspend fun repairSiteWithAi(bookId: String, chapterIndex: Int): Pair<ChapterContent, String> =
        withContext(Dispatchers.IO) {
            val meta = db.getChapterFetchMeta(bookId, chapterIndex)
                ?: throw IllegalStateException("找不到当前章节地址，无法诊断网页结构")
            val extractor = extractorProvider()
            val html = extractor.fetchHtml(meta.url)
            val doc = Jsoup.parse(html, meta.url)
            val rule = SiteRules.match(meta.url, db)
            val hintsJson = extractor.collectDomHintsFromDoc(doc, meta.url, rule)
            val patch = extractor.repairSiteWithAi(meta.url, hintsJson)
            val refreshed = extractor.fetchAndSaveChapter(bookId, chapterIndex, meta.url)
            refreshed to "AI 提取优化已生效（${patch.reason}）"
        }

    override suspend fun resetSiteRule(bookId: String, chapterIndex: Int): ChapterContent =
        withContext(Dispatchers.IO) {
            val meta = db.getChapterFetchMeta(bookId, chapterIndex)
            val host = meta?.url?.let {
                runCatchingCancellable { Uri.parse(it).host.orEmpty().lowercase() }.getOrDefault("")
            }.orEmpty()
            if (host.isNotEmpty()) db.deleteSitePatch(host)
            refetchChapter(bookId, chapterIndex)
        }

    override suspend fun openOrAppendChapterUrl(bookId: String, targetUrl: String, fallbackTitle: String): Int =
        withContext(Dispatchers.IO) {
            db.findOrAppendChapter(bookId, targetUrl, fallbackTitle)
        }

    override suspend fun saveManualTranslation(
        bookId: String,
        chapterIndex: Int,
        paragraphIndex: Int,
        text: String,
    ) = withContext(Dispatchers.IO) {
        db.saveParagraphTranslation(
            bookId = bookId,
            chapterIndex = chapterIndex,
            paragraphIndex = paragraphIndex,
            translation = text,
            modelName = null,
            viaBackup = false,
            manuallyEdited = true,
        )
    }
}

class SqlBookmarkRepository(
    private val db: YiYueDatabase,
    private val appSupportDao: AppSupportDao = db.appSupportDao,
) : BookmarkRepository {

    override fun observeBookmarks(): Flow<List<Bookmark>> =
        db.observeTables(YiYueDatabase.T_BOOKMARKS) { appSupportDao.listBookmarks().map { it.toDomain() } }

    override suspend fun add(title: String, url: String) = withContext(Dispatchers.IO) {
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty()) return@withContext
        appSupportDao.insertBookmarkIgnore(
            BookmarkEntity(
                id = UUID.randomUUID().toString(),
                title = title.trim().ifEmpty { cleanUrl },
                url = cleanUrl,
                createdAt = System.currentTimeMillis(),
            ),
        )
        Unit
    }

    override suspend fun remove(url: String) = withContext(Dispatchers.IO) {
        appSupportDao.deleteBookmarkByUrl(url)
    }
}
