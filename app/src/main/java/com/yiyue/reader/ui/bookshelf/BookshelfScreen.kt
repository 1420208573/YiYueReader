package com.yiyue.reader.ui.bookshelf

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.LocalOffer
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.yiyue.reader.domain.contract.AppContainer
import com.yiyue.reader.domain.model.Book
import com.yiyue.reader.ui.privacy.authenticatePrivateShelf
import com.yiyue.reader.ui.privacy.findFragmentActivity
import com.yiyue.reader.ui.theme.LocalYiYuePalette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun BookshelfScreen(
    onOpenReader: (bookId: String, chapterIndex: Int) -> Unit,
    onOpenDetail: (bookId: String) -> Unit,
    onOpenGlossary: (bookId: String) -> Unit,
) {
    val palette = LocalYiYuePalette.current
    val context = LocalContext.current
    val activity = remember(context) { context.findFragmentActivity() }
    val lifecycleOwner = LocalLifecycleOwner.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val listState = rememberLazyListState()

    val allBooks by AppContainer.bookshelf.observeBooks().collectAsState(initial = emptyList())
    val allTags by AppContainer.bookshelf.observeTags().collectAsState(initial = emptyList())

    var isSecondFloorOpen by remember { mutableStateOf(false) }
    var selectedTag by remember { mutableStateOf<String?>(null) }
    var showSearchBar by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var isCheckingUpdates by remember { mutableStateOf(false) }
    var showTagManager by remember { mutableStateOf(false) }
    var tagEditingBook by remember { mutableStateOf<Book?>(null) }
    var renameTargetBook by remember { mutableStateOf<Book?>(null) }
    var deleteConfirmBook by remember { mutableStateOf<Book?>(null) }

    BackHandler(enabled = showSearchBar || isSecondFloorOpen) {
        if (showSearchBar) {
            showSearchBar = false
            searchQuery = ""
        } else {
            isSecondFloorOpen = false
        }
    }

    // 主界面仅展示已收书架且匹配当前楼层、标签及搜索词的书籍
    val visibleBooks = remember(allBooks, isSecondFloorOpen, selectedTag, searchQuery) {
        val kw = searchQuery.trim().lowercase()
        allBooks
            .filter { it.inShelf }
            .filter { it.isPrivate == isSecondFloorOpen }
            .filter { selectedTag == null || selectedTag in it.tags }
            .filter { b ->
                kw.isEmpty() ||
                    b.displayTitle.lowercase().contains(kw) ||
                    b.titleOriginal.lowercase().contains(kw) ||
                    b.author.lowercase().contains(kw) ||
                    b.sourceSite.lowercase().contains(kw) ||
                    b.tags.any { it.lowercase().contains(kw) }
            }
            .sortedByDescending { it.lastReadAt }
    }

    // 两段式下拉阻尼阈值：76dp 检查更新；156dp 震动提示并进入二楼私密书架
    val density = LocalDensity.current
    val stage1Px = with(density) { 76.dp.toPx() }
    val stage2Px = with(density) { 156.dp.toPx() }
    val maxPullPx = with(density) { 210.dp.toPx() }

    var pullOffsetPx by remember { mutableFloatStateOf(0f) }
    var crossedStage2 by remember { mutableStateOf(false) }

    // 切后台或退出至桌面时立即隔离二楼私密书架，并重置下拉偏移
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                if (isSecondFloorOpen) {
                    showSearchBar = false
                    searchQuery = ""
                }
                isSecondFloorOpen = false
                pullOffsetPx = 0f
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(isSecondFloorOpen) {
        pullOffsetPx = 0f
    }

    // 修复下拉手势在非 fling 取消态（如系统打断、多指取消等）下 pullOffsetPx 不回弹的问题
    LaunchedEffect(listState.isScrollInProgress, pullOffsetPx > 0f) {
        if (!listState.isScrollInProgress && pullOffsetPx > 0f) {
            delay(80)
            if (!listState.isScrollInProgress && pullOffsetPx > 0f) {
                pullOffsetPx = 0f
            }
        }
    }

    LaunchedEffect(pullOffsetPx >= stage2Px) {
        val nowCrossed = pullOffsetPx >= stage2Px
        if (nowCrossed && !crossedStage2 && !isSecondFloorOpen) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
        crossedStage2 = nowCrossed
    }

    fun triggerUpdateCheck() {
        if (isCheckingUpdates) return
        scope.launch {
            isCheckingUpdates = true
            try {
                val res = AppContainer.bookshelf.checkForUpdates()
                val msg = if (res.newChapters > 0) {
                    if (res.autoTranslateQueued > 0) {
                        "发现 ${res.booksWithUpdates} 本书有新章节，已自动翻成熟肉"
                    } else {
                        "发现 ${res.booksWithUpdates} 本书共 ${res.newChapters} 章更新"
                    }
                } else {
                    "已检查 ${res.checkedBooks} 本连载，暂无新章节"
                }
                snackbarHostState.showSnackbar(msg)
            } catch (e: Exception) {
                snackbarHostState.showSnackbar("检查更新失败：${e.message ?: "请检查网络连接"}")
            } finally {
                isCheckingUpdates = false
            }
        }
    }

    val nestedScrollConnection = remember(isSecondFloorOpen, isCheckingUpdates) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && pullOffsetPx > 0f && available.y < 0f) {
                    val consumed = available.y.coerceAtLeast(-pullOffsetPx)
                    pullOffsetPx = (pullOffsetPx + consumed).coerceAtLeast(0f)
                    return Offset(0f, consumed)
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (source == NestedScrollSource.UserInput && available.y > 0f && !isCheckingUpdates) {
                    pullOffsetPx = (pullOffsetPx + available.y * 0.55f).coerceIn(0f, maxPullPx)
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                val pulled = pullOffsetPx
                pullOffsetPx = 0f
                if (pulled >= stage2Px && !isSecondFloorOpen) {
                    authenticatePrivateShelf(
                        activity = activity,
                        onUnlocked = { isSecondFloorOpen = true },
                        onMessage = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } },
                    )
                } else if (pulled >= stage1Px) {
                    triggerUpdateCheck()
                }
                return Velocity.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (pullOffsetPx > 0f) {
                    pullOffsetPx = 0f
                }
                return Velocity.Zero
            }
        }
    }

    val pullHeightDp by animateDpAsState(
        targetValue = when {
            isCheckingUpdates -> 52.dp
            pullOffsetPx > 0f -> with(density) { (pullOffsetPx * 0.65f).toDp() }.coerceAtMost(120.dp)
            else -> 0.dp
        },
        label = "pullHeader",
    )

    Scaffold(
        containerColor = palette.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            // 顶部栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isSecondFloorOpen) {
                    IconButton(onClick = { isSecondFloorOpen = false }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "返回一楼书架",
                            tint = palette.textPrimary,
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "私密书架",
                            fontSize = 21.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.textPrimary,
                        )
                        Text(
                            text = "已隐身藏于二楼，退出或切后台自动隔离",
                            fontSize = 12.sp,
                            color = palette.textSecondary,
                        )
                    }
                } else {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "译阅",
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.textPrimary,
                        )
                        Text(
                            text = if (AppContainer.isPreviewData) "演示书架 · 轻拉查更新" else "共 ${visibleBooks.size} 本在读",
                            fontSize = 12.sp,
                            color = palette.textSecondary,
                        )
                    }
                }

                IconButton(onClick = {
                    showSearchBar = !showSearchBar
                    if (!showSearchBar) searchQuery = ""
                }) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = "搜索书架",
                        tint = if (showSearchBar) palette.accent else palette.textSecondary,
                    )
                }

                IconButton(onClick = { showTagManager = true }) {
                    Icon(
                        imageVector = Icons.Rounded.LocalOffer,
                        contentDescription = "管理标签",
                        tint = palette.textSecondary,
                    )
                }
            }

            AnimatedVisibility(visible = showSearchBar) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("搜书名 / 原名 / 作者 / 网站…", fontSize = 13.5.sp) },
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Rounded.Search, null, modifier = Modifier.size(18.dp)) },
                    trailingIcon = {
                        IconButton(onClick = {
                            if (searchQuery.isNotEmpty()) searchQuery = "" else showSearchBar = false
                        }) {
                            Icon(Icons.Rounded.Close, "清空搜索", modifier = Modifier.size(18.dp))
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }

            // 分类标签栏
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    FilterChip(
                        selected = selectedTag == null,
                        onClick = { selectedTag = null },
                        label = { Text("全部") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = palette.accent,
                            selectedLabelColor = palette.onAccent,
                        ),
                    )
                }
                items(allTags) { tag ->
                    FilterChip(
                        selected = selectedTag == tag,
                        onClick = { selectedTag = if (selectedTag == tag) null else tag },
                        label = { Text(tag) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = palette.accent,
                            selectedLabelColor = palette.onAccent,
                        ),
                    )
                }
            }

            Spacer(Modifier.height(6.dp))

            // 两段式下拉指示区
            if (pullHeightDp > 0.dp) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(pullHeightDp)
                        .background(
                            if (pullOffsetPx >= stage2Px && !isSecondFloorOpen) {
                                palette.accent.copy(alpha = 0.14f)
                            } else {
                                palette.surfaceVariant.copy(alpha = 0.6f)
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        when {
                            isCheckingUpdates -> {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = palette.accent,
                                )
                                Text("正在检查连载更新…", fontSize = 13.sp, color = palette.textSecondary)
                            }
                            pullOffsetPx >= stage2Px && !isSecondFloorOpen -> {
                                Icon(
                                    imageVector = Icons.Rounded.AutoAwesome,
                                    contentDescription = null,
                                    tint = palette.accent,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = "松手进入二楼私密书架",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = palette.accent,
                                )
                            }
                            pullOffsetPx >= stage1Px -> {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    tint = palette.textPrimary,
                                    modifier = Modifier.size(17.dp),
                                )
                                Text(
                                    text = if (isSecondFloorOpen) "松手检查更新" else "松手检查更新 · 继续深拉进入二楼",
                                    fontSize = 13.sp,
                                    color = palette.textPrimary,
                                )
                            }
                            else -> {
                                Icon(
                                    imageVector = Icons.Rounded.ExpandMore,
                                    contentDescription = null,
                                    tint = palette.textSecondary,
                                    modifier = Modifier.size(17.dp),
                                )
                                Text("下拉检查连载更新", fontSize = 12.5.sp, color = palette.textSecondary)
                            }
                        }
                    }
                }
            }

            // 书籍信息卡片列表
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(nestedScrollConnection),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (visibleBooks.isEmpty()) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillParentMaxHeight(0.65f)
                                .fillMaxWidth(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = when {
                                        searchQuery.isNotBlank() -> "未找到匹配「$searchQuery」的书籍"
                                        isSecondFloorOpen -> "私密书架暂无藏书"
                                        else -> "书架还是空的"
                                    },
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = palette.textPrimary,
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = when {
                                        searchQuery.isNotBlank() -> "换个关键词试试，支持按中文名、外文原名、作者或网站域名搜索"
                                        isSecondFloorOpen -> "在一楼书架卡片右上角菜单选择「移入二楼私密书架」即可隐藏到这里"
                                        else -> "去底部「逛书」页找一本喜欢的小说收进书架吧"
                                    },
                                    fontSize = 13.sp,
                                    color = palette.textSecondary,
                                )
                            }
                        }
                    }
                } else {
                    items(visibleBooks, key = { it.id }) { book ->
                        BookInfoCard(
                            book = book,
                            onClick = {
                                scope.launch { AppContainer.bookshelf.markFreshUpdateSeen(book.id) }
                                onOpenReader(book.id, -1)
                            },
                            onOpenDetail = { onOpenDetail(book.id) },
                            onOpenGlossary = { onOpenGlossary(book.id) },
                            onEditTags = { tagEditingBook = book },
                            onRename = { renameTargetBook = book },
                            onTogglePrivate = {
                                scope.launch {
                                    AppContainer.bookshelf.setPrivate(book.id, !book.isPrivate)
                                    snackbarHostState.showSnackbar(
                                        if (!book.isPrivate) "已移入二楼私密书架" else "已移回一楼书架",
                                    )
                                }
                            },
                            onDelete = { deleteConfirmBook = book },
                        )
                    }
                }
            }
        }
    }

    if (showTagManager) {
        TagManagerDialog(
            tags = allTags,
            onCreateTag = { name -> scope.launch { AppContainer.bookshelf.createTag(name) } },
            onDeleteTag = { name ->
                scope.launch {
                    if (selectedTag == name) selectedTag = null
                    AppContainer.bookshelf.deleteTag(name)
                }
            },
            onDismiss = { showTagManager = false },
        )
    }

    tagEditingBook?.let { book ->
        EditBookTagsDialog(
            book = book,
            allTags = allTags,
            onSave = { tags ->
                scope.launch { AppContainer.bookshelf.setTags(book.id, tags) }
                tagEditingBook = null
            },
            onDismiss = { tagEditingBook = null },
        )
    }

    deleteConfirmBook?.let { book ->
        AlertDialog(
            onDismissRequest = { deleteConfirmBook = null },
            title = { Text("移出书架") },
            text = { Text("确定删除《${book.displayTitle}》及本地译文缓存吗？") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch { AppContainer.bookshelf.removeBook(book.id) }
                    deleteConfirmBook = null
                }) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { deleteConfirmBook = null }) { Text("取消") }
            },
        )
    }

    renameTargetBook?.let { book ->
        BookTitleEditorDialog(
            book = book,
            onSaved = { msg ->
                renameTargetBook = null
                scope.launch { snackbarHostState.showSnackbar(msg) }
            },
            onDismiss = { renameTargetBook = null },
        )
    }
}

