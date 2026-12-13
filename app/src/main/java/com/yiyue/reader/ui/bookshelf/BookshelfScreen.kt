package com.yiyue.reader.ui.bookshelf

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.yiyue.reader.domain.contract.AppContainer
import com.yiyue.reader.domain.model.Book
import com.yiyue.reader.ui.privacy.authenticatePrivateShelf
import com.yiyue.reader.ui.privacy.findFragmentActivity
import com.yiyue.reader.ui.theme.LocalYiYuePalette
import com.yiyue.reader.ui.theme.YiYueIcons
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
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

    val settings by AppContainer.settings.settings.collectAsStateWithLifecycle()
    val isGridMode = settings.reading.bookshelfGrid
    val booksFlow = remember { AppContainer.bookshelf.observeBooks() }
    val tagsFlow = remember { AppContainer.bookshelf.observeTags() }
    val allBooks by booksFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val allTags by tagsFlow.collectAsStateWithLifecycle(initialValue = emptyList())

    var isSecondFloorOpen by remember { mutableStateOf(false) }
    var selectedTag by remember { mutableStateOf<String?>(null) }
    var showSearchBar by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var isCheckingUpdates by remember { mutableStateOf(false) }
    var isImportingLocal by remember { mutableStateOf(false) }
    var showTagManager by remember { mutableStateOf(false) }
    var actionSheetBook by remember { mutableStateOf<Book?>(null) }
    var tagEditingBook by remember { mutableStateOf<Book?>(null) }
    var renameTargetBook by remember { mutableStateOf<Book?>(null) }
    var deleteConfirmBook by remember { mutableStateOf<Book?>(null) }

    val localImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null && !isImportingLocal) {
            scope.launch {
                isImportingLocal = true
                try {
                    val imported = AppContainer.bookshelf.importLocalBook(uri)
                    snackbarHostState.showSnackbar(
                        "已导入《${imported.displayTitle}》（共 ${imported.totalChapters} 章）",
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (err: Exception) {
                    snackbarHostState.showSnackbar("导入失败：${err.message ?: "请确认文件为有效 EPUB 或 TXT"}")
                } finally {
                    isImportingLocal = false
                }
            }
        }
    }

    fun launchLocalImport() {
        localImportLauncher.launch(arrayOf("application/epub+zip", "text/plain", "*/*"))
    }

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

    val showHeroCard = !isSecondFloorOpen && selectedTag == null && searchQuery.isBlank() && visibleBooks.isNotEmpty()
    val heroBook = if (showHeroCard) visibleBooks.first() else null
    val shelfBooks = if (showHeroCard) visibleBooks.drop(1) else visibleBooks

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
                        "发现 ${res.booksWithUpdates} 本书有新章节，已自动完成翻译"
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
                    .padding(horizontal = 16.dp, vertical = 10.dp),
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
                            text = "共 ${visibleBooks.size} 本在读",
                            fontSize = 12.sp,
                            color = palette.textSecondary,
                        )
                    }
                }

                IconButton(
                    onClick = { launchLocalImport() },
                    enabled = !isImportingLocal,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "导入本地 EPUB / TXT",
                        tint = palette.accent,
                    )
                }

                IconButton(
                    onClick = {
                        scope.launch {
                            AppContainer.settings.update {
                                it.copy(reading = it.reading.copy(bookshelfGrid = !isGridMode))
                            }
                        }
                    },
                ) {
                    Icon(
                        imageVector = if (isGridMode) YiYueIcons.ViewAgenda else YiYueIcons.GridView,
                        contentDescription = if (isGridMode) "切换列表视图" else "切换封面宫格视图",
                        tint = palette.textSecondary,
                    )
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
                        imageVector = YiYueIcons.LocalOffer,
                        contentDescription = "管理标签",
                        tint = palette.textSecondary,
                    )
                }
            }

            if (isImportingLocal) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp, color = palette.accent)
                    Text("正在解析并导入本地电子书…", fontSize = 12.5.sp, color = palette.accent)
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

            Spacer(Modifier.height(4.dp))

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
                                    imageVector = YiYueIcons.AutoAwesome,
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
                                    imageVector = YiYueIcons.ExpandMore,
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

            // 书架内容区（支持信息列表 / 双列封面宫格平滑切换，保留两段式下拉）
            AnimatedContent(
                targetState = isGridMode,
                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
                label = "bookshelfLayout",
                modifier = Modifier.fillMaxSize(),
            ) { gridEnabled ->
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .nestedScroll(nestedScrollConnection),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (visibleBooks.isEmpty()) {
                        item(key = "empty_shelf") {
                            Box(
                                modifier = Modifier
                                    .fillParentMaxHeight(0.65f)
                                    .fillMaxWidth(),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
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
                                    Text(
                                        text = when {
                                            searchQuery.isNotBlank() -> "换个关键词试试，支持按中文名、外文原名、作者或网站域名搜索"
                                            isSecondFloorOpen -> "在一楼书架卡片右上角菜单选择「移入二楼私密书架」即可隐藏到这里"
                                            else -> "去底部「逛书」页收藏外文小说，或直接导入本地 EPUB / TXT 原文开始阅读"
                                        },
                                        fontSize = 13.sp,
                                        color = palette.textSecondary,
                                    )
                                    if (searchQuery.isBlank() && !isSecondFloorOpen) {
                                        Spacer(Modifier.height(4.dp))
                                        OutlinedButton(
                                            onClick = { launchLocalImport() },
                                            enabled = !isImportingLocal,
                                        ) {
                                            Icon(Icons.Rounded.Add, null, modifier = Modifier.size(17.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("导入本地 EPUB / TXT")
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        if (heroBook != null) {
                            item(key = "hero_${heroBook.id}") {
                                ContinueReadingHeroCard(
                                    book = heroBook,
                                    onContinue = {
                                        scope.launch { AppContainer.bookshelf.markFreshUpdateSeen(heroBook.id) }
                                        onOpenReader(heroBook.id, -1)
                                    },
                                    onOpenDetail = { onOpenDetail(heroBook.id) },
                                    onMore = { actionSheetBook = heroBook },
                                )
                            }
                            if (shelfBooks.isNotEmpty()) {
                                item(key = "section_all_books") {
                                    Text(
                                        text = "全部藏书（${shelfBooks.size}）",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = palette.textSecondary,
                                        modifier = Modifier.padding(top = 2.dp, start = 2.dp),
                                    )
                                }
                            }
                        }

                        if (gridEnabled) {
                            val rows = shelfBooks.chunked(2)
                            items(rows, key = { row -> "grid_${row.joinToString("_") { it.id }}" }) { pair ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    pair.forEach { book ->
                                        BookCoverGridCard(
                                            book = book,
                                            modifier = Modifier.weight(1f),
                                            onClick = {
                                                scope.launch { AppContainer.bookshelf.markFreshUpdateSeen(book.id) }
                                                onOpenReader(book.id, -1)
                                            },
                                            onMore = { actionSheetBook = book },
                                        )
                                    }
                                    if (pair.size == 1) {
                                        Spacer(Modifier.weight(1f))
                                    }
                                }
                            }
                        } else {
                            items(shelfBooks, key = { it.id }) { book ->
                                BookInfoCard(
                                    book = book,
                                    onClick = {
                                        scope.launch { AppContainer.bookshelf.markFreshUpdateSeen(book.id) }
                                        onOpenReader(book.id, -1)
                                    },
                                    onMore = { actionSheetBook = book },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    actionSheetBook?.let { book ->
        BookActionSheet(
            book = book,
            onOpenDetail = { onOpenDetail(book.id) },
            onOpenGlossary = { onOpenGlossary(book.id) },
            onRename = { renameTargetBook = book },
            onEditTags = { tagEditingBook = book },
            onTogglePrivate = {
                scope.launch {
                    AppContainer.bookshelf.setPrivate(book.id, !book.isPrivate)
                    snackbarHostState.showSnackbar(
                        if (!book.isPrivate) "已移入二楼私密书架" else "已移回一楼书架",
                    )
                }
            },
            onDelete = { deleteConfirmBook = book },
            onDismiss = { actionSheetBook = null },
        )
    }

    if (showTagManager) {
        TagManagerSheet(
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
        EditBookTagsSheet(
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
private fun ContinueReadingHeroCard(
    book: Book,
    onContinue: () -> Unit,
    onOpenDetail: () -> Unit,
    onMore: () -> Unit,
) {
    val palette = LocalYiYuePalette.current
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .clickable(onClick = onContinue),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = palette.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.Top,
            ) {
                BookCoverArt(
                    book = book,
                    modifier = Modifier
                        .width(68.dp)
                        .height(94.dp),
                    compact = true,
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = palette.accent.copy(alpha = 0.13f),
                        ) {
                            Text(
                                text = "最近在读",
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.accent,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                        if (book.hasFreshTranslatedUpdate) {
                            Spacer(Modifier.width(6.dp))
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = palette.badgeBg,
                            ) {
                                Text(
                                    text = if (book.newChapterCount > 0) "新章已译 +${book.newChapterCount}" else "新章已译",
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.badgeFg,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                )
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        IconButton(onClick = onMore, modifier = Modifier.size(28.dp)) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = "书籍菜单",
                                tint = palette.textSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }

                    Text(
                        text = book.displayTitle,
                        fontSize = 17.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = book.readingChapterTitle?.let {
                            "读至：$it（第 ${book.readingParagraphIndex + 1} 段）"
                        } ?: "${book.sourceSite} · 共 ${book.totalChapters} 章",
                        fontSize = 12.sp,
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        LinearProgressIndicator(
                            progress = { book.translatedFraction },
                            modifier = Modifier
                                .weight(1f)
                                .height(5.dp)
                                .clip(RoundedCornerShape(999.dp)),
                            color = palette.accent,
                            trackColor = palette.surfaceVariant,
                        )
                        Text(
                            text = "${book.translatedChapters}/${book.totalChapters}章",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.accent,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = onContinue,
                    modifier = Modifier.weight(1.4f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.accent,
                        contentColor = palette.onAccent,
                    ),
                ) {
                    Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("继续阅读")
                }
                OutlinedButton(
                    onClick = onOpenDetail,
                    modifier = Modifier.weight(0.9f),
                ) {
                    Text("目录 / 检索")
                }
            }
        }
    }
}

@Composable
private fun BookCoverGridCard(
    book: Book,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onMore: () -> Unit,
) {
    val palette = LocalYiYuePalette.current
    Card(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = palette.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.76f),
            ) {
                BookCoverArt(
                    book = book,
                    modifier = Modifier.fillMaxSize(),
                    compact = false,
                )
                if (book.hasFreshTranslatedUpdate) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = palette.badgeBg,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(8.dp),
                    ) {
                        Text(
                            text = if (book.newChapterCount > 0) "+${book.newChapterCount}" else "新译",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.badgeFg,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                        )
                    }
                }
                IconButton(
                    onClick = onMore,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp)
                        .size(28.dp)
                        .background(Color.Black.copy(alpha = 0.28f), RoundedCornerShape(999.dp)),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "书籍菜单",
                        tint = Color.White,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            Column(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    text = book.displayTitle,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 19.sp,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = book.sourceSite,
                        fontSize = 11.sp,
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(end = 4.dp),
                    )
                    Text(
                        text = "${book.translatedChapters}/${book.totalChapters}",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.accent,
                    )
                }
                LinearProgressIndicator(
                    progress = { book.translatedFraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(999.dp)),
                    color = palette.accent,
                    trackColor = palette.surfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun BookCoverArt(
    book: Book,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val palette = LocalYiYuePalette.current
    val coverColors = remember(book.id, palette.isDark) {
        val swatches = if (palette.isDark) {
            listOf(
                Color(0xFF283447) to Color(0xFF1A2230),
                Color(0xFF3A2D36) to Color(0xFF231B22),
                Color(0xFF263B34) to Color(0xFF182622),
                Color(0xFF3E3326) to Color(0xFF262018),
                Color(0xFF2E2C44) to Color(0xFF1E1D2E),
            )
        } else {
            listOf(
                Color(0xFF425449) to Color(0xFF2B3830),
                Color(0xFF7B4A38) to Color(0xFF533024),
                Color(0xFF3D4E63) to Color(0xFF263342),
                Color(0xFF6B5A45) to Color(0xFF483C2D),
                Color(0xFF56445D) to Color(0xFF382C3D),
            )
        }
        swatches[abs(book.id.hashCode()) % swatches.size]
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(if (compact) 10.dp else 0.dp))
            .background(Brush.verticalGradient(listOf(coverColors.first, coverColors.second))),
    ) {
        if (!book.coverUrl.isNullOrBlank()) {
            AsyncImage(
                model = book.coverUrl,
                contentDescription = book.displayTitle,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(if (compact) 8.dp else 12.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = Color.White.copy(alpha = 0.16f),
                ) {
                    Text(
                        text = book.language.label,
                        fontSize = if (compact) 9.sp else 10.sp,
                        color = Color.White.copy(alpha = 0.92f),
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
                Text(
                    text = book.displayTitle,
                    fontSize = if (compact) 11.sp else 14.5.sp,
                    lineHeight = if (compact) 14.sp else 20.sp,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White.copy(alpha = 0.95f),
                    maxLines = if (compact) 3 else 4,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!compact) {
                    Text(
                        text = book.author.ifBlank { book.sourceSite },
                        fontSize = 10.5.sp,
                        color = Color.White.copy(alpha = 0.72f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun BookInfoCard(
    book: Book,
    onClick: () -> Unit,
    onMore: () -> Unit,
) {
    val palette = LocalYiYuePalette.current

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
                                    text = if (book.newChapterCount > 0) "新章已译 +${book.newChapterCount}" else "新章已译",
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

                IconButton(
                    onClick = onMore,
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "书籍菜单",
                        tint = palette.textSecondary,
                    )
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
