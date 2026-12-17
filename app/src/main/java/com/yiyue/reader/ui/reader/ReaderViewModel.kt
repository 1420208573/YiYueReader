package com.yiyue.reader.ui.reader

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.yiyue.reader.domain.contract.AppContainer
import com.yiyue.reader.domain.model.Book
import com.yiyue.reader.domain.model.ChapterContent
import com.yiyue.reader.domain.model.ChapterPreReadResult
import com.yiyue.reader.domain.model.ChoiceLink
import com.yiyue.reader.domain.model.ContentBlock
import com.yiyue.reader.domain.model.DisplayMode
import com.yiyue.reader.domain.model.GlossaryEntry
import com.yiyue.reader.domain.model.PreReadTermCandidate
import com.yiyue.reader.domain.model.RenameApplyResult
import com.yiyue.reader.domain.model.RenamePreview
import com.yiyue.reader.domain.model.TextKind
import com.yiyue.reader.domain.model.TranslationEvent
import java.util.UUID
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ReaderUiState(
    val book: Book? = null,
    val chapter: ChapterContent? = null,
    val glossaryEntries: List<GlossaryEntry> = emptyList(),
    val isLoading: Boolean = true,
    val isPreReading: Boolean = false,
    val preReadResult: ChapterPreReadResult? = null,
    val pendingTranslateStartPara: Int = 0,
    val autoStartAfterPreRead: Boolean = false,
    val isRepairingSite: Boolean = false,
    val initialParagraphIndex: Int = 0,
    val initialScrollOffset: Int = 0,
    val restoreToken: Long = 0L,
    val previewMap: Map<Int, String> = emptyMap(),
    val expandedOriginalIndices: Set<Int> = emptySet(),
    val isTranslating: Boolean = false,
    val doneCount: Int = 0,
    val totalCount: Int = 0,
    val statusHint: String? = null,
)