@Composable
fun BookTitleEditorDialog(
    book: Book,
    onSaved: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalYiYuePalette.current
    val scope = rememberCoroutineScope()
    var origTitle by remember(book.id) { mutableStateOf(book.titleOriginal) }
    var titleInput by remember(book.id) { mutableStateOf(book.titleZh ?: book.titleOriginal) }
    var isRecognizing by remember { mutableStateOf(false) }
    var hintMsg by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!isRecognizing) onDismiss() },
        title = { Text("AI 识别与修改书名") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "外文原名：$origTitle",
                    fontSize = 12.5.sp,
                    color = palette.textSecondary,
                )
                Button(
                    onClick = {
                        scope.launch {
                            isRecognizing = true
                            hintMsg = "正在通过网页结构与正文内容识别书名…"
                            runCatching {
                                val (recognizedOrig, suggestedZh) = AppContainer.bookshelf.recognizeBookTitleWithAi(book.id)
                                origTitle = recognizedOrig
                                titleInput = suggestedZh
                                hintMsg = "AI 已识别原名《$recognizedOrig》，可直接保存或手动微调下方书名"
                            }.onFailure { err ->
                                hintMsg = "AI 识别未完成：${err.message ?: "请检查接口配置，也可直接手动输入"}"
                            }
                            isRecognizing = false
                        }
                    },
                    enabled = !isRecognizing,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.accent,
                        contentColor = palette.onAccent,
                    ),
                ) {
                    if (isRecognizing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = palette.onAccent,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("AI 正在识别书名…")
                    } else {
                        Icon(Icons.Rounded.AutoAwesome, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("AI 自动识别书名并汉化")
                    }
                }
                hintMsg?.let {
                    Text(it, fontSize = 12.sp, color = palette.accent, lineHeight = 17.sp)
                }
                OutlinedTextField(
                    value = titleInput,
                    onValueChange = { titleInput = it },
                    label = { Text("手动修改显示书名（留空则显示原名）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    scope.launch {
                        runCatching { AppContainer.bookshelf.renameBook(book.id, titleInput) }
                        onSaved("书名已更新")
                    }
                },
                enabled = !isRecognizing,
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isRecognizing,
            ) { Text("取消") }
        },
    )
}

