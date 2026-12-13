package com.yiyue.reader.ui.reader

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface as AndroidTypeface
import android.net.Uri
import android.os.BatteryManager
import android.provider.OpenableColumns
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
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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
import coil.compose.AsyncImage
import com.yiyue.reader.domain.contract.AppContainer
import com.yiyue.reader.domain.model.AppSettings
import com.yiyue.reader.domain.model.ChapterContent
import com.yiyue.reader.domain.model.ChoiceLink
import com.yiyue.reader.domain.model.ContentBlock
import com.yiyue.reader.domain.model.DisplayMode
import com.yiyue.reader.domain.model.PageMode
import com.yiyue.reader.domain.model.ReaderFont
import com.yiyue.reader.domain.model.ReadingPrefs
import com.yiyue.reader.domain.model.TextKind
import com.yiyue.reader.ui.theme.ChineseTypesetter
import com.yiyue.reader.ui.theme.LocalReaderFontFamily
import com.yiyue.reader.ui.theme.LocalYiYuePalette
import com.yiyue.reader.ui.theme.YiYueIcons
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
            // 翻译进行中：只在最顶边走一条极细的流光进度线，绝不弹窗打断
            if (uiState.isTranslating) {
                val frac = (uiState.doneCount.toFloat() / uiState.totalCount.coerceAtLeast(1)).coerceIn(0.06f, 1f)
                LinearProgressIndicator(
                    progress = { frac },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .align(Alignment.TopCenter),
                    color = palette.accent,
                    trackColor = Color.Transparent,
                )
            }

            // 第一步（开翻前预读提取）：顶部轻量状态胶囊，随时可点「跳过直翻」不阻塞阅读
            if (uiState.isPreReading) {
                val topPad = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
                Surface(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = topPad + 10.dp, start = 16.dp, end = 16.dp),
                    shape = RoundedCornerShape(24.dp),
                    color = palette.surface.copy(alpha = 0.96f),
                    shadowElevation = 6.dp,
                ) {
                    Row(
                        modifier = Modifier.padding(start = 14.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = palette.accent,
                        )
                        Text(
                            text = "AI 正在预读本章专业术语与设定…",
                            fontSize = 12.sp,
                            color = palette.textPrimary,
                        )
                        TextButton(
                            onClick = { vm.skipPreReadAndTranslate() },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        ) {
                            Text("跳过直翻", fontSize = 12.sp, color = palette.accent)
                        }
                    }
                }
            }

            // 屏幕最底端一行极细小字：章节名 · 进度% · 时间 · 电量（点击亦可呼出控制面板）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { showControls = !showControls }
                    .padding(horizontal = 20.dp, vertical = 6.dp)
                    .padding(bottom = navBottomPad),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = chapter.displayTitle,
                    fontSize = 11.sp,
                    color = palette.textSecondary.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    text = "${(currentProgress.third * 100).toInt()}% · $clockText · ${batteryPct}%",
                    fontSize = 11.sp,
                    color = palette.textSecondary.copy(alpha = 0.72f),
                    maxLines = 1,
                )
            }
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

        // 顶栏
        AnimatedVisibility(
            visible = showControls && chapter != null,
            enter = slideInVertically { -it } + fadeIn(),
            exit = slideOutVertically { -it } + fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            val statusPad = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
            Surface(
                color = palette.surface.copy(alpha = 0.97f),
                shadowElevation = 6.dp,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = statusPad + 6.dp, bottom = 8.dp, start = 6.dp, end = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回", tint = palette.textPrimary)
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = chapter?.displayTitle ?: "",
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = uiState.book?.displayTitle ?: "",
                            fontSize = 11.5.sp,
                            color = palette.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = { vm.toggleTranslate(currentProgress.first) }) {
                        Icon(
                            imageVector = if (uiState.isTranslating) YiYueIcons.Pause else YiYueIcons.Translate,
                            contentDescription = if (uiState.isTranslating) "暂停翻译" else "翻译本章",
                            tint = palette.accent,
                        )
                    }
                    if (uiState.book?.inShelf == false) {
                        IconButton(onClick = { vm.addBookToShelf() }) {
                            Icon(YiYueIcons.BookmarkAdd, "收入书架", tint = palette.accent)
                        }
                    }
                    IconButton(onClick = { showControls = false; vm.onNavigateToGlossary(); onOpenGlossary(bookId) }) {
                        Icon(YiYueIcons.Book, "世界观与词典", tint = palette.textPrimary)
                    }
                    IconButton(onClick = { showControls = false; onOpenDetail(bookId) }) {
                        Icon(Icons.AutoMirrored.Rounded.List, "章节目录", tint = palette.textPrimary)
                    }
                }
            }
        }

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

    // 长按段落底部操作表
    actionTargetBlock?.let { block ->
        ParagraphActionSheet(
            block = block,
            onDismiss = { actionTargetBlock = null },
            onRetranslate = {
                actionTargetBlock = null
                vm.retranslateSingle(block.index, forceBackup = false)
            },
            onRetranslateBackup = {
                actionTargetBlock = null
                vm.retranslateSingle(block.index, forceBackup = true)
            },
            onEdit = {
                editingBlock = block
                actionTargetBlock = null
            },
            onRename = {
                renamingBlock = block
                actionTargetBlock = null
            },
            onCopy = {
                val txt = buildString {
                    if (!block.translation.isNullOrBlank()) appendLine(block.translation)
                    append(block.original)
                }
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.setPrimaryClip(ClipData.newPlainText("yiyue", txt))
                actionTargetBlock = null
                scope.launch { snackbarHostState.showSnackbar("已复制到剪贴板") }
            },
        )
    }

    // 手动微调译文弹窗
    editingBlock?.let { block ->
        EditTranslationDialog(
            block = block,
            onSave = { editedText ->
                vm.saveManualEdit(block.index, editedText)
                editingBlock = null
            },
            onDismiss = { editingBlock = null },
        )
    }

    // 全书统一修改角色译名弹窗（支持安全预览、旧译名自动带出/手填、例句核对与一键撤销）
    renamingBlock?.let { block ->
        SafeRenameAcrossBookDialog(
            block = block,
            glossaryEntries = uiState.glossaryEntries,
            onPreviewRename = { orig, oldZh, newZh ->
                vm.previewRename(
                    original = orig,
                    oldTranslation = oldZh,
                    newTranslation = newZh,
                )
            },
            onConfirmRename = { orig, oldZh, newZh ->
                renamingBlock = null
                vm.applySafeRename(
                    original = orig,
                    oldTranslation = oldZh,
                    newTranslation = newZh,
                ) { result ->
                    scope.launch {
                        val summary = buildString {
                            append("已将「$orig」统一为「$newZh」")
                            if (result.totalReplaced > 0) {
                                append("（同步 ${result.totalReplaced} 处")
                                if (result.skippedNonOriginalCount > 0) {
                                    append("，跳过 ${result.skippedNonOriginalCount} 处无关段")
                                }
                                append("）")
                            } else {
                                append("（已记入本书词典）")
                            }
                        }
                        val undoId = result.undoId
                        if (!undoId.isNullOrBlank() && result.totalReplaced > 0) {
                            val action = snackbarHostState.showSnackbar(
                                message = summary,
                                actionLabel = "撤销",
                                duration = SnackbarDuration.Long,
                            )
                            if (action == SnackbarResult.ActionPerformed) {
                                vm.undoRename(undoId) { restored ->
                                    scope.launch {
                                        snackbarHostState.showSnackbar("已撤销本次统一改名（恢复 $restored 处）")
                                    }
                                }
                            }
                        } else {
                            snackbarHostState.showSnackbar(summary)
                        }
                    }
                }
            },
            onDismiss = { renamingBlock = null },
        )
    }

    // 插画点击全屏缩放查看
    zoomedImage?.let { img ->
        ZoomedImageDialog(
            image = img,
            onDismiss = { zoomedImage = null },
        )
    }

    // 新章开翻前「第一步：专业术语/俚语双关与世界观生长增量」审校确认弹窗
    uiState.preReadResult?.let { preResult ->
        PreReadConfirmDialog(
            result = preResult,
            hasExistingWorldview = !uiState.book?.worldviewNote.isNullOrBlank(),
            onConfirm = { bookTerms, chapterTerms, applyDelta, editedDelta ->
                vm.confirmPreRead(
                    bookGlossaryTerms = bookTerms,
                    chapterOnlyTerms = chapterTerms,
                    applyWorldviewDelta = applyDelta,
                    editedWorldviewDelta = editedDelta,
                )
            },
            onSkip = { vm.skipPreReadAndTranslate() },
            onDismiss = { vm.dismissPreReadDialog() },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReaderBlockItem(
    block: ContentBlock,
    readingPrefs: ReadingPrefs,
    previewText: String?,
    isOriginalExpanded: Boolean,
    isPagedMode: Boolean = false,
    onPagedTapAt: ((globalX: Float) -> Unit)? = null,
    onTapText: (ContentBlock.Text) -> Unit,
    onLongPressText: (ContentBlock.Text) -> Unit,
    onTapImage: (ContentBlock.Image) -> Unit,
) {
    val palette = LocalYiYuePalette.current
    val fontFamily = LocalReaderFontFamily.current
    val latestBlock by rememberUpdatedState(block)
    val latestOnPagedTapAt by rememberUpdatedState(onPagedTapAt)
    val latestOnLongPressText by rememberUpdatedState(onLongPressText)

    when (block) {
        is ContentBlock.Image -> {
            var imgLeftPx by remember { mutableFloatStateOf(0f) }
            val imageTapModifier = if (isPagedMode && onPagedTapAt != null) {
                Modifier
                    .onGloballyPositioned { coords -> imgLeftPx = coords.positionInRoot().x }
                    .pointerInput(isPagedMode) {
                        detectTapGestures(
                            onTap = { localOffset ->
                                latestOnPagedTapAt?.invoke(imgLeftPx + localOffset.x)
                            },
                        )
                    }
            } else {
                Modifier.clickable { onTapImage(block) }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                AsyncImage(
                    model = block.url,
                    contentDescription = block.caption,
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .then(imageTapModifier),
                )
                if (!block.caption.isNullOrBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = block.caption,
                        fontSize = 12.sp,
                        color = palette.textSecondary,
                    )
                }
            }
        }

        is ContentBlock.Text -> {
            if (block.kind == TextKind.DIVIDER) {
                var divLeftPx by remember { mutableFloatStateOf(0f) }
                val dividerTapModifier = if (isPagedMode && onPagedTapAt != null) {
                    Modifier
                        .onGloballyPositioned { coords -> divLeftPx = coords.positionInRoot().x }
                        .pointerInput(isPagedMode) {
                            detectTapGestures(
                                onTap = { localOffset ->
                                    latestOnPagedTapAt?.invoke(divLeftPx + localOffset.x)
                                },
                            )
                        }
                } else {
                    Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { onTapText(block) }
                }
                Text(
                    text = "✦   ✦   ✦",
                    fontSize = 14.sp,
                    color = palette.textSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 10.dp)
                        .then(dividerTapModifier),
                )
                return
            }

            val isHeading = block.kind == TextKind.HEADING
            val effectiveTranslation = block.translation ?: previewText
            val isPreview = block.translation == null && previewText != null
            val fontSize = if (isHeading) (readingPrefs.fontSizeSp + 3f).sp else readingPrefs.fontSizeSp.sp
            val lineHeight = if (isHeading) ((readingPrefs.fontSizeSp + 3f) * 1.45f).sp else (readingPrefs.fontSizeSp * readingPrefs.lineHeight).sp

            val formattedZh = remember(
                effectiveTranslation,
                readingPrefs.indentFirstLine,
                readingPrefs.smartPunctuation,
                isHeading,
            ) {
                effectiveTranslation?.let {
                    ChineseTypesetter.format(
                        text = it,
                        indentFirstLine = readingPrefs.indentFirstLine,
                        smartPunctuation = readingPrefs.smartPunctuation,
                        isBody = !isHeading,
                    )
                }
            }

            var itemLeftPx by remember { mutableFloatStateOf(0f) }
            val blockGestureModifier = if (isPagedMode && onPagedTapAt != null) {
                Modifier
                    .onGloballyPositioned { coords -> itemLeftPx = coords.positionInRoot().x }
                    .pointerInput(isPagedMode) {
                        detectTapGestures(
                            onLongPress = {
                                (latestBlock as? ContentBlock.Text)?.let { latestOnLongPressText(it) }
                            },
                            onTap = { localOffset ->
                                latestOnPagedTapAt?.invoke(itemLeftPx + localOffset.x)
                            },
                        )
                    }
            } else {
                Modifier.combinedClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = { onTapText(block) },
                    onLongClick = { onLongPressText(block) },
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(blockGestureModifier),
            ) {
                when (readingPrefs.displayMode) {
                    DisplayMode.ORIGINAL -> {
                        Text(
                            text = block.original,
                            fontFamily = fontFamily,
                            fontSize = fontSize,
                            lineHeight = lineHeight,
                            fontWeight = if (isHeading) FontWeight.Bold else FontWeight.Normal,
                            textAlign = if (isHeading) TextAlign.Center else TextAlign.Start,
                            color = palette.textPrimary,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    DisplayMode.TRANSLATED -> {
                        if (formattedZh != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Bottom,
                            ) {
                                Text(
                                    text = formattedZh,
                                    fontFamily = fontFamily,
                                    fontSize = fontSize,
                                    lineHeight = lineHeight,
                                    fontWeight = if (isHeading) FontWeight.Bold else FontWeight.Normal,
                                    textAlign = if (isHeading) TextAlign.Center else TextAlign.Start,
                                    color = palette.textPrimary,
                                    modifier = Modifier
                                        .weight(1f)
                                        .alpha(if (isPreview) 0.78f else 1f),
                                )
                                if (block.viaBackup) {
                                    Box(
                                        modifier = Modifier
                                            .padding(start = 4.dp, bottom = 6.dp)
                                            .size(5.dp)
                                            .clip(CircleShape)
                                            .background(palette.quoteBar.copy(alpha = 0.75f)),
                                    )
                                }
                            }
                            // 「纯净中文 + 点按查原文」：轻点译文在下方柔和展开外文原句
                            AnimatedVisibility(visible = isOriginalExpanded) {
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 6.dp),
                                    shape = RoundedCornerShape(8.dp),
                                    color = palette.surfaceVariant.copy(alpha = 0.65f),
                                ) {
                                    Text(
                                        text = block.original,
                                        fontSize = (readingPrefs.fontSizeSp - 2.5f).coerceAtLeast(12f).sp,
                                        lineHeight = ((readingPrefs.fontSizeSp - 2.5f).coerceAtLeast(12f) * 1.55f).sp,
                                        color = palette.textSecondary,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    )
                                }
                            }
                        } else {
                            // 未翻完时用浅色原文等高占位，避免译文出现后画面跳动
                            Text(
                                text = block.original,
                                fontFamily = fontFamily,
                                fontSize = fontSize,
                                lineHeight = lineHeight,
                                fontWeight = if (isHeading) FontWeight.Bold else FontWeight.Normal,
                                textAlign = if (isHeading) TextAlign.Center else TextAlign.Start,
                                color = palette.textSecondary.copy(alpha = 0.65f),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }

                    DisplayMode.BILINGUAL -> {
                        Text(
                            text = block.original,
                            fontFamily = fontFamily,
                            fontSize = (readingPrefs.fontSizeSp - 2f).coerceAtLeast(13f).sp,
                            lineHeight = ((readingPrefs.fontSizeSp - 2f).coerceAtLeast(13f) * 1.6f).sp,
                            fontWeight = if (isHeading) FontWeight.SemiBold else FontWeight.Normal,
                            textAlign = if (isHeading) TextAlign.Center else TextAlign.Start,
                            color = palette.textSecondary,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (formattedZh != null) {
                            Spacer(Modifier.height(6.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (!isHeading) {
                                    Box(
                                        modifier = Modifier
                                            .width(2.5.dp)
                                            .height(22.dp)
                                            .background(palette.quoteBar, RoundedCornerShape(2.dp)),
                                    )
                                    Spacer(Modifier.width(10.dp))
                                }
                                Text(
                                    text = formattedZh,
                                    fontFamily = fontFamily,
                                    fontSize = fontSize,
                                    lineHeight = lineHeight,
                                    fontWeight = if (isHeading) FontWeight.Bold else FontWeight.Normal,
                                    textAlign = if (isHeading) TextAlign.Center else TextAlign.Start,
                                    color = palette.textPrimary,
                                    modifier = Modifier
                                        .weight(1f)
                                        .alpha(if (isPreview) 0.78f else 1f),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChapterFooterSection(
    chapter: ChapterContent,
    onChoiceClick: (ChoiceLink) -> Unit,
    onPrev: () -> Unit,
    onCatalog: () -> Unit,
    onNext: () -> Unit,
) {
    val palette = LocalYiYuePalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 18.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        HorizontalDivider(color = palette.divider)

        if (chapter.choices.isNotEmpty()) {
            Text(
                text = "剧情分支选择",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.textSecondary,
            )
            chapter.choices.forEach { choice ->
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onChoiceClick(choice) },
                    shape = RoundedCornerShape(12.dp),
                    color = palette.surface,
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = "➤ ${choice.textZh ?: choice.text}",
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.textPrimary,
                        )
                        if (!choice.textZh.isNullOrBlank()) {
                            Spacer(Modifier.height(2.dp))
                            Text(choice.text, fontSize = 12.sp, color = palette.textSecondary)
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                onClick = onPrev,
                enabled = chapter.hasPrev,
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("上一章")
            }
            OutlinedButton(
                onClick = onCatalog,
                modifier = Modifier.weight(0.9f),
            ) {
                Text("目录")
            }
            Button(
                onClick = onNext,
                enabled = chapter.hasNext,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(
                    containerColor = palette.accent,
                    contentColor = palette.onAccent,
                ),
            ) {
                Text("下一章")
                Spacer(Modifier.width(4.dp))
                Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, modifier = Modifier.size(16.dp))
            }
        }
    }
}

private val clockFormatterThreadLocal = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
}

private fun formatClock(): String =
    (clockFormatterThreadLocal.get() ?: SimpleDateFormat("HH:mm", Locale.getDefault())).format(Date())

private fun readBatteryPercent(context: Context): Int {
    val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager ?: return 100
    val lvl = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    return if (lvl in 1..100) lvl else 100
}

private const val MAX_CUSTOM_FONT_BYTES = 60L * 1024L * 1024L

private fun hasValidFontMagicHeader(header: ByteArray): Boolean {
    if (header.size < 4) return false
    val isTtf = header[0] == 0x00.toByte() && header[1] == 0x01.toByte() && header[2] == 0x00.toByte() && header[3] == 0x00.toByte()
    val isOtf = header[0] == 'O'.code.toByte() && header[1] == 'T'.code.toByte() && header[2] == 'T'.code.toByte() && header[3] == 'O'.code.toByte()
    val isTrue = header[0] == 't'.code.toByte() && header[1] == 'r'.code.toByte() && header[2] == 'u'.code.toByte() && header[3] == 'e'.code.toByte()
    val isTtc = header[0] == 't'.code.toByte() && header[1] == 't'.code.toByte() && header[2] == 'c'.code.toByte() && header[3] == 'f'.code.toByte()
    return isTtf || isOtf || isTrue || isTtc
}

private suspend fun copyFontToPrivateDir(context: Context, uri: Uri): Pair<String, String>? = withContext(Dispatchers.IO) {
    var tempFile: File? = null
    try {
        val fontsDir = File(context.filesDir, "fonts").apply { mkdirs() }
        var displayName = "自定义字体.ttf"
        var declaredSize = -1L
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIdx >= 0) {
                    displayName = cursor.getString(nameIdx)?.takeIf { it.isNotBlank() } ?: displayName
                }
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                    declaredSize = cursor.getLong(sizeIdx)
                }
            }
        }
        if (declaredSize > MAX_CUSTOM_FONT_BYTES) return@withContext null

        val safeName = displayName.replace(Regex("""[^A-Za-z0-9._\-\u4e00-\u9fa5]"""), "_")
        val staged = File(fontsDir, "staging_${System.currentTimeMillis()}_$safeName")
        tempFile = staged

        var totalBytes = 0L
        var exceededLimit = false
        val opened = context.contentResolver.openInputStream(uri)?.use { input ->
            staged.outputStream().use { output ->
                val buffer = ByteArray(8192)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    totalBytes += read
                    if (totalBytes > MAX_CUSTOM_FONT_BYTES) {
                        exceededLimit = true
                        break
                    }
                    output.write(buffer, 0, read)
                }
            }
            true
        } ?: false

        if (!opened || exceededLimit || totalBytes < 4L || totalBytes > MAX_CUSTOM_FONT_BYTES) {
            staged.delete()
            return@withContext null
        }

        val header = ByteArray(4)
        val headerRead = staged.inputStream().use { it.read(header) }
        if (headerRead < 4 || !hasValidFontMagicHeader(header)) {
            staged.delete()
            return@withContext null
        }

        val validated = runCatching { AndroidTypeface.createFromFile(staged) }.getOrNull()
        if (validated == null) {
            staged.delete()
            return@withContext null
        }

        val dest = File(fontsDir, "${System.currentTimeMillis()}_$safeName")
        val finalFile = if (staged.renameTo(dest)) dest else staged
        finalFile.absolutePath to displayName.substringBeforeLast('.')
    } catch (ce: CancellationException) {
        tempFile?.delete()
        throw ce
    } catch (_: Throwable) {
        tempFile?.delete()
        null
    }
}
