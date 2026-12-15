package com.yiyue.reader.ui.bookdetail

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yiyue.reader.domain.contract.AppContainer
import com.yiyue.reader.domain.model.BookSearchHit
import com.yiyue.reader.domain.model.ChapterInfo
import com.yiyue.reader.domain.model.ChapterTranslationState
import com.yiyue.reader.domain.model.ExportOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class BookDetailUiState(
    val batchMode: Boolean = false,
    val reverseOrder: Boolean = false,
    val selectedIndices: Set<Int> = emptySet(),
    val skipTranslated: Boolean = true,
    val isExporting: Boolean = false,
    val pendingExportOptions: ExportOptions = ExportOptions(),
    val pendingBatchList: List<Int>? = null,
    val searchQuery: String = "",
    val isSearching: Boolean = false,
    val searchResults: List<BookSearchHit> = emptyList(),
    val hasSearched: Boolean = false,
    val isRefreshingCatalog: Boolean = false,
)

/**
 * 书籍详情页 ViewModel：
 * 托管批量翻译勾选状态、导出配置、通知权限回调暂存队列以及长周期导出/入队协程，
 * 确保打开系统文件选择器（SAF）、弹出权限框或旋转屏幕时状态与后台任务不丢失、不中断。
 */
class BookDetailViewModel : ViewModel() {

    private val _uiState = MutableStateFlow(BookDetailUiState())
    val uiState: StateFlow<BookDetailUiState> = _uiState.asStateFlow()

    private val _snackbarMessage = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val snackbarMessage: SharedFlow<String> = _snackbarMessage.asSharedFlow()

    private var searchJob: Job? = null
    private val autoRefreshedBookIds = mutableSetOf<String>()

    fun autoRefreshCatalogIfSparse(bookId: String, sourceUrl: String, chapterCount: Int) {
        if (chapterCount > 1 || !sourceUrl.startsWith("http")) return
        if (!autoRefreshedBookIds.add(bookId)) return
        refreshCatalogInternal(bookId, silentWhenUnchanged = true)
    }

    fun refreshCatalog(bookId: String) {
        refreshCatalogInternal(bookId, silentWhenUnchanged = false)
    }