@Composable
private fun BookInfoCard(
    book: Book,
    onClick: () -> Unit,
    onOpenDetail: () -> Unit,
    onOpenGlossary: () -> Unit,
    onEditTags: () -> Unit,
    onRename: () -> Unit,
    onTogglePrivate: () -> Unit,
    onDelete: () -> Unit,
) {
    val palette = LocalYiYuePalette.current
    var menuExpanded by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = palette.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = book.displayTitle,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        AnimatedVisibility(
                            visible = book.hasFreshTranslatedUpdate,
                            enter = fadeIn(),
                            exit = fadeOut(),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = palette.badgeBg,
                            ) {
                                Text(
                                    text = if (book.newChapterCount > 0) "熟肉就绪 +${book.newChapterCount}" else "熟肉就绪",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.badgeFg,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "${book.titleOriginal} · ${book.sourceSite}",
                        fontSize = 12.5.sp,
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = "书籍菜单",
                            tint = palette.textSecondary,
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("章节目录与导出") },
                            onClick = { menuExpanded = false; onOpenDetail() },
                        )
                        DropdownMenuItem(
                            text = { Text("角色与专有名词词典") },
                            onClick = { menuExpanded = false; onOpenGlossary() },
                        )
                        DropdownMenuItem(
                            text = { Text("AI 识别 / 修改书名") },
                            onClick = { menuExpanded = false; onRename() },
                        )
                        DropdownMenuItem(
                            text = { Text("编辑分类标签") },
                            onClick = { menuExpanded = false; onEditTags() },
                        )
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Rounded.VisibilityOff, null, modifier = Modifier.size(18.dp)) },
                            text = { Text(if (book.isPrivate) "移回一楼书架" else "移入二楼私密书架") },
                            onClick = { menuExpanded = false; onTogglePrivate() },
                        )
                        HorizontalDivider()
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null, modifier = Modifier.size(18.dp)) },
                            text = { Text("删除书籍") },
                            onClick = { menuExpanded = false; onDelete() },
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            val readingText = book.readingChapterTitle?.let {
                "读至：$it（第 ${book.readingParagraphIndex + 1} 段）"
            } ?: "尚未开始阅读 · 共 ${book.totalChapters} 章"

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = readingText,
                    fontSize = 12.5.sp,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "已译 ${book.translatedChapters}/${book.totalChapters}",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.accent,
                )
            }

            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { book.translatedFraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(RoundedCornerShape(999.dp)),
                color = palette.accent,
                trackColor = palette.surfaceVariant,
            )

            if (book.tags.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    book.tags.take(4).forEach { tag ->
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = palette.surfaceVariant,
                        ) {
                            Text(
                                text = tag,
                                fontSize = 11.sp,
                                color = palette.textSecondary,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TagManagerDialog(
    tags: List<String>,
    onCreateTag: (String) -> Unit,
    onDeleteTag: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var input by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("管理书架标签") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it },
                        placeholder = { Text("输入新标签名") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = {
                        if (input.isNotBlank()) {
                            onCreateTag(input.trim())
                            input = ""
                        }
                    }) {
                        Icon(Icons.Rounded.Add, contentDescription = "添加标签")
                    }
                }
                tags.forEach { tag ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(tag, fontSize = 14.sp)
                        IconButton(onClick = { onDeleteTag(tag) }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除", modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("完成") }
        },
    )
}

@Composable
private fun EditBookTagsDialog(
    book: Book,
    allTags: List<String>,
    onSave: (List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    var selected by remember(book) { mutableStateOf(book.tags.toSet()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("设置《${book.displayTitle}》标签") },
        text = {
            Column {
                allTags.forEach { tag ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                selected = if (tag in selected) selected - tag else selected + tag
                            }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = tag in selected,
                            onCheckedChange = { checked ->
                                selected = if (checked) selected + tag else selected - tag
                            },
                        )
                        Text(tag, fontSize = 14.sp)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(selected.toList()) }) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
