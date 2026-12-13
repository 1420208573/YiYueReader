package com.yiyue.reader.backend.glossary

import com.yiyue.reader.backend.db.YiYueDatabase
import com.yiyue.reader.backend.db.room.BookChapterDao
import com.yiyue.reader.backend.db.room.GlossaryDataStore
import com.yiyue.reader.backend.db.room.SafeRenameStore
import com.yiyue.reader.backend.extractor.NovelExtractorService
import com.yiyue.reader.backend.translator.LlmHttpClient
import com.yiyue.reader.backend.translator.LlmRefusalException
import com.yiyue.reader.domain.contract.GlossaryRepository
import com.yiyue.reader.domain.contract.SettingsRepository
import com.yiyue.reader.domain.model.ChapterPreReadResult
import com.yiyue.reader.domain.model.ContentBlock
import com.yiyue.reader.domain.model.Gender
import com.yiyue.reader.domain.model.GlossaryCandidate
import com.yiyue.reader.domain.model.GlossaryCategory
import com.yiyue.reader.domain.model.GlossaryEntry
import com.yiyue.reader.domain.model.GlossaryScanProgress
import com.yiyue.reader.domain.model.PreReadTermCandidate
import com.yiyue.reader.domain.model.RenameApplyResult
import com.yiyue.reader.domain.model.RenamePreview
import com.yiyue.reader.domain.model.TextKind
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 词典、章节级专业术语、开翻前预读与世界观设定仓储（直连 Room DAO/Store，零 org.json 依赖）。
 */
