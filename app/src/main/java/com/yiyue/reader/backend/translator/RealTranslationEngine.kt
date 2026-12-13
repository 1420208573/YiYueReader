package com.yiyue.reader.backend.translator

import com.yiyue.reader.backend.db.YiYueDatabase
import com.yiyue.reader.backend.extractor.NovelExtractorService
import com.yiyue.reader.backend.extractor.SiteRules
import com.yiyue.reader.backend.glossary.RealGlossaryRepository
import com.yiyue.reader.domain.contract.GlossaryRepository
import com.yiyue.reader.domain.contract.SettingsRepository
import com.yiyue.reader.domain.contract.TranslationEngine
import com.yiyue.reader.domain.model.ApiConfig
import com.yiyue.reader.domain.model.ChoiceLink
import com.yiyue.reader.domain.model.ContentBlock
import com.yiyue.reader.domain.model.GlossaryCategory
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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * 核心 AI 小说翻译引擎：
 * 1. 首屏小块快出 + 视口优先调度（滑到哪先翻哪）+ 并发工作池；
 * 2. 「主力 + 备用」双接口防拒翻路由：遇到敏感词拒翻、截断或超时失败自动将残余段落切给备用接口补齐；
 * 3. 单书角色与专有名词词典动态匹配注入 Prompt；
 * 4. 读至 70% 时后台静默预加载并翻译下一章；
 * 5. 每译完一段立即落库，随时暂停不丢进度。
 */
