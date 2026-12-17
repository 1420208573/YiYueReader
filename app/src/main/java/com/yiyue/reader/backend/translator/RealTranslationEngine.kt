package com.yiyue.reader.backend.translator

import com.yiyue.reader.backend.db.YiYueDatabase
import com.yiyue.reader.backend.extractor.NovelExtractorService
import com.yiyue.reader.backend.extractor.SiteRules
import com.yiyue.reader.domain.contract.AppContainer
import com.yiyue.reader.domain.contract.GlossaryRepository
import com.yiyue.reader.domain.contract.SettingsRepository
import com.yiyue.reader.domain.contract.TranslationEngine
import com.yiyue.reader.domain.model.ApiConfig
import com.yiyue.reader.domain.model.ChoiceLink
import com.yiyue.reader.domain.model.ContentBlock
import com.yiyue.reader.domain.model.GlossaryEntry
import com.yiyue.reader.domain.model.TextKind
import com.yiyue.reader.domain.model.TranslationEvent
import com.yiyue.reader.domain.model.TranslationPrefs
import com.yiyue.reader.domain.model.TranslationStyle
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * 核心 AI 小说翻译引擎：
 * 1. 首屏小块快出 + 视口优先调度（滑到哪先翻哪）+ 并发工作池 + 顺序上屏协调；
 * 2. 关键状态事件（ParagraphDone / Progress / Finished / Failed）走每订阅者无损通道，
 *    与高频流式 Preview 彻底隔离，杜绝高并发流式预览挤丢已落库译文；
 * 3. 「主力 + 备用」双接口防拒翻路由：遇到拒翻、截断或丢标自动拆小重试并切换备用接口补齐；
 * 4. 读至 70% 时后台静默预加载/预读下一章，每译完一段立即落库，随时暂停不丢进度。
 */