    private fun refreshCatalogInternal(bookId: String, silentWhenUnchanged: Boolean) {
        if (_uiState.value.isRefreshingCatalog) return
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshingCatalog = true) }
            try {
                val added = AppContainer.bookshelf.refreshBookCatalog(bookId)
                if (added > 0) {
                    sendSnackbar("已更新目录，新增 $added 章")
                } else if (!silentWhenUnchanged) {
                    sendSnackbar("当前目录已是最新")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                if (!silentWhenUnchanged) {
                    sendSnackbar("刷新目录失败：${err.message ?: "请检查网络"}")
                }
            } finally {
                _uiState.update { it.copy(isRefreshingCatalog = false) }
            }
        }
    }

    fun searchInBook(bookId: String, query: String, immediate: Boolean = false) {
        searchJob?.cancel()
        val trimmed = query.trim()
        _uiState.update {
            it.copy(
                searchQuery = query,
                isSearching = trimmed.isNotEmpty(),
                hasSearched = if (trimmed.isEmpty()) false else it.hasSearched,
                searchResults = if (trimmed.isEmpty()) emptyList() else it.searchResults,
            )
        }
        if (trimmed.isEmpty()) return
        searchJob = viewModelScope.launch {
            if (!immediate) delay(240L)
            val hits = runCatching { AppContainer.bookshelf.searchInBook(bookId, trimmed, limit = 80) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrDefault(emptyList())
            _uiState.update {
                it.copy(
                    isSearching = false,
                    searchResults = hits,
                    hasSearched = true,
                )
            }
        }
    }

    fun clearSearch() {
        searchJob?.cancel()
        _uiState.update {
            it.copy(
                searchQuery = "",
                isSearching = false,
                searchResults = emptyList(),
                hasSearched = false,
            )
        }
    }

    fun toggleBatchMode(chapters: List<ChapterInfo>) {
        _uiState.update { state ->
            val nextMode = !state.batchMode
            state.copy(
                batchMode = nextMode,
                selectedIndices = if (nextMode) {
                    chapters.filter { it.state != ChapterTranslationState.DONE }
                        .map { it.index }
                        .toSet()
                } else {
                    emptySet()
                },
                pendingBatchList = if (nextMode) state.pendingBatchList else null,
            )
        }
    }

    fun cancelBatchMode() {
        _uiState.update {
            it.copy(
                batchMode = false,
                selectedIndices = emptySet(),
                pendingBatchList = null,
            )
        }
    }

    fun toggleReverseOrder() {
        _uiState.update { it.copy(reverseOrder = !it.reverseOrder) }
    }

    fun setSkipTranslated(skip: Boolean) {
        _uiState.update { it.copy(skipTranslated = skip) }
    }

    fun toggleChapterSelection(chapterIndex: Int) {
        _uiState.update { state ->
            val next = if (chapterIndex in state.selectedIndices) {
                state.selectedIndices - chapterIndex
            } else {
                state.selectedIndices + chapterIndex
            }
            state.copy(selectedIndices = next)
        }
    }

    fun selectUntranslated(chapters: List<ChapterInfo>) {
        _uiState.update { state ->
            state.copy(
                selectedIndices = chapters.filter { it.state != ChapterTranslationState.DONE }
                    .map { it.index }
                    .toSet(),
            )
        }
    }

    fun selectAll(chapters: List<ChapterInfo>) {
        _uiState.update { state ->
            state.copy(selectedIndices = chapters.map { it.index }.toSet())
        }
    }

    fun updatePendingExportOptions(options: ExportOptions) {
        _uiState.update { it.copy(pendingExportOptions = options) }
    }

    fun setPendingBatchList(list: List<Int>?) {
        _uiState.update { it.copy(pendingBatchList = list) }
    }

    fun onNotificationPermissionResult(bookId: String) {
        var pending: List<Int>? = null
        _uiState.update { state ->
            pending = state.pendingBatchList
            state.copy(pendingBatchList = null)
        }
        pending?.takeIf { it.isNotEmpty() }?.let { enqueueBatch(bookId, it) }
    }

    fun enqueueBatch(bookId: String, list: List<Int>) {
        if (list.isEmpty()) return
        val skip = _uiState.value.skipTranslated
        viewModelScope.launch {
            runCatching {
                AppContainer.batch.enqueue(bookId, list, skip)
                _uiState.update {
                    it.copy(
                        batchMode = false,
                        selectedIndices = emptySet(),
                        pendingBatchList = null,
                    )
                }
                sendSnackbar("已加入后台锁屏翻译队列（共 ${list.size} 章），可去「任务与设置」查看进度")
            }.onFailure { err ->
                if (err is CancellationException) throw err
                sendSnackbar("加入后台翻译队列失败：${err.message ?: "请稍后重试"}")
            }
        }
    }

    fun exportBook(bookId: String, uri: Uri) {
        if (_uiState.value.isExporting) return
        val options = _uiState.value.pendingExportOptions
        viewModelScope.launch {
            _uiState.update { it.copy(isExporting = true) }
            try {
                val res = AppContainer.exporter.export(bookId, options, uri)
                sendSnackbar(res.message)
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                sendSnackbar("导出失败：${err.message ?: "写入文件异常"}")
            } finally {
                _uiState.update { it.copy(isExporting = false) }
            }
        }
    }

    fun addToShelf(bookId: String) {
        viewModelScope.launch {
            runCatching {
                AppContainer.bookshelf.setInShelf(bookId, true)
                sendSnackbar("已永久收入书架")
            }.onFailure { err ->
                if (err is CancellationException) throw err
                sendSnackbar("收入书架失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun postMessage(message: String) {
        sendSnackbar(message)
    }

    private fun sendSnackbar(message: String) {
        viewModelScope.launch {
            // 若恰逢旋屏或 SAF 返回瞬间的 UI 重建空窗，等待界面重新挂载订阅后再发送
            _snackbarMessage.subscriptionCount.first { it > 0 }
            _snackbarMessage.emit(message)
        }
    }
}