class ReaderViewModel(
    private val bookId: String,
    initialChapterIndex: Int,
    initialTargetParagraph: Int = -1,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ReaderUiState())
    val uiState: StateFlow<ReaderUiState> = _uiState.asStateFlow()

    private var translationJob: Job? = null
    private var singleRetranslateJob: Job? = null
    private var preReadJob: Job? = null
    private val chapterTempTerms = mutableMapOf<Int, List<GlossaryEntry>>()
    private val finalizedParagraphsInRun = mutableSetOf<Int>()
    private var leftForGlossary = false
    private var wasPreReadingBeforeGlossary = false
    private var lastReportedPara = -1
    private var lastReportedOffset = -1
    private var lastReportedChapter = -1

    @Volatile
    var liveParagraphIndex: Int = 0
        private set

    @Volatile
    var liveScrollOffset: Int = 0
        private set

    init {
        viewModelScope.launch {
            AppContainer.bookshelf.observeBook(bookId).collect { book ->
                _uiState.update { it.copy(book = book) }
                reconcileActivePreRead()
            }
        }
        viewModelScope.launch {
            AppContainer.glossary.observeEntries(bookId).collect { entries ->
                _uiState.update { it.copy(glossaryEntries = entries) }
                reconcileActivePreRead()
            }
        }
        viewModelScope.launch {
            val snap = AppContainer.bookshelf.getBookSnapshot(bookId)
            _uiState.update { it.copy(book = snap) }
            val startCh = if (initialChapterIndex < 0) (snap?.readingChapterIndex ?: 0) else initialChapterIndex
            openChapterInternal(startCh, snap, targetParagraph = initialTargetParagraph)
        }
    }

    fun openChapter(chapterIndex: Int, targetParagraph: Int = -1) {
        viewModelScope.launch {
            val snap = AppContainer.bookshelf.getBookSnapshot(bookId)
            openChapterInternal(chapterIndex, snap, targetParagraph = targetParagraph)
        }
    }

    private suspend fun openChapterInternal(
        chapterIndex: Int,
        bookSnapshot: Book?,
        targetParagraph: Int = -1,
    ) {
        translationJob?.cancel()
        translationJob = null
        singleRetranslateJob?.cancel()
        singleRetranslateJob = null
        preReadJob?.cancel()
        preReadJob = null
        finalizedParagraphsInRun.clear()
        _uiState.update {
            it.copy(
                isLoading = true,
                isPreReading = false,
                preReadResult = null,
                autoStartAfterPreRead = false,
                isTranslating = false,
                previewMap = emptyMap(),
                expandedOriginalIndices = emptySet(),
            )
        }
        val loaded = AppContainer.reader.loadChapter(bookId, chapterIndex)
        val actualIndex = loaded.chapterIndex
        val persistedChapterTerms = runCatching { AppContainer.glossary.getChapterTerms(bookId, actualIndex) }
            .getOrDefault(emptyList())
        if (persistedChapterTerms.isNotEmpty()) {
            val merged = (chapterTempTerms[actualIndex].orEmpty() + persistedChapterTerms)
                .distinctBy { it.original.lowercase() }
            chapterTempTerms[actualIndex] = merged
        }
        val latestSnap = AppContainer.bookshelf.getBookSnapshot(bookId) ?: bookSnapshot
        val isSameSavedChapter = latestSnap != null && latestSnap.readingChapterIndex == actualIndex
        val maxParaIdx = (loaded.blocks.size - 1).coerceAtLeast(0)
        val startPara = when {
            targetParagraph >= 0 -> targetParagraph.coerceIn(0, maxParaIdx)
            isSameSavedChapter -> latestSnap!!.readingParagraphIndex.coerceAtLeast(0)
            else -> 0
        }
        val startOffset = when {
            targetParagraph >= 0 -> 0
            isSameSavedChapter -> latestSnap!!.readingScrollOffset.coerceAtLeast(0)
            else -> 0
        }

        val textBlocks = loaded.blocks.filterIsInstance<ContentBlock.Text>().filter { it.kind != TextKind.DIVIDER }
        val done = textBlocks.count { !it.translation.isNullOrBlank() }

        lastReportedChapter = actualIndex
        lastReportedPara = startPara
        lastReportedOffset = startOffset
        liveParagraphIndex = startPara
        liveScrollOffset = startOffset

        _uiState.update {
            it.copy(
                book = latestSnap,
                chapter = loaded,
                isLoading = false,
                initialParagraphIndex = startPara,
                initialScrollOffset = startOffset,
                restoreToken = System.nanoTime(),
                doneCount = done,
                totalCount = textBlocks.size,
            )
        }
        AppContainer.bookshelf.updateReadingProgress(bookId, actualIndex, startPara, startOffset)

        val settings = AppContainer.settings.settings.value
        val mode = settings.reading.displayMode
        if (mode != DisplayMode.ORIGINAL && done < textBlocks.size) {
            val transPrefs = settings.translation
            val hasKey = transPrefs.primary.hasKey || (transPrefs.backupEnabled && transPrefs.backup.hasKey)
            if (transPrefs.preReadIdiomsBeforeTranslate && done == 0 && hasKey) {
                startPreRead(startParagraph = startPara, autoStartAfter = true, forceRefresh = false)
            } else {
                startChapterTranslation(startParagraph = startPara, onlyMissing = true)
            }
        }
    }

    fun refetchCurrentChapter() {
        val ch = _uiState.value.chapter ?: return
        translationJob?.cancel()
        translationJob = null
        singleRetranslateJob?.cancel()
        singleRetranslateJob = null
        preReadJob?.cancel()
        preReadJob = null
        finalizedParagraphsInRun.clear()
        viewModelScope.launch {
            _uiState.update {
                it.copy(isRepairingSite = true, isTranslating = false, autoStartAfterPreRead = false)
            }
            runCatching {
                val refreshed = AppContainer.reader.refetchChapter(bookId, ch.chapterIndex)
                val textBlocks = refreshed.blocks.filterIsInstance<ContentBlock.Text>().filter { it.kind != TextKind.DIVIDER }
                val done = textBlocks.count { !it.translation.isNullOrBlank() }
                _uiState.update {
                    it.copy(
                        chapter = refreshed,
                        isRepairingSite = false,
                        doneCount = done,
                        totalCount = textBlocks.size,
                        statusHint = "已重新抓取本章（共 ${textBlocks.size} 段）",
                    )
                }
                val mode = AppContainer.settings.settings.value.reading.displayMode
                if (mode != DisplayMode.ORIGINAL && done < textBlocks.size) {
                    startChapterTranslation(startParagraph = 0, onlyMissing = true)
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                _uiState.update {
                    it.copy(isRepairingSite = false, statusHint = "重新抓取失败：${err.message ?: "请检查网络"}")
                }
            }
        }
    }

    fun repairChapterWithAi() {
        val ch = _uiState.value.chapter ?: return
        translationJob?.cancel()
        translationJob = null
        singleRetranslateJob?.cancel()
        singleRetranslateJob = null
        preReadJob?.cancel()
        preReadJob = null
        finalizedParagraphsInRun.clear()
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isRepairingSite = true,
                    isTranslating = false,
                    autoStartAfterPreRead = false,
                    statusHint = "正在用 AI 诊断页面结构并优化提取…",
                )
            }
            runCatching {
                val (refreshed, message) = AppContainer.reader.repairSiteWithAi(bookId, ch.chapterIndex)
                val textBlocks = refreshed.blocks.filterIsInstance<ContentBlock.Text>().filter { it.kind != TextKind.DIVIDER }
                val done = textBlocks.count { !it.translation.isNullOrBlank() }
                _uiState.update {
                    it.copy(
                        chapter = refreshed,
                        isRepairingSite = false,
                        doneCount = done,
                        totalCount = textBlocks.size,
                        statusHint = "$message（提取到 ${textBlocks.size} 段正文）",
                    )
                }
                val mode = AppContainer.settings.settings.value.reading.displayMode
                if (mode != DisplayMode.ORIGINAL && done < textBlocks.size) {
                    startChapterTranslation(startParagraph = 0, onlyMissing = true)
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                _uiState.update {
                    it.copy(isRepairingSite = false, statusHint = "AI 修复失败：${err.message ?: "未知错误"}")
                }
            }
        }
    }

    fun resetSiteRuleAndRefetch() {
        val ch = _uiState.value.chapter ?: return
        translationJob?.cancel()
        translationJob = null
        singleRetranslateJob?.cancel()
        singleRetranslateJob = null
        preReadJob?.cancel()
        preReadJob = null
        finalizedParagraphsInRun.clear()
        viewModelScope.launch {
            _uiState.update {
                it.copy(isRepairingSite = true, isTranslating = false, autoStartAfterPreRead = false)
            }
            runCatching {
                val refreshed = AppContainer.reader.resetSiteRule(bookId, ch.chapterIndex)
                val textBlocks = refreshed.blocks.filterIsInstance<ContentBlock.Text>().filter { it.kind != TextKind.DIVIDER }
                val done = textBlocks.count { !it.translation.isNullOrBlank() }
                _uiState.update {
                    it.copy(
                        chapter = refreshed,
                        isRepairingSite = false,
                        doneCount = done,
                        totalCount = textBlocks.size,
                        statusHint = "已恢复站点默认提取规则并重抓本章",
                    )
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                _uiState.update {
                    it.copy(isRepairingSite = false, statusHint = "恢复失败：${err.message ?: "未知错误"}")
                }
            }
        }
    }

    fun addBookToShelf() {
        viewModelScope.launch {
            AppContainer.bookshelf.setInShelf(bookId, true)
            _uiState.update { it.copy(statusHint = "已收入书架，译文与进度将永久保留") }
        }
    }

    fun openChoice(choice: ChoiceLink) {
        viewModelScope.launch {
            runCatching {
                val nextIdx = AppContainer.reader.openOrAppendChapterUrl(bookId, choice.url, choice.text)
                openChapterInternal(nextIdx, null)
            }.onFailure { err ->
                if (err is CancellationException) throw err
                _uiState.update { it.copy(statusHint = "分支打开失败：${err.message ?: "未知错误"}") }
            }
        }
    }

    fun toggleTranslate(startParagraph: Int) {
        if (_uiState.value.isTranslating) {
            translationJob?.cancel()
            translationJob = null
            singleRetranslateJob?.cancel()
            singleRetranslateJob = null
            _uiState.update {
                it.copy(
                    isTranslating = false,
                    previewMap = emptyMap(),
                    statusHint = "已暂停翻译，已译段落已保存",
                )
            }
        } else {
            val ch = _uiState.value.chapter ?: return
            val textBlocks = ch.blocks.filterIsInstance<ContentBlock.Text>().filter { it.kind != TextKind.DIVIDER }
            val allDone = textBlocks.isNotEmpty() && textBlocks.all { !it.translation.isNullOrBlank() }
            startChapterTranslation(startParagraph = startParagraph, onlyMissing = !allDone)
        }
    }

    fun triggerManualPreRead(startParagraph: Int) {
        startPreRead(startParagraph = startParagraph, autoStartAfter = false, forceRefresh = true)
    }

    private fun startPreRead(startParagraph: Int, autoStartAfter: Boolean, forceRefresh: Boolean) {
        val ch = _uiState.value.chapter ?: return
        translationJob?.cancel()
        translationJob = null
        preReadJob?.cancel()
        preReadJob = viewModelScope.launch {
            val deferIndicator = autoStartAfter && !forceRefresh
            _uiState.update {
                it.copy(
                    isPreReading = !deferIndicator,
                    isTranslating = singleRetranslateJob?.isActive == true,
                    pendingTranslateStartPara = startParagraph,
                    autoStartAfterPreRead = autoStartAfter,
                    preReadResult = null,
                )
            }
            val indicatorJob = if (deferIndicator) {
                launch {
                    delay(150)
                    _uiState.update { it.copy(isPreReading = true) }
                }
            } else {
                null
            }
            try {
                val found = AppContainer.glossary.preReadChapter(
                    bookId = bookId,
                    chapterIndex = ch.chapterIndex,
                    forceRefresh = forceRefresh,
                )
                indicatorJob?.cancel()
                if (!found.isEmpty) {
                    _uiState.update {
                        it.copy(
                            isPreReading = false,
                            preReadResult = found,
                            autoStartAfterPreRead = autoStartAfter,
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            isPreReading = false,
                            autoStartAfterPreRead = false,
                            statusHint = if (autoStartAfter) null else "AI 已通读本章，未发现易误译的专业术语或新设定",
                        )
                    }
                    if (autoStartAfter) {
                        startChapterTranslation(startParagraph = startParagraph, onlyMissing = true)
                    }
                }
            } catch (ce: CancellationException) {
                indicatorJob?.cancel()
                throw ce
            } catch (err: Exception) {
                indicatorJob?.cancel()
                _uiState.update {
                    it.copy(
                        isPreReading = false,
                        autoStartAfterPreRead = false,
                        statusHint = if (autoStartAfter) null else "预读未完成：${err.message ?: "请检查接口配置"}",
                    )
                }
                if (autoStartAfter) {
                    startChapterTranslation(startParagraph = startParagraph, onlyMissing = true)
                }
            } finally {
                indicatorJob?.cancel()
            }
        }
    }

    /** 前往世界观与词典页前暂停正在进行的预读，避免与词典页 AI 扫描并发重复扣费 */
    fun onNavigateToGlossary() {
        leftForGlossary = true
        val state = _uiState.value
        val activeAutoPreRead = (preReadJob?.isActive == true && state.autoStartAfterPreRead) ||
            (state.preReadResult != null && state.autoStartAfterPreRead)
        if (preReadJob?.isActive == true) {
            preReadJob?.cancel()
            preReadJob = null
            _uiState.update { it.copy(isPreReading = false) }
        }
        wasPreReadingBeforeGlossary = activeAutoPreRead
    }

    /** 从世界观与词典页返回阅读页时同步本章术语与预读覆盖状态，避免弹出过期预读或重复预读 */
    fun onReturnFromGlossary() {
        if (!leftForGlossary) return
        leftForGlossary = false
        val resumePreReadFlow = wasPreReadingBeforeGlossary
        wasPreReadingBeforeGlossary = false
        val ch = _uiState.value.chapter ?: return
        viewModelScope.launch {
            val persisted = runCatching { AppContainer.glossary.getChapterTerms(bookId, ch.chapterIndex) }
                .getOrDefault(emptyList())
            chapterTempTerms[ch.chapterIndex] = persisted
            reconcileActivePreRead()

            val state = _uiState.value
            val mode = AppContainer.settings.settings.value.reading.displayMode
            if (resumePreReadFlow &&
                mode != DisplayMode.ORIGINAL &&
                state.doneCount < state.totalCount &&
                !state.isTranslating &&
                state.preReadResult == null
            ) {
                val transPrefs = AppContainer.settings.settings.value.translation
                val hasKey = transPrefs.primary.hasKey || (transPrefs.backupEnabled && transPrefs.backup.hasKey)
                if (transPrefs.preReadIdiomsBeforeTranslate && state.doneCount == 0 && hasKey) {
                    // 若在词典页刚扫描覆盖过本章，此处 0ms 命中覆盖缓存并直接进入整章翻译
                    startPreRead(startParagraph = liveParagraphIndex, autoStartAfter = true, forceRefresh = false)
                } else {
                    startChapterTranslation(startParagraph = liveParagraphIndex, onlyMissing = true)
                }
            }
        }
    }

    private fun reconcileActivePreRead() {
        val state = _uiState.value
        val active = state.preReadResult ?: return
        val chIdx = state.chapter?.chapterIndex
        val existingOriginals = buildSet {
            state.glossaryEntries.forEach { add(it.original.lowercase()) }
            if (chIdx != null) {
                chapterTempTerms[chIdx].orEmpty().forEach { add(it.original.lowercase()) }
            }
        }
        val filteredTerms = active.terms.filter { it.original.lowercase() !in existingOriginals }
        val hasWorldview = !state.book?.worldviewNote.isNullOrBlank()
        val delta = if (hasWorldview && active.worldviewDelta.length > 260) "" else active.worldviewDelta
        val reconciled = ChapterPreReadResult(terms = filteredTerms, worldviewDelta = delta)
        if (reconciled == active) return
        if (reconciled.isEmpty) {
            val shouldStart = state.autoStartAfterPreRead && state.doneCount < state.totalCount && !state.isTranslating
            _uiState.update { it.copy(preReadResult = null, autoStartAfterPreRead = false) }
            if (shouldStart) {
                startChapterTranslation(startParagraph = state.pendingTranslateStartPara, onlyMissing = true)
            }
        } else {
            _uiState.update { it.copy(preReadResult = reconciled) }
        }
    }

    fun skipPreReadAndTranslate() {
        preReadJob?.cancel()
        preReadJob = null
        val state = _uiState.value
        val startPara = state.pendingTranslateStartPara
        val hadShownDialog = state.preReadResult != null
        val chIdx = state.chapter?.chapterIndex
        _uiState.update {
            it.copy(isPreReading = false, preReadResult = null, autoStartAfterPreRead = false)
        }
        if (hadShownDialog && chIdx != null) {
            viewModelScope.launch {
                runCatching { AppContainer.glossary.markChapterPreReadReviewed(bookId, chIdx) }
            }
        }
        if (state.doneCount < state.totalCount) {
            startChapterTranslation(startParagraph = startPara, onlyMissing = true)
        }
    }

    fun dismissPreReadDialog() {
        val state = _uiState.value
        val shouldAutoStart = state.autoStartAfterPreRead
        val startPara = state.pendingTranslateStartPara
        _uiState.update { it.copy(preReadResult = null, autoStartAfterPreRead = false) }
        if (shouldAutoStart && state.doneCount < state.totalCount) {
            startChapterTranslation(startParagraph = startPara, onlyMissing = true)
        }
    }

    fun confirmPreRead(
        bookGlossaryTerms: List<PreReadTermCandidate>,
        chapterOnlyTerms: List<PreReadTermCandidate>,
        applyWorldviewDelta: Boolean,
        editedWorldviewDelta: String,
    ) {
        val ch = _uiState.value.chapter ?: return
        val state = _uiState.value
        val startPara = state.pendingTranslateStartPara
        val hadTranslatedAlready = state.doneCount > 0
        _uiState.update { it.copy(preReadResult = null, autoStartAfterPreRead = false) }

        viewModelScope.launch {
            var worldviewUpdated = false
            if (applyWorldviewDelta && editedWorldviewDelta.isNotBlank()) {
                runCatching {
                    AppContainer.glossary.evolveWorldviewWithDelta(bookId, editedWorldviewDelta)
                    worldviewUpdated = true
                }
            }

            if (bookGlossaryTerms.isNotEmpty()) {
                runCatching { AppContainer.glossary.acceptPreReadTerms(bookId, bookGlossaryTerms) }
            }

            if (chapterOnlyTerms.isNotEmpty()) {
                val tempEntries = chapterOnlyTerms.map { cand ->
                    GlossaryEntry(
                        id = "ch-${UUID.randomUUID()}",
                        bookId = bookId,
                        original = cand.original.trim(),
                        translation = cand.contextualMeaning.trim(),
                        category = cand.category,
                        note = cand.buildNote(),
                    )
                }
                val mergedTemp = (tempEntries + chapterTempTerms[ch.chapterIndex].orEmpty())
                    .distinctBy { it.original.lowercase() }
                chapterTempTerms[ch.chapterIndex] = mergedTemp
                runCatching { AppContainer.glossary.saveChapterTerms(bookId, ch.chapterIndex, tempEntries) }
            }

            runCatching { AppContainer.glossary.markChapterPreReadReviewed(bookId, ch.chapterIndex) }

            val hintParts = buildList {
                if (worldviewUpdated) add("已更新全书世界观设定")
                if (bookGlossaryTerms.isNotEmpty()) add("已存入本书词典 ${bookGlossaryTerms.size} 项")
                if (chapterOnlyTerms.isNotEmpty()) add("仅本章生效 ${chapterOnlyTerms.size} 项专业术语")
            }
            if (hintParts.isNotEmpty()) {
                _uiState.update { it.copy(statusHint = hintParts.joinToString("，") + "，开始精翻") }
            }

            val allApplied = bookGlossaryTerms + chapterOnlyTerms
            val forceTerms = if (hadTranslatedAlready) allApplied.map { it.original } else emptyList()
            if (state.doneCount < state.totalCount || forceTerms.isNotEmpty()) {
                startChapterTranslation(
                    startParagraph = startPara,
                    onlyMissing = true,
                    forceRetranslateTerms = forceTerms,
                )
            }
        }
    }

    private fun startChapterTranslation(
        startParagraph: Int,
        onlyMissing: Boolean,
        forceRetranslateTerms: List<String> = emptyList(),
    ) {
        val ch = _uiState.value.chapter ?: return
        val extra = chapterTempTerms[ch.chapterIndex].orEmpty()
        finalizedParagraphsInRun.clear()
        translationJob?.cancel()
        translationJob = viewModelScope.launch {
            val selfJob = coroutineContext[Job]
            _uiState.update { state ->
                state.copy(
                    isTranslating = true,
                    previewMap = if (singleRetranslateJob?.isActive == true) state.previewMap else emptyMap(),
                )
            }
            try {
                AppContainer.translation.translateChapter(
                    bookId = bookId,
                    chapterIndex = ch.chapterIndex,
                    startParagraph = startParagraph,
                    onlyMissing = onlyMissing,
                    extraTerms = extra,
                    forceRetranslateTerms = forceRetranslateTerms,
                ).collect { event ->
                    handleTranslationEvent(event)
                }
            } finally {
                val stillRunning = (translationJob != null && translationJob != selfJob && translationJob?.isActive == true) ||
                    singleRetranslateJob?.isActive == true
                _uiState.update { it.copy(isTranslating = stillRunning) }
            }
        }
    }

    fun retranslateSingle(paragraphIndex: Int, forceBackup: Boolean) {
        val ch = _uiState.value.chapter ?: return
        val extra = chapterTempTerms[ch.chapterIndex].orEmpty()
        // 使用独立的单段重翻协程，严禁取消正在运行的整章翻译 translationJob
        singleRetranslateJob?.cancel()
        singleRetranslateJob = viewModelScope.launch {
            val selfJob = coroutineContext[Job]
            _uiState.update { it.copy(isTranslating = true) }
            var hadFailure = false
            try {
                AppContainer.translation.retranslateParagraph(
                    bookId = bookId,
                    chapterIndex = ch.chapterIndex,
                    paragraphIndex = paragraphIndex,
                    forceBackup = forceBackup,
                    extraTerms = extra,
                ).collect { event ->
                    if (event is TranslationEvent.Failed) hadFailure = true
                    handleTranslationEvent(
                        event = event,
                        isSingleRetranslate = true,
                        singleTargetParagraph = paragraphIndex,
                    )
                }
                if (!hadFailure) {
                    _uiState.update {
                        it.copy(statusHint = if (forceBackup) "已用备用接口补译该段" else "已重译该段")
                    }
                }
            } finally {
                val stillRunning = translationJob?.isActive == true ||
                    (singleRetranslateJob != null && singleRetranslateJob != selfJob && singleRetranslateJob?.isActive == true)
                _uiState.update { state ->
                    state.copy(
                        isTranslating = stillRunning,
                        previewMap = state.previewMap - paragraphIndex,
                    )
                }
            }
        }
    }

    private fun handleTranslationEvent(
        event: TranslationEvent,
        isSingleRetranslate: Boolean = false,
        singleTargetParagraph: Int = -1,
    ) {
        when (event) {
            is TranslationEvent.Started -> {
                _uiState.update { state ->
                    if (isSingleRetranslate) {
                        state.copy(isTranslating = true)
                    } else {
                        state.copy(isTranslating = true, totalCount = event.totalParagraphs.coerceAtLeast(1))
                    }
                }
            }
            is TranslationEvent.Progress -> {
                if (!isSingleRetranslate || translationJob?.isActive != true) {
                    // 严禁直接用引擎计数器虚高覆盖界面已渲染的译文段数，始终以界面实际持有的译文块数为准
                    _uiState.update { state ->
                        val (renderedDone, renderedTotal) = countRenderedTranslatedBlocks(state.chapter)
                        val effectiveDone = if (state.chapter != null) renderedDone else event.done
                        val effectiveTotal = maxOf(renderedTotal, event.total, 1)
                        state.copy(doneCount = effectiveDone, totalCount = effectiveTotal)
                    }
                }
            }
            is TranslationEvent.Preview -> {
                if (!isSingleRetranslate && event.paragraphIndex in finalizedParagraphsInRun) return
                _uiState.update { state ->
                    state.copy(previewMap = state.previewMap + (event.paragraphIndex to event.text))
                }
            }
            is TranslationEvent.ParagraphDone -> {
                if (!isSingleRetranslate) {
                    finalizedParagraphsInRun.add(event.paragraphIndex)
                }
                _uiState.update { state ->
                    val current = state.chapter ?: return@update state
                    val updatedBlocks = current.blocks.map { block ->
                        if (block is ContentBlock.Text && block.index == event.paragraphIndex) {
                            block.copy(
                                translation = event.text,
                                translatedBy = event.modelName,
                                viaBackup = event.viaBackup,
                                manuallyEdited = false,
                            )
                        } else {
                            block
                        }
                    }
                    val updatedChapter = current.copy(blocks = updatedBlocks)
                    val (done, total) = countRenderedTranslatedBlocks(updatedChapter)
                    state.copy(
                        chapter = updatedChapter,
                        previewMap = state.previewMap - event.paragraphIndex,
                        doneCount = done,
                        totalCount = total.coerceAtLeast(1),
                    )
                }
            }
            is TranslationEvent.TitleTranslated -> {
                _uiState.update { state ->
                    val current = state.chapter ?: return@update state
                    state.copy(chapter = current.copy(titleZh = event.titleZh))
                }
            }
            is TranslationEvent.ChoicesTranslated -> {
                _uiState.update { state ->
                    val current = state.chapter ?: return@update state
                    state.copy(chapter = current.copy(choices = event.choices))
                }
            }
            is TranslationEvent.Finished -> {
                val stillTranslating = if (isSingleRetranslate) {
                    translationJob?.isActive == true
                } else {
                    singleRetranslateJob?.isActive == true
                }
                val currentChapterIdx = _uiState.value.chapter?.chapterIndex
                _uiState.update { state ->
                    state.copy(
                        isTranslating = stillTranslating,
                        previewMap = if (isSingleRetranslate) {
                            if (singleTargetParagraph >= 0) state.previewMap - singleTargetParagraph else state.previewMap
                        } else {
                            emptyMap()
                        },
                    )
                }
                // 翻译完成后无条件做一次轻量本地缓存逐段对齐（仅读本地 SQLite），彻底杜绝已落库但界面漏显
                if (currentChapterIdx != null) {
                    syncChapterFromCacheIfNeeded(currentChapterIdx)
                }
            }
            is TranslationEvent.Failed -> {
                val stillTranslating = if (isSingleRetranslate) {
                    translationJob?.isActive == true
                } else {
                    singleRetranslateJob?.isActive == true
                }
                val currentChapterIdx = _uiState.value.chapter?.chapterIndex
                _uiState.update { state ->
                    state.copy(
                        isTranslating = stillTranslating,
                        previewMap = if (isSingleRetranslate) {
                            if (singleTargetParagraph >= 0) state.previewMap - singleTargetParagraph else state.previewMap
                        } else {
                            emptyMap()
                        },
                        statusHint = event.message,
                    )
                }
                if (currentChapterIdx != null) {
                    syncChapterFromCacheIfNeeded(currentChapterIdx)
                }
            }
        }
    }

    fun toggleOriginalExpanded(paragraphIndex: Int) {
        _uiState.update { state ->
            val next = if (paragraphIndex in state.expandedOriginalIndices) {
                state.expandedOriginalIndices - paragraphIndex
            } else {
                state.expandedOriginalIndices + paragraphIndex
            }
            state.copy(expandedOriginalIndices = next)
        }
    }

    fun saveManualEdit(paragraphIndex: Int, newText: String) {
        val ch = _uiState.value.chapter ?: return
        viewModelScope.launch {
            AppContainer.reader.saveManualTranslation(bookId, ch.chapterIndex, paragraphIndex, newText)
            _uiState.update { state ->
                val current = state.chapter ?: return@update state
                val updatedBlocks = current.blocks.map { block ->
                    if (block is ContentBlock.Text && block.index == paragraphIndex) {
                        block.copy(translation = newText, manuallyEdited = true)
                    } else {
                        block
                    }
                }
                val newDone = updatedBlocks
                    .filterIsInstance<ContentBlock.Text>()
                    .count { it.kind != TextKind.DIVIDER && !it.translation.isNullOrBlank() }
                state.copy(
                    chapter = current.copy(blocks = updatedBlocks),
                    doneCount = newDone,
                    statusHint = "已保存手动修改",
                )
            }
        }
    }

    fun renameTermAcrossBook(original: String, newTranslation: String) {
        val ch = _uiState.value.chapter ?: return
        viewModelScope.launch {
            val count = AppContainer.glossary.renameAcrossBook(bookId, original, newTranslation)
            val reloaded = AppContainer.reader.loadChapter(bookId, ch.chapterIndex)
            _uiState.update {
                it.copy(
                    chapter = reloaded,
                    statusHint = "已将「$original」统一为「$newTranslation」（同步更新 $count 处译文）",
                )
            }
        }
    }

    suspend fun previewRename(
        original: String,
        oldTranslation: String?,
        newTranslation: String,
    ): RenamePreview {
        return AppContainer.glossary.previewRenameAcrossBook(
            bookId = bookId,
            original = original,
            oldTranslation = oldTranslation?.takeIf { it.isNotBlank() },
            newTranslation = newTranslation,
        )
    }

    fun applySafeRename(
        original: String,
        oldTranslation: String?,
        newTranslation: String,
        onDone: (RenameApplyResult) -> Unit,
    ) {
        val ch = _uiState.value.chapter ?: return
        viewModelScope.launch {
            runCatching {
                val result = AppContainer.glossary.applySafeRenameAcrossBook(
                    bookId = bookId,
                    original = original,
                    oldTranslation = oldTranslation?.takeIf { it.isNotBlank() },
                    newTranslation = newTranslation,
                )
                val reloaded = AppContainer.reader.loadChapter(bookId, ch.chapterIndex)
                val textBlocks = reloaded.blocks.filterIsInstance<ContentBlock.Text>().filter { it.kind != TextKind.DIVIDER }
                _uiState.update {
                    it.copy(
                        chapter = reloaded,
                        doneCount = textBlocks.count { b -> !b.translation.isNullOrBlank() },
                        totalCount = textBlocks.size,
                    )
                }
                onDone(result)
            }.onFailure { err ->
                if (err is CancellationException) throw err
                _uiState.update { it.copy(statusHint = "全书统一译名失败：${err.message ?: "未知错误"}") }
            }
        }
    }

    fun undoRename(undoId: String, onDone: (Int) -> Unit) {
        val ch = _uiState.value.chapter ?: return
        viewModelScope.launch {
            runCatching {
                val restored = AppContainer.glossary.undoRenameAcrossBook(undoId)
                val reloaded = AppContainer.reader.loadChapter(bookId, ch.chapterIndex)
                val textBlocks = reloaded.blocks.filterIsInstance<ContentBlock.Text>().filter { it.kind != TextKind.DIVIDER }
                _uiState.update {
                    it.copy(
                        chapter = reloaded,
                        doneCount = textBlocks.count { b -> !b.translation.isNullOrBlank() },
                        totalCount = textBlocks.size,
                    )
                }
                onDone(restored)
            }.onFailure { err ->
                if (err is CancellationException) throw err
                _uiState.update { it.copy(statusHint = "撤销改译名失败：${err.message ?: "未知错误"}") }
            }
        }
    }

    fun reportScrollProgress(paragraphIndex: Int, scrollOffset: Int, fraction: Float) {
        val ch = _uiState.value.chapter ?: return
        liveParagraphIndex = paragraphIndex
        liveScrollOffset = scrollOffset
        if (ch.chapterIndex != lastReportedChapter ||
            paragraphIndex != lastReportedPara ||
            abs(scrollOffset - lastReportedOffset) >= 120
        ) {
            lastReportedChapter = ch.chapterIndex
            lastReportedPara = paragraphIndex
            lastReportedOffset = scrollOffset
            viewModelScope.launch {
                AppContainer.bookshelf.updateReadingProgress(bookId, ch.chapterIndex, paragraphIndex, scrollOffset)
            }
        }
        AppContainer.translation.onReadingProgress(bookId, ch.chapterIndex, fraction)
    }

    fun flushProgress(chapterIndex: Int, paragraphIndex: Int, scrollOffset: Int) {
        viewModelScope.launch {
            AppContainer.bookshelf.updateReadingProgress(bookId, chapterIndex, paragraphIndex, scrollOffset)
        }
    }

    fun clearStatusHint() {
        _uiState.update { it.copy(statusHint = null) }
    }

    /** 兜底自愈：逐段比对本地数据库缓存与界面状态，只要数据库存在缺失/更新的译文或中文标题即刻同步刷回界面 */
    private fun syncChapterFromCacheIfNeeded(chapterIndex: Int) {
        viewModelScope.launch {
            val cached = runCatching { AppContainer.reader.loadCachedChapter(bookId, chapterIndex) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull() ?: return@launch
            val (cachedDone, cachedTotal) = countRenderedTranslatedBlocks(cached)
            _uiState.update { state ->
                val cur = state.chapter ?: return@update state
                if (cur.chapterIndex != chapterIndex) return@update state
                val needsSync = hasCacheTranslationUpdates(cur, cached) ||
                    state.doneCount != cachedDone ||
                    state.totalCount != cachedTotal.coerceAtLeast(1)
                if (!needsSync) return@update state
                state.copy(
                    chapter = cached,
                    doneCount = cachedDone,
                    totalCount = cachedTotal.coerceAtLeast(1),
                )
            }
        }
    }

    override fun onCleared() {
        translationJob?.cancel()
        singleRetranslateJob?.cancel()
        preReadJob?.cancel()
        super.onCleared()
    }

    companion object {
        /** 统计当前章节对象中实际可渲染且已有译文的正文段数与总段数 */
        internal fun countRenderedTranslatedBlocks(chapter: ChapterContent?): Pair<Int, Int> {
            if (chapter == null) return 0 to 0
            val textBlocks = chapter.blocks
                .filterIsInstance<ContentBlock.Text>()
                .filter { it.kind != TextKind.DIVIDER }
            val done = textBlocks.count { !it.translation.isNullOrBlank() }
            return done to textBlocks.size
        }

        /** 逐段核对本地缓存是否包含界面缺失或更新的译文、中文标题与分支译文 */
        internal fun hasCacheTranslationUpdates(
            current: ChapterContent,
            cached: ChapterContent,
        ): Boolean {
            if (!cached.titleZh.isNullOrBlank() && cached.titleZh != current.titleZh) return true
            if (cached.choices != current.choices && cached.choices.any { !it.textZh.isNullOrBlank() }) return true
            val currentByIdx = HashMap<Int, ContentBlock.Text>(current.blocks.size)
            for (blk in current.blocks) {
                if (blk is ContentBlock.Text) currentByIdx[blk.index] = blk
            }
            for (blk in cached.blocks) {
                if (blk is ContentBlock.Text && !blk.translation.isNullOrBlank()) {
                    val curBlk = currentByIdx[blk.index]
                    if (curBlk == null || curBlk.translation != blk.translation) {
                        return true
                    }
                }
            }
            return false
        }
    }

    class Factory(
        private val bookId: String,
        private val chapterIndex: Int,
        private val targetParagraph: Int = -1,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return ReaderViewModel(bookId, chapterIndex, targetParagraph) as T
        }
    }
}