class RealGlossaryRepository(
    private val db: YiYueDatabase,
    private val settingsRepo: SettingsRepository,
    private val llmClient: LlmHttpClient,
    private val extractorProvider: () -> NovelExtractorService,
    private val bookChapterDao: BookChapterDao = db.bookChapterDao,
    private val glossaryStore: GlossaryDataStore = db.glossaryStore,
    private val safeRenameStore: SafeRenameStore = db.safeRenameStore,
) : GlossaryRepository {

    companion object {
        /** 世界观设定集硬上限（AI 建议控制在 400~620 字，保存/合并/系统提示词注入统一使用此红线） */
        const val MAX_WORLDVIEW_CHARS = 800
        private const val MAX_PREREAD_MEM_CACHE_SIZE = 64
        private const val CHAPTER_FETCH_TIMEOUT_MS = 12_000L
        private const val SCAN_LLM_TIMEOUT_SEC = 40
        private const val MIN_SUPPLEMENTAL_LOCAL_CHARS = 2400
        private const val MIN_INITIAL_LOCAL_CHARS = 4500

        internal fun planScanChapterIndices(
            totalChapters: Int,
            readingChapterIndex: Int,
            chapterCount: Int,
            fetchedIndices: Set<Int>,
            isSupplemental: Boolean,
        ): List<Int> = GlossarySamplingAndParsing.planScanChapterIndices(
            totalChapters,
            readingChapterIndex,
            chapterCount,
            fetchedIndices,
            isSupplemental,
        )

        internal fun sampleMultiChapterParagraphs(
            chapterParagraphs: List<Pair<Int, List<String>>>,
            maxTotalChars: Int,
            priorityChapterIndex: Int,
        ): Pair<List<String>, List<Int>> = GlossarySamplingAndParsing.sampleMultiChapterParagraphs(
            chapterParagraphs,
            maxTotalChars,
            priorityChapterIndex,
        )

        internal fun parseGlossaryImportText(bookId: String, text: String): List<GlossaryEntry> =
            GlossarySamplingAndParsing.parseGlossaryImportText(bookId, text)
    }

    private val preReadCache = ConcurrentHashMap<String, ChapterPreReadResult>()
    private val inFlightPreReads = ConcurrentHashMap<String, CompletableDeferred<ChapterPreReadResult>>()

    override fun observeEntries(bookId: String): Flow<List<GlossaryEntry>> =
        db.observeTables(YiYueDatabase.T_GLOSSARY) { glossaryStore.listGlossary(bookId) }

    override suspend fun upsert(entry: GlossaryEntry) = withContext(Dispatchers.IO) {
        glossaryStore.upsertGlossary(entry)
    }

    override suspend fun delete(entryId: String) = withContext(Dispatchers.IO) {
        glossaryStore.deleteGlossary(entryId)
    }

    override suspend fun scanCandidates(
        bookId: String,
        chapterCount: Int,
        onProgress: ((GlossaryScanProgress) -> Unit)?,
    ): List<GlossaryCandidate> =
        withContext(Dispatchers.IO) {
            val prefs = settingsRepo.settings.value.translation
            if (!prefs.primary.hasKey && !(prefs.backupEnabled && prefs.backup.hasKey)) {
                throw IllegalStateException("请先在「任务与设置」填写主力接口 API Key")
            }

            val book = bookChapterDao.getBook(bookId)?.toDomain() ?: return@withContext emptyList()
            val bookGlossary = glossaryStore.listGlossary(bookId)
            val readingChapterTerms = glossaryStore.getChapterScopedTerms(bookId, book.readingChapterIndex)
            val existingOriginals = (bookGlossary + readingChapterTerms).map { it.original.lowercase() }.toSet()
            val needWorldview = book.worldviewNote.isNullOrBlank()
            val isSupplemental = !needWorldview && bookGlossary.isNotEmpty()
            val maxSampleChars = if (isSupplemental) 4800 else 6000

            onProgress?.invoke(
                GlossaryScanProgress(
                    stage = "正在准备章节样本",
                    detail = if (isSupplemental) "优先读取当前阅读第 ${book.readingChapterIndex + 1} 章及已缓存邻近章节…" else "正在读取前几章与当前章缓存…",
                    completedSteps = 0,
                    totalSteps = 3,
                ),
            )

            val (allParagraphs, scannedIndices) = collectBookSampleParagraphs(
                bookId = bookId,
                chapterCount = chapterCount,
                maxChars = maxSampleChars,
                isSupplemental = isSupplemental,
                onProgress = onProgress,
            )
            if (allParagraphs.isEmpty()) {
                throw IllegalStateException("未读取到正文章节内容，请先打开任意一章加载正文后再试")
            }

            val sampleText = allParagraphs.joinToString("\n").take(maxSampleChars).trim()
            val chapterLabel = scannedIndices.joinToString("、") { "第${it + 1}章" }
            onProgress?.invoke(
                GlossaryScanProgress(
                    stage = "正在调用 AI 分析",
                    detail = "已采样 $chapterLabel（约 ${sampleText.length} 字），正在提取角色与专业术语…",
                    completedSteps = 1,
                    totalSteps = 3,
                ),
            )

            val arraySysPrompt = "你是一个精准的小说专有名词、人名与专业术语提取助手。只输出合法的 JSON 数组，不要输出任何代码块标记或多余文字。"
            val mergedSysPrompt = "你是一个精准的小说译审专家与专有名词提取助手。只输出合法的 JSON 对象，不要输出任何 Markdown 代码块标记或多余解释。"
            val sysPrompt = if (needWorldview) mergedSysPrompt else arraySysPrompt
            val fullPrompt = GlossaryPromptsAndWorldview.buildScanPrompt(
                existingOriginals = existingOriginals,
                textBody = sampleText,
                includeWorldview = needWorldview,
                isSupplemental = isSupplemental,
                bookTitle = book.displayTitle,
            )

            val raw = try {
                llmClient.completeJsonWithFailover(
                    prefs = prefs,
                    systemPrompt = sysPrompt,
                    userPrompt = fullPrompt,
                    readTimeoutSec = SCAN_LLM_TIMEOUT_SEC,
                    preferStreaming = prefs.stream,
                    onStatus = { msg ->
                        onProgress?.invoke(
                            GlossaryScanProgress(
                                stage = "AI 分析中",
                                detail = msg,
                                completedSteps = 1,
                                totalSteps = 3,
                            ),
                        )
                    },
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (refusal: LlmRefusalException) {
                onProgress?.invoke(
                    GlossaryScanProgress(
                        stage = "切换脱敏摘要重试",
                        detail = "原文触发接口审查，正在用安全专有名词摘要重试…",
                        completedSteps = 1,
                        totalSteps = 3,
                    ),
                )
                val sanitizedDigest = GlossarySamplingAndParsing.buildSanitizedProperNounDigest(allParagraphs, existingOriginals)
                if (sanitizedDigest.isBlank()) throw refusal
                llmClient.completeJsonWithFailover(
                    prefs = prefs,
                    systemPrompt = arraySysPrompt,
                    userPrompt = GlossaryPromptsAndWorldview.buildScanPrompt(
                        existingOriginals = existingOriginals,
                        textBody = sanitizedDigest,
                        includeWorldview = false,
                        isSupplemental = isSupplemental,
                        bookTitle = book.displayTitle,
                    ),
                    readTimeoutSec = SCAN_LLM_TIMEOUT_SEC,
                    preferStreaming = prefs.stream,
                    onStatus = { msg ->
                        onProgress?.invoke(
                            GlossaryScanProgress(
                                stage = "脱敏重试中",
                                detail = msg,
                                completedSteps = 1,
                                totalSteps = 3,
                            ),
                        )
                    },
                )
            }

            onProgress?.invoke(
                GlossaryScanProgress(
                    stage = "正在整理结果",
                    detail = "解析候选词条并同步当前章预读状态…",
                    completedSteps = 2,
                    totalSteps = 3,
                ),
            )

            val parsed = GlossarySamplingAndParsing.parseScanResponse(raw, existingOriginals, MAX_WORLDVIEW_CHARS)

            if (needWorldview) {
                val parsedWorldview = parsed.worldview
                if (!parsedWorldview.isNullOrBlank()) {
                    bookChapterDao.updateBookWorldview(bookId, parsedWorldview.trim().takeIf { it.isNotEmpty() })
                    invalidatePreReadWorldviewCache(bookId)
                } else if (bookChapterDao.getBookWorldview(bookId).isNullOrBlank()) {
                    onProgress?.invoke(
                        GlossaryScanProgress(
                            stage = "正在补全世界观设定",
                            detail = "复用已采样本生成本书世界观与人物口吻…",
                            completedSteps = 2,
                            totalSteps = 3,
                        ),
                    )
                    try {
                        generateWorldviewFromParagraphs(
                            bookId = bookId,
                            bookTitle = book.displayTitle,
                            existingWorldview = book.worldviewNote,
                            allParagraphs = allParagraphs,
                        )
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        // 兜底生成世界观失败时不阻塞词条结果
                    }
                }
            }

            val coveredMarker = ChapterPreReadResult()
            val coveredBatch = LinkedHashMap<Int, ChapterPreReadResult>(scannedIndices.size)
            for (chIdx in scannedIndices) {
                putPreReadMemCache("$bookId:$chIdx", coveredMarker)
                coveredBatch[chIdx] = coveredMarker
            }
            glossaryStore.savePreReadCacheBatch(bookId, coveredBatch)

            onProgress?.invoke(
                GlossaryScanProgress(
                    stage = "扫描完成",
                    detail = if (parsed.candidates.isEmpty()) "未发现新词条" else "发现 ${parsed.candidates.size} 项候选词条",
                    completedSteps = 3,
                    totalSteps = 3,
                ),
            )

            parsed.candidates
        }

    private suspend fun collectBookSampleParagraphs(
        bookId: String,
        chapterCount: Int,
        maxChars: Int,
        isSupplemental: Boolean = false,
        onProgress: ((GlossaryScanProgress) -> Unit)? = null,
    ): Pair<List<String>, List<Int>> {
        val book = bookChapterDao.getBook(bookId)?.toDomain() ?: return emptyList<String>() to emptyList()
        val chapterCountInDb = bookChapterDao.countChapters(bookId)
        val totalAvailable = chapterCountInDb.coerceAtLeast(book.totalChapters).coerceAtLeast(1)
        val readingIdx = book.readingChapterIndex.coerceIn(0, totalAvailable - 1)
        val fetchedIndices = LinkedHashSet(bookChapterDao.listFetchedChapterIndices(bookId))
        val plannedIndices = planScanChapterIndices(
            totalChapters = totalAvailable,
            readingChapterIndex = readingIdx,
            chapterCount = chapterCount,
            fetchedIndices = fetchedIndices,
            isSupplemental = isSupplemental,
        )

        fun readChapterParagraphs(idx: Int): List<String> {
            return bookChapterDao.listBlocksForChapter(bookId, idx)
                .filter { it.blockType == "TEXT" && it.textKind != TextKind.DIVIDER.name && it.original.isNotBlank() }
                .map { it.original }
        }

        val loadedByIndex = LinkedHashMap<Int, List<String>>()
        val missingIndices = mutableListOf<Int>()
        var localCharTotal = 0
        for (idx in plannedIndices) {
            if (idx in fetchedIndices) {
                val paras = readChapterParagraphs(idx)
                if (paras.isNotEmpty()) {
                    loadedByIndex[idx] = paras
                    localCharTotal += paras.sumOf { it.length + 1 }
                } else {
                    missingIndices.add(idx)
                }
            } else {
                missingIndices.add(idx)
            }
        }

        val hasReadingLocally = loadedByIndex[readingIdx]?.isNotEmpty() == true
        val minLocalEnough = if (isSupplemental) MIN_SUPPLEMENTAL_LOCAL_CHARS else MIN_INITIAL_LOCAL_CHARS
        val shouldFetchMissing = missingIndices.isNotEmpty() && (!hasReadingLocally || localCharTotal < minLocalEnough)

        if (shouldFetchMissing) {
            val fetchCap = if (isSupplemental && hasReadingLocally) 1 else 2
            val toFetch = missingIndices.take(fetchCap).mapNotNull { idx ->
                val ch = bookChapterDao.getChapter(bookId, idx)
                if (ch != null && ch.url.startsWith("http")) idx to ch.url else null
            }
            if (toFetch.isNotEmpty()) {
                val fetchNames = toFetch.joinToString("、") { "第${it.first + 1}章" }
                onProgress?.invoke(
                    GlossaryScanProgress(
                        stage = "正在抓取未缓存章节",
                        detail = "并发获取 $fetchNames 正文（单章限时 ${CHAPTER_FETCH_TIMEOUT_MS / 1000} 秒）…",
                        completedSteps = 0,
                        totalSteps = 3,
                    ),
                )
                coroutineScope {
                    toFetch.map { (idx, url) ->
                        async {
                            withTimeoutOrNull(CHAPTER_FETCH_TIMEOUT_MS) {
                                runCatching { extractorProvider().fetchAndSaveChapter(bookId, idx, url) }
                            }
                            idx
                        }
                    }.awaitAll()
                }
                for ((idx, _) in toFetch) {
                    val paras = readChapterParagraphs(idx)
                    if (paras.isNotEmpty()) {
                        loadedByIndex[idx] = paras
                    }
                }
            }
        }

        if (loadedByIndex.isEmpty() && fetchedIndices.isNotEmpty()) {
            for (idx in fetchedIndices.take(2)) {
                val paras = readChapterParagraphs(idx)
                if (paras.isNotEmpty()) loadedByIndex[idx] = paras
            }
        }

        val orderedChapters = plannedIndices.mapNotNull { idx ->
            loadedByIndex[idx]?.takeIf { it.isNotEmpty() }?.let { idx to it }
        }.ifEmpty { loadedByIndex.entries.map { it.key to it.value } }

        return sampleMultiChapterParagraphs(
            chapterParagraphs = orderedChapters,
            maxTotalChars = maxChars,
            priorityChapterIndex = readingIdx,
        )
    }

    override suspend fun acceptCandidates(bookId: String, candidates: List<GlossaryCandidate>) =
        withContext(Dispatchers.IO) {
            val entries = candidates.mapNotNull { c ->
                val cleanOrig = c.original.trim()
                val cleanTrans = c.suggestedTranslation.trim()
                if (cleanOrig.isEmpty() || cleanTrans.isEmpty()) {
                    null
                } else {
                    GlossaryEntry(
                        id = UUID.randomUUID().toString(),
                        bookId = bookId,
                        original = cleanOrig,
                        translation = cleanTrans,
                        category = c.category,
                        gender = c.gender,
                        note = c.evidence.trim().take(60),
                        autoAdded = false,
                    )
                }
            }
            if (entries.isNotEmpty()) {
                glossaryStore.upsertGlossaryBatch(entries)
            }
        }

    override fun observeChapterTerms(bookId: String, chapterIndex: Int): Flow<List<GlossaryEntry>> =
        db.observeTables(YiYueDatabase.T_GLOSSARY) { glossaryStore.getChapterScopedTerms(bookId, chapterIndex) }

    override suspend fun getChapterTerms(bookId: String, chapterIndex: Int): List<GlossaryEntry> =
        withContext(Dispatchers.IO) {
            glossaryStore.getChapterScopedTerms(bookId, chapterIndex)
        }

    override suspend fun saveChapterTerms(bookId: String, chapterIndex: Int, terms: List<GlossaryEntry>) =
        withContext(Dispatchers.IO) {
            glossaryStore.saveChapterScopedTerms(bookId, chapterIndex, terms)
        }

    override suspend fun deleteChapterTerm(bookId: String, chapterIndex: Int, original: String) =
        withContext(Dispatchers.IO) {
            glossaryStore.deleteChapterScopedTerm(bookId, chapterIndex, original)
        }

    override suspend fun promoteChapterTermToBookGlossary(bookId: String, chapterIndex: Int, entry: GlossaryEntry) =
        withContext(Dispatchers.IO) {
            glossaryStore.promoteChapterTermToBookGlossary(bookId, chapterIndex, entry)
        }

    override suspend fun markChapterPreReadReviewed(bookId: String, chapterIndex: Int) =
        withContext(Dispatchers.IO) {
            val empty = ChapterPreReadResult()
            putPreReadMemCache("$bookId:$chapterIndex", empty)
            glossaryStore.savePreReadCache(bookId, chapterIndex, empty)
        }

    override suspend fun preReadChapter(
        bookId: String,
        chapterIndex: Int,
        forceRefresh: Boolean,
    ): ChapterPreReadResult = withContext(Dispatchers.IO) {
        val currentWorldview = bookChapterDao.getBookWorldview(bookId)?.trim().orEmpty()
        val cacheKey = "$bookId:$chapterIndex"
        val existingGlossary = glossaryStore.listGlossary(bookId)
        val chapterScopedTerms = glossaryStore.getChapterScopedTerms(bookId, chapterIndex)
        val existingOriginals = (existingGlossary + chapterScopedTerms).map { it.original.lowercase() }.toSet()

        if (!forceRefresh) {
            preReadCache[cacheKey]?.let { cached ->
                return@withContext filterPreReadForCurrentState(cached, existingOriginals, currentWorldview)
            }
            glossaryStore.getPreReadCache(bookId, chapterIndex)?.let { persisted ->
                putPreReadMemCache(cacheKey, persisted)
                return@withContext filterPreReadForCurrentState(persisted, existingOriginals, currentWorldview)
            }
        }

        val prefs = settingsRepo.settings.value.translation
        if (!prefs.primary.hasKey && !(prefs.backupEnabled && prefs.backup.hasKey)) {
            throw IllegalStateException("请先在「任务与设置」填写主力接口 API Key")
        }

        val ownedDeferred: CompletableDeferred<ChapterPreReadResult> = if (!forceRefresh) {
            val candidate = CompletableDeferred<ChapterPreReadResult>()
            val existing = inFlightPreReads.putIfAbsent(cacheKey, candidate)
            if (existing != null) {
                val shared = try {
                    existing.await()
                } catch (ce: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    null
                }
                if (shared != null) {
                    return@withContext filterPreReadForCurrentState(shared, existingOriginals, currentWorldview)
                }
                val retry = CompletableDeferred<ChapterPreReadResult>()
                val race = inFlightPreReads.putIfAbsent(cacheKey, retry)
                if (race != null) {
                    val sharedRetry = race.await()
                    return@withContext filterPreReadForCurrentState(sharedRetry, existingOriginals, currentWorldview)
                }
                retry
            } else {
                candidate
            }
        } else {
            val fresh = CompletableDeferred<ChapterPreReadResult>()
            inFlightPreReads[cacheKey] = fresh
            fresh
        }

        try {
            if (!forceRefresh) {
                preReadCache[cacheKey]?.let { cached ->
                    ownedDeferred.complete(cached)
                    return@withContext filterPreReadForCurrentState(cached, existingOriginals, currentWorldview)
                }
            }

            val chMeta = bookChapterDao.getChapter(bookId, chapterIndex)
            if (chMeta != null && chMeta.fetched != 1 && chMeta.url.startsWith("http")) {
                runCatching { extractorProvider().fetchAndSaveChapter(bookId, chapterIndex, chMeta.url) }
            }
            val blocks = bookChapterDao.listBlocksForChapter(bookId, chapterIndex)
            if (chMeta == null && blocks.isEmpty()) {
                throw IllegalStateException("未读取到当前章节内容")
            }

            val paras = blocks
                .filter { it.blockType == "TEXT" && it.textKind != TextKind.DIVIDER.name && it.original.isNotBlank() }
                .map { it.original }
            if (paras.isEmpty()) {
                val empty = ChapterPreReadResult()
                ownedDeferred.complete(empty)
                return@withContext empty
            }

            val fullText = paras.joinToString("\n\n")
            val chapterSample = if (fullText.length <= 15000) {
                fullText
            } else {
                val head = fullText.take(7500)
                val midStart = (fullText.length / 2 - 2000).coerceAtLeast(head.length)
                val mid = fullText.substring(midStart, (midStart + 4000).coerceAtMost(fullText.length))
                val tail = fullText.takeLast(3500)
                "$head\n\n[...中段节选...]\n$mid\n\n[...章末节选...]\n$tail"
            }

            val sysPrompt = "你是一名屡获殊荣的小说上下文译审与世界观设定专家。只输出合法的 JSON 对象，不要输出任何 Markdown 代码块标记或多余解释。"
            val userPrompt = GlossaryPromptsAndWorldview.buildPreReadPrompt(existingOriginals, currentWorldview, chapterSample)

            val raw = try {
                llmClient.completeJsonWithFailover(
                    prefs = prefs,
                    systemPrompt = sysPrompt,
                    userPrompt = userPrompt,
                    readTimeoutSec = SCAN_LLM_TIMEOUT_SEC,
                    preferStreaming = prefs.stream,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (refusal: LlmRefusalException) {
                val fallbackDigest = GlossarySamplingAndParsing.buildSanitizedIdiomDigest(paras, existingOriginals)
                if (fallbackDigest.isBlank()) {
                    val empty = ChapterPreReadResult()
                    ownedDeferred.complete(empty)
                    return@withContext empty
                }
                llmClient.completeJsonWithFailover(
                    prefs = prefs,
                    systemPrompt = sysPrompt,
                    userPrompt = GlossaryPromptsAndWorldview.buildPreReadPrompt(existingOriginals, currentWorldview, fallbackDigest),
                    readTimeoutSec = SCAN_LLM_TIMEOUT_SEC,
                    preferStreaming = prefs.stream,
                )
            }

            val parsed = GlossarySamplingAndParsing.parsePreReadResult(raw, existingOriginals)
            putPreReadMemCache(cacheKey, parsed)
            glossaryStore.savePreReadCache(bookId, chapterIndex, parsed)
            ownedDeferred.complete(parsed)
            parsed
        } catch (t: Throwable) {
            ownedDeferred.completeExceptionally(t)
            throw t
        } finally {
            inFlightPreReads.remove(cacheKey, ownedDeferred)
        }
    }

    private fun filterPreReadForCurrentState(
        cached: ChapterPreReadResult,
        existingOriginals: Set<String>,
        currentWorldview: String,
    ): ChapterPreReadResult {
        val filteredTerms = cached.terms.filter { it.original.lowercase() !in existingOriginals }
        val delta = if (currentWorldview.isNotEmpty() && cached.worldviewDelta.length > 260) {
            ""
        } else {
            cached.worldviewDelta
        }
        return ChapterPreReadResult(terms = filteredTerms, worldviewDelta = delta)
    }

    private fun putPreReadMemCache(cacheKey: String, result: ChapterPreReadResult) {
        if (!preReadCache.containsKey(cacheKey) && preReadCache.size >= MAX_PREREAD_MEM_CACHE_SIZE) {
            val excess = preReadCache.size - MAX_PREREAD_MEM_CACHE_SIZE + 1
            preReadCache.keys.take(excess).forEach { preReadCache.remove(it) }
        }
        preReadCache[cacheKey] = result
    }

    override suspend fun acceptPreReadTerms(bookId: String, terms: List<PreReadTermCandidate>) =
        withContext(Dispatchers.IO) {
            val entries = terms.mapNotNull { t ->
                val cleanOrig = t.original.trim()
                val cleanTrans = t.contextualMeaning.trim()
                if (cleanOrig.isEmpty() || cleanTrans.isEmpty()) {
                    null
                } else {
                    GlossaryEntry(
                        id = UUID.randomUUID().toString(),
                        bookId = bookId,
                        original = cleanOrig,
                        translation = cleanTrans,
                        category = t.category,
                        gender = null,
                        note = t.buildNote(),
                        autoAdded = false,
                    )
                }
            }
            if (entries.isNotEmpty()) {
                glossaryStore.upsertGlossaryBatch(entries)
            }
        }

    override suspend fun generateOrRefreshWorldview(bookId: String, chapterCount: Int): String =
        withContext(Dispatchers.IO) {
            val prefs = settingsRepo.settings.value.translation
            if (!prefs.primary.hasKey && !(prefs.backupEnabled && prefs.backup.hasKey)) {
                throw IllegalStateException("请先在「任务与设置」填写主力接口 API Key")
            }

            val book = bookChapterDao.getBook(bookId)?.toDomain() ?: throw IllegalStateException("未找到该书籍")
            val (allParagraphs, _) = collectBookSampleParagraphs(
                bookId = bookId,
                chapterCount = chapterCount,
                maxChars = 7000,
                isSupplemental = false,
            )
            if (allParagraphs.isEmpty()) {
                throw IllegalStateException("未读取到正文章节内容，请先打开任意一章加载正文后再试")
            }

            generateWorldviewFromParagraphs(
                bookId = bookId,
                bookTitle = book.displayTitle,
                existingWorldview = book.worldviewNote,
                allParagraphs = allParagraphs,
            )
        }

    private suspend fun generateWorldviewFromParagraphs(
        bookId: String,
        bookTitle: String,
        existingWorldview: String?,
        allParagraphs: List<String>,
    ): String {
        val prefs = settingsRepo.settings.value.translation
        val existingGlossary = glossaryStore.listGlossary(bookId).take(35)
        val glossaryHint = if (existingGlossary.isEmpty()) {
            "暂无"
        } else {
            existingGlossary.joinToString("；") { "${it.original}=${it.translation}" }
        }

        val sampleText = allParagraphs.joinToString("\n").take(6500).trim()
        val sysPrompt = "你是一位资深小说译审总监。请提炼精准、紧凑的全书通用《世界观与人物口吻设定集》，只输出纯文本设定集，不要寒暄或代码块。"

        val raw = try {
            llmClient.completeJsonWithFailover(
                prefs = prefs,
                systemPrompt = sysPrompt,
                userPrompt = GlossaryPromptsAndWorldview.buildWorldviewPrompt(bookTitle, glossaryHint, existingWorldview, sampleText),
                readTimeoutSec = SCAN_LLM_TIMEOUT_SEC,
                preferStreaming = prefs.stream,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (refusal: LlmRefusalException) {
            val safeParas = allParagraphs.filterNot {
                Regex("""\b(?:sex|fuck|cock|dick|pussy|cum|rape|slut|whore|naked|orgasm|blowjob)\w*\b""", RegexOption.IGNORE_CASE).containsMatchIn(it)
            }
            val safeText = safeParas.joinToString("\n").take(5500)
                .ifBlank { GlossarySamplingAndParsing.buildSanitizedProperNounDigest(allParagraphs, emptySet()) }
            if (safeText.isBlank()) throw refusal
            llmClient.completeJsonWithFailover(
                prefs = prefs,
                systemPrompt = sysPrompt,
                userPrompt = GlossaryPromptsAndWorldview.buildWorldviewPrompt(bookTitle, glossaryHint, existingWorldview, safeText),
                readTimeoutSec = SCAN_LLM_TIMEOUT_SEC,
                preferStreaming = prefs.stream,
            )
        }

        val cleaned = GlossarySamplingAndParsing.stripCodeFence(raw).take(MAX_WORLDVIEW_CHARS).trim()
        if (cleaned.isBlank()) throw IllegalStateException("AI 未返回有效的世界观设定")
        bookChapterDao.updateBookWorldview(bookId, cleaned)
        invalidatePreReadWorldviewCache(bookId)
        return cleaned
    }

    override suspend fun evolveWorldviewWithDelta(bookId: String, delta: String): String =
        withContext(Dispatchers.IO) {
            val cleanDelta = delta.trim()
            val existing = bookChapterDao.getBookWorldview(bookId)?.trim().orEmpty()
            if (cleanDelta.isEmpty()) return@withContext existing

            if (existing.isEmpty()) {
                val initial = cleanDelta.take(MAX_WORLDVIEW_CHARS).trim()
                bookChapterDao.updateBookWorldview(bookId, initial.takeIf { it.isNotEmpty() })
                invalidatePreReadWorldviewCache(bookId)
                return@withContext initial
            }

            val prefs = settingsRepo.settings.value.translation
            val merged = runCatching {
                val sysPrompt = "你是一位小说设定档案管理员。请将新增设定融入原世界观设定集中并做精炼控长，只输出合并后的设定集正文，不要任何多余解释。"
                val userPrompt = GlossaryPromptsAndWorldview.buildWorldviewEvolvePrompt(existing, cleanDelta, MAX_WORLDVIEW_CHARS)
                GlossarySamplingAndParsing.stripCodeFence(
                    llmClient.completeJsonWithFailover(
                        prefs = prefs,
                        systemPrompt = sysPrompt,
                        userPrompt = userPrompt,
                        readTimeoutSec = 25,
                        preferStreaming = prefs.stream,
                    ),
                ).take(MAX_WORLDVIEW_CHARS).trim()
            }.getOrElse { err ->
                if (err is CancellationException) throw err
                GlossaryPromptsAndWorldview.mergeWorldviewOfflineSafe(existing, cleanDelta, MAX_WORLDVIEW_CHARS)
            }.ifBlank {
                GlossaryPromptsAndWorldview.mergeWorldviewOfflineSafe(existing, cleanDelta, MAX_WORLDVIEW_CHARS)
            }.take(MAX_WORLDVIEW_CHARS).trim()

            bookChapterDao.updateBookWorldview(bookId, merged.takeIf { it.isNotEmpty() })
            invalidatePreReadWorldviewCache(bookId)
            merged
        }

    override suspend fun saveWorldview(bookId: String, worldview: String) = withContext(Dispatchers.IO) {
        bookChapterDao.updateBookWorldview(bookId, worldview.trim().take(MAX_WORLDVIEW_CHARS).takeIf { it.isNotEmpty() })
        invalidatePreReadWorldviewCache(bookId)
    }

    private fun invalidatePreReadWorldviewCache(bookId: String) {
        val prefix = "$bookId:"
        for ((k, v) in preReadCache.entries) {
            if (k.startsWith(prefix) && v.worldviewDelta.isNotEmpty()) {
                preReadCache[k] = v.copy(worldviewDelta = "")
            }
        }
        glossaryStore.clearPreReadWorldviewDelta(bookId)
    }

    override suspend fun importFromText(bookId: String, text: String): Int = withContext(Dispatchers.IO) {
        val entries = parseGlossaryImportText(bookId, text)
        if (entries.isNotEmpty()) {
            glossaryStore.upsertGlossaryBatch(entries)
        }
        entries.size
    }

    override suspend fun exportAsText(bookId: String): String = withContext(Dispatchers.IO) {
        val wv = bookChapterDao.getBookWorldview(bookId)?.trim().orEmpty()
        val header = if (wv.isNotEmpty()) {
            wv.lines().joinToString("\n") { "# $it" } + "\n\n"
        } else {
            ""
        }
        val body = glossaryStore.listGlossary(bookId).joinToString("\n") { e ->
            val g = when (e.gender) {
                Gender.MALE -> " #男"
                Gender.FEMALE -> " #女"
                else -> ""
            }
            val catTag = when (e.category) {
                GlossaryCategory.IDIOM -> " #俚语"
                GlossaryCategory.WORLDVIEW -> " #设定"
                GlossaryCategory.PLACE -> " #地名"
                GlossaryCategory.SKILL -> " #技能"
                else -> ""
            }
            val n = if (e.note.isNotBlank()) " // ${e.note}" else ""
            "${e.original} = ${e.translation}$g$catTag$n"
        }
        (header + body).trim()
    }

    override suspend fun previewRenameAcrossBook(
        bookId: String,
        original: String,
        oldTranslation: String?,
        newTranslation: String,
    ): RenamePreview = withContext(Dispatchers.IO) {
        val cleanOrig = original.trim()
        val cleanNew = newTranslation.trim()
        val existing = if (cleanOrig.isNotEmpty()) glossaryStore.findGlossaryEntry(bookId, cleanOrig) else null
        val resolvedOld = oldTranslation?.trim()?.takeIf { it.isNotEmpty() }
            ?: existing?.translation?.trim().orEmpty()
        if (cleanOrig.isEmpty() || cleanNew.isEmpty() || resolvedOld.isEmpty() || resolvedOld == cleanNew) {
            return@withContext RenamePreview(
                bookId = bookId,
                original = cleanOrig,
                oldTranslation = resolvedOld,
                newTranslation = cleanNew,
                matchedBlockCount = 0,
                matchedChapterTitleCount = 0,
                worldviewMatched = false,
                skippedNonOriginalCount = 0,
                sampleSnippets = emptyList(),
            )
        }
        safeRenameStore.previewSafeRenameInBook(bookId, cleanOrig, resolvedOld, cleanNew)
    }

    override suspend fun applySafeRenameAcrossBook(
        bookId: String,
        original: String,
        oldTranslation: String?,
        newTranslation: String,
    ): RenameApplyResult = withContext(Dispatchers.IO) {
        val cleanOrig = original.trim()
        val cleanNew = newTranslation.trim()
        if (cleanOrig.isEmpty() || cleanNew.isEmpty()) {
            return@withContext RenameApplyResult(
                undoId = null,
                replacedBlocks = 0,
                replacedTitles = 0,
                worldviewUpdated = false,
                skippedNonOriginalCount = 0,
            )
        }

        val existing = glossaryStore.findGlossaryEntry(bookId, cleanOrig)
        val resolvedOld = oldTranslation?.trim()?.takeIf { it.isNotEmpty() }
            ?: existing?.translation?.trim()

        glossaryStore.upsertGlossary(
            existing?.copy(translation = cleanNew) ?: GlossaryEntry(
                id = UUID.randomUUID().toString(),
                bookId = bookId,
                original = cleanOrig,
                translation = cleanNew,
                category = GlossaryCategory.CHARACTER,
            ),
        )

        if (resolvedOld.isNullOrBlank() || resolvedOld == cleanNew) {
            return@withContext RenameApplyResult(
                undoId = null,
                replacedBlocks = 0,
                replacedTitles = 0,
                worldviewUpdated = false,
                skippedNonOriginalCount = 0,
            )
        }

        val result = safeRenameStore.applySafeRenameInBook(bookId, cleanOrig, resolvedOld, cleanNew)
        if (result.worldviewUpdated) {
            invalidatePreReadWorldviewCache(bookId)
        }
        result
    }

    override suspend fun undoRenameAcrossBook(undoId: String): Int = withContext(Dispatchers.IO) {
        if (undoId.isBlank()) return@withContext 0
        safeRenameStore.undoSafeRename(undoId)
    }

    override suspend fun renameAcrossBook(bookId: String, original: String, newTranslation: String): Int =
        applySafeRenameAcrossBook(
            bookId = bookId,
            original = original,
            oldTranslation = null,
            newTranslation = newTranslation,
        ).totalReplaced
}