class RealTranslationEngine(
    private val db: YiYueDatabase,
    private val settingsRepo: SettingsRepository,
    private val llmClient: LlmHttpClient,
    private val extractorProvider: () -> NovelExtractorService,
    private val glossaryProvider: () -> GlossaryRepository,
    private val engineScope: CoroutineScope = AppContainer.appScope,
    private val preloadScope: CoroutineScope = AppContainer.appScope,
) : TranslationEngine {

    private val preloadingChapters = ConcurrentHashMap.newKeySet<String>()
    private val lastChapterBoundaryCache = ConcurrentHashMap<String, Long>()
    private val activeChapterRuns = ConcurrentHashMap<String, ActiveChapterRun>()
    private val runsLock = Any()

    companion object {
        internal fun mergeGlossaryWithChapterScope(
            chapterTerms: List<GlossaryEntry>,
            bookGlossary: List<GlossaryEntry>,
        ): List<GlossaryEntry> =
            TranslationPromptsAndGlossary.mergeGlossaryWithChapterScope(chapterTerms, bookGlossary)

        internal fun buildTitleSystemPrompt(
            worldviewNote: String,
            glossary: List<GlossaryEntry>,
            title: String,
        ): String =
            TranslationPromptsAndGlossary.buildTitleSystemPrompt(worldviewNote, glossary, title)

        internal fun buildChoicesSystemPrompt(
            worldviewNote: String,
            glossary: List<GlossaryEntry>,
            choicesPrompt: String,
        ): String =
            TranslationPromptsAndGlossary.buildChoicesSystemPrompt(worldviewNote, glossary, choicesPrompt)

        internal fun buildSystemPrompt(
            style: TranslationStyle,
            worldviewNote: String,
            glossary: List<GlossaryEntry>,
            chunkText: String,
            numbered: Boolean,
        ): String =
            TranslationPromptsAndGlossary.buildSystemPrompt(style, worldviewNote, glossary, chunkText, numbered)

        internal fun matchRelevantGlossary(chunkText: String, glossary: List<GlossaryEntry>): List<GlossaryEntry> =
            TranslationPromptsAndGlossary.matchRelevantGlossary(chunkText, glossary)

        internal fun matchesGlossaryTerm(chunkText: String, rawTerm: String): Boolean =
            TranslationPromptsAndGlossary.matchesGlossaryTerm(chunkText, rawTerm)

        internal fun parseTranslatedParts(
            text: String,
            count: Int,
            cutOff: Boolean,
            preview: Boolean,
        ): List<String> =
            TranslationChunkingAndParsing.parseTranslatedParts(text, count, cutOff, preview)
    }

    /**
     * 单章活跃翻译会话：
     * - [stateSubscribers] 为每个订阅者分配独立无界通道，承载 Started / TitleTranslated / ChoicesTranslated /
     *   ParagraphDone / Progress / Finished / Failed，100% 零丢弃；
     * - [previewEvents] 单独承载高频流式 Preview，允许 DROP_OLDEST 丢弃陈旧预览而不影响任何关键状态事件。
     */
    private class ActiveChapterRun(
        val key: String,
        val previewEvents: MutableSharedFlow<TranslationEvent.Preview> = MutableSharedFlow(
            replay = 0,
            extraBufferCapacity = 64,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        ),
    ) {
        val stateSubscribers = LinkedHashSet<Channel<TranslationEvent>>()
        val subscribers = AtomicInteger(0)
        val completed = AtomicBoolean(false)
        val terminalEvent = AtomicReference<TranslationEvent?>(null)
        val latestStarted = AtomicReference<TranslationEvent.Started?>(null)
        val latestTitle = AtomicReference<TranslationEvent.TitleTranslated?>(null)
        val latestChoices = AtomicReference<TranslationEvent.ChoicesTranslated?>(null)
        val latestProgress = AtomicReference<TranslationEvent.Progress?>(null)
        val completedParagraphs = ConcurrentHashMap<Int, TranslationEvent.ParagraphDone>()
        @Volatile var job: Job? = null
    }

    private fun emitRunPreview(run: ActiveChapterRun, event: TranslationEvent.Preview) {
        if (run.completed.get() || run.completedParagraphs.containsKey(event.paragraphIndex)) return
        run.previewEvents.tryEmit(event)
    }

    private fun emitRunStateEvent(run: ActiveChapterRun, event: TranslationEvent) {
        synchronized(runsLock) {
            if (run.terminalEvent.get() != null) return
            when (event) {
                is TranslationEvent.Started -> run.latestStarted.set(event)
                is TranslationEvent.ParagraphDone -> run.completedParagraphs[event.paragraphIndex] = event
                is TranslationEvent.TitleTranslated -> run.latestTitle.set(event)
                is TranslationEvent.ChoicesTranslated -> run.latestChoices.set(event)
                is TranslationEvent.Progress -> run.latestProgress.set(event)
                else -> Unit
            }
            for (ch in run.stateSubscribers) {
                ch.trySend(event)
            }
        }
    }

    private fun finishRun(run: ActiveChapterRun, terminal: TranslationEvent) {
        synchronized(runsLock) {
            if (!run.terminalEvent.compareAndSet(null, terminal)) return
            run.completed.set(true)
            activeChapterRuns.remove(run.key, run)
            for (ch in run.stateSubscribers) {
                ch.trySend(terminal)
                ch.close()
            }
            run.stateSubscribers.clear()
        }
    }

    override fun translateChapter(
        bookId: String,
        chapterIndex: Int,
        startParagraph: Int,
        onlyMissing: Boolean,
        extraTerms: List<GlossaryEntry>,
        forceRetranslateTerms: List<String>,
    ): Flow<TranslationEvent> = channelFlow {
        val prefs = settingsRepo.settings.value.translation
        if (!prefs.primary.hasKey) {
            send(TranslationEvent.Failed("请先在「任务与设置」填写主力接口 API Key"))
            return@channelFlow
        }

        val key = "$bookId#$chapterIndex"
        val stateChannel = Channel<TranslationEvent>(Channel.UNLIMITED)
        var replacedOldRun: ActiveChapterRun? = null

        val run = synchronized(runsLock) {
            val existing = activeChapterRuns[key]
            val targetRun: ActiveChapterRun
            val joinedExisting: Boolean
            if (existing != null && onlyMissing && forceRetranslateTerms.isEmpty() &&
                !existing.completed.get() && existing.job?.isActive != false
            ) {
                existing.subscribers.incrementAndGet()
                targetRun = existing
                joinedExisting = true
            } else {
                if (existing != null) {
                    activeChapterRuns.remove(key, existing)
                    existing.completed.set(true)
                    replacedOldRun = existing
                }
                val created = ActiveChapterRun(key = key)
                created.subscribers.set(1)
                created.job = engineScope.launch(start = CoroutineStart.LAZY) {
                    executeChapterRun(
                        run = created,
                        bookId = bookId,
                        chapterIndex = chapterIndex,
                        startParagraph = startParagraph,
                        onlyMissing = onlyMissing,
                        extraTerms = extraTerms,
                        forceRetranslateTerms = forceRetranslateTerms,
                    )
                }
                activeChapterRuns[key] = created
                targetRun = created
                joinedExisting = false
            }

            // 在同一把锁内原子完成快照有序回放与订阅注册，彻底消除回放与实时事件之间的竞态空窗
            if (joinedExisting) {
                targetRun.latestStarted.get()?.let { stateChannel.trySend(it) }
                targetRun.latestTitle.get()?.let { stateChannel.trySend(it) }
                targetRun.latestChoices.get()?.let { stateChannel.trySend(it) }
                targetRun.completedParagraphs.values
                    .sortedBy { it.paragraphIndex }
                    .forEach { stateChannel.trySend(it) }
                targetRun.latestProgress.get()?.let { stateChannel.trySend(it) }
            }

            val alreadyTerminal = targetRun.terminalEvent.get()
            if (alreadyTerminal != null) {
                stateChannel.trySend(alreadyTerminal)
                stateChannel.close()
            } else {
                targetRun.stateSubscribers.add(stateChannel)
            }
            targetRun
        }

        replacedOldRun?.let { old ->
            old.job?.cancel()
            finishRun(old, TranslationEvent.Failed("翻译任务已由重翻请求替换", recoverable = true))
        }

        run.job?.start()
        val previewJob = launch {
            run.previewEvents.collect { preview ->
                if (!run.completedParagraphs.containsKey(preview.paragraphIndex)) {
                    trySend(preview)
                }
            }
        }

        try {
            for (ev in stateChannel) {
                send(ev)
                if (ev is TranslationEvent.Finished || ev is TranslationEvent.Failed) break
            }
        } finally {
            previewJob.cancel()
            val jobToCancel: Job? = synchronized(runsLock) {
                run.stateSubscribers.remove(stateChannel)
                stateChannel.close()
                val remaining = run.subscribers.decrementAndGet()
                if (remaining <= 0 && !run.completed.get()) {
                    activeChapterRuns.remove(key, run)
                    run.completed.set(true)
                    run.job
                } else {
                    null
                }
            }
            jobToCancel?.cancel()
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun executeChapterRun(
        run: ActiveChapterRun,
        bookId: String,
        chapterIndex: Int,
        startParagraph: Int,
        onlyMissing: Boolean,
        extraTerms: List<GlossaryEntry>,
        forceRetranslateTerms: List<String>,
    ) {
        try {
            val prefs = settingsRepo.settings.value.translation
            if (!prefs.primary.hasKey) {
                finishRun(run, TranslationEvent.Failed("请先在「任务与设置」填写主力接口 API Key"))
                return
            }

            // 确保章节已抓到本地
            val meta = db.getChapterFetchMeta(bookId, chapterIndex)
            if (meta != null && !meta.fetched && meta.url.startsWith("http")) {
                runCatching { extractorProvider().fetchAndSaveChapter(bookId, chapterIndex, meta.url) }
            }

            val chapter = db.loadChapterContent(bookId, chapterIndex)
            if (chapter == null) {
                finishRun(run, TranslationEvent.Failed("未能加载章节内容"))
                return
            }

            // 读取本书全书通用的世界观设定，并合并「当前章生效术语 + 全书词典」，确保标题、分支选项与正文段落一致生效
            val worldviewNote = db.getBook(bookId)?.worldviewNote?.trim().orEmpty()
            val chapterScopedTerms = db.getChapterScopedTerms(bookId, chapterIndex)
            val mergedGlossary = mergeGlossaryWithChapterScope(extraTerms + chapterScopedTerms, db.listGlossary(bookId))

            coroutineScope {
                // 汉化书名、章节标题与章末互动剧情选项（跳过年龄验证页/错误占位标题）
                if (prefs.translateTitles) {
                    if (chapter.titleZh.isNullOrBlank() && !SiteRules.isAgeGateOrErrorText(chapter.titleOriginal)) {
                        runCatching {
                            val titleZh = translateTitleText(
                                title = chapter.titleOriginal,
                                prefs = prefs,
                                worldviewNote = worldviewNote,
                                glossary = mergedGlossary,
                            )
                            if (titleZh.isNotBlank()) {
                                db.updateChapterTitleZh(bookId, chapterIndex, titleZh)
                                emitRunStateEvent(run, TranslationEvent.TitleTranslated(titleZh))
                            }
                        }
                    }
                    preloadScope.launch { runCatching { translateBookTitleIfNeeded(bookId) } }
                }
                val choicesJob = if (chapter.choices.any { it.textZh.isNullOrBlank() }) {
                    launch {
                        runCatching {
                            val updatedChoices = translateChoicesList(
                                choices = chapter.choices,
                                prefs = prefs,
                                worldviewNote = worldviewNote,
                                glossary = mergedGlossary,
                            )
                            if (updatedChoices != null) {
                                db.updateChapterChoices(bookId, chapterIndex, updatedChoices)
                                emitRunStateEvent(run, TranslationEvent.ChoicesTranslated(updatedChoices))
                            }
                        }
                    }
                } else {
                    null
                }

                val allTextBlocks = chapter.blocks
                    .filterIsInstance<ContentBlock.Text>()
                    .filter { it.kind != TextKind.DIVIDER }

                val targets = allTextBlocks
                    .filter { blk ->
                        val forcedHit = forceRetranslateTerms.any { term -> matchesGlossaryTerm(blk.original, term) }
                        when {
                            forcedHit -> !blk.manuallyEdited
                            onlyMissing -> blk.translation.isNullOrBlank()
                            else -> !blk.manuallyEdited
                        }
                    }
                    .map { ParagraphUnit(it.index, it.original) }

                if (targets.isEmpty()) {
                    choicesJob?.join()
                    finishRun(run, TranslationEvent.Finished)
                    return@coroutineScope
                }

                val totalChapterParas = allTextBlocks.size.coerceAtLeast(1)
                val alreadyDone = (totalChapterParas - targets.size).coerceAtLeast(0)
                emitRunStateEvent(run, TranslationEvent.Started(totalChapterParas))

                // 视口优先切块：当前可见段起首走 850 字快车道，且并发结果按槽位顺序释放不乱序
                val orderedChunks = TranslationChunkingAndParsing.buildViewportOrderedChunks(
                    targets = targets,
                    chunkSize = prefs.chunkSize,
                    startParagraph = startParagraph,
                )

                val completedIndices = ConcurrentHashMap.newKeySet<Int>()
                val dispatcher = OrderedChunkDispatcher(
                    totalSlots = orderedChunks.size,
                    onPreview = { idx, text ->
                        emitRunPreview(run, TranslationEvent.Preview(idx, text))
                    },
                    onParagraphDone = { doneEvent ->
                        completedIndices.add(doneEvent.paragraphIndex)
                        emitRunStateEvent(run, doneEvent)
                        emitRunStateEvent(
                            run,
                            TranslationEvent.Progress(alreadyDone + completedIndices.size, totalChapterParas),
                        )
                    },
                )

                val semaphore = Semaphore(prefs.concurrency.coerceIn(1, 3))
                val fatalError = AtomicReference<String?>(null)
                val firstBlockError = AtomicReference<String?>(null)

                val jobs = orderedChunks.mapIndexed { slot, block ->
                    launch {
                        try {
                            semaphore.withPermit {
                                if (fatalError.get() != null) return@withPermit
                                try {
                                    translateBlockWithFailover(
                                        bookId = bookId,
                                        chapterIndex = chapterIndex,
                                        block = block,
                                        worldviewNote = worldviewNote,
                                        glossary = mergedGlossary,
                                        prefs = prefs,
                                        persistToDb = true,
                                        onPreview = { idx, text ->
                                            dispatcher.publishPreview(slot, idx, text)
                                        },
                                        onParagraphDone = { idx, text, model, viaBackup ->
                                            dispatcher.publishParagraphDone(
                                                slot,
                                                TranslationEvent.ParagraphDone(idx, text, model, viaBackup),
                                            )
                                        },
                                    )
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (fatal: LlmFatalException) {
                                    fatalError.compareAndSet(null, fatal.message ?: "接口鉴权失败")
                                } catch (e: Exception) {
                                    // 单块失败不阻塞后续分块，记录首个错误供收尾判断
                                    firstBlockError.compareAndSet(null, e.message ?: "翻译失败")
                                }
                            }
                        } finally {
                            dispatcher.markSlotFinished(slot)
                        }
                    }
                }
                jobs.forEach { it.join() }
                dispatcher.drainAllRemaining()
                choicesJob?.join()

                val fatal = fatalError.get()
                val blockErr = firstBlockError.get()
                val completedThisRun = completedIndices.size
                when {
                    fatal != null -> finishRun(run, TranslationEvent.Failed(fatal, recoverable = true))
                    blockErr != null && completedThisRun == 0 ->
                        finishRun(run, TranslationEvent.Failed(blockErr, recoverable = true))
                    blockErr != null && completedThisRun < targets.size ->
                        finishRun(
                            run,
                            TranslationEvent.Failed(
                                "部分段落未译完（$blockErr），已译段落已保存，可点击续译",
                                recoverable = true,
                            ),
                        )
                    else -> finishRun(run, TranslationEvent.Finished)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            finishRun(run, TranslationEvent.Failed(e.message ?: "翻译失败", recoverable = true))
        } finally {
            finishRun(run, TranslationEvent.Failed("翻译任务已取消", recoverable = true))
        }
    }

    override fun retranslateParagraph(
        bookId: String,
        chapterIndex: Int,
        paragraphIndex: Int,
        forceBackup: Boolean,
        extraTerms: List<GlossaryEntry>,
    ): Flow<TranslationEvent> = channelFlow {
        val prefs = settingsRepo.settings.value.translation
        val config = if (forceBackup) prefs.backup else prefs.primary
        if (!config.hasKey) {
            send(TranslationEvent.Failed(if (forceBackup) "请先在设置中填写备用接口 API Key" else "请先填写主力接口 API Key"))
            return@channelFlow
        }

        val chapter = db.loadChapterContent(bookId, chapterIndex)
        val allTextBlocks = chapter?.blocks
            ?.filterIsInstance<ContentBlock.Text>()
            ?.filter { it.kind != TextKind.DIVIDER }
            .orEmpty()
        val block = allTextBlocks.firstOrNull { it.index == paragraphIndex }
        if (block == null) {
            send(TranslationEvent.Failed("未找到该段落"))
            return@channelFlow
        }

        val totalParas = allTextBlocks.size.coerceAtLeast(1)
        val baseDone = allTextBlocks.count { it.index != paragraphIndex && !it.translation.isNullOrBlank() }
        send(TranslationEvent.Started(totalParas))
        val worldviewNote = db.getBook(bookId)?.worldviewNote?.trim().orEmpty()
        val chapterScopedTerms = db.getChapterScopedTerms(bookId, chapterIndex)
        val glossary = mergeGlossaryWithChapterScope(extraTerms + chapterScopedTerms, db.listGlossary(bookId))
        val unit = listOf(ParagraphUnit(block.index, block.original))

        try {
            translateBlockWithFailover(
                bookId = bookId,
                chapterIndex = chapterIndex,
                block = unit,
                worldviewNote = worldviewNote,
                glossary = glossary,
                prefs = if (forceBackup) prefs.copy(primary = prefs.backup, backupEnabled = false) else prefs,
                persistToDb = true,
                forceMarkBackup = forceBackup,
                onPreview = { idx, text -> trySend(TranslationEvent.Preview(idx, text)) },
                onParagraphDone = { idx, text, model, viaBackup ->
                    send(TranslationEvent.ParagraphDone(idx, text, model, viaBackup))
                    send(TranslationEvent.Progress(baseDone + 1, totalParas))
                },
            )
            send(TranslationEvent.Finished)
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            send(TranslationEvent.Failed(err.message ?: "段落重翻失败"))
        }
    }.flowOn(Dispatchers.IO)

    override fun onReadingProgress(bookId: String, chapterIndex: Int, fraction: Float) {
        if (fraction < 0.70f) return
        val prefs = settingsRepo.settings.value.translation
        if (!prefs.preloadNextChapter || !prefs.primary.hasKey) return

        val key = "$bookId#$chapterIndex"
        val now = System.currentTimeMillis()
        val cachedUntil = lastChapterBoundaryCache[key]
        if (cachedUntil != null && now < cachedUntil) return
        if (!preloadingChapters.add(key)) return

        preloadScope.launch {
            try {
                val nextIdx = chapterIndex + 1
                val book = db.getBook(bookId)
                if (book == null || nextIdx >= book.totalChapters) {
                    if (lastChapterBoundaryCache.size > 256) {
                        lastChapterBoundaryCache.entries.removeIf { it.value <= now }
                    }
                    lastChapterBoundaryCache[key] = System.currentTimeMillis() + 30_000L
                    return@launch
                }
                val meta = db.getChapterFetchMeta(bookId, nextIdx) ?: return@launch
                if (!meta.fetched && meta.url.startsWith("http")) {
                    extractorProvider().fetchAndSaveChapter(bookId, nextIdx, meta.url)
                }
                val ch = db.loadChapterContent(bookId, nextIdx) ?: return@launch
                val missing = ch.blocks.filterIsInstance<ContentBlock.Text>()
                    .any { it.kind != TextKind.DIVIDER && it.translation.isNullOrBlank() }
                if (missing) {
                    if (prefs.preReadIdiomsBeforeTranslate) {
                        glossaryProvider().preReadChapter(bookId, nextIdx, forceRefresh = false)
                    } else {
                        translateChapter(bookId, nextIdx, startParagraph = 0, onlyMissing = true).collect { }
                    }
                }
                if (lastChapterBoundaryCache.size > 256) {
                    lastChapterBoundaryCache.entries.removeIf { it.value <= now }
                }
                lastChapterBoundaryCache[key] = System.currentTimeMillis() + 60_000L
            } catch (_: Exception) {
                // 静默预加载失败不打扰用户阅读
            } finally {
                preloadingChapters.remove(key)
            }
        }
    }

    /** 供内置浏览器「原网页直译」直接调用的流式段落翻译（同页去重 + 视口优先有序释放 + 全书世界观与词典一致生效） */
    fun translateInlineParagraphs(
        items: List<Pair<Int, String>>,
        bookId: String?,
        startIndex: Int = 0,
        extraTerms: List<GlossaryEntry> = emptyList(),
    ): Flow<TranslationEvent> = channelFlow {
        val prefs = settingsRepo.settings.value.translation
        if (!prefs.primary.hasKey) {
            send(TranslationEvent.Failed("请先在「任务与设置」填写主力接口 API Key"))
            return@channelFlow
        }
        // 1. 同页重复原文去重（按 text.trim() 分组，保留原始出现顺序，0 重复扣费）
        val grouped = LinkedHashMap<String, MutableList<Int>>()
        for ((idx, rawText) in items) {
            val trimmed = rawText.trim()
            if (trimmed.isEmpty()) continue
            grouped.getOrPut(trimmed) { mutableListOf() }.add(idx)
        }
        val effectiveStart = startIndex.coerceAtLeast(0)
        val uniqueTargets = ArrayList<ParagraphUnit>(grouped.size)
        val duplicateTargets = HashMap<Int, List<Int>>(grouped.size)
        var totalCount = 0
        for ((trimmedText, indices) in grouped) {
            val repIndex = indices.firstOrNull { it >= effectiveStart } ?: indices.first()
            val allIndices = indices.toList()
            uniqueTargets.add(ParagraphUnit(repIndex, trimmedText))
            duplicateTargets[repIndex] = allIndices
            totalCount += allIndices.size
        }
        send(TranslationEvent.Started(totalCount))
        if (uniqueTargets.isEmpty()) {
            send(TranslationEvent.Finished)
            return@channelFlow
        }

        val worldviewNote = if (bookId != null) db.getBook(bookId)?.worldviewNote?.trim().orEmpty() else ""
        val bookGlossary = if (bookId != null) db.listGlossary(bookId) else emptyList()
        val glossary = mergeGlossaryWithChapterScope(extraTerms, bookGlossary)

        // 2. 视口优先切块 + 并发有序释放，确保首屏先出且页面内译文自上而下顺序呈现
        val chunks = TranslationChunkingAndParsing.buildViewportOrderedChunks(
            targets = uniqueTargets,
            chunkSize = prefs.chunkSize,
            startParagraph = effectiveStart,
        )

        val doneCounter = AtomicInteger(0)
        val finalizedInlineIndices = ConcurrentHashMap.newKeySet<Int>()
        val dispatcher = OrderedChunkDispatcher(
            totalSlots = chunks.size,
            onPreview = { idx, text ->
                val targetsForRep = duplicateTargets[idx] ?: listOf(idx)
                for (targetIdx in targetsForRep) {
                    if (targetIdx !in finalizedInlineIndices) {
                        trySend(TranslationEvent.Preview(targetIdx, text))
                    }
                }
            },
            onParagraphDone = { doneEvent ->
                val targetsForRep = duplicateTargets[doneEvent.paragraphIndex] ?: listOf(doneEvent.paragraphIndex)
                for (targetIdx in targetsForRep) {
                    finalizedInlineIndices.add(targetIdx)
                    send(
                        TranslationEvent.ParagraphDone(
                            paragraphIndex = targetIdx,
                            text = doneEvent.text,
                            modelName = doneEvent.modelName,
                            viaBackup = doneEvent.viaBackup,
                        ),
                    )
                }
                val done = doneCounter.addAndGet(targetsForRep.size)
                send(TranslationEvent.Progress(done, totalCount))
            },
        )

        val semaphore = Semaphore(prefs.concurrency.coerceIn(1, 3))
        val fatalError = AtomicReference<String?>(null)
        val firstBlockError = AtomicReference<String?>(null)

        val jobs = chunks.mapIndexed { slot, block ->
            launch {
                try {
                    semaphore.withPermit {
                        if (fatalError.get() != null) return@withPermit
                        try {
                            translateBlockWithFailover(
                                bookId = bookId,
                                chapterIndex = 0,
                                block = block,
                                worldviewNote = worldviewNote,
                                glossary = glossary,
                                prefs = prefs,
                                persistToDb = false,
                                onPreview = { idx, text ->
                                    dispatcher.publishPreview(slot, idx, text)
                                },
                                onParagraphDone = { idx, text, model, viaBackup ->
                                    dispatcher.publishParagraphDone(
                                        slot,
                                        TranslationEvent.ParagraphDone(idx, text, model, viaBackup),
                                    )
                                },
                            )
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (fatal: LlmFatalException) {
                            fatalError.compareAndSet(null, fatal.message ?: "接口鉴权失败")
                        } catch (e: Exception) {
                            firstBlockError.compareAndSet(null, e.message ?: "翻译失败")
                        }
                    }
                } finally {
                    dispatcher.markSlotFinished(slot)
                }
            }
        }
        jobs.forEach { it.join() }
        dispatcher.drainAllRemaining()

        val fatal = fatalError.get()
        val firstErr = firstBlockError.get()
        val completed = doneCounter.get()
        when {
            fatal != null -> send(TranslationEvent.Failed(fatal, recoverable = true))
            firstErr != null && completed == 0 -> send(TranslationEvent.Failed(firstErr, recoverable = true))
            firstErr != null && completed < totalCount ->
                send(TranslationEvent.Failed("部分段落未译完（$firstErr），可再次点击直译补齐", recoverable = true))
            else -> send(TranslationEvent.Finished)
        }
    }.flowOn(Dispatchers.IO)

    suspend fun translateBookTitleIfNeeded(bookId: String) {
        val prefs = settingsRepo.settings.value.translation
        if (!prefs.translateTitles || (!prefs.primary.hasKey && !(prefs.backupEnabled && prefs.backup.hasKey))) return
        val book = db.getBook(bookId) ?: return
        if (SiteRules.isAgeGateOrErrorText(book.titleOriginal)) return
        if (!book.titleZh.isNullOrBlank() && !SiteRules.isAgeGateOrErrorText(book.titleZh)) return
        val zh = translateTitleText(
            title = book.titleOriginal,
            prefs = prefs,
            worldviewNote = book.worldviewNote?.trim().orEmpty(),
            glossary = db.listGlossary(bookId),
        )
        if (zh.isNotBlank() && !SiteRules.isAgeGateOrErrorText(zh)) db.updateBookTitleZh(bookId, zh)
    }

    private suspend fun translateTitleText(
        title: String,
        prefs: TranslationPrefs,
        worldviewNote: String = "",
        glossary: List<GlossaryEntry> = emptyList(),
    ): String {
        if (title.isBlank()) return ""
        return runCatching {
            llmClient.completeJsonWithFailover(
                prefs = prefs,
                systemPrompt = buildTitleSystemPrompt(worldviewNote, glossary, title),
                userPrompt = title,
                maxTokens = null,
            ).trim().trim('"', '“', '”', '《', '》')
        }.getOrDefault("")
    }

    private suspend fun translateChoicesList(
        choices: List<ChoiceLink>,
        prefs: TranslationPrefs,
        worldviewNote: String = "",
        glossary: List<GlossaryEntry> = emptyList(),
    ): List<ChoiceLink>? {
        if (choices.isEmpty()) return null
        val prompt = choices.mapIndexed { i, c -> "[[P${i + 1}]]\n${c.text}" }.joinToString("\n\n")
        val raw = llmClient.completeJsonWithFailover(
            prefs = prefs,
            systemPrompt = buildChoicesSystemPrompt(worldviewNote, glossary, prompt),
            userPrompt = prompt,
        )
        val parts = parseTranslatedParts(raw, choices.size, cutOff = false, preview = false)
        var changed = false
        val updated = choices.mapIndexed { idx, c ->
            val zh = parts.getOrNull(idx)?.takeIf { it.isNotBlank() }
            if (zh != null && zh != c.textZh) {
                changed = true
                c.copy(textZh = zh)
            } else {
                c
            }
        }
        return if (changed) updated else null
    }

    private suspend fun translateBlockWithFailover(
        bookId: String?,
        chapterIndex: Int,
        block: List<ParagraphUnit>,
        worldviewNote: String,
        glossary: List<GlossaryEntry>,
        prefs: TranslationPrefs,
        persistToDb: Boolean,
        forceMarkBackup: Boolean = false,
        onPreview: suspend (Int, String) -> Unit,
        onParagraphDone: suspend (Int, String, String, Boolean) -> Unit,
    ) {
        val pending = block.toMutableList()
        var lastError: Exception? = null

        // 第一轮：主力接口翻译（可重试瞬时错误；遇截断/丢标导致零进展时自动拆小重试；遇拒翻直接切备用接口）
        var attempts = 0
        var splitFallbackUsed = false
        while (pending.isNotEmpty() && attempts <= 2) {
            try {
                val doneIndices = executeChunkOnce(
                    bookId = bookId,
                    chapterIndex = chapterIndex,
                    pending = pending.toList(),
                    worldviewNote = worldviewNote,
                    glossary = glossary,
                    style = prefs.style,
                    config = prefs.primary,
                    stream = prefs.stream,
                    persistToDb = persistToDb,
                    isBackup = forceMarkBackup,
                    onPreview = onPreview,
                    onParagraphDone = onParagraphDone,
                )
                pending.removeAll { it.index in doneIndices }
                if (pending.isEmpty()) return
                if (doneIndices.isEmpty()) {
                    lastError = LlmTransientException("模型返回不完整或缺少段落标记")
                    // 若整块多段零进展（常见于超长输出截断或模型未按 [[Pn]] 分段），拆分单段/小批补译一次
                    if (pending.size > 1 && !splitFallbackUsed) {
                        splitFallbackUsed = true
                        val subBatches = if (pending.size <= 3) {
                            pending.map { listOf(it) }
                        } else {
                            val mid = pending.size / 2
                            listOf(pending.subList(0, mid).toList(), pending.subList(mid, pending.size).toList())
                        }
                        for (sub in subBatches) {
                            val subDone = executeChunkOnce(
                                bookId = bookId,
                                chapterIndex = chapterIndex,
                                pending = sub,
                                worldviewNote = worldviewNote,
                                glossary = glossary,
                                style = prefs.style,
                                config = prefs.primary,
                                stream = prefs.stream,
                                persistToDb = persistToDb,
                                isBackup = forceMarkBackup,
                                onPreview = onPreview,
                                onParagraphDone = onParagraphDone,
                            )
                            pending.removeAll { it.index in subDone }
                        }
                        if (pending.isEmpty()) return
                    }
                }
                attempts++
            } catch (refusal: LlmRefusalException) {
                lastError = refusal
                break
            } catch (fatal: LlmFatalException) {
                throw fatal
            } catch (transient: LlmTransientException) {
                lastError = transient
                if (attempts < 2) {
                    delay(700L * (1 shl attempts))
                    attempts++
                } else {
                    break
                }
            }
        }

        // 第二轮：如果仍有未译段落（例如敏感词拒翻、半途截断或漏段），自动由「备用兜底接口」接管补全
        if (pending.isNotEmpty() && prefs.backupEnabled && prefs.backup.hasKey) {
            var backupTransientRetries = 0
            var backupTruncatePasses = 0
            var backupSplitUsed = false
            while (pending.isNotEmpty()) {
                try {
                    val backupDone = executeChunkOnce(
                        bookId = bookId,
                        chapterIndex = chapterIndex,
                        pending = pending.toList(),
                        worldviewNote = worldviewNote,
                        glossary = glossary,
                        style = prefs.style,
                        config = prefs.backup,
                        stream = prefs.stream,
                        persistToDb = persistToDb,
                        isBackup = true,
                        onPreview = onPreview,
                        onParagraphDone = onParagraphDone,
                    )
                    if (backupDone.isNotEmpty()) {
                        pending.removeAll { it.index in backupDone }
                    } else if (pending.size > 1 && !backupSplitUsed) {
                        backupSplitUsed = true
                        for (single in pending.toList()) {
                            val singleDone = executeChunkOnce(
                                bookId = bookId,
                                chapterIndex = chapterIndex,
                                pending = listOf(single),
                                worldviewNote = worldviewNote,
                                glossary = glossary,
                                style = prefs.style,
                                config = prefs.backup,
                                stream = prefs.stream,
                                persistToDb = persistToDb,
                                isBackup = true,
                                onPreview = onPreview,
                                onParagraphDone = onParagraphDone,
                            )
                            pending.removeAll { it.index in singleDone }
                        }
                    }
                    if (pending.isEmpty()) return
                    if (backupTruncatePasses < 1) {
                        backupTruncatePasses++
                    } else {
                        break
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (transient: LlmTransientException) {
                    lastError = transient
                    if (backupTransientRetries < 1) {
                        backupTransientRetries++
                        delay(500L)
                    } else {
                        throw transient
                    }
                } catch (e: Exception) {
                    lastError = e
                    throw e
                }
            }
        }

        if (pending.isNotEmpty()) {
            throw lastError ?: LlmTransientException("仍有 ${pending.size} 段未能完整返回译文，请重试")
        }
    }

    private suspend fun executeChunkOnce(
        bookId: String?,
        chapterIndex: Int,
        pending: List<ParagraphUnit>,
        worldviewNote: String,
        glossary: List<GlossaryEntry>,
        style: TranslationStyle,
        config: ApiConfig,
        stream: Boolean,
        persistToDb: Boolean,
        isBackup: Boolean,
        onPreview: suspend (Int, String) -> Unit,
        onParagraphDone: suspend (Int, String, String, Boolean) -> Unit,
    ): Set<Int> {
        val numbered = pending.size > 1
        val userPrompt = if (numbered) {
            pending.mapIndexed { i, u -> "[[P${i + 1}]]\n${u.text}" }.joinToString("\n\n")
        } else {
            pending.first().text
        }
        val sysPrompt = buildSystemPrompt(style, worldviewNote, glossary, userPrompt, numbered)
        // 仅在某段流式文本实际增长/变化时发出预览，减少 70%-90% 重复预览抖动
        val lastPreviewByIdx = HashMap<Int, String>(pending.size)

        val result = llmClient.translateText(
            config = config,
            systemPrompt = sysPrompt,
            userPrompt = userPrompt,
            stream = stream,
            onPreview = { rawPreview ->
                val parts = parseTranslatedParts(rawPreview, pending.size, cutOff = false, preview = true)
                parts.forEachIndexed { idx, txt ->
                    if (txt.isNotEmpty()) {
                        val paraIdx = pending[idx].index
                        if (lastPreviewByIdx[paraIdx] != txt) {
                            lastPreviewByIdx[paraIdx] = txt
                            onPreview(paraIdx, txt)
                        }
                    }
                }
            },
        )

        val parsed = parseTranslatedParts(result.text, pending.size, cutOff = result.cutOff, preview = false)
        val completed = mutableSetOf<Int>()
        var dstChars = 0L
        var srcChars = 0L

        parsed.forEachIndexed { idx, translated ->
            if (translated.isNotBlank()) {
                val unit = pending[idx]
                completed.add(unit.index)
                srcChars += unit.text.length
                dstChars += translated.length
                if (persistToDb && bookId != null) {
                    db.saveParagraphTranslation(
                        bookId = bookId,
                        chapterIndex = chapterIndex,
                        paragraphIndex = unit.index,
                        translation = translated,
                        modelName = config.model,
                        viaBackup = isBackup,
                        manuallyEdited = false,
                        recountNow = false,
                    )
                }
                onParagraphDone(unit.index, translated, config.model, isBackup)
            }
        }

        if (persistToDb && bookId != null && completed.isNotEmpty()) {
            db.recountTranslatedChapters(bookId)
        }

        if (dstChars > 0) {
            db.recordUsage(
                bookId = bookId ?: YiYueDatabase.WEB_INLINE_USAGE_ID,
                sourceChars = srcChars,
                translatedChars = dstChars,
                inputTokens = result.inputTokens,
                outputTokens = result.outputTokens,
                costCny = result.costCny,
            )
        }
        return completed
    }
}
