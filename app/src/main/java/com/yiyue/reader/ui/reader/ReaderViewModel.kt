package com.yiyue.reader.ui.reader

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.yiyue.reader.domain.contract.AppContainer
import com.yiyue.reader.domain.model.Book
import com.yiyue.reader.domain.model.ChapterContent
import com.yiyue.reader.domain.model.ChoiceLink
import com.yiyue.reader.domain.model.ContentBlock
import com.yiyue.reader.domain.model.DisplayMode
import com.yiyue.reader.domain.model.GlossaryEntry
import com.yiyue.reader.domain.model.TextKind
import com.yiyue.reader.domain.model.TranslationEvent
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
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
) : ViewModel() {

    private val _uiState = MutableStateFlow(ReaderUiState())
    val uiState: StateFlow<ReaderUiState> = _uiState.asStateFlow()

    private var translationJob: Job? = null
    private var lastReportedPara = -1
    private var lastReportedOffset = -1
    private var lastReportedChapter = -1

    init {
        viewModelScope.launch {
            AppContainer.bookshelf.observeBook(bookId).collect { book ->
                _uiState.update { it.copy(book = book) }
            }
        }
        viewModelScope.launch {
            AppContainer.glossary.observeEntries(bookId).collect { entries ->
                _uiState.update { it.copy(glossaryEntries = entries) }
            }
        }
        viewModelScope.launch {
            val snap = AppContainer.bookshelf.getBookSnapshot(bookId)
            _uiState.update { it.copy(book = snap) }
            val startCh = if (initialChapterIndex < 0) (snap?.readingChapterIndex ?: 0) else initialChapterIndex
            openChapterInternal(startCh, snap)
        }
    }

    fun openChapter(chapterIndex: Int) {
        viewModelScope.launch {
            val snap = AppContainer.bookshelf.getBookSnapshot(bookId)
            openChapterInternal(chapterIndex, snap)
        }
    }

    private suspend fun openChapterInternal(chapterIndex: Int, bookSnapshot: Book?) {
        translationJob?.cancel()
        _uiState.update {
            it.copy(
                isLoading = true,
                isTranslating = false,
                previewMap = emptyMap(),
                expandedOriginalIndices = emptySet(),
            )
        }
        val loaded = AppContainer.reader.loadChapter(bookId, chapterIndex)
        val actualIndex = loaded.chapterIndex
        val latestSnap = AppContainer.bookshelf.getBookSnapshot(bookId) ?: bookSnapshot
        val isSameSavedChapter = latestSnap != null && latestSnap.readingChapterIndex == actualIndex
        val startPara = if (isSameSavedChapter) latestSnap!!.readingParagraphIndex.coerceAtLeast(0) else 0
        val startOffset = if (isSameSavedChapter) latestSnap!!.readingScrollOffset.coerceAtLeast(0) else 0

        val textBlocks = loaded.blocks.filterIsInstance<ContentBlock.Text>().filter { it.kind != TextKind.DIVIDER }
        val done = textBlocks.count { !it.translation.isNullOrBlank() }

        lastReportedChapter = actualIndex
        lastReportedPara = startPara
        lastReportedOffset = startOffset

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

        val mode = AppContainer.settings.settings.value.reading.displayMode
        if (mode != DisplayMode.ORIGINAL && done < textBlocks.size) {
            startChapterTranslation(startParagraph = startPara, onlyMissing = true)
        }
    }

    fun refetchCurrentChapter() {
        val ch = _uiState.value.chapter ?: return
        translationJob?.cancel()
        viewModelScope.launch {
            _uiState.update { it.copy(isRepairingSite = true, isTranslating = false) }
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
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isRepairingSite = true,
                    isTranslating = false,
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
        viewModelScope.launch {
            _uiState.update { it.copy(isRepairingSite = true, isTranslating = false) }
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

    private fun startChapterTranslation(startParagraph: Int, onlyMissing: Boolean) {
        val ch = _uiState.value.chapter ?: return
        translationJob?.cancel()
        translationJob = viewModelScope.launch {
            _uiState.update { it.copy(isTranslating = true, previewMap = emptyMap()) }
            AppContainer.translation.translateChapter(
                bookId = bookId,
                chapterIndex = ch.chapterIndex,
                startParagraph = startParagraph,
                onlyMissing = onlyMissing,
            ).collect { event ->
                handleTranslationEvent(event)
            }
        }
    }

    fun retranslateSingle(paragraphIndex: Int, forceBackup: Boolean) {
        val ch = _uiState.value.chapter ?: return
        translationJob?.cancel()
        translationJob = viewModelScope.launch {
            _uiState.update { it.copy(isTranslating = true) }
            var hadFailure = false
            AppContainer.translation.retranslateParagraph(
                bookId = bookId,
                chapterIndex = ch.chapterIndex,
                paragraphIndex = paragraphIndex,
                forceBackup = forceBackup,
            ).collect { event ->
                if (event is TranslationEvent.Failed) hadFailure = true
                handleTranslationEvent(event)
            }
            if (!hadFailure) {
                _uiState.update {
                    it.copy(statusHint = if (forceBackup) "已用备用接口补译该段" else "已重译该段")
                }
            }
        }
    }

    private fun handleTranslationEvent(event: TranslationEvent) {
        when (event) {
            is TranslationEvent.Started -> {
                _uiState.update { it.copy(isTranslating = true, totalCount = event.totalParagraphs.coerceAtLeast(1)) }
            }
            is TranslationEvent.Progress -> {
                _uiState.update { it.copy(doneCount = event.done, totalCount = event.total.coerceAtLeast(1)) }
            }
            is TranslationEvent.Preview -> {
                _uiState.update { state ->
                    state.copy(previewMap = state.previewMap + (event.paragraphIndex to event.text))
                }
            }
            is TranslationEvent.ParagraphDone -> {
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
                    val textBlocks = updatedBlocks.filterIsInstance<ContentBlock.Text>().filter { it.kind != TextKind.DIVIDER }
                    state.copy(
                        chapter = current.copy(blocks = updatedBlocks),
                        previewMap = state.previewMap - event.paragraphIndex,
                        doneCount = textBlocks.count { !it.translation.isNullOrBlank() },
                        totalCount = textBlocks.size.coerceAtLeast(1),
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
                _uiState.update { it.copy(isTranslating = false, previewMap = emptyMap()) }
            }
            is TranslationEvent.Failed -> {
                _uiState.update {
                    it.copy(isTranslating = false, previewMap = emptyMap(), statusHint = event.message)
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
                val updated = current.blocks.map { block ->
                    if (block is ContentBlock.Text && block.index == paragraphIndex) {
                        block.copy(translation = newText, manuallyEdited = true)
                    } else {
                        block
                    }
                }
                state.copy(chapter = current.copy(blocks = updated), statusHint = "已保存手动修改")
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

    fun reportScrollProgress(paragraphIndex: Int, scrollOffset: Int, fraction: Float) {
        val ch = _uiState.value.chapter ?: return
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

    override fun onCleared() {
        translationJob?.cancel()
        super.onCleared()
    }

    class Factory(
        private val bookId: String,
        private val chapterIndex: Int,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return ReaderViewModel(bookId, chapterIndex) as T
        }
    }
}
