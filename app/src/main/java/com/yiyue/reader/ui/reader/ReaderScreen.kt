package com.yiyue.reader.ui.reader

import android.app.Activity
import android.net.Uri
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yiyue.reader.domain.contract.AppContainer
import com.yiyue.reader.domain.model.AppSettings
import com.yiyue.reader.domain.model.ContentBlock
import com.yiyue.reader.domain.model.DisplayMode
import com.yiyue.reader.domain.model.PageMode
import com.yiyue.reader.domain.model.ReaderFont
import com.yiyue.reader.domain.model.TextKind
import com.yiyue.reader.ui.theme.LocalReaderFontFamily
import com.yiyue.reader.ui.theme.LocalYiYuePalette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 供 MainActivity 把物理音量键事件转发给当前正在阅读的页面 */
class VolumeKeyDispatcher {
    var handler: ((direction: Int) -> Boolean)? = null
}

val LocalVolumeKeyDispatcher = compositionLocalOf { VolumeKeyDispatcher() }

@Composable
fun ReaderScreen(
    bookId: String,
    initialChapterIndex: Int,
    initialTargetParagraph: Int = -1,
    onBack: () -> Unit,
    onOpenDetail: (String) -> Unit,
    onOpenGlossary: (String) -> Unit,
) {
    val vm: ReaderViewModel = viewModel(
        key = bookId,
        factory = ReaderViewModel.Factory(bookId, initialChapterIndex, initialTargetParagraph),
    )
    val uiState by vm.uiState.collectAsStateWithLifecycle()
    val settings by AppContainer.settings.settings.collectAsStateWithLifecycle(initialValue = AppSettings())
    val readingPrefs = settings.reading

    val palette = LocalYiYuePalette.current
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val volumeDispatcher = LocalVolumeKeyDispatcher.current
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner, vm) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                vm.onReturnFromGlossary()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var showControls by remember { mutableStateOf(false) }
    var actionTargetBlock by remember { mutableStateOf<ContentBlock.Text?>(null) }
    var editingBlock by remember { mutableStateOf<ContentBlock.Text?>(null) }
    var renamingBlock by remember { mutableStateOf<ContentBlock.Text?>(null) }
    var zoomedImage by remember { mutableStateOf<ContentBlock.Image?>(null) }

    val listState = rememberLazyListState()
    val chapter = uiState.chapter

    // 当从目录页或全书检索切换到同一本书的另一章节或指定段落时，自动跳转至目标位置
    var handledInitialNav by remember(bookId) { mutableStateOf(initialChapterIndex to initialTargetParagraph) }
    LaunchedEffect(bookId, initialChapterIndex, initialTargetParagraph) {
        val targetNav = initialChapterIndex to initialTargetParagraph
        if (targetNav != handledInitialNav) {
            handledInitialNav = targetNav
            if (initialChapterIndex >= 0) {
                vm.openChapter(initialChapterIndex, initialTargetParagraph)
            }
        }
    }

    // 导入手机本地字体文件（.ttf / .otf / .ttc，异步 IO 拷贝并校验合法性）
    val fontPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val imported = copyFontToPrivateDir(context, uri)
                if (imported != null) {
                    AppContainer.settings.update {
                        it.copy(
                            reading = it.reading.copy(
                                font = ReaderFont.CUSTOM,
                                customFontPath = imported.first,
                                customFontName = imported.second,
                            ),
                        )
                    }
                    snackbarHostState.showSnackbar("已导入字体：${imported.second}")
                } else {
                    snackbarHostState.showSnackbar("字体导入失败，请选择有效的 TTF/OTF/TTC 字体文件（≤60MB）")
                }
            }
        }
    }

    // 全屏无打扰沉浸：隐藏手机顶部系统状态栏（呼出菜单时临时显现）
    DisposableEffect(view, showControls, readingPrefs.keepScreenOn) {
        val window = (context as? Activity)?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        if (controller != null) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (showControls) {
                controller.show(WindowInsetsCompat.Type.statusBars())
            } else {
                controller.hide(WindowInsetsCompat.Type.statusBars())
            }
        }
        if (window != null) {
            if (readingPrefs.keepScreenOn) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
        onDispose {
            controller?.show(WindowInsetsCompat.Type.systemBars())
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    BackHandler {
        if (showControls) showControls = false else onBack()
    }

    LaunchedEffect(uiState.statusHint) {
        val msg = uiState.statusHint ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        vm.clearStatusHint()
    }

    // 底部极细微状态字所需时间与电量
    var clockText by remember { mutableStateOf(formatClock()) }
    var batteryPct by remember { mutableStateOf(readBatteryPercent(context)) }
    LaunchedEffect(Unit) {
        while (true) {
            clockText = formatClock()
            batteryPct = readBatteryPercent(context)
            delay(30_000L)
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background),
    ) {
        val density = LocalDensity.current
        val fontFamily = LocalReaderFontFamily.current
        val textMeasurer = rememberTextMeasurer(cacheSize = 128)
        val navBottomPad = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val containerWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val contentWidthPx = with(density) { (maxWidth - 44.dp).coerceAtLeast(160.dp).toPx().toInt() }
        val contentHeightPx = with(density) {
            // 扣除顶部 28.dp、底部 (44.dp + navBottomPad) 与底部微状态栏安全余量 6.dp
            (maxHeight - 28.dp - 44.dp - navBottomPad - 6.dp).coerceAtLeast(240.dp).toPx().toInt()
        }

        // 基于 TextMeasurer 的真实高度分页（仅在左右翻页模式计算；最后一页为章末导航 / 互动剧情选项）
        val pages = remember(
            chapter,
            readingPrefs.pageMode,
            readingPrefs.fontSizeSp,
            readingPrefs.lineHeight,
            readingPrefs.paragraphSpacingDp,
            readingPrefs.indentFirstLine,
            readingPrefs.smartPunctuation,
            readingPrefs.displayMode,
            contentWidthPx,
            contentHeightPx,
            density,
            fontFamily,
        ) {
            if (chapter == null || readingPrefs.pageMode != PageMode.PAGED) {
                emptyList()
            } else {
                paginateChapterMeasured(
                    chapter = chapter,
                    textMeasurer = textMeasurer,
                    contentWidthPx = contentWidthPx,
                    availableHeightPx = contentHeightPx,
                    density = density,
                    fontFamily = fontFamily,
                    readingPrefs = readingPrefs,
                )
            }
        }
        val pagerState = rememberPagerState(pageCount = { (pages.size + 1).coerceAtLeast(1) })
        var restoredToken by remember { mutableStateOf(0L) }

        // 实时阅读段落锚点（切翻页模式与流式翻译重分页时保位不跳页）
        var anchorBlockIndex by remember(chapter?.chapterIndex) {
            mutableIntStateOf(uiState.initialParagraphIndex)
        }
        var anchorScrollOffset by remember(chapter?.chapterIndex) {
            mutableIntStateOf(uiState.initialScrollOffset)
        }
        var isOnFooterPage by remember(chapter?.chapterIndex) { mutableStateOf(false) }
        var syncedPageMode by remember(chapter?.chapterIndex) { mutableStateOf(readingPrefs.pageMode) }
        var syncedPagesRef by remember(chapter?.chapterIndex) { mutableStateOf<List<MeasuredPage>?>(null) }

        // 1) 开章初次精准恢复上次阅读位置
        LaunchedEffect(uiState.restoreToken, uiState.isLoading) {
            val token = uiState.restoreToken
            val ch = uiState.chapter
            if (token == 0L || ch == null || uiState.isLoading) return@LaunchedEffect
            if (restoredToken == token) return@LaunchedEffect

            anchorBlockIndex = uiState.initialParagraphIndex
            anchorScrollOffset = uiState.initialScrollOffset
            isOnFooterPage = false

            if (readingPrefs.pageMode == PageMode.PAGED) {
                if (pagerState.pageCount > 0) {
                    val targetPage = findPageForBlockIndex(pages, anchorBlockIndex, pagerState.pageCount)
                    pagerState.scrollToPage(targetPage)
                }
                syncedPagesRef = pages
            } else {
                val targetIdx = ch.blocks.indexOfFirst { it.index >= anchorBlockIndex }.let { idx ->
                    if (idx >= 0) idx else ch.blocks.lastIndex.coerceAtLeast(0)
                }
                val safeOffset = anchorScrollOffset.coerceAtLeast(0)
                listState.scrollToItem(targetIdx, safeOffset)
                syncedPagesRef = null
            }
            syncedPageMode = readingPrefs.pageMode
            restoredToken = token
        }

        // 2) 切换滚动 / 翻页模式时按当前实时 anchorBlockIndex 平滑定位，不回跳到进章旧位置
        LaunchedEffect(readingPrefs.pageMode, chapter?.chapterIndex) {
            val ch = chapter ?: return@LaunchedEffect
            if (uiState.isLoading || uiState.restoreToken == 0L || restoredToken != uiState.restoreToken) return@LaunchedEffect
            if (syncedPageMode == readingPrefs.pageMode) return@LaunchedEffect

            val targetBlock = anchorBlockIndex
            if (readingPrefs.pageMode == PageMode.PAGED) {
                if (pagerState.pageCount > 0) {
                    val targetPage = if (isOnFooterPage) {
                        pages.size.coerceIn(0, pagerState.pageCount - 1)
                    } else {
                        findPageForBlockIndex(pages, targetBlock, pagerState.pageCount)
                    }
                    pagerState.scrollToPage(targetPage)
                }
                syncedPagesRef = pages
            } else {
                val targetIdx = ch.blocks.indexOfFirst { it.index >= targetBlock }.let { idx ->
                    if (idx >= 0) idx else ch.blocks.lastIndex.coerceAtLeast(0)
                }
                listState.scrollToItem(targetIdx, 0)
                syncedPagesRef = null
            }
            syncedPageMode = readingPrefs.pageMode
        }

        // 3) 流式翻译 / 字号排版引起 pages 重算时静默锚定当前段落，拖动翻页中不打断
        LaunchedEffect(pages) {
            if (readingPrefs.pageMode != PageMode.PAGED) return@LaunchedEffect
            if (uiState.isLoading || uiState.restoreToken == 0L || restoredToken != uiState.restoreToken) return@LaunchedEffect
            if (syncedPageMode != PageMode.PAGED) return@LaunchedEffect
            if (syncedPagesRef === pages) return@LaunchedEffect

            if (!pagerState.isScrollInProgress && pagerState.pageCount > 0) {
                val targetPage = if (isOnFooterPage) {
                    pages.size.coerceIn(0, pagerState.pageCount - 1)
                } else {
                    findPageForBlockIndex(pages, anchorBlockIndex, pagerState.pageCount)
                }
                if (pagerState.currentPage != targetPage) {
                    pagerState.scrollToPage(targetPage)
                }
            }
            syncedPagesRef = pages
        }

        // 物理音量键上下翻页
        DisposableEffect(readingPrefs.volumeKeyPaging, readingPrefs.pageMode, chapter?.chapterIndex, pages.size) {
            volumeDispatcher.handler = { direction ->
                if (!readingPrefs.volumeKeyPaging || showControls) {
                    false
                } else {
                    scope.launch {
                        if (readingPrefs.pageMode == PageMode.PAGED) {
                            val nextPage = pagerState.currentPage + direction
                            if (nextPage in 0 until pagerState.pageCount) {
                                pagerState.animateScrollToPage(nextPage)
                            } else if (direction > 0 && chapter?.hasNext == true) {
                                vm.openChapter(chapter.chapterIndex + 1)
                            } else if (direction < 0 && chapter?.hasPrev == true) {
                                vm.openChapter(chapter.chapterIndex - 1)
                            }
                        } else {
                            val h = listState.layoutInfo.viewportSize.height.toFloat().coerceAtLeast(480f)
                            listState.animateScrollBy(direction * h * 0.85f)
                        }
                    }
                    true
                }
            }
            onDispose { volumeDispatcher.handler = null }
        }

        // 当前可读进度（段落索引, 像素偏移, 百分比）—— 仅在位置恢复与重分页锚定完成后上报，防止初帧覆写
        val currentProgress by remember(chapter, readingPrefs.pageMode, pages) {
            derivedStateOf {
                if (chapter == null || chapter.blocks.isEmpty()) {
                    Triple(0, 0, 0f)
                } else if (readingPrefs.pageMode == PageMode.PAGED) {
                    val p = pagerState.currentPage
                    val total = pagerState.pageCount.coerceAtLeast(1)
                    val firstPara = pages.getOrNull(p)?.blocks?.firstOrNull()?.index
                        ?: chapter.blocks.last().index
                    Triple(firstPara, 0, ((p + 1).toFloat() / total).coerceIn(0f, 1f))
                } else {
                    val firstIdx = listState.firstVisibleItemIndex.coerceIn(0, chapter.blocks.lastIndex)
                    val offset = listState.firstVisibleItemScrollOffset.coerceAtLeast(0)
                    val blockIdx = chapter.blocks.getOrNull(firstIdx)?.index ?: 0
                    val total = chapter.blocks.size.coerceAtLeast(1)
                    Triple(blockIdx, offset, ((firstIdx + 1).toFloat() / total).coerceIn(0f, 1f))
                }
            }
        }

        val isPositionSynced = !uiState.isLoading &&
            uiState.restoreToken != 0L &&
            restoredToken == uiState.restoreToken &&
            syncedPageMode == readingPrefs.pageMode &&
            (readingPrefs.pageMode != PageMode.PAGED || syncedPagesRef === pages)

        LaunchedEffect(currentProgress, isPositionSynced) {
            if (isPositionSynced) {
                anchorBlockIndex = currentProgress.first
                anchorScrollOffset = currentProgress.second
                isOnFooterPage = readingPrefs.pageMode == PageMode.PAGED && pagerState.currentPage >= pages.size
                vm.reportScrollProgress(currentProgress.first, currentProgress.second, currentProgress.third)
            }
        }

        val latestAnchorBlock by rememberUpdatedState(anchorBlockIndex)
        val latestAnchorOffset by rememberUpdatedState(anchorScrollOffset)
        val latestRestored by rememberUpdatedState(!uiState.isLoading && uiState.restoreToken != 0L && restoredToken == uiState.restoreToken)
        DisposableEffect(chapter?.chapterIndex) {
            val chIdx = chapter?.chapterIndex
            onDispose {
                if (chIdx != null && latestRestored) {
                    vm.flushProgress(chIdx, latestAnchorBlock, latestAnchorOffset)
                }
            }
        }

        // 左右翻页模式统一点击区域分发：左 28% 上一页/章 · 右 28% 下一页/章 · 中 44% 展开原文/缩放图/呼出控制板
        val latestHandlePagedTap by rememberUpdatedState(
            newValue = { globalX: Float, tappedText: ContentBlock.Text?, tappedImage: ContentBlock.Image? ->
                val ch = chapter
                if (ch != null) {
                    when {
                        globalX < containerWidthPx * 0.28f -> {
                            scope.launch {
                                if (pagerState.currentPage > 0) {
                                    pagerState.animateScrollToPage(pagerState.currentPage - 1)
                                } else if (ch.hasPrev) {
                                    vm.openChapter(ch.chapterIndex - 1)
                                }
                            }
                        }
                        globalX > containerWidthPx * 0.72f -> {
                            scope.launch {
                                if (pagerState.currentPage < pagerState.pageCount - 1) {
                                    pagerState.animateScrollToPage(pagerState.currentPage + 1)
                                } else if (ch.hasNext) {
                                    vm.openChapter(ch.chapterIndex + 1)
                                }
                            }
                        }
                        else -> {
                            when {
                                tappedImage != null -> zoomedImage = tappedImage
                                tappedText != null &&
                                    readingPrefs.displayMode == DisplayMode.TRANSLATED &&
                                    !tappedText.translation.isNullOrBlank() &&
                                    tappedText.kind == TextKind.BODY -> {
                                    vm.toggleOriginalExpanded(tappedText.index)
                                }
                                else -> showControls = !showControls
                            }
                        }
                    }
                }
            },
        )

        Crossfade(
            targetState = uiState.isLoading || chapter == null,
            animationSpec = tween(220),
            label = "readerContentCrossfade",
        ) { loading ->
            if (loading || chapter == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = palette.accent)
                }
            } else {
                // 正文阅读区
                if (readingPrefs.pageMode == PageMode.SCROLL) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 22.dp,
                        end = 22.dp,
                        top = 28.dp,
                        bottom = 54.dp + navBottomPad,
                    ),
                    verticalArrangement = Arrangement.spacedBy(readingPrefs.paragraphSpacingDp.dp),
                ) {
                    items(chapter.blocks, key = { "${chapter.chapterIndex}:${it.index}" }) { block ->
                        ReaderBlockItem(
                            block = block,
                            readingPrefs = readingPrefs,
                            previewText = uiState.previewMap[block.index],
                            isOriginalExpanded = block.index in uiState.expandedOriginalIndices,
                            isPagedMode = false,
                            onTapText = { textBlock ->
                                if (readingPrefs.displayMode == DisplayMode.TRANSLATED &&
                                    !textBlock.translation.isNullOrBlank() &&
                                    textBlock.kind == TextKind.BODY
                                ) {
                                    vm.toggleOriginalExpanded(textBlock.index)
                                } else {
                                    showControls = !showControls
                                }
                            },
                            onLongPressText = { actionTargetBlock = it },
                            onTapImage = { zoomedImage = it },
                        )
                    }

                    item(key = "chapter_footer") {
                        ChapterFooterSection(
                            chapter = chapter,
                            onChoiceClick = { choice -> vm.openChoice(choice) },
                            onPrev = { if (chapter.hasPrev) vm.openChapter(chapter.chapterIndex - 1) },
                            onCatalog = { onOpenDetail(bookId) },
                            onNext = { if (chapter.hasNext) vm.openChapter(chapter.chapterIndex + 1) },
                        )
                    }
                }
            } else {
                // 左右点击或滑动翻页模式（全屏空白区 + 段落内容区均走统一左28%/中44%/右28%分发，零冲突）
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTapGestures { offset ->
                                latestHandlePagedTap(offset.x, null, null)
                            }
                        },
                ) { pageIdx ->
                    if (pageIdx < pages.size) {
                        val page = pages[pageIdx]
                        val hasExpandedOriginal = page.blocks.any { it.index in uiState.expandedOriginalIndices }
                        val pageColumnModifier = Modifier
                            .fillMaxSize()
                            .then(
                                if (page.needsVerticalScroll || hasExpandedOriginal) {
                                    Modifier.verticalScroll(rememberScrollState())
                                } else {
                                    Modifier
                                },
                            )
                            .padding(
                                start = 22.dp,
                                end = 22.dp,
                                top = 28.dp,
                                bottom = 44.dp + navBottomPad,
                            )

                        Column(
                            modifier = pageColumnModifier,
                            verticalArrangement = Arrangement.spacedBy(readingPrefs.paragraphSpacingDp.dp),
                        ) {
                            page.blocks.forEach { block ->
                                ReaderBlockItem(
                                    block = block,
                                    readingPrefs = readingPrefs,
                                    previewText = uiState.previewMap[block.index],
                                    isOriginalExpanded = block.index in uiState.expandedOriginalIndices,
                                    isPagedMode = true,
                                    onPagedTapAt = { globalX ->
                                        latestHandlePagedTap(
                                            globalX,
                                            block as? ContentBlock.Text,
                                            block as? ContentBlock.Image,
                                        )
                                    },
                                    onTapText = { textBlock ->
                                        if (readingPrefs.displayMode == DisplayMode.TRANSLATED &&
                                            !textBlock.translation.isNullOrBlank() &&
                                            textBlock.kind == TextKind.BODY
                                        ) {
                                            vm.toggleOriginalExpanded(textBlock.index)
                                        } else {
                                            showControls = !showControls
                                        }
                                    },
                                    onLongPressText = { actionTargetBlock = it },
                                    onTapImage = { zoomedImage = it },
                                )
                            }
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            ChapterFooterSection(
                                chapter = chapter,
                                onChoiceClick = { choice -> vm.openChoice(choice) },
                                onPrev = { if (chapter.hasPrev) vm.openChapter(chapter.chapterIndex - 1) },
                                onCatalog = { onOpenDetail(bookId) },
                                onNext = { if (chapter.hasNext) vm.openChapter(chapter.chapterIndex + 1) },
                            )
                        }
                    }
                }
            }
        }
        }

        if (!uiState.isLoading && chapter != null) {
            ReaderStatusChromeOverlays(
                chapter = chapter,
                uiState = uiState,
                progressFraction = currentProgress.third,
                clockText = clockText,
                batteryPct = batteryPct,
                navBottomPad = navBottomPad,
                onSkipPreRead = { vm.skipPreReadAndTranslate() },
                onToggleControls = { showControls = !showControls },
            )
        }

        // 点击呼出的顶部 & 底部沉浸控制面板
        AnimatedVisibility(
            visible = showControls && chapter != null,
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.22f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { showControls = false },
            )
        }

        ReaderTopControlBar(
            visible = showControls && chapter != null,
            chapterTitle = chapter?.displayTitle ?: "",
            bookTitle = uiState.book?.displayTitle ?: "",
            isTranslating = uiState.isTranslating,
            showAddToShelf = uiState.book?.inShelf == false,
            onBack = onBack,
            onToggleTranslate = { vm.toggleTranslate(currentProgress.first) },
            onAddToShelf = { vm.addBookToShelf() },
            onOpenGlossary = { showControls = false; vm.onNavigateToGlossary(); onOpenGlossary(bookId) },
            onOpenCatalog = { showControls = false; onOpenDetail(bookId) },
        )

        // 底部设置控制板
        AnimatedVisibility(
            visible = showControls && chapter != null,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            ReaderControlSheet(
                chapter = chapter!!,
                readingPrefs = readingPrefs,
                progressFraction = currentProgress.third,
                isTranslating = uiState.isTranslating,
                isPreReading = uiState.isPreReading,
                preReadEnabled = settings.translation.preReadIdiomsBeforeTranslate,
                isRepairingSite = uiState.isRepairingSite,
                doneCount = uiState.doneCount,
                totalCount = uiState.totalCount,
                onSeekProgress = { targetFraction ->
                    scope.launch {
                        if (readingPrefs.pageMode == PageMode.PAGED) {
                            val targetPage = ((pagerState.pageCount - 1) * targetFraction).toInt()
                                .coerceIn(0, (pagerState.pageCount - 1).coerceAtLeast(0))
                            isOnFooterPage = targetPage >= pages.size
                            pages.getOrNull(targetPage)?.blocks?.firstOrNull()?.index?.let {
                                anchorBlockIndex = it
                            }
                            pagerState.scrollToPage(targetPage)
                        } else {
                            val targetItem = ((chapter.blocks.size - 1) * targetFraction).toInt()
                                .coerceIn(0, (chapter.blocks.size - 1).coerceAtLeast(0))
                            chapter.blocks.getOrNull(targetItem)?.index?.let {
                                anchorBlockIndex = it
                            }
                            anchorScrollOffset = 0
                            listState.scrollToItem(targetItem, 0)
                        }
                    }
                },
                onUpdateReading = { transform ->
                    scope.launch {
                        AppContainer.settings.update { it.copy(reading = transform(it.reading)) }
                    }
                },
                onPickCustomFont = { fontPickerLauncher.launch(arrayOf("*/*")) },
                onPrevChapter = {
                    if (chapter.hasPrev) {
                        showControls = false
                        vm.openChapter(chapter.chapterIndex - 1)
                    }
                },
                onNextChapter = {
                    if (chapter.hasNext) {
                        showControls = false
                        vm.openChapter(chapter.chapterIndex + 1)
                    }
                },
                onToggleTranslate = { vm.toggleTranslate(currentProgress.first) },
                onTriggerPreRead = {
                    showControls = false
                    vm.triggerManualPreRead(currentProgress.first)
                },
                onTogglePreReadPref = { enabled ->
                    scope.launch {
                        AppContainer.settings.update {
                            it.copy(translation = it.translation.copy(preReadIdiomsBeforeTranslate = enabled))
                        }
                    }
                },
                onAiRepair = { showControls = false; vm.repairChapterWithAi() },
                onRefetchChapter = { showControls = false; vm.refetchCurrentChapter() },
                onResetSiteRule = { showControls = false; vm.resetSiteRuleAndRefetch() },
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 32.dp),
        )
    }

    ReaderModalHosts(
        context = context,
        vm = vm,
        uiState = uiState,
        scope = scope,
        snackbarHostState = snackbarHostState,
        actionTargetBlock = actionTargetBlock,
        onSetActionTarget = { actionTargetBlock = it },
        editingBlock = editingBlock,
        onSetEditingBlock = { editingBlock = it },
        renamingBlock = renamingBlock,
        onSetRenamingBlock = { renamingBlock = it },
        zoomedImage = zoomedImage,
        onSetZoomedImage = { zoomedImage = it },
    )
}