class RealTranslationEngine(
    private val db: YiYueDatabase,
    private val settingsRepo: SettingsRepository,
    private val llmClient: LlmHttpClient,
    private val extractorProvider: () -> NovelExtractorService,
    private val glossaryProvider: () -> GlossaryRepository,
) : TranslationEngine {

    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val preloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val preloadingChapters = ConcurrentHashMap.newKeySet<String>()
    private val lastChapterBoundaryCache = ConcurrentHashMap<String, Long>()
    private val activeChapterRuns = ConcurrentHashMap<String, ActiveChapterRun>()
    private val runsLock = Any()

    companion object {
        private const val MAX_GLOSSARY_REGEX_CACHE_SIZE = 512
        private const val MAX_MATCHED_GLOSSARY_TERMS = 32
        private val WHITESPACE_REGEX = Regex("""\s+""")
        private val VOWELS = setOf('a', 'e', 'i', 'o', 'u')
        private val glossaryRegexCache = ConcurrentHashMap<String, Regex>()

        /** 合并仅当前章节生效的临时术语与全书词典：同名词条以当前章生效项优先，且不修改全书词典 */
        internal fun mergeGlossaryWithChapterScope(
            chapterTerms: List<GlossaryEntry>,
            bookGlossary: List<GlossaryEntry>,
        ): List<GlossaryEntry> = (chapterTerms + bookGlossary).distinctBy { it.original.lowercase() }

        internal fun buildTitleSystemPrompt(
            worldviewNote: String,
            glossary: List<GlossaryEntry>,
            title: String,
        ): String = buildString {
            append("你是一名小说译者。请把用户提供的小说书名或章节标题翻译成简洁传神的简体中文，只输出译文，不要引号或解释。")
            if (worldviewNote.isNotBlank()) {
                append("\n\n本书全书世界观与行文基调参考（请保持译名与风格一致）：\n")
                append(worldviewNote.take(RealGlossaryRepository.MAX_WORLDVIEW_CHARS))
            }
            val matched = matchRelevantGlossary(title, glossary)
            if (matched.isNotEmpty()) {
                append("\n\n必须遵守的词条译名：")
                append(matched.joinToString("；") { "${it.original} -> ${it.translation}" })
            }
        }

        internal fun buildChoicesSystemPrompt(
            worldviewNote: String,
            glossary: List<GlossaryEntry>,
            choicesPrompt: String,
        ): String = buildString {
            append("你是一名互动小说译者。请将每个 [[Pn]] 后的分支选项翻译成简洁自然的简体中文，严格保留 [[P1]]、[[P2]] 编号，只输出译文。")
            if (worldviewNote.isNotBlank()) {
                append("\n\n请遵循本书全书通用的《世界观与人物口吻设定集》：\n")
                append(worldviewNote.take(RealGlossaryRepository.MAX_WORLDVIEW_CHARS))
            }
            val matched = matchRelevantGlossary(choicesPrompt, glossary)
            if (matched.isNotEmpty()) {
                append("\n\n必须遵守的词条对照：")
                append(matched.joinToString("；") { "${it.original} -> ${it.translation}" })
            }
        }

        internal fun buildSystemPrompt(
            style: TranslationStyle,
            worldviewNote: String,
            glossary: List<GlossaryEntry>,
            chunkText: String,
            numbered: Boolean,
        ): String = buildString {
            appendLine("【小说翻译专家系统】")
            appendLine("你是一位屡获殊荣的资深小说翻译家。请识别原文语言，将用户输入的小说段落翻译为自然流畅、符合中文阅读习惯的简体中文译文。")

            val styleHint = when (style) {
                TranslationStyle.LITERARY -> "细腻文学风——保留原作的文学意象、修辞张力与人物情感细节，行文雅致自然。"
                TranslationStyle.LIGHT_NOVEL -> "日系轻小说风——保留对话节奏、语气助词与角色鲜活感，吐槽与心理描写自然灵动。"
                TranslationStyle.WEB_NOVEL -> "通俗网文风——用词地道流畅、节奏明快，符合中文长篇小说阅读习惯。"
            }

            if (worldviewNote.isNotBlank()) {
                appendLine("\n请严格遵循以下本书全书通用的《世界观与人物口吻设定集》（适用于本书所有章节与片段）：")
                appendLine(worldviewNote.take(RealGlossaryRepository.MAX_WORLDVIEW_CHARS))
                appendLine("全局文风偏好：$styleHint")
            } else {
                appendLine("文风要求：$styleHint")
            }

            val matchedTerms = matchRelevantGlossary(chunkText, glossary)
            val (idiomTerms, properTerms) = matchedTerms.partition {
                it.category == GlossaryCategory.IDIOM || it.category == GlossaryCategory.WORLDVIEW
            }
            if (properTerms.isNotEmpty()) {
                appendLine("\n专属人名、专有名词与角色口吻对照表（绝对遵守）：")
                properTerms.forEach { t ->
                    val extra = buildList {
                        t.gender?.let { add("性别:${it.label}") }
                        if (t.note.isNotBlank()) add(t.note)
                    }.joinToString("，")
                    appendLine("- ${t.original} -> ${t.translation}${if (extra.isNotEmpty()) "（$extra）" else ""}")
                }
            }
            if (idiomTerms.isNotEmpty()) {
                appendLine("\n本章专属专业术语、特色用语与双关语对照表（绝对遵守，切勿按字面死译）：")
                idiomTerms.forEach { t ->
                    val notePart = if (t.note.isNotBlank()) "（${t.note}）" else ""
                    appendLine("- \"${t.original}\" -> 本章真实意思：${t.translation}$notePart")
                }
            }

            appendLine("\n翻译原则：")
            appendLine("1. 拒绝机翻味，不要逐字死译，允许在不改变原意的情况下调整语序，使人物对话贴合其性格与说话口吻。")
            appendLine("2. 若遇到未在术语表中列出、但明显属于特定专业术语/特色用语/双关的词汇，请结合世界观背景与上下文自然意译。")
            appendLine("3. 忠实原文剧情，不擅自删减，绝不输出任何解释、注释或免责声明，只输出译文。")

            if (numbered) {
                appendLine("\n输入使用独立编号 [[P1]]、[[P2]] 等标记原文段落。请严格按顺序原样输出每个编号并紧接对应译文，所有编号准确且各出现一次，不要用代码块包裹。")
            } else {
                appendLine("\n本次只提供单个片段，直接输出完整中文译文，不添加任何编号或代码块。")
            }
        }

        /** 筛选当前分块命中的词条：超过上限时按手工编辑 > 人物/俚语/设定 > 原词长度优先排序，再取前 32 条 */
        internal fun matchRelevantGlossary(chunkText: String, glossary: List<GlossaryEntry>): List<GlossaryEntry> {
            if (glossary.isEmpty() || chunkText.isBlank()) return emptyList()
            val matched = glossary.filter { matchesGlossaryTerm(chunkText, it.original) }
            if (matched.size <= MAX_MATCHED_GLOSSARY_TERMS) return matched
            return matched
                .sortedWith(
                    compareBy<GlossaryEntry>(
                        { if (it.autoAdded) 1 else 0 },
                        {
                            when (it.category) {
                                GlossaryCategory.CHARACTER,
                                GlossaryCategory.IDIOM,
                                GlossaryCategory.WORLDVIEW,
                                -> 0
                                else -> 1
                            }
                        },
                        { -it.original.trim().length },
                    ),
                )
                .take(MAX_MATCHED_GLOSSARY_TERMS)
        }

        /** 英文词条/多词俚语按整词及常见词尾变形边界匹配（带正则缓存，支持复数/时态及辅音+y 变 ies/ied），日文/符号词条按子串匹配 */
        internal fun matchesGlossaryTerm(chunkText: String, rawTerm: String): Boolean {
            val term = rawTerm.trim()
            if (term.isEmpty()) return false
            val first = term.first()
            val last = term.last()
            val isAsciiWord = (first in 'A'..'Z' || first in 'a'..'z' || first in '0'..'9') &&
                (last in 'A'..'Z' || last in 'a'..'z' || last in '0'..'9')
            return if (isAsciiWord) {
                getOrCompileGlossaryRegex(term).containsMatchIn(chunkText)
            } else {
                chunkText.contains(term, ignoreCase = true)
            }
        }

        private fun getOrCompileGlossaryRegex(term: String): Regex {
            val words = term.split(WHITESPACE_REGEX)
            val cacheKey = words.joinToString(" ").lowercase()
            glossaryRegexCache[cacheKey]?.let { return it }
            if (glossaryRegexCache.size >= MAX_GLOSSARY_REGEX_CACHE_SIZE) {
                glossaryRegexCache.clear()
            }
            val lastPattern = buildInflectedWordPattern(words.last())
            val pattern = if (words.size == 1) {
                """\b$lastPattern\b"""
            } else {
                val prefix = words.dropLast(1).joinToString("""\s+""") { Regex.escape(it) }
                """\b$prefix\s+$lastPattern\b"""
            }
            val compiled = Regex(pattern, RegexOption.IGNORE_CASE)
            glossaryRegexCache[cacheKey] = compiled
            return compiled
        }

        private fun buildInflectedWordPattern(word: String): String {
            val escaped = Regex.escape(word)
            if (word.length >= 3 && word.last().lowercaseChar() == 'y') {
                val prev = word[word.length - 2].lowercaseChar()
                if (prev in 'a'..'z' && prev !in VOWELS) {
                    val stem = Regex.escape(word.dropLast(1))
                    return """$stem(?:y(?:'s|’s|s|ing)?|ies|ied)"""
                }
            }
            if (word.length >= 4 && word.last().lowercaseChar() == 'e') {
                val prev = word[word.length - 2].lowercaseChar()
                if (prev in 'a'..'z' && prev !in VOWELS) {
                    val stem = Regex.escape(word.dropLast(1))
                    return """$stem(?:e(?:'s|’s|s|d|ing)?|ing)"""
                }
            }
            return """$escaped(?:'s|’s|s|es|d|ed|ing)?"""
        }
    }

    private data class ParagraphUnit(val index: Int, val text: String)

    private class ActiveChapterRun(
        val key: String,
        val events: MutableSharedFlow<TranslationEvent> = MutableSharedFlow(
            replay = 0,
            extraBufferCapacity = 128,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        ),
    ) {
        val subscribers = AtomicInteger(0)
        val completed = AtomicBoolean(false)
        val terminalEvent = AtomicReference<TranslationEvent?>(null)
        val latestStarted = AtomicReference<TranslationEvent.Started?>(null)
        val latestTitle = AtomicReference<TranslationEvent.TitleTranslated?>(null)
        val latestChoices = AtomicReference<TranslationEvent.ChoicesTranslated?>(null)
        val completedParagraphs = ConcurrentHashMap<Int, TranslationEvent.ParagraphDone>()
        @Volatile var job: Job? = null
    }

    private fun emitRunEvent(run: ActiveChapterRun, event: TranslationEvent) {
        when (event) {
            is TranslationEvent.Started -> run.latestStarted.set(event)
            is TranslationEvent.ParagraphDone -> run.completedParagraphs[event.paragraphIndex] = event
            is TranslationEvent.TitleTranslated -> run.latestTitle.set(event)
            is TranslationEvent.ChoicesTranslated -> run.latestChoices.set(event)
            else -> Unit
        }
        run.events.tryEmit(event)
    }

    private fun finishRun(run: ActiveChapterRun, terminal: TranslationEvent) {
        val shouldEmit = synchronized(runsLock) {
            if (run.terminalEvent.compareAndSet(null, terminal)) {
                run.completed.set(true)
                activeChapterRuns.remove(run.key, run)
                true
            } else {
                false
            }
        }
        if (shouldEmit) {
            run.events.tryEmit(terminal)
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
        var replacedOldRun: ActiveChapterRun? = null
        val (run, shouldStart) = synchronized(runsLock) {
            val existing = activeChapterRuns[key]
            if (existing != null && onlyMissing && forceRetranslateTerms.isEmpty() &&
                !existing.completed.get() && existing.job?.isActive != false
            ) {
                existing.subscribers.incrementAndGet()
                existing to false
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
                created to true
            }
        }

        replacedOldRun?.let { old ->
            old.job?.cancel()
            finishRun(old, TranslationEvent.Failed("翻译任务已由重翻请求替换", recoverable = true))
        }

        try {
            run.events
                .onSubscription {
                    run.job?.start()
                    if (!shouldStart) {
                        run.latestStarted.get()?.let { emit(it) }
                        run.latestTitle.get()?.let { emit(it) }
                        run.latestChoices.get()?.let { emit(it) }
                        run.completedParagraphs.values.forEach { emit(it) }
                    }
                    val term = run.terminalEvent.get()
                    if (term != null) {
                        emit(term)
                    } else if (run.completed.get()) {
                        emit(TranslationEvent.Finished)
                    }
                }
                .transformWhile { ev ->
                    emit(ev)
                    ev !is TranslationEvent.Finished && ev !is TranslationEvent.Failed
                }
                .collect { ev ->
                    send(ev)
                }
        } finally {
            val jobToCancel: Job? = synchronized(runsLock) {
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
                                emitRunEvent(run, TranslationEvent.TitleTranslated(titleZh))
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
                                emitRunEvent(run, TranslationEvent.ChoicesTranslated(updatedChoices))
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
                emitRunEvent(run, TranslationEvent.Started(totalChapterParas))

                val chunks = buildChunks(targets, prefs.chunkSize)
                // 「滑到哪优先翻哪」：当前可见段落所在分块优先
                val orderedChunks = chunks.filter { block -> block.last().index >= startParagraph } +
                    chunks.filter { block -> block.last().index < startParagraph }

                val doneCounter = AtomicInteger(0)
                val semaphore = Semaphore(prefs.concurrency.coerceIn(1, 3))
                val fatalError = AtomicReference<String?>(null)
                val firstBlockError = AtomicReference<String?>(null)

                val jobs = orderedChunks.map { block ->
                    launch {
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
                                        emitRunEvent(run, TranslationEvent.Preview(idx, text))
                                    },
                                    onParagraphDone = { idx, text, model, viaBackup ->
                                        emitRunEvent(run, TranslationEvent.ParagraphDone(idx, text, model, viaBackup))
                                        val done = doneCounter.incrementAndGet()
                                        emitRunEvent(run, TranslationEvent.Progress(alreadyDone + done, totalChapterParas))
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
                    }
                }
                jobs.forEach { it.join() }
                choicesJob?.join()

                val fatal = fatalError.get()
                val blockErr = firstBlockError.get()
                when {
                    fatal != null -> finishRun(run, TranslationEvent.Failed(fatal, recoverable = true))
                    doneCounter.get() == 0 && blockErr != null -> finishRun(run, TranslationEvent.Failed(blockErr, recoverable = true))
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
                    trySend(TranslationEvent.ParagraphDone(idx, text, model, viaBackup))
                    trySend(TranslationEvent.Progress(baseDone + 1, totalParas))
                },
            )
            send(TranslationEvent.Finished)
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            trySend(TranslationEvent.Failed(err.message ?: "段落重翻失败"))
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
                        // 开启「开翻前预读确认」时：70% 提前静默预读下一章俚语清单与设定生长增量，等用户翻到下一章时 0 秒弹窗确认后再精翻！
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

    /** 供内置浏览器「原网页直译」直接调用的流式段落翻译（同页去重 + 视口优先首屏快出 + 全书世界观与词典一致生效） */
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
            // 若重复段落在当前视口及之后出现，优先选视口内的索引作为代表，保证首屏立刻出字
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

        // 2. 视口优先排序后再分块，确保当前屏幕段落立刻走 850 字首屏快车道先出字
        val orderedTargets = uniqueTargets.filter { it.index >= effectiveStart } +
            uniqueTargets.filter { it.index < effectiveStart }
        val chunks = buildChunks(orderedTargets, prefs.chunkSize)

        val doneCounter = AtomicInteger(0)
        val semaphore = Semaphore(prefs.concurrency.coerceIn(1, 3))
        val fatalError = AtomicReference<String?>(null)
        val firstBlockError = AtomicReference<String?>(null)

        val jobs = chunks.map { block ->
            launch {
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
                                val targetsForRep = duplicateTargets[idx] ?: listOf(idx)
                                for (targetIdx in targetsForRep) {
                                    trySend(TranslationEvent.Preview(targetIdx, text))
                                }
                            },
                            onParagraphDone = { idx, text, model, viaBackup ->
                                val targetsForRep = duplicateTargets[idx] ?: listOf(idx)
                                for (targetIdx in targetsForRep) {
                                    send(TranslationEvent.ParagraphDone(targetIdx, text, model, viaBackup))
                                }
                                val done = doneCounter.addAndGet(targetsForRep.size)
                                send(TranslationEvent.Progress(done, totalCount))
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
            }
        }
        jobs.forEach { it.join() }

        val fatal = fatalError.get()
        val firstErr = firstBlockError.get()
        when {
            fatal != null -> send(TranslationEvent.Failed(fatal, recoverable = true))
            doneCounter.get() == 0 && firstErr != null -> send(TranslationEvent.Failed(firstErr, recoverable = true))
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

        // 第一轮：主力接口翻译（可重试瞬时错误；遇到拒翻直接跳到备用接口）
        var attempts = 0
        while (pending.isNotEmpty() && attempts <= 2) {
            try {
                val doneIndices = executeChunkOnce(
                    bookId = bookId,
                    chapterIndex = chapterIndex,
                    pending = pending,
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

        // 第二轮：如果仍有未译段落（例如触发敏感词拒翻或半途截断），自动由「备用兜底接口」接管补全！
        if (pending.isNotEmpty() && prefs.backupEnabled && prefs.backup.hasKey) {
            var backupTransientRetries = 0
            var backupTruncatePasses = 0
            var backupAnyDone = false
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
                        backupAnyDone = true
                        pending.removeAll { it.index in backupDone }
                    }
                    if (pending.isEmpty()) return
                    // 若截断或漏段导致仍有剩余未译段，补跑 1 次剩余段避免静默丢段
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
            if (backupAnyDone) return
        }

        if (pending.isNotEmpty() && lastError != null) {
            throw lastError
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

        val result = llmClient.translateText(
            config = config,
            systemPrompt = sysPrompt,
            userPrompt = userPrompt,
            stream = stream,
            onPreview = { rawPreview ->
                val parts = parseTranslatedParts(rawPreview, pending.size, cutOff = false, preview = true)
                parts.forEachIndexed { idx, txt ->
                    if (txt.isNotEmpty()) onPreview(pending[idx].index, txt)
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

    private fun buildChunks(targets: List<ParagraphUnit>, chunkSize: Int): List<List<ParagraphUnit>> {
        val normalMax = chunkSize.coerceIn(500, 6000)
        val firstMax = minOf(normalMax, 850) // 首屏小分块快出字
        val chunks = mutableListOf<List<ParagraphUnit>>()
        var current = mutableListOf<ParagraphUnit>()
        var currentLen = 0

        for (u in targets) {
            val targetMax = if (chunks.isEmpty()) firstMax else normalMax
            val hitFirstCap = chunks.isEmpty() && current.size >= 4
            if (current.isNotEmpty() && (currentLen + u.text.length > targetMax || hitFirstCap)) {
                chunks.add(current)
                current = mutableListOf()
                currentLen = 0
            }
            current.add(u)
            currentLen += u.text.length
        }
        if (current.isNotEmpty()) chunks.add(current)
        return chunks
    }

    private fun parseTranslatedParts(
        text: String,
        count: Int,
        cutOff: Boolean,
        preview: Boolean,
    ): List<String> {
        val parts = MutableList(count) { "" }
        val markerRegex = Regex("""\[\[\s*p(\d+)\s*\]\]""", RegexOption.IGNORE_CASE)
        val markers = markerRegex.findAll(text).toList()

        if (markers.isEmpty() && count == 1 && (!cutOff || preview)) {
            parts[0] = text.trim()
            return parts
        }

        val seen = mutableSetOf<Int>()
        markers.forEachIndexed { i, match ->
            val idx = match.groupValues[1].toIntOrNull()?.minus(1) ?: return@forEachIndexed
            if (idx !in 0 until count) return@forEachIndexed
            if (!seen.add(idx)) {
                parts[idx] = ""
                return@forEachIndexed
            }
            val next = markers.getOrNull(i + 1)
            if (cutOff && !preview && next == null) return@forEachIndexed
            val endPos = next?.range?.first ?: text.length
            var seg = text.substring(match.range.last + 1, endPos)
            if (preview && next == null) {
                seg = seg.replace(Regex("""\[{1,2}(?:p\d*\]?)?$""", RegexOption.IGNORE_CASE), "")
            }
            parts[idx] = seg.trim()
        }
        return parts
    }
}
