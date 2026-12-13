package com.yiyue.reader.backend.glossary

import com.yiyue.reader.backend.db.YiYueDatabase
import com.yiyue.reader.backend.db.optNullableString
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
import org.json.JSONArray
import org.json.JSONObject

class RealGlossaryRepository(
    private val db: YiYueDatabase,
    private val settingsRepo: SettingsRepository,
    private val llmClient: LlmHttpClient,
    private val extractorProvider: () -> NovelExtractorService,
) : GlossaryRepository {

    companion object {
        /** 世界观设定集硬上限（AI 建议控制在 400~620 字，保存/合并/系统提示词注入统一使用此红线） */
        const val MAX_WORLDVIEW_CHARS = 800
        private const val MAX_PREREAD_MEM_CACHE_SIZE = 64
        private const val CHAPTER_FETCH_TIMEOUT_MS = 12_000L
        private const val SCAN_LLM_TIMEOUT_SEC = 40
        private const val MIN_SUPPLEMENTAL_LOCAL_CHARS = 2400
        private const val MIN_INITIAL_LOCAL_CHARS = 4500

        /**
         * 规划扫描目标章节顺序：
         * - 补充扫描：优先当前阅读章及其相邻已缓存章节，避免反复回扫第 1~3 章或串行下载旧章；
         * - 首次扫描：同时覆盖当前阅读章与前几章，确保建好全书世界观且当前章免重复预读。
         */
        internal fun planScanChapterIndices(
            totalChapters: Int,
            readingChapterIndex: Int,
            chapterCount: Int,
            fetchedIndices: Set<Int>,
            isSupplemental: Boolean,
        ): List<Int> {
            val safeTotal = totalChapters.coerceAtLeast(1)
            val safeReading = readingChapterIndex.coerceIn(0, safeTotal - 1)
            val targetCount = chapterCount.coerceIn(1, 3).coerceAtMost(safeTotal)
            val planned = LinkedHashSet<Int>(targetCount)

            if (isSupplemental) {
                planned.add(safeReading)
                val nearby = listOf(safeReading + 1, safeReading - 1, safeReading + 2, safeReading - 2)
                    .filter { it in 0 until safeTotal }
                // 优先挑选已本地缓存的邻近章节，实现近零等待补充扫描
                for (idx in nearby) {
                    if (planned.size >= targetCount) break
                    if (idx in fetchedIndices) planned.add(idx)
                }
                if (planned.size < targetCount) {
                    val otherFetched = fetchedIndices
                        .filter { it in 0 until safeTotal && it !in planned }
                        .sortedBy { kotlin.math.abs(it - safeReading) }
                    for (idx in otherFetched) {
                        if (planned.size >= targetCount) break
                        planned.add(idx)
                    }
                }
                if (planned.size < targetCount) {
                    for (idx in nearby) {
                        if (planned.size >= targetCount) break
                        planned.add(idx)
                    }
                }
                if (planned.size < targetCount) {
                    for (i in 0 until safeTotal) {
                        if (planned.size >= targetCount) break
                        planned.add(i)
                    }
                }
            } else {
                planned.add(safeReading)
                // 优先已缓存的前几章，再补齐前几章未缓存索引
                for (i in 0 until minOf(targetCount, safeTotal)) {
                    if (planned.size >= targetCount) break
                    if (i in fetchedIndices) planned.add(i)
                }
                for (i in 0 until safeTotal) {
                    if (planned.size >= targetCount) break
                    planned.add(i)
                }
            }
            return planned.toList()
        }

        /**
         * 多章均衡采样：为每章分配预算（短章全取并把余量让给长章，当前阅读章享优先配额），
         * 单章超长时按「开头 55% + 中段 25% + 结尾 20%」按段采样，彻底杜绝单一长章饿死后续章节与当前章。
         */
        internal fun sampleMultiChapterParagraphs(
            chapterParagraphs: List<Pair<Int, List<String>>>,
            maxTotalChars: Int,
            priorityChapterIndex: Int,
        ): Pair<List<String>, List<Int>> {
            val nonEmpty = chapterParagraphs.filter { (_, paras) -> paras.isNotEmpty() }
            if (nonEmpty.isEmpty() || maxTotalChars <= 0) return emptyList<String>() to emptyList()

            val chapterLens = nonEmpty.map { (_, paras) -> paras.sumOf { it.length + 1 } }
            val totalRaw = chapterLens.sum()
            if (totalRaw <= maxTotalChars) {
                val merged = nonEmpty.flatMap { it.second }
                return merged to nonEmpty.map { it.first }
            }

            // 先给短章全额分配，剩余预算按权重分给长章（priorityChapterIndex 获得 1.25x 优先权重）
            val budgets = IntArray(nonEmpty.size)
            val remainingIdx = nonEmpty.indices.toMutableList()
            var remainingBudget = maxTotalChars
            while (remainingIdx.isNotEmpty()) {
                val weights = remainingIdx.map { idx ->
                    if (nonEmpty[idx].first == priorityChapterIndex) 1.25 else 1.0
                }
                val totalWeight = weights.sum().coerceAtLeast(1.0)
                var settledAny = false
                val nextRemaining = mutableListOf<Int>()
                for ((pos, idx) in remainingIdx.withIndex()) {
                    val share = ((remainingBudget * (weights[pos] / totalWeight)).toInt()).coerceAtLeast(240)
                    if (chapterLens[idx] <= share) {
                        budgets[idx] = chapterLens[idx]
                        remainingBudget = (remainingBudget - chapterLens[idx]).coerceAtLeast(0)
                        settledAny = true
                    } else {
                        nextRemaining.add(idx)
                    }
                }
                if (!settledAny) {
                    for ((pos, idx) in remainingIdx.withIndex()) {
                        budgets[idx] = ((remainingBudget * (weights[pos] / totalWeight)).toInt()).coerceAtLeast(240)
                    }
                    break
                }
                remainingIdx.clear()
                remainingIdx.addAll(nextRemaining)
            }

            val sampled = mutableListOf<String>()
            val scannedIndices = mutableListOf<Int>()
            for ((i, pair) in nonEmpty.withIndex()) {
                val (chIdx, paras) = pair
                val picked = sampleSingleChapter(paras, budgets[i].coerceAtLeast(240))
                if (picked.isNotEmpty()) {
                    sampled.addAll(picked)
                    scannedIndices.add(chIdx)
                }
            }
            return sampled to scannedIndices
        }

        private fun sampleSingleChapter(paragraphs: List<String>, budgetChars: Int): List<String> {
            val totalLen = paragraphs.sumOf { it.length + 1 }
            if (totalLen <= budgetChars || paragraphs.size <= 3) {
                val out = mutableListOf<String>()
                var acc = 0
                for (p in paragraphs) {
                    if (out.isNotEmpty() && acc + p.length > budgetChars) break
                    out.add(if (p.length > budgetChars && out.isEmpty()) p.take(budgetChars) else p)
                    acc += p.length + 1
                }
                return out
            }

            val headBudget = (budgetChars * 0.55).toInt().coerceAtLeast(160)
            val midBudget = (budgetChars * 0.25).toInt().coerceAtLeast(100)
            val tailBudget = (budgetChars - headBudget - midBudget).coerceAtLeast(100)

            val pickedIndices = LinkedHashSet<Int>()
            var acc = 0
            for (i in paragraphs.indices) {
                val len = paragraphs[i].length + 1
                if (pickedIndices.isNotEmpty() && acc + len > headBudget) break
                pickedIndices.add(i)
                acc += len
            }

            val midStart = (paragraphs.size / 2 - 1).coerceAtLeast(0)
            acc = 0
            for (i in midStart until paragraphs.size) {
                if (i in pickedIndices) continue
                val len = paragraphs[i].length + 1
                if (acc > 0 && acc + len > midBudget) break
                pickedIndices.add(i)
                acc += len
            }

            val tailPicked = mutableListOf<Int>()
            acc = 0
            for (i in paragraphs.lastIndex downTo 0) {
                if (i in pickedIndices) continue
                val len = paragraphs[i].length + 1
                if (tailPicked.isNotEmpty() && acc + len > tailBudget) break
                tailPicked.add(i)
                acc += len
            }
            tailPicked.asReversed().forEach { pickedIndices.add(it) }

            return pickedIndices.sorted().map { paragraphs[it] }
        }

        /**
         * 解析用户粘贴导入的词典文本，支持 #专业术语 / #术语 / #设定，并向后兼容历史 #黑话 标签。
         */
        internal fun parseGlossaryImportText(bookId: String, text: String): List<GlossaryEntry> {
            val seen = mutableSetOf<String>()
            return buildList {
                text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.forEach { line ->
                    val sep = when {
                        "=" in line -> "="
                        "：" in line -> "："
                        ":" in line -> ":"
                        "\t" in line -> "\t"
                        else -> null
                    } ?: return@forEach
                    val parts = line.split(sep, limit = 2)
                    if (parts.size < 2) return@forEach
                    val orig = parts[0].trim()
                    var rhs = parts[1].trim()
                    var note = ""
                    if ("//" in rhs) {
                        val splitNote = rhs.split("//", limit = 2)
                        rhs = splitNote[0].trim()
                        note = splitNote[1].trim()
                    }
                    val gender = when {
                        rhs.contains("#女") -> Gender.FEMALE
                        rhs.contains("#男") -> Gender.MALE
                        else -> null
                    }
                    val category = when {
                        rhs.contains("#俚语") || rhs.contains("#双关") -> GlossaryCategory.IDIOM
                        rhs.contains("#专业术语") || rhs.contains("#术语") || rhs.contains("#设定") || rhs.contains("#黑话") -> GlossaryCategory.WORLDVIEW
                        rhs.contains("#地名") -> GlossaryCategory.PLACE
                        rhs.contains("#技能") -> GlossaryCategory.SKILL
                        rhs.contains("#组织") || rhs.contains("#势力") -> GlossaryCategory.ORGANIZATION
                        rhs.contains("#物品") -> GlossaryCategory.ITEM
                        else -> GlossaryCategory.CHARACTER
                    }
                    val trans = rhs
                        .replace("#女", "").replace("#男", "")
                        .replace("#俚语", "").replace("#双关", "")
                        .replace("#专业术语", "").replace("#术语", "")
                        .replace("#设定", "").replace("#黑话", "")
                        .replace("#地名", "").replace("#技能", "")
                        .replace("#组织", "").replace("#势力", "")
                        .replace("#物品", "")
                        .trim()
                    if (orig.isNotEmpty() && trans.isNotEmpty() && seen.add(orig.lowercase())) {
                        add(
                            GlossaryEntry(
                                id = UUID.randomUUID().toString(),
                                bookId = bookId,
                                original = orig,
                                translation = trans,
                                category = category,
                                gender = gender,
                                note = note,
                                autoAdded = false,
                            ),
                        )
                    }
                }
            }
        }
    }

    private val preReadCache = ConcurrentHashMap<String, ChapterPreReadResult>()
    private val inFlightPreReads = ConcurrentHashMap<String, CompletableDeferred<ChapterPreReadResult>>()

    override fun observeEntries(bookId: String): Flow<List<GlossaryEntry>> =
        db.observe(YiYueDatabase.T_GLOSSARY) { it.listGlossary(bookId) }

    override suspend fun upsert(entry: GlossaryEntry) = withContext(Dispatchers.IO) {
        db.upsertGlossary(entry)
    }

    override suspend fun delete(entryId: String) = withContext(Dispatchers.IO) {
        db.deleteGlossary(entryId)
    }

    private data class ScanParseResult(
        val worldview: String?,
        val candidates: List<GlossaryCandidate>,
    )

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

            val book = db.getBook(bookId) ?: return@withContext emptyList()
            val bookGlossary = db.listGlossary(bookId)
            val readingChapterTerms = db.getChapterScopedTerms(bookId, book.readingChapterIndex)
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
            val fullPrompt = buildScanPrompt(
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
                // 二次防拒翻兜底：若原文含成人/敏感描写导致模型拒答或返回空串，本地提取高频专有名词与安全短上下文再交由 AI 识别译名！
                val sanitizedDigest = buildSanitizedProperNounDigest(allParagraphs, existingOriginals)
                if (sanitizedDigest.isBlank()) throw refusal
                llmClient.completeJsonWithFailover(
                    prefs = prefs,
                    systemPrompt = arraySysPrompt,
                    userPrompt = buildScanPrompt(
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

            val parsed = parseScanResponse(raw, existingOriginals)

            // 当本书原本无世界观时，优先直接落库本次单次合并扫描出的世界观；若 AI 仅返回数组导致世界观仍为空，直接复用已采样本兜底（避免重复抓章）
            if (needWorldview) {
                val parsedWorldview = parsed.worldview
                if (!parsedWorldview.isNullOrBlank()) {
                    db.updateBookWorldview(bookId, parsedWorldview)
                    invalidatePreReadWorldviewCache(bookId)
                } else if (db.getBook(bookId)?.worldviewNote.isNullOrBlank()) {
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

            // 单事务批量标记本次已扫描章节为预读已覆盖（覆盖旧的未审校预读缓存），彻底避免回到阅读页后重复触发开翻前预读
            val coveredMarker = ChapterPreReadResult()
            val coveredBatch = LinkedHashMap<Int, ChapterPreReadResult>(scannedIndices.size)
            for (chIdx in scannedIndices) {
                putPreReadMemCache("$bookId:$chIdx", coveredMarker)
                coveredBatch[chIdx] = coveredMarker
            }
            db.savePreReadCacheBatch(bookId, coveredBatch)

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
        val book = db.getBook(bookId) ?: return emptyList<String>() to emptyList()
        val chapters = db.listChapters(bookId)
        val totalAvailable = chapters.size.coerceAtLeast(book.totalChapters).coerceAtLeast(1)
        val readingIdx = book.readingChapterIndex.coerceIn(0, totalAvailable - 1)
        val fetchedIndices = db.listFetchedChapterIndices(bookId)
        val plannedIndices = planScanChapterIndices(
            totalChapters = totalAvailable,
            readingChapterIndex = readingIdx,
            chapterCount = chapterCount,
            fetchedIndices = fetchedIndices,
            isSupplemental = isSupplemental,
        )

        fun readChapterParagraphs(idx: Int): List<String> {
            val ch = db.loadChapterContent(bookId, idx) ?: return emptyList()
            return ch.blocks
                .filterIsInstance<ContentBlock.Text>()
                .filter { it.kind != TextKind.DIVIDER && it.original.isNotBlank() }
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
            // 补充扫描时若只需补当前章或邻近章，最多并发抓 2 章；每章独立超时保护，避免串行长耗时卡死
            val fetchCap = if (isSupplemental && hasReadingLocally) 1 else 2
            val toFetch = missingIndices.take(fetchCap).mapNotNull { idx ->
                val meta = db.getChapterFetchMeta(bookId, idx)
                if (meta != null && meta.url.startsWith("http")) idx to meta.url else null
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

        // 若目标章节均无正文，回退读取任意已缓存章节兜底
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

    private fun buildScanPrompt(
        existingOriginals: Set<String>,
        textBody: String,
        includeWorldview: Boolean,
        isSupplemental: Boolean = false,
        bookTitle: String = "",
    ): String {
        val existingList = existingOriginals.take(160).joinToString(", ").ifBlank { "无" }
        val maxTermsHint = if (isSupplemental) "0~10" else "0~15"
        return if (includeWorldview) {
            """
            请仔细阅读以下小说${if (bookTitle.isNotBlank()) "《$bookTitle》" else ""}的章节样本，在同一次回复中完成两项译前准备任务，并严格输出为一个 JSON 对象（不要 Markdown 代码块，不要解释文字）：

            【任务 A：建立本书全书通用《世界观与人物口吻设定集》（填入 worldview 字段）】
            请提炼用于辅助全书后续 AI 翻译的精炼设定集，总字数严格控制在 350~580 个中文字以内，固定按以下三段组织（使用 \n 分段）：
            1. 世界观背景：故事发生的时代、核心背景、社会结构或特殊力量/科技规则。
            2. 人物口吻：主要出场人物的名字（与下方 terms 译名保持一致）、性格特征与说话腔调。
            3. 行文基调：整体叙事氛围与推荐译文文风（如冷峻疏离、压抑悬疑、轻松幽默或细腻古典）。

            【任务 B：提取重要角色译名、专有名词、专业术语与特色用语（填入 terms 数组）】
            1. 提取重要人物名字、关键地名、特殊技能、组织势力、关键物品；
            2. 同时提取文中如果按字面直译会翻错或产生机翻感的非字面俚语/双关语（category 填 IDIOM）或特定世界观专业术语/设定词（category 填 WORLDVIEW）；
            3. 精选最关键的 $maxTermsHint 项即可，evidence 控制在 20 字以内；普通日常单词不要提取；已有词典请勿重复：$existingList。若未发现新词条则 terms 填 []。

            严格只输出如下结构的 JSON 对象：
            {
              "worldview": "1. 世界观背景：...\n2. 人物口吻：...\n3. 行文基调：...",
              "terms": [
                {
                  "original": "外文原名或术语短语",
                  "suggestedTranslation": "中文译名或语境准确译意",
                  "category": "CHARACTER|PLACE|SKILL|ORGANIZATION|ITEM|IDIOM|WORLDVIEW|OTHER",
                  "gender": "MALE|FEMALE|UNKNOWN",
                  "occurrences": 5,
                  "evidence": "简短身份、口吻或语境说明（易误译词可注明勿直译）"
                }
              ]
            }

            待分析内容：
            $textBody
            """.trimIndent()
        } else {
            """
            请从下面的小说文本或专有名词上下文摘要中，提取尚未入库的重要人物名字、关键地名、特殊技能、组织势力、关键物品，以及如果按字面直译会翻错的非字面俚语/双关语（IDIOM）或特定世界观专业术语/设定词（WORLDVIEW），给出推荐的简体中文译名与性别判断。
            请精选最关键的 $maxTermsHint 项，evidence 简洁控制在 20 字以内。要求只输出 JSON 数组，不要 Markdown 代码块，不要解释文字。若未发现新词条则返回 []。
            每个元素的格式：
            {"original":"外文原名或术语短语","suggestedTranslation":"中文译名或语境译意","category":"CHARACTER|PLACE|SKILL|ORGANIZATION|ITEM|IDIOM|WORLDVIEW|OTHER","gender":"MALE|FEMALE|UNKNOWN","occurrences":5,"evidence":"简短身份、性格口吻或语境说明"}
            已有词典请勿重复：$existingList

            待分析内容：
            $textBody
            """.trimIndent()
        }
    }

    /**
     * 本地脱敏名词摘要：统计句中大写专有名词及日文常见片假名/人名候选，仅截取词汇与中性统计信息，彻底规避成人段落触发审查导致的空回复。
     */
    private fun buildSanitizedProperNounDigest(paragraphs: List<String>, existing: Set<String>): String {
        val stopWords = setOf(
            "the", "and", "but", "for", "with", "that", "this", "from", "have", "what", "when", "where",
            "which", "while", "there", "their", "they", "them", "then", "than", "into", "onto", "upon",
            "just", "only", "even", "still", "also", "very", "much", "more", "most", "some", "such",
            "like", "well", "back", "down", "over", "after", "before", "about", "around", "through",
            "chapter", "part", "book", "yes", "yeah", "okay", "sure", "maybe", "perhaps", "never",
            "always", "every", "something", "nothing", "anything", "everything", "someone", "anyone",
            "everyone", "nobody", "she", "her", "hers", "herself", "him", "his", "himself", "you", "your",
        )
        val counts = linkedMapOf<String, Int>()
        val snippets = mutableMapOf<String, String>()
        val properRegex = Regex("""\b([A-Z][a-z]{2,18}(?:\s+[A-Z][a-z]{2,18})?)\b""")
        val katakanaRegex = Regex("""[\u30A0-\u30FFー]{2,14}""")

        for (p in paragraphs) {
            for (m in properRegex.findAll(p)) {
                val word = m.groupValues[1].trim()
                if (word.lowercase() in stopWords || word.lowercase() in existing) continue
                counts[word] = (counts[word] ?: 0) + 1
                if (word !in snippets) {
                    val genderHint = when {
                        Regex("""\b(?:she|her|girl|woman|sister|mother|lady|queen|princess)\b""", RegexOption.IGNORE_CASE).containsMatchIn(p) -> "常见于女性代词附近"
                        Regex("""\b(?:he|him|his|boy|man|brother|father|lord|king|prince)\b""", RegexOption.IGNORE_CASE).containsMatchIn(p) -> "常见于男性代词附近"
                        else -> "专有名词候选"
                    }
                    snippets[word] = genderHint
                }
            }
            for (km in katakanaRegex.findAll(p)) {
                val kw = km.value
                if (kw.lowercase() in existing) continue
                counts[kw] = (counts[kw] ?: 0) + 1
                snippets.putIfAbsent(kw, "日文片假名名词候选")
            }
        }

        val top = counts.entries
            .filter { it.value >= 2 || counts.size <= 15 }
            .sortedByDescending { it.value }
            .take(30)
        if (top.isEmpty()) return ""
        return top.joinToString("\n") { (name, cnt) ->
            "- 候选词: $name | 出现次数: $cnt | 线索: ${snippets[name] ?: "无"}"
        }
    }

    private fun parseScanResponse(raw: String, existingOriginals: Set<String>): ScanParseResult {
        val cleaned = stripCodeFence(raw)
        val objStart = cleaned.indexOf('{')
        val arrStart = cleaned.indexOf('[')

        // 优先解析合并扫描 JSON 对象 {"worldview": "...", "terms": [...]}
        if (objStart >= 0 && (arrStart < 0 || objStart < arrStart)) {
            val objEnd = cleaned.lastIndexOf('}')
            if (objEnd > objStart) {
                val root = runCatching { JSONObject(cleaned.substring(objStart, objEnd + 1)) }.getOrNull()
                if (root != null) {
                    val wv = extractWorldviewField(root)
                    val arr = root.optJSONArray("terms")
                        ?: root.optJSONArray("candidates")
                        ?: root.optJSONArray("glossary")
                        ?: root.optJSONArray("entries")
                    val candidates = if (arr != null) {
                        parseCandidatesArray(arr, existingOriginals)
                    } else {
                        emptyList()
                    }
                    return ScanParseResult(worldview = wv, candidates = candidates)
                }
            }
        }

        // 向后兼容：模型直接返回 JSON 数组 [...]
        return ScanParseResult(
            worldview = null,
            candidates = parseCandidatesJson(cleaned, existingOriginals),
        )
    }

    private fun extractWorldviewField(root: JSONObject): String? {
        val rawVal = root.opt("worldview") ?: root.opt("worldviewNote") ?: return null
        val text = when (rawVal) {
            JSONObject.NULL -> ""
            is String -> rawVal
            is JSONObject -> buildList {
                val keys = rawVal.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = rawVal.optString(k, "").trim()
                    if (v.isNotEmpty()) add("$k：$v")
                }
            }.joinToString("\n")
            else -> rawVal.toString()
        }
        return stripCodeFence(text)
            .trim()
            .takeIf {
                it.isNotEmpty() &&
                    !it.equals("null", ignoreCase = true) &&
                    !it.equals("none", ignoreCase = true) &&
                    it != "无"
            }
            ?.take(MAX_WORLDVIEW_CHARS)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    private fun parseCandidatesJson(raw: String, existingOriginals: Set<String>): List<GlossaryCandidate> {
        val cleaned = stripCodeFence(raw)
        val start = cleaned.indexOf('[')
        val end = cleaned.lastIndexOf(']')
        if (start < 0 || end <= start) return emptyList()

        val arr = runCatching { JSONArray(cleaned.substring(start, end + 1)) }.getOrNull()
            ?: return emptyList()

        return parseCandidatesArray(arr, existingOriginals)
    }

    private fun parseCandidatesArray(arr: JSONArray, existingOriginals: Set<String>): List<GlossaryCandidate> {
        val seen = mutableSetOf<String>()
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val orig = obj.optString("original", "").trim().trim('"', '“', '”', '\'')
                val trans = obj.optString("suggestedTranslation", "")
                    .ifBlank { obj.optString("contextualMeaning", "") }
                    .ifBlank { obj.optString("translation", "") }
                    .trim()
                val lower = orig.lowercase()
                if (orig.isEmpty() || trans.isEmpty() || lower in existingOriginals || !seen.add(lower)) continue
                val cat = runCatching {
                    GlossaryCategory.valueOf(obj.optString("category", "CHARACTER").uppercase())
                }.getOrDefault(GlossaryCategory.CHARACTER)
                val gender = obj.optNullableString("gender")?.let { g ->
                    runCatching { Gender.valueOf(g.uppercase()) }.getOrNull()
                }
                val evidence = obj.optString("evidence", "")
                    .ifBlank { obj.optString("explanation", "") }
                    .trim()
                add(
                    GlossaryCandidate(
                        original = orig,
                        suggestedTranslation = trans,
                        category = cat,
                        gender = gender,
                        occurrences = obj.optInt("occurrences", 1).coerceAtLeast(1),
                        evidence = evidence,
                    ),
                )
            }
        }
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
                db.upsertGlossaryBatch(entries)
            }
        }

    override fun observeChapterTerms(bookId: String, chapterIndex: Int): Flow<List<GlossaryEntry>> =
        db.observe(YiYueDatabase.T_GLOSSARY) { it.getChapterScopedTerms(bookId, chapterIndex) }

    override suspend fun getChapterTerms(bookId: String, chapterIndex: Int): List<GlossaryEntry> =
        withContext(Dispatchers.IO) {
            db.getChapterScopedTerms(bookId, chapterIndex)
        }

    override suspend fun saveChapterTerms(bookId: String, chapterIndex: Int, terms: List<GlossaryEntry>) =
        withContext(Dispatchers.IO) {
            db.saveChapterScopedTerms(bookId, chapterIndex, terms)
        }

    override suspend fun deleteChapterTerm(bookId: String, chapterIndex: Int, original: String) =
        withContext(Dispatchers.IO) {
            db.deleteChapterScopedTerm(bookId, chapterIndex, original)
        }

    override suspend fun promoteChapterTermToBookGlossary(bookId: String, chapterIndex: Int, entry: GlossaryEntry) =
        withContext(Dispatchers.IO) {
            db.promoteChapterTermToBookGlossary(bookId, chapterIndex, entry)
        }

    override suspend fun markChapterPreReadReviewed(bookId: String, chapterIndex: Int) =
        withContext(Dispatchers.IO) {
            val empty = ChapterPreReadResult()
            putPreReadMemCache("$bookId:$chapterIndex", empty)
            db.savePreReadCache(bookId, chapterIndex, empty)
        }

    override suspend fun preReadChapter(
        bookId: String,
        chapterIndex: Int,
        forceRefresh: Boolean,
    ): ChapterPreReadResult = withContext(Dispatchers.IO) {
        val book = db.getBook(bookId)
        val currentWorldview = book?.worldviewNote?.trim().orEmpty()
        val cacheKey = "$bookId:$chapterIndex"
        val existingGlossary = db.listGlossary(bookId)
        val chapterScopedTerms = db.getChapterScopedTerms(bookId, chapterIndex)
        val existingOriginals = (existingGlossary + chapterScopedTerms).map { it.original.lowercase() }.toSet()

        if (!forceRefresh) {
            preReadCache[cacheKey]?.let { cached ->
                return@withContext filterPreReadForCurrentState(cached, existingOriginals, currentWorldview)
            }
            db.getPreReadCache(bookId, chapterIndex)?.let { persisted ->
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

            val meta = db.getChapterFetchMeta(bookId, chapterIndex)
            if (meta != null && !meta.fetched && meta.url.startsWith("http")) {
                runCatching { extractorProvider().fetchAndSaveChapter(bookId, chapterIndex, meta.url) }
            }
            val ch = db.loadChapterContent(bookId, chapterIndex)
                ?: throw IllegalStateException("未读取到当前章节内容")

            val paras = ch.blocks
                .filterIsInstance<ContentBlock.Text>()
                .filter { it.kind != TextKind.DIVIDER && it.original.isNotBlank() }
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
            val userPrompt = buildPreReadPrompt(existingOriginals, currentWorldview, chapterSample)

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
                val fallbackDigest = buildSanitizedIdiomDigest(paras, existingOriginals)
                if (fallbackDigest.isBlank()) {
                    val empty = ChapterPreReadResult()
                    ownedDeferred.complete(empty)
                    return@withContext empty
                }
                llmClient.completeJsonWithFailover(
                    prefs = prefs,
                    systemPrompt = sysPrompt,
                    userPrompt = buildPreReadPrompt(existingOriginals, currentWorldview, fallbackDigest),
                    readTimeoutSec = SCAN_LLM_TIMEOUT_SEC,
                    preferStreaming = prefs.stream,
                )
            }

            val parsed = parsePreReadResult(raw, existingOriginals)
            putPreReadMemCache(cacheKey, parsed)
            db.savePreReadCache(bookId, chapterIndex, parsed)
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
            // 若缓存时本书尚无世界观（生成了初始长摘要），而现在本书已有世界观，则不再重复弹出整段初始世界观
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

    private fun buildPreReadPrompt(
        existingOriginals: Set<String>,
        currentWorldview: String,
        body: String,
    ): String {
        val worldviewInstruction = if (currentWorldview.isEmpty()) {
            """
            【任务 A：初始化本书《世界观与人物口吻设定集》（填入 worldviewDelta 字段）】
            本书目前尚未建立世界观设定。请根据本章内容，用精炼中文（控制在 180~350 字以内）总结出用于辅助翻译的设定集，按以下三行组织：
            1. 世界观背景：（时代、社会规则或核心奇幻/科幻/现实设定）
            2. 人物口吻：（主要出场人物的性格特征与说话腔调，如简短冷酷、带反讽、温柔礼貌等）
            3. 行文基调：（如冷峻疏离、轻松幽默、压抑悬疑、细腻唯美等）
            """.trimIndent()
        } else {
            """
            【任务 A：检测世界观或新角色口吻“生长增量”（填入 worldviewDelta 字段）】
            本书当前已有的《世界观与人物口吻设定集》如下：
            ---
            $currentWorldview
            ---
            请判断本章是否出现了**上面尚未记录**的【全新重要设定/规则/核心地点】或【新登场重要角色及其鲜明说话口吻】：
            - 若有重要新增：在 worldviewDelta 中用 40~130 字精炼写出新增条目（例如："新角色 Raven：地下诊所医生，说话夹杂医学冷笑话；新增设定 Greyzone：无监管义体黑市。"）。
            - 若本章没有重大新设定或新核心角色：worldviewDelta **必须输出空字符串 ""**，切勿重复已有设定！
            """.trimIndent()
        }

        return """
            请仔细阅读以下小说章节文本，在正式翻译前完成两项上下文预审任务，并严格输出为一个 JSON 对象：

            $worldviewInstruction

            【任务 B：提取本章非字面含义的俚语/双关语、专业术语或设定词（填入 terms 数组）】
            1. 只提取“如果按字面直译会翻错、费解或产生明显机翻感”的词或短语（例如小说中用 "too blue" 表示“精神枯竭/筋疲力竭”，而非字面的“太蓝/忧郁”；用 "deck" 指“神经接入舱”而非“甲板”）。
            2. 普通日常单词、直白对话不要提取；精选本章最关键的 0~8 项即可。若本章语言直白无特殊用语/双关，terms 直接填 []。
            3. 已在词典中的词请勿重复：${existingOriginals.take(160).joinToString(", ").ifBlank { "无" }}

            严格只输出如下格式的 JSON 对象（不要 ```json 代码块）：
            {
              "worldviewDelta": "按任务A要求填写的字符串或空串",
              "terms": [
                {
                  "original": "原文词或短语",
                  "contextualMeaning": "结合本章上下文的准确中文译意",
                  "literalTrap": "字面直译误区",
                  "explanation": "结合上下文推断的简短说明或角色口吻提示",
                  "category": "IDIOM|WORLDVIEW|CHARACTER|SKILL|ITEM|OTHER",
                  "sampleQuote": "包含该词的简短原句"
                }
              ]
            }

            待预读章节内容：
            $body
        """.trimIndent()
    }

    private fun buildSanitizedIdiomDigest(paragraphs: List<String>, existing: Set<String>): String {
        val candidates = linkedSetOf<String>()
        val quoteRegex = Regex("""["“'‘]([^"”'’\n]{3,36})["”'’]""")
        val dashOrHyphen = Regex("""\b([a-zA-Z]{2,14}-[a-zA-Z]{2,14})\b""")
        val sensitiveRe = Regex("""\b(?:sex|fuck|cock|dick|pussy|cum|rape|slut|whore|bitch|naked|orgasm|blowjob)\w*\b""", RegexOption.IGNORE_CASE)

        for (p in paragraphs) {
            if (sensitiveRe.containsMatchIn(p)) continue
            for (m in quoteRegex.findAll(p)) {
                val phrase = m.groupValues[1].trim()
                if (phrase.split(Regex("""\s+""")).size in 1..4 && phrase.lowercase() !in existing) {
                    candidates.add("原句片段: ${p.take(140)}")
                    if (candidates.size >= 18) break
                }
            }
            for (m in dashOrHyphen.findAll(p)) {
                val term = m.groupValues[1]
                if (term.lowercase() !in existing) {
                    candidates.add("复合词候选 [$term] 上下文: ${p.take(120)}")
                }
            }
            if (candidates.size >= 20) break
        }
        return candidates.joinToString("\n")
    }

    private fun parsePreReadResult(raw: String, existingOriginals: Set<String>): ChapterPreReadResult {
        val cleaned = stripCodeFence(raw)
        val objStart = cleaned.indexOf('{')
        val arrStart = cleaned.indexOf('[')

        // 优先解析标准 JSON 对象 {"worldviewDelta": "...", "terms": [...]}
        if (objStart >= 0 && (arrStart < 0 || objStart < arrStart)) {
            val objEnd = cleaned.lastIndexOf('}')
            if (objEnd > objStart) {
                val root = runCatching { JSONObject(cleaned.substring(objStart, objEnd + 1)) }.getOrNull()
                if (root != null) {
                    val delta = root.optString("worldviewDelta", "")
                        .trim()
                        .takeIf { it != "无" && it != "null" && it != "None" }
                        .orEmpty()
                        .take(500)
                    val arr = root.optJSONArray("terms") ?: JSONArray()
                    return ChapterPreReadResult(
                        terms = parsePreReadTermsArray(arr, existingOriginals),
                        worldviewDelta = delta,
                    )
                }
            }
        }

        // 兼容模型直接返回 JSON 数组 [...] 的情况
        if (arrStart >= 0) {
            val arrEnd = cleaned.lastIndexOf(']')
            if (arrEnd > arrStart) {
                val arr = runCatching { JSONArray(cleaned.substring(arrStart, arrEnd + 1)) }.getOrNull()
                if (arr != null) {
                    return ChapterPreReadResult(
                        terms = parsePreReadTermsArray(arr, existingOriginals),
                        worldviewDelta = "",
                    )
                }
            }
        }
        return ChapterPreReadResult()
    }

    private fun parsePreReadTermsArray(arr: JSONArray, existingOriginals: Set<String>): List<PreReadTermCandidate> {
        val seen = mutableSetOf<String>()
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val orig = obj.optString("original", "").trim().trim('"', '“', '”', '\'')
                val meaning = obj.optString("contextualMeaning", "")
                    .ifBlank { obj.optString("suggestedTranslation", "") }
                    .trim()
                val lower = orig.lowercase()
                if (orig.isEmpty() || meaning.isEmpty() || lower in existingOriginals || !seen.add(lower)) continue
                val cat = runCatching {
                    GlossaryCategory.valueOf(obj.optString("category", "IDIOM").uppercase())
                }.getOrDefault(GlossaryCategory.IDIOM)
                add(
                    PreReadTermCandidate(
                        original = orig,
                        contextualMeaning = meaning,
                        literalTrap = obj.optString("literalTrap", "").trim(),
                        explanation = obj.optString("explanation", "").trim(),
                        category = cat,
                        sampleQuote = obj.optString("sampleQuote", "").trim(),
                    ),
                )
            }
        }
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
                db.upsertGlossaryBatch(entries)
            }
        }

    override suspend fun generateOrRefreshWorldview(bookId: String, chapterCount: Int): String =
        withContext(Dispatchers.IO) {
            val prefs = settingsRepo.settings.value.translation
            if (!prefs.primary.hasKey && !(prefs.backupEnabled && prefs.backup.hasKey)) {
                throw IllegalStateException("请先在「任务与设置」填写主力接口 API Key")
            }

            val book = db.getBook(bookId) ?: throw IllegalStateException("未找到该书籍")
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
        val existingGlossary = db.listGlossary(bookId).take(35)
        val glossaryHint = if (existingGlossary.isEmpty()) {
            "暂无"
        } else {
            existingGlossary.joinToString("；") { "${it.original}=${it.translation}" }
        }

        val sampleText = allParagraphs.joinToString("\n").take(6500).trim()
        val sysPrompt = "你是一位资深小说译审总监。请提炼精准、紧凑的全书通用《世界观与人物口吻设定集》，只输出纯文本设定集，不要寒暄或代码块。"
        fun buildPrompt(sample: String) = """
            请仔细阅读以下小说《$bookTitle》的章节样本，提取并总结出用于辅助全书所有章节 AI 翻译的《世界观与人物口吻设定集》。
            已知译名参考（请保持人名译名一致）：$glossaryHint
            ${if (!existingWorldview.isNullOrBlank()) "原设定集（请在此基础上结合最新章节刷新完善）：\n$existingWorldview\n" else ""}
            要求总结精炼、准确，**总字数严格控制在 400~620 个中文字以内**（避免过长喧宾夺主），固定按以下三个维度分段输出：
            1. 世界观背景：故事发生的时代、核心背景、社会结构或特殊力量/科技规则。
            2. 人物口吻：主要出场人物的名字、性格特征与说话腔调（如：主角说话简短冷酷接地气；某配角用词精确冰冷或喜欢带反讽）。
            3. 行文基调：整体叙事氛围与推荐译文文风（如冷峻疏离、压抑悬疑、轻松幽默或细腻古典）。

            小说文本样本：
            $sample
        """.trimIndent()

        val raw = try {
            llmClient.completeJsonWithFailover(
                prefs = prefs,
                systemPrompt = sysPrompt,
                userPrompt = buildPrompt(sampleText),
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
                .ifBlank { buildSanitizedProperNounDigest(allParagraphs, emptySet()) }
            if (safeText.isBlank()) throw refusal
            llmClient.completeJsonWithFailover(
                prefs = prefs,
                systemPrompt = sysPrompt,
                userPrompt = buildPrompt(safeText),
                readTimeoutSec = SCAN_LLM_TIMEOUT_SEC,
                preferStreaming = prefs.stream,
            )
        }

        val cleaned = stripCodeFence(raw).take(MAX_WORLDVIEW_CHARS).trim()
        if (cleaned.isBlank()) throw IllegalStateException("AI 未返回有效的世界观设定")
        db.updateBookWorldview(bookId, cleaned)
        invalidatePreReadWorldviewCache(bookId)
        return cleaned
    }

    override suspend fun evolveWorldviewWithDelta(bookId: String, delta: String): String =
        withContext(Dispatchers.IO) {
            val cleanDelta = delta.trim()
            val existing = db.getBook(bookId)?.worldviewNote?.trim().orEmpty()
            if (cleanDelta.isEmpty()) return@withContext existing

            // 若本书原先还没有世界观，直接采用本次预读生成的初始世界观
            if (existing.isEmpty()) {
                val initial = cleanDelta.take(MAX_WORLDVIEW_CHARS).trim()
                db.updateBookWorldview(bookId, initial)
                invalidatePreReadWorldviewCache(bookId)
                return@withContext initial
            }

            val prefs = settingsRepo.settings.value.translation
            val merged = runCatching {
                val sysPrompt = "你是一位小说设定档案管理员。请将新增设定融入原世界观设定集中并做精炼控长，只输出合并后的设定集正文，不要任何多余解释。"
                val userPrompt = """
                    请将【本章新发现的设定/角色口吻增量】自然合并进【原有世界观与人物口吻设定集】中：
                    1. 保留核心世界观、主要角色性格口吻与整体行文基调，补充新登场重要角色或新规则。
                    2. **严格控制合并后的总长度在 620 个中文字以内（上限 $MAX_WORLDVIEW_CHARS 字）**！如果合并后超长，请自动精简次要修饰词，防止提示词膨胀喧宾夺主。
                    3. 保持“1. 世界观背景 / 2. 人物口吻 / 3. 行文基调”的清晰三段结构。

                    【原有世界观与人物口吻设定集】：
                    $existing

                    【本章新发现的设定/角色口吻增量】：
                    $cleanDelta
                """.trimIndent()
                stripCodeFence(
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
                // 离线或接口波动时本地安全拼接并控长，保留开头核心设定，绝不砍头
                mergeWorldviewOfflineSafe(existing, cleanDelta)
            }.ifBlank {
                mergeWorldviewOfflineSafe(existing, cleanDelta)
            }.take(MAX_WORLDVIEW_CHARS).trim()

            db.updateBookWorldview(bookId, merged)
            invalidatePreReadWorldviewCache(bookId)
            merged
        }

    /**
     * 离线兜底合并设定集：严格保留开头核心世界观和主要人物段，把 delta 追加在末尾；
     * 超出 MAX_WORLDVIEW_CHARS 时优先精简旧的重复/早期“补充：”行，仍超长时仅裁剪增量尾部，绝不使用 takeLast 砍掉开头核心设定。
     */
    private fun mergeWorldviewOfflineSafe(existing: String, delta: String): String {
        val cleanExisting = existing.trim()
        val cleanDelta = delta.trim()
        if (cleanExisting.isEmpty()) return cleanDelta.take(MAX_WORLDVIEW_CHARS).trim()
        if (cleanDelta.isEmpty() || cleanExisting.contains(cleanDelta)) {
            return cleanExisting.take(MAX_WORLDVIEW_CHARS).trim()
        }

        val deltaLine = if (cleanDelta.startsWith("补充：") || cleanDelta.startsWith("补充:")) {
            cleanDelta
        } else {
            "补充：$cleanDelta"
        }

        val direct = "$cleanExisting\n$deltaLine"
        if (direct.length <= MAX_WORLDVIEW_CHARS) return direct

        val allLines = cleanExisting.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
        val coreLines = mutableListOf<String>()
        val supplementLines = LinkedHashSet<String>()
        for (line in allLines) {
            val trimmed = line.trim()
            if (trimmed.startsWith("补充：") || trimmed.startsWith("补充:")) {
                if (trimmed != deltaLine) supplementLines.add(trimmed)
            } else {
                coreLines.add(line)
            }
        }
        // 极端情况：原文本全是“补充：”行时，保留第一行作为头部锚点
        if (coreLines.isEmpty() && supplementLines.isNotEmpty()) {
            val first = supplementLines.first()
            supplementLines.remove(first)
            coreLines.add(first)
        }

        val coreText = coreLines.joinToString("\n").trim()
        val remainingSupplements = supplementLines.toMutableList()

        fun compose(core: String, sups: List<String>, tail: String): String =
            buildList {
                if (core.isNotEmpty()) add(core)
                addAll(sups)
                if (tail.isNotEmpty()) add(tail)
            }.joinToString("\n")

        // 先依次淘汰最早的旧“补充：”行
        while (remainingSupplements.isNotEmpty() &&
            compose(coreText, remainingSupplements, deltaLine).length > MAX_WORLDVIEW_CHARS
        ) {
            remainingSupplements.removeAt(0)
        }

        val afterTrimSupplements = compose(coreText, remainingSupplements, deltaLine)
        if (afterTrimSupplements.length <= MAX_WORLDVIEW_CHARS) {
            return afterTrimSupplements
        }

        // 即使去掉所有旧“补充：”行仍超长：完整保留核心头部，仅裁剪本次增量尾部
        if (coreText.length >= MAX_WORLDVIEW_CHARS) {
            return coreText.take(MAX_WORLDVIEW_CHARS).trimEnd()
        }
        val remainingBudget = MAX_WORLDVIEW_CHARS - coreText.length - 1
        return if (remainingBudget >= 12) {
            "$coreText\n${deltaLine.take(remainingBudget).trimEnd()}"
        } else {
            coreText.take(MAX_WORLDVIEW_CHARS).trimEnd()
        }
    }

    override suspend fun saveWorldview(bookId: String, worldview: String) = withContext(Dispatchers.IO) {
        db.updateBookWorldview(bookId, worldview.trim().take(MAX_WORLDVIEW_CHARS))
        invalidatePreReadWorldviewCache(bookId)
    }

    private fun invalidatePreReadWorldviewCache(bookId: String) {
        val prefix = "$bookId:"
        for ((k, v) in preReadCache.entries) {
            if (k.startsWith(prefix) && v.worldviewDelta.isNotEmpty()) {
                preReadCache[k] = v.copy(worldviewDelta = "")
            }
        }
        db.clearPreReadWorldviewDelta(bookId)
    }

    private fun stripCodeFence(raw: String): String =
        raw.trim()
            .replace(Regex("""<think>[\s\S]*?</think>""", RegexOption.IGNORE_CASE), "")
            .trim()
            .removePrefix("```json")
            .removePrefix("```text")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()

    override suspend fun importFromText(bookId: String, text: String): Int = withContext(Dispatchers.IO) {
        val entries = parseGlossaryImportText(bookId, text)
        if (entries.isNotEmpty()) {
            db.upsertGlossaryBatch(entries)
        }
        entries.size
    }

    override suspend fun exportAsText(bookId: String): String = withContext(Dispatchers.IO) {
        val wv = db.getBook(bookId)?.worldviewNote?.trim().orEmpty()
        val header = if (wv.isNotEmpty()) {
            wv.lines().joinToString("\n") { "# $it" } + "\n\n"
        } else {
            ""
        }
        val body = db.listGlossary(bookId).joinToString("\n") { e ->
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
        val existing = if (cleanOrig.isNotEmpty()) db.findGlossaryEntry(bookId, cleanOrig) else null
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
        db.previewSafeRenameInBook(bookId, cleanOrig, resolvedOld, cleanNew)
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

        val existing = db.findGlossaryEntry(bookId, cleanOrig)
        val resolvedOld = oldTranslation?.trim()?.takeIf { it.isNotEmpty() }
            ?: existing?.translation?.trim()

        db.upsertGlossary(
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

        val result = db.applySafeRenameInBook(bookId, cleanOrig, resolvedOld, cleanNew)
        if (result.worldviewUpdated) {
            invalidatePreReadWorldviewCache(bookId)
        }
        result
    }

    override suspend fun undoRenameAcrossBook(undoId: String): Int = withContext(Dispatchers.IO) {
        if (undoId.isBlank()) return@withContext 0
        db.undoSafeRename(undoId)
    }

    override suspend fun renameAcrossBook(bookId: String, original: String, newTranslation: String): Int =
        applySafeRenameAcrossBook(
            bookId = bookId,
            original = original,
            oldTranslation = null,
            newTranslation = newTranslation,
        ).totalReplaced
}
