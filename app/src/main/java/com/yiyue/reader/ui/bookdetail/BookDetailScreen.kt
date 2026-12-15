package com.yiyue.reader.ui.bookdetail

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yiyue.reader.domain.contract.AppContainer
import com.yiyue.reader.domain.model.BookSearchHit
import com.yiyue.reader.domain.model.ChapterInfo
import com.yiyue.reader.domain.model.ChapterTranslationState
import com.yiyue.reader.domain.model.ExportContent
import com.yiyue.reader.domain.model.ExportFormat
import com.yiyue.reader.domain.model.ExportOptions
import com.yiyue.reader.ui.bookshelf.BookTitleEditorDialog
import com.yiyue.reader.ui.theme.LocalYiYuePalette
import com.yiyue.reader.ui.theme.YiYueIcons
import kotlinx.coroutines.launch

private enum class DetailHeaderSection {
    BOOK_CARD,
    CHAPTER_BAR,
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookDetailScreen(
    bookId: String,
    onBack: () -> Unit,
    onOpenReader: (bookId: String, chapterIndex: Int, targetParagraph: Int) -> Unit,
    onOpenGlossary: (bookId: String) -> Unit,
) {
    val vm: BookDetailViewModel = viewModel(key = "detail_$bookId")
    val uiState by vm.uiState.collectAsStateWithLifecycle()

    val palette = LocalYiYuePalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val chapterListState = rememberLazyListState()

    val bookFlow = remember(bookId) { AppContainer.bookshelf.observeBook(bookId) }
    val chaptersFlow = remember(bookId) { AppContainer.bookshelf.observeChapters(bookId) }
    val book by bookFlow.collectAsStateWithLifecycle(initialValue = null)
    val chapters by chaptersFlow.collectAsStateWithLifecycle(initialValue = emptyList())

    var showExportDialog by rememberSaveable(bookId) { mutableStateOf(false) }
    var showRenameDialog by rememberSaveable(bookId) { mutableStateOf(false) }
    var showSearchSheet by rememberSaveable(bookId) { mutableStateOf(false) }

    val displayedChapters = remember(chapters, uiState.reverseOrder) {
        if (uiState.reverseOrder) chapters.asReversed() else chapters
    }

    // 统一声明位于章节列表前方的头部区块，保证「定位当前」偏移量与 LazyColumn 头部 item 数量严格一致
    val headerSections = remember {
        listOf(DetailHeaderSection.BOOK_CARD, DetailHeaderSection.CHAPTER_BAR)
    }

    LaunchedEffect(vm) {
        vm.snackbarMessage.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    val notifPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { _ ->
        vm.onNotificationPermissionResult(bookId)
    }

    val exportDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*"),
    ) { uri ->
        if (uri != null) {
            vm.exportBook(bookId, uri)
        }
    }

    Scaffold(
        containerColor = palette.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = book?.displayTitle ?: "书籍详情",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回")
                    }
                },
                actions = {
                    IconButton(onClick = { showSearchSheet = true }) {
                        Icon(Icons.Rounded.Search, contentDescription = "全书全文检索", tint = palette.textPrimary)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = palette.background,
                    titleContentColor = palette.textPrimary,
                ),
            )
        },
        bottomBar = {
            if (uiState.batchMode) {
                Surface(color = palette.surface, shadowElevation = 8.dp) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.clickable { vm.setSkipTranslated(!uiState.skipTranslated) },
                            ) {
                                Checkbox(
                                    checked = uiState.skipTranslated,
                                    onCheckedChange = { vm.setSkipTranslated(it) },
                                )
                                Text("跳过已译章节", fontSize = 13.sp, color = palette.textPrimary)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(onClick = { vm.selectUntranslated(chapters) }) { Text("选未译") }
                                TextButton(onClick = { vm.selectAll(chapters) }) { Text("全选") }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedButton(
                                onClick = { vm.cancelBatchMode() },
                                modifier = Modifier.weight(0.8f),
                            ) { Text("取消") }
                            Button(
                                onClick = {
                                    val list = uiState.selectedIndices.sorted()
                                    if (list.isNotEmpty()) {
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                                        ) {
                                            vm.setPendingBatchList(list)
                                            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                        } else {
                                            vm.enqueueBatch(bookId, list)
                                        }
                                    }
                                },
                                enabled = uiState.selectedIndices.isNotEmpty(),
                                modifier = Modifier.weight(1.4f),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = palette.accent,
                                    contentColor = palette.onAccent,
                                ),
                            ) {
                                Text("开始后台翻译 (${uiState.selectedIndices.size}章)")
                            }
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        val currentBook = book
        if (currentBook == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center,
            ) {
                Text("未找到该书籍", color = palette.textSecondary)
            }
            return@Scaffold
        }

        LaunchedEffect(currentBook.id, currentBook.sourceUrl, chapters.size) {
            vm.autoRefreshCatalogIfSparse(currentBook.id, currentBook.sourceUrl, chapters.size)
        }

        LazyColumn(
            state = chapterListState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            headerSections.forEach { section ->
                when (section) {
                    DetailHeaderSection.BOOK_CARD -> item(key = "header_book_card") {
                        Card(
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = palette.surface),
                        ) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = currentBook.displayTitle,
                                        fontSize = 19.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = palette.textPrimary,
                                        modifier = Modifier.weight(1f),
                                    )
                                    IconButton(
                                        onClick = { showRenameDialog = true },
                                        modifier = Modifier.size(32.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Edit,
                                            contentDescription = "修改书名",
                                            tint = palette.textSecondary,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                                Text(
                                    text = currentBook.titleOriginal,
                                    fontSize = 13.sp,
                                    color = palette.textSecondary,
                                )
                                Text(
                                    text = "${currentBook.author} · ${currentBook.sourceSite} · ${currentBook.language.label} · ${currentBook.status.label}",
                                    fontSize = 12.5.sp,
                                    color = palette.textSecondary,
                                )
                                Spacer(Modifier.height(6.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Button(
                                        onClick = { onOpenReader(currentBook.id, -1, -1) },
                                        modifier = Modifier.weight(1.2f),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = palette.accent,
                                            contentColor = palette.onAccent,
                                        ),
                                    ) {
                                        Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("继续阅读")
                                    }
                                    if (!currentBook.inShelf) {
                                        OutlinedButton(
                                            onClick = { vm.addToShelf(currentBook.id) },
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Icon(Icons.Rounded.Add, null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("收书架")
                                        }
                                    } else {
                                        OutlinedButton(
                                            onClick = { onOpenGlossary(currentBook.id) },
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Icon(YiYueIcons.Book, null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("词典")
                                        }
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OutlinedButton(
                                        onClick = { vm.toggleBatchMode(chapters) },
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Icon(YiYueIcons.Checklist, null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("批量翻译")
                                    }
                                    OutlinedButton(
                                        onClick = { showExportDialog = true },
                                        enabled = !uiState.isExporting,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        if (uiState.isExporting) {
                                            CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp)
                                            Spacer(Modifier.width(5.dp))
                                            Text("打包中…")
                                        } else {
                                            Icon(YiYueIcons.Download, null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("导出电子书")
                                        }
                                    }
                                }
                            }
                        }
                    }

                    DetailHeaderSection.CHAPTER_BAR -> item(key = "header_chapter_bar") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "章节目录（共 ${chapters.size} 章 · 已译 ${currentBook.translatedChapters} 章）",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.textPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            if (currentBook.sourceUrl.startsWith("http")) {
                                TextButton(
                                    onClick = { vm.refreshCatalog(currentBook.id) },
                                    enabled = !uiState.isRefreshingCatalog,
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                ) {
                                    if (uiState.isRefreshingCatalog) {
                                        CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 1.8.dp)
                                        Spacer(Modifier.width(4.dp))
                                        Text("刷新中", fontSize = 12.sp)
                                    } else {
                                        Icon(Icons.Rounded.Refresh, null, modifier = Modifier.size(15.dp))
                                        Spacer(Modifier.width(2.dp))
                                        Text("刷新目录", fontSize = 12.sp)
                                    }
                                }
                            }
                            if (chapters.size > 4) {
                                TextButton(
                                    onClick = {
                                        val targetPos = displayedChapters.indexOfFirst { it.index == currentBook.readingChapterIndex }
                                        if (targetPos >= 0) {
                                            val headerOffset = headerSections.size
                                            val totalItems = chapterListState.layoutInfo.totalItemsCount
                                            val targetIndex = (targetPos + headerOffset).let { idx ->
                                                if (totalItems > 0) idx.coerceIn(0, totalItems - 1) else idx
                                            }
                                            scope.launch { chapterListState.animateScrollToItem(targetIndex) }
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                ) {
                                    Icon(YiYueIcons.MyLocation, null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(3.dp))
                                    Text("定位当前", fontSize = 12.sp)
                                }
                                TextButton(
                                    onClick = { vm.toggleReverseOrder() },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                ) {
                                    Icon(YiYueIcons.SwapVert, null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(2.dp))
                                    Text(if (uiState.reverseOrder) "倒序" else "正序", fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }

            items(displayedChapters, key = { it.index }) { ch ->
                ChapterRowCard(
                    chapter = ch,
                    isCurrentReading = ch.index == currentBook.readingChapterIndex,
                    batchMode = uiState.batchMode,
                    checked = ch.index in uiState.selectedIndices,
                    onClick = {
                        if (uiState.batchMode) {
                            vm.toggleChapterSelection(ch.index)
                        } else {
                            onOpenReader(bookId, ch.index, -1)
                        }
                    },
                )
            }
        }
    }

    if (showExportDialog) {
        ExportOptionsBottomSheet(
            initial = uiState.pendingExportOptions,
            onConfirm = { options ->
                vm.updatePendingExportOptions(options)
                showExportDialog = false
                val baseName = (book?.displayTitle ?: "译阅导出").replace(Regex("""[<>:"/\\|?*]"""), "_")
                val fileName = "$baseName.${options.format.extension}"
                exportDocLauncher.launch(fileName)
            },
            onDismiss = { showExportDialog = false },
        )
    }

    if (showSearchSheet) {
        BookSearchBottomSheet(
            query = uiState.searchQuery,
            isSearching = uiState.isSearching,
            hasSearched = uiState.hasSearched,
            results = uiState.searchResults,
            onQueryChange = { vm.searchInBook(bookId, it) },
            onSubmit = { vm.searchInBook(bookId, uiState.searchQuery, immediate = true) },
            onClear = { vm.clearSearch() },
            onSelectHit = { hit ->
                showSearchSheet = false
                onOpenReader(bookId, hit.chapterIndex, hit.paragraphIndex)
            },
            onDismiss = { showSearchSheet = false },
        )
    }

    if (showRenameDialog && book != null) {
        BookTitleEditorDialog(
            book = book!!,
            onSaved = { msg ->
                showRenameDialog = false
                vm.postMessage(msg)
            },
            onDismiss = { showRenameDialog = false },
        )
    }
}

@Composable
private fun ChapterRowCard(
    chapter: ChapterInfo,
    isCurrentReading: Boolean,
    batchMode: Boolean,
    checked: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalYiYuePalette.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = palette.surface,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (batchMode) {
                Checkbox(checked = checked, onCheckedChange = { onClick() })
                Spacer(Modifier.width(4.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (isCurrentReading) {
                        Icon(
                            imageVector = YiYueIcons.MenuBook,
                            contentDescription = "正在读",
                            tint = palette.accent,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                    Text(
                        text = chapter.displayTitle,
                        fontSize = 14.5.sp,
                        fontWeight = if (isCurrentReading) FontWeight.SemiBold else FontWeight.Normal,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!chapter.titleZh.isNullOrBlank()) {
                    Text(
                        text = chapter.titleOriginal,
                        fontSize = 12.sp,
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            val stateColor = when (chapter.state) {
                ChapterTranslationState.DONE -> palette.accent
                ChapterTranslationState.PARTIAL, ChapterTranslationState.TRANSLATING -> palette.quoteBar
                ChapterTranslationState.NONE -> palette.textSecondary
            }
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = stateColor.copy(alpha = 0.12f),
            ) {
                Text(
                    text = chapter.state.label,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = stateColor,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExportOptionsBottomSheet(
    initial: ExportOptions,
    onConfirm: (ExportOptions) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalYiYuePalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var format by remember { mutableStateOf(initial.format) }
    var content by remember { mutableStateOf(initial.content) }
    var includeGlossary by remember { mutableStateOf(initial.includeGlossaryPage) }
    var includeImages by remember { mutableStateOf(initial.includeImages) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "打包导出电子书",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary,
            )
            Text("导出格式", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = palette.textSecondary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ExportFormat.entries.forEach { f ->
                    FilterChip(
                        selected = format == f,
                        onClick = { format = f },
                        label = { Text(f.label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = palette.accent,
                            selectedLabelColor = palette.onAccent,
                        ),
                    )
                }
            }
            Text("正文内容", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = palette.textSecondary)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ExportContent.entries.forEach { c ->
                    FilterChip(
                        selected = content == c,
                        onClick = { content = c },
                        label = { Text(c.label, fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = palette.accent,
                            selectedLabelColor = palette.onAccent,
                        ),
                    )
                }
            }
            HorizontalDivider(color = palette.divider)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { includeGlossary = !includeGlossary },
            ) {
                Checkbox(checked = includeGlossary, onCheckedChange = { includeGlossary = it })
                Text("扉页附带「主要角色与译名表」", fontSize = 13.5.sp, color = palette.textPrimary)
            }
            if (format == ExportFormat.EPUB) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { includeImages = !includeImages },
                ) {
                    Checkbox(checked = includeImages, onCheckedChange = { includeImages = it })
                    Text("同时打包章节内插画", fontSize = 13.5.sp, color = palette.textPrimary)
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(0.8f),
                ) { Text("取消") }
                Button(
                    onClick = {
                        onConfirm(
                            ExportOptions(
                                format = format,
                                content = content,
                                includeGlossaryPage = includeGlossary,
                                includeImages = includeImages,
                            ),
                        )
                    },
                    modifier = Modifier.weight(1.4f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.accent,
                        contentColor = palette.onAccent,
                    ),
                ) {
                    Icon(YiYueIcons.Download, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("选择位置并导出")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BookSearchBottomSheet(
    query: String,
    isSearching: Boolean,
    hasSearched: Boolean,
    results: List<BookSearchHit>,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onClear: () -> Unit,
    onSelectHit: (BookSearchHit) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalYiYuePalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "全书正文检索",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary,
            )
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = { Text("搜角色名、伏笔线索或外文原词…", fontSize = 13.5.sp) },
                singleLine = true,
                leadingIcon = { Icon(Icons.Rounded.Search, null, modifier = Modifier.size(18.dp)) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = onClear) {
                            Icon(Icons.Rounded.Close, "清空", modifier = Modifier.size(18.dp))
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
                modifier = Modifier.fillMaxWidth(),
            )

            when {
                isSearching -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 20.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = palette.accent)
                        Spacer(Modifier.width(8.dp))
                        Text("正在检索本书已缓存章节…", fontSize = 13.sp, color = palette.textSecondary)
                    }
                }
                !hasSearched -> {
                    Text(
                        text = "支持同时搜索全书已缓存章节的中文译文与外文原文，点击结果可直接跳转到对应段落。",
                        fontSize = 12.5.sp,
                        color = palette.textSecondary,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                }
                results.isEmpty() -> {
                    Text(
                        text = "未在已缓存章节中找到「${query.trim()}」（仅检索已打开、已导入或已翻译的章节）。",
                        fontSize = 13.sp,
                        color = palette.textSecondary,
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                }
                else -> {
                    Text(
                        text = "找到 ${results.size} 处匹配（点击跳转至对应段落）",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.accent,
                    )
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(360.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(results, key = { "${it.chapterIndex}_${it.paragraphIndex}" }) { hit ->
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { onSelectHit(hit) },
                                shape = RoundedCornerShape(12.dp),
                                color = palette.surfaceVariant,
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = hit.chapterTitle,
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = palette.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                                        )
                                        Surface(
                                            shape = RoundedCornerShape(999.dp),
                                            color = (if (hit.matchedInTranslation) palette.accent else palette.quoteBar).copy(alpha = 0.14f),
                                        ) {
                                            Text(
                                                text = if (hit.matchedInTranslation) "译文" else "原文",
                                                fontSize = 10.5.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = if (hit.matchedInTranslation) palette.accent else palette.quoteBar,
                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                    Text(
                                        text = buildHighlightedSnippet(hit.snippet, query.trim(), palette.accent),
                                        fontSize = 13.sp,
                                        lineHeight = 19.sp,
                                        color = palette.textSecondary,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun buildHighlightedSnippet(
    snippet: String,
    query: String,
    highlightColor: androidx.compose.ui.graphics.Color,
) = buildAnnotatedString {
    if (query.isEmpty()) {
        append(snippet)
        return@buildAnnotatedString
    }
    var cursor = 0
    while (cursor < snippet.length) {
        val idx = snippet.indexOf(query, startIndex = cursor, ignoreCase = true)
        if (idx < 0) {
            append(snippet.substring(cursor))
            break
        }
        if (idx > cursor) {
            append(snippet.substring(cursor, idx))
        }
        withStyle(SpanStyle(color = highlightColor, fontWeight = FontWeight.Bold)) {
            append(snippet.substring(idx, idx + query.length))
        }
        cursor = idx + query.length
    }
}
