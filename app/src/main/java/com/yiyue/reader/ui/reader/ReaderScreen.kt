package com.yiyue.reader.ui.reader

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Typeface as AndroidTypeface
import android.net.Uri
import android.os.BatteryManager
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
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
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Book
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FontDownload
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.yiyue.reader.domain.contract.AppContainer
import com.yiyue.reader.domain.model.AppSettings
import com.yiyue.reader.domain.model.ChapterContent
import com.yiyue.reader.domain.model.ChapterPreReadResult
import com.yiyue.reader.domain.model.ChoiceLink
import com.yiyue.reader.domain.model.ContentBlock
import com.yiyue.reader.domain.model.DisplayMode
import com.yiyue.reader.domain.model.GlossaryEntry
import com.yiyue.reader.domain.model.PageMode
import com.yiyue.reader.domain.model.PreReadTermCandidate
import com.yiyue.reader.domain.model.ReaderFont
import com.yiyue.reader.domain.model.ReaderThemeMode
import com.yiyue.reader.domain.model.ReadingPrefs
import com.yiyue.reader.domain.model.RenamePreview
import com.yiyue.reader.domain.model.TextKind
import com.yiyue.reader.ui.theme.ChineseTypesetter
import com.yiyue.reader.ui.theme.LocalReaderFontFamily
import com.yiyue.reader.ui.theme.LocalYiYuePalette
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(
    bookId: String,
    initialChapterIndex: Int,
    onBack: () -> Unit,
    onOpenDetail: (String) -> Unit,
    onOpenGlossary: (String) -> Unit,
) {
    val vm: ReaderViewModel = viewModel(
        key = bookId,
        factory = ReaderViewModel.Factory(bookId, initialChapterIndex),
    )
    val uiState by vm.uiState.collectAsState()
    val settings by AppContainer.settings.settings.collectAsState(initial = AppSettings())
    val readingPrefs = settings.reading

    val palette = LocalYiYuePalette.current
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val snackbarHostState = remember { SnackbarHostState() }
    val volumeDispatcher = LocalVolumeKeyDispatcher.current

    var showControls by remember { mutableStateOf(false) }
    var actionTargetBlock by remember { mutableStateOf<ContentBlock.Text?>(null) }
    var editingBlock by remember { mutableStateOf<ContentBlock.Text?>(null) }
    var renamingBlock by remember { mutableStateOf<ContentBlock.Text?>(null) }
    var zoomedImage by remember { mutableStateOf<ContentBlock.Image?>(null) }

    val listState = rememberLazyListState()
    val chapter = uiState.chapter

    // 当从目录页切换到同一本书的另一章节时，自动跳转至对应新章节
    var handledInitialChapter by remember(bookId) { mutableStateOf(initialChapterIndex) }
    LaunchedEffect(bookId, initialChapterIndex) {
        if (initialChapterIndex != handledInitialChapter) {
            handledInitialChapter = initialChapterIndex
            if (initialChapterIndex >= 0) {
                vm.openChapter(initialChapterIndex)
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

        if (uiState.isLoading || chapter == null) {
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
                            text = "AI 正在预读本章黑话俚语与设定…",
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
                            imageVector = if (uiState.isTranslating) Icons.Rounded.Pause else Icons.Rounded.Translate,
                            contentDescription = if (uiState.isTranslating) "暂停翻译" else "翻译本章",
                            tint = palette.accent,
                        )
                    }
                    if (uiState.book?.inShelf == false) {
                        IconButton(onClick = { vm.addBookToShelf() }) {
                            Icon(Icons.Rounded.BookmarkAdd, "收入书架", tint = palette.accent)
                        }
                    }
                    IconButton(onClick = { showControls = false; onOpenGlossary(bookId) }) {
                        Icon(Icons.Rounded.Book, "角色词典", tint = palette.textPrimary)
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
        ModalBottomSheet(
            onDismissRequest = { actionTargetBlock = null },
            containerColor = palette.surface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 24.dp),
            ) {
                Text(
                    text = "段落操作",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                )
                if (!block.translatedBy.isNullOrBlank()) {
                    Text(
                        text = buildString {
                            append("当前模型：${block.translatedBy}")
                            if (block.viaBackup) append("（由备用兜底接口补译）")
                            if (block.manuallyEdited) append(" · 已手动微调")
                        },
                        fontSize = 12.sp,
                        color = palette.textSecondary,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp),
                    )
                }
                Spacer(Modifier.height(6.dp))
                ListItem(
                    leadingContent = { Icon(Icons.Rounded.Refresh, null, tint = palette.accent) },
                    headlineContent = { Text("单独重翻这一段") },
                    supportingContent = { Text("不重新翻整章，仅刷新本段") },
                    modifier = Modifier.clickable {
                        actionTargetBlock = null
                        vm.retranslateSingle(block.index, forceBackup = false)
                    },
                )
                ListItem(
                    leadingContent = { Icon(Icons.Rounded.AutoAwesome, null, tint = palette.quoteBar) },
                    headlineContent = { Text("强制使用备用接口补翻此段") },
                    supportingContent = { Text("适合主力接口拒翻、漏细节或语句僵硬时") },
                    modifier = Modifier.clickable {
                        actionTargetBlock = null
                        vm.retranslateSingle(block.index, forceBackup = true)
                    },
                )
                ListItem(
                    leadingContent = { Icon(Icons.Rounded.Edit, null, tint = palette.textPrimary) },
                    headlineContent = { Text("手动微调这句译文") },
                    modifier = Modifier.clickable {
                        editingBlock = block
                        actionTargetBlock = null
                    },
                )
                ListItem(
                    leadingContent = { Icon(Icons.Rounded.MenuBook, null, tint = palette.textPrimary) },
                    headlineContent = { Text("修改角色/名词译名并全书统一") },
                    supportingContent = { Text("改完后自动记入本书词典并同步更新已译章节") },
                    modifier = Modifier.clickable {
                        renamingBlock = block
                        actionTargetBlock = null
                    },
                )
                ListItem(
                    leadingContent = { Icon(Icons.Rounded.ContentCopy, null, tint = palette.textSecondary) },
                    headlineContent = { Text("复制译文与原文") },
                    modifier = Modifier.clickable {
                        val txt = buildString {
                            if (!block.translation.isNullOrBlank()) appendLine(block.translation)
                            append(block.original)
                        }
                        clipboard.setText(AnnotatedString(txt))
                        actionTargetBlock = null
                        scope.launch { snackbarHostState.showSnackbar("已复制到剪贴板") }
                    },
                )
            }
        }
    }

    // 手动微调译文弹窗
    editingBlock?.let { block ->
        var text by remember(block) { mutableStateOf(block.translation ?: block.original) }
        AlertDialog(
            onDismissRequest = { editingBlock = null },
            title = { Text("微调本段译文") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = block.original,
                        fontSize = 12.5.sp,
                        color = palette.textSecondary,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        minLines = 3,
                        maxLines = 8,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.saveManualEdit(block.index, text.trim())
                    editingBlock = null
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { editingBlock = null }) { Text("取消") }
            },
        )
    }

    // 全书统一修改角色译名弹窗（支持安全预览、旧译名自动带出/手填、例句核对与一键撤销）
    renamingBlock?.let { block ->
        val candidates = remember(block.original, uiState.glossaryEntries) {
            extractTermCandidatesFromParagraph(block.original, uiState.glossaryEntries)
        }
        var originalTerm by remember(block) { mutableStateOf(candidates.firstOrNull()?.first ?: "") }
        var oldTranslation by remember(block) { mutableStateOf(candidates.firstOrNull()?.second ?: "") }
        var newTranslation by remember(block) { mutableStateOf("") }
        var isPreviewLoading by remember(block) { mutableStateOf(false) }
        var previewResult by remember(block) { mutableStateOf<RenamePreview?>(null) }
        var previewError by remember(block) { mutableStateOf<String?>(null) }

        val matchedGlossary = remember(originalTerm, uiState.glossaryEntries) {
            val clean = originalTerm.trim()
            if (clean.isEmpty()) null else uiState.glossaryEntries.firstOrNull { it.original.equals(clean, ignoreCase = true) }
        }

        AlertDialog(
            onDismissRequest = { renamingBlock = null },
            title = { Text("全书统一角色 / 名词译名") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "原文参考：${block.original.take(110)}",
                        fontSize = 12.sp,
                        color = palette.textSecondary,
                    )
                    if (!block.translation.isNullOrBlank()) {
                        Text(
                            text = "当前译文：${block.translation.take(110)}",
                            fontSize = 12.sp,
                            color = palette.textSecondary,
                        )
                    }
                    if (candidates.isNotEmpty()) {
                        Text(
                            text = "点选句中人名/名词快速填入：",
                            fontSize = 11.5.sp,
                            color = palette.accent,
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(candidates) { (orig, existingZh) ->
                                FilterChip(
                                    selected = originalTerm.equals(orig, ignoreCase = true),
                                    onClick = {
                                        originalTerm = orig
                                        oldTranslation = existingZh
                                        previewResult = null
                                        previewError = null
                                    },
                                    label = {
                                        Text(
                                            text = if (existingZh.isNotBlank()) "$orig → $existingZh" else orig,
                                            fontSize = 12.sp,
                                        )
                                    },
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = originalTerm,
                        onValueChange = {
                            originalTerm = it
                            val hit = uiState.glossaryEntries.firstOrNull { g -> g.original.equals(it.trim(), ignoreCase = true) }
                            if (hit != null) {
                                oldTranslation = hit.translation
                            }
                            previewResult = null
                            previewError = null
                        },
                        label = { Text("外文原名（例如 Kael）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = oldTranslation,
                        onValueChange = {
                            oldTranslation = it
                            previewResult = null
                            previewError = null
                        },
                        label = { Text("旧译名（当前译文中要替换的写法）") },
                        supportingText = {
                            Text(
                                text = if (matchedGlossary != null) {
                                    "已自动带出词典原译名「${matchedGlossary.translation}」，也可按需修改"
                                } else {
                                    "新候选词请填入本段当前译文里的旧称呼，以安全替换已译章节"
                                },
                                fontSize = 11.sp,
                            )
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = newTranslation,
                        onValueChange = {
                            newTranslation = it
                            previewResult = null
                            previewError = null
                        },
                        label = { Text("统一改成的中文译名") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    if (isPreviewLoading) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = palette.accent,
                            )
                            Text("正在扫描全书已译章节与安全匹配…", fontSize = 12.sp, color = palette.textSecondary)
                        }
                    }

                    previewError?.let { err ->
                        Text(text = err, fontSize = 12.sp, color = palette.quoteBar)
                    }

                    previewResult?.let { preview ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = palette.surfaceVariant.copy(alpha = 0.72f),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = buildString {
                                        append("预览结果：命中 ${preview.matchedBlockCount} 处正文段落")
                                        if (preview.matchedChapterTitleCount > 0) {
                                            append(" · ${preview.matchedChapterTitleCount} 个章节标题")
                                        }
                                        if (preview.worldviewMatched) {
                                            append(" · 世界观设定集")
                                        }
                                    },
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.textPrimary,
                                )
                                if (preview.skippedNonOriginalCount > 0) {
                                    Text(
                                        text = "已安全跳过 ${preview.skippedNonOriginalCount} 处原文不含「${preview.original}」的无关段落，防止误替",
                                        fontSize = 11.5.sp,
                                        color = palette.accent,
                                    )
                                }
                                if (preview.totalHits == 0) {
                                    Text(
                                        text = if (oldTranslation.isBlank() && preview.oldTranslation.isBlank()) {
                                            "未填写旧译名，确认后仅会存入本书词典；如需替换已译章节请先填写上方「旧译名」。"
                                        } else {
                                            "未在已译章节中命中需替换的段落（确认后仍会更新本书词典，后续新译自动生效）。"
                                        },
                                        fontSize = 11.5.sp,
                                        color = palette.textSecondary,
                                    )
                                }
                                if (preview.sampleSnippets.isNotEmpty()) {
                                    HorizontalDivider(color = palette.divider)
                                    Text(
                                        text = "替换前后例句预览：",
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = palette.textSecondary,
                                    )
                                    preview.sampleSnippets.take(3).forEach { snippet ->
                                        Text(
                                            text = "• $snippet",
                                            fontSize = 11.5.sp,
                                            lineHeight = 16.sp,
                                            color = palette.textPrimary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                val preview = previewResult
                if (preview == null) {
                    TextButton(
                        onClick = {
                            isPreviewLoading = true
                            previewError = null
                            scope.launch {
                                runCatching {
                                    vm.previewRename(
                                        original = originalTerm.trim(),
                                        oldTranslation = oldTranslation.trim().ifBlank { null },
                                        newTranslation = newTranslation.trim(),
                                    )
                                }.onSuccess { res ->
                                    previewResult = res
                                    if (oldTranslation.isBlank() && res.oldTranslation.isNotBlank()) {
                                        oldTranslation = res.oldTranslation
                                    }
                                }.onFailure { err ->
                                    previewError = "预览失败：${err.message ?: "未知错误"}"
                                }
                                isPreviewLoading = false
                            }
                        },
                        enabled = originalTerm.isNotBlank() && newTranslation.isNotBlank() && !isPreviewLoading,
                    ) { Text("预览并统一") }
                } else {
                    Button(
                        onClick = {
                            val orig = originalTerm.trim()
                            val oldZh = oldTranslation.trim().ifBlank { null }
                            val newZh = newTranslation.trim()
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
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.accent,
                            contentColor = palette.onAccent,
                        ),
                    ) {
                        Text(if (preview.totalHits > 0) "确认统一 (${preview.totalHits}处)" else "确认存入词典")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { renamingBlock = null }) { Text("取消") }
            },
        )
    }

    // 插画点击全屏缩放查看
    zoomedImage?.let { img ->
        var scale by remember { mutableFloatStateOf(1f) }
        var offset by remember { mutableStateOf(Offset.Zero) }
        val transformState = rememberTransformableState { zoomChange, offsetChange, _ ->
            scale = (scale * zoomChange).coerceIn(1f, 4f)
            offset = if (scale > 1f) offset + offsetChange else Offset.Zero
        }
        Dialog(
            onDismissRequest = { zoomedImage = null },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.94f))
                    .clickable { zoomedImage = null },
                contentAlignment = Alignment.Center,
            ) {
                AsyncImage(
                    model = img.url,
                    contentDescription = img.caption,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .transformable(transformState)
                        .graphicsLayer(
                            scaleX = scale,
                            scaleY = scale,
                            translationX = offset.x,
                            translationY = offset.y,
                        ),
                )
                IconButton(
                    onClick = { zoomedImage = null },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(16.dp)
                        .background(Color.Black.copy(alpha = 0.5f), CircleShape),
                ) {
                    Icon(Icons.Rounded.Close, "关闭图片", tint = Color.White)
                }
                img.caption?.let { cap ->
                    Text(
                        text = cap,
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 13.sp,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(20.dp),
                    )
                }
            }
        }
    }

    // 新章开翻前「第一步：黑话/俚语/双关语与世界观生长增量」审校确认弹窗
    uiState.preReadResult?.let { preResult ->
        PreReadConfirmDialog(
            result = preResult,
            hasExistingWorldview = !uiState.book?.worldviewNote.isNullOrBlank(),
            onConfirm = { selectedTerms, saveToBookGlossary, applyDelta, editedDelta ->
                vm.confirmPreRead(
                    selectedTerms = selectedTerms,
                    saveToBookGlossary = saveToBookGlossary,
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

@Composable
private fun ReaderControlSheet(
    chapter: ChapterContent,
    readingPrefs: ReadingPrefs,
    progressFraction: Float,
    isTranslating: Boolean,
    isPreReading: Boolean,
    preReadEnabled: Boolean,
    isRepairingSite: Boolean,
    doneCount: Int,
    totalCount: Int,
    onSeekProgress: (Float) -> Unit,
    onUpdateReading: ((ReadingPrefs) -> ReadingPrefs) -> Unit,
    onPickCustomFont: () -> Unit,
    onPrevChapter: () -> Unit,
    onNextChapter: () -> Unit,
    onToggleTranslate: () -> Unit,
    onTriggerPreRead: () -> Unit,
    onTogglePreReadPref: (Boolean) -> Unit,
    onAiRepair: () -> Unit,
    onRefetchChapter: () -> Unit,
    onResetSiteRule: () -> Unit,
) {
    val palette = LocalYiYuePalette.current
    val navPad = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Surface(
        color = palette.surface.copy(alpha = 0.98f),
        shadowElevation = 12.dp,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 14.dp)
                .padding(bottom = navPad),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 本章阅读进度快速拖动滑杆
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "进度 ${(progressFraction * 100).toInt()}%",
                    fontSize = 12.sp,
                    color = palette.textSecondary,
                    modifier = Modifier.width(64.dp),
                )
                Slider(
                    value = progressFraction.coerceIn(0f, 1f),
                    onValueChange = onSeekProgress,
                    valueRange = 0f..1f,
                    modifier = Modifier.weight(1f),
                )
            }

            // 章节切换与翻译动作
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = onPrevChapter,
                    enabled = chapter.hasPrev,
                    modifier = Modifier.weight(1f),
                ) { Text("上一章") }
                Button(
                    onClick = onToggleTranslate,
                    modifier = Modifier.weight(1.3f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.accent,
                        contentColor = palette.onAccent,
                    ),
                ) {
                    Text(if (isTranslating) "暂停 $doneCount/$totalCount" else "译/补译本章")
                }
                OutlinedButton(
                    onClick = onNextChapter,
                    enabled = chapter.hasNext,
                    modifier = Modifier.weight(1f),
                ) { Text("下一章") }
            }

            // 第一步语境预读快捷栏：手动预读本章黑话俚语/世界观增量 + 新章自动预读开关
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = onTriggerPreRead,
                    enabled = !isPreReading,
                    modifier = Modifier.weight(1.35f),
                ) {
                    Icon(Icons.Rounded.AutoAwesome, null, modifier = Modifier.size(15.dp), tint = palette.accent)
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = if (isPreReading) "预读提取中…" else "预读本章黑话与设定",
                        fontSize = 12.sp,
                        maxLines = 1,
                    )
                }
                FilterChip(
                    selected = preReadEnabled,
                    onClick = { onTogglePreReadPref(!preReadEnabled) },
                    label = { Text("新章自动预读", fontSize = 12.sp, maxLines = 1) },
                    modifier = Modifier.weight(1f),
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = palette.accent,
                        selectedLabelColor = palette.onAccent,
                    ),
                )
            }

            // 显示模式：纯净中文 / 上下双语 / 仅原文
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DisplayMode.entries.forEach { mode ->
                    FilterChip(
                        selected = readingPrefs.displayMode == mode,
                        onClick = { onUpdateReading { it.copy(displayMode = mode) } },
                        label = { Text(mode.label, fontSize = 12.5.sp) },
                        modifier = Modifier.weight(1f),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = palette.accent,
                            selectedLabelColor = palette.onAccent,
                        ),
                    )
                }
            }

            // 五套护眼主题
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ReaderThemeMode.entries.forEach { mode ->
                    val shortName = when (mode) {
                        ReaderThemeMode.AUTO -> "自动"
                        ReaderThemeMode.LIGHT -> "浅色"
                        ReaderThemeMode.SEPIA -> "羊皮纸"
                        ReaderThemeMode.DARK -> "深灰"
                        ReaderThemeMode.OLED -> "纯黑"
                    }
                    FilterChip(
                        selected = readingPrefs.theme == mode,
                        onClick = { onUpdateReading { it.copy(theme = mode) } },
                        label = { Text(shortName, fontSize = 11.5.sp, maxLines = 1) },
                        modifier = Modifier.weight(1f),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = palette.accent,
                            selectedLabelColor = palette.onAccent,
                        ),
                    )
                }
            }

            // 字体切换（黑体 / 宋体 / 导入手机字体）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = readingPrefs.font == ReaderFont.SANS,
                    onClick = { onUpdateReading { it.copy(font = ReaderFont.SANS) } },
                    label = { Text("清晰黑体", fontSize = 12.sp) },
                    modifier = Modifier.weight(1f),
                )
                FilterChip(
                    selected = readingPrefs.font == ReaderFont.SERIF,
                    onClick = { onUpdateReading { it.copy(font = ReaderFont.SERIF) } },
                    label = { Text("书卷宋体", fontSize = 12.sp) },
                    modifier = Modifier.weight(1f),
                )
                FilterChip(
                    selected = readingPrefs.font == ReaderFont.CUSTOM,
                    onClick = {
                        if (readingPrefs.customFontPath != null) {
                            onUpdateReading { it.copy(font = ReaderFont.CUSTOM) }
                        } else {
                            onPickCustomFont()
                        }
                    },
                    label = {
                        Text(
                            text = readingPrefs.customFontName?.take(6) ?: "导入字体",
                            fontSize = 12.sp,
                            maxLines = 1,
                        )
                    },
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onPickCustomFont, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Rounded.FontDownload, "从手机导入字体文件", tint = palette.accent, modifier = Modifier.size(18.dp))
                }
            }

            // 字号与行距滑块（拖动仅本地预览标签，松手 onValueChangeFinished 才加密写盘防卡顿）
            var localFontSize by remember(readingPrefs.fontSizeSp) { mutableFloatStateOf(readingPrefs.fontSizeSp) }
            var localLineHeight by remember(readingPrefs.lineHeight) { mutableFloatStateOf(readingPrefs.lineHeight) }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("字号 ${localFontSize.toInt()}", fontSize = 12.5.sp, color = palette.textSecondary, modifier = Modifier.width(64.dp))
                Slider(
                    value = localFontSize,
                    onValueChange = { localFontSize = it },
                    onValueChangeFinished = {
                        val committed = localFontSize
                        onUpdateReading { it.copy(fontSizeSp = committed) }
                    },
                    valueRange = 14f..32f,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("行距 ${String.format(Locale.US, "%.1f", localLineHeight)}", fontSize = 12.5.sp, color = palette.textSecondary, modifier = Modifier.width(64.dp))
                Slider(
                    value = localLineHeight,
                    onValueChange = { localLineHeight = it },
                    onValueChangeFinished = {
                        val committed = localLineHeight
                        onUpdateReading { it.copy(lineHeight = committed) }
                    },
                    valueRange = 1.4f..2.4f,
                    modifier = Modifier.weight(1f),
                )
            }

            // 翻页方式 & 中文实体书排版开关
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PageMode.entries.forEach { pm ->
                    FilterChip(
                        selected = readingPrefs.pageMode == pm,
                        onClick = { onUpdateReading { it.copy(pageMode = pm) } },
                        label = { Text(pm.label, fontSize = 12.5.sp) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("段首空两格", fontSize = 13.sp, color = palette.textPrimary)
                    Spacer(Modifier.width(6.dp))
                    Switch(
                        checked = readingPrefs.indentFirstLine,
                        onCheckedChange = { onUpdateReading { r -> r.copy(indentFirstLine = it) } },
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("弯引号美化", fontSize = 13.sp, color = palette.textPrimary)
                    Spacer(Modifier.width(6.dp))
                    Switch(
                        checked = readingPrefs.smartPunctuation,
                        onCheckedChange = { onUpdateReading { r -> r.copy(smartPunctuation = it) } },
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("音量键上下翻页", fontSize = 13.sp, color = palette.textPrimary)
                Switch(
                    checked = readingPrefs.volumeKeyPaging,
                    onCheckedChange = { onUpdateReading { r -> r.copy(volumeKeyPaging = it) } },
                )
            }

            HorizontalDivider(color = palette.divider)
            Text("正文提取优化（遇到错抓 / 缺段时使用）", fontSize = 12.sp, color = palette.textSecondary)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onAiRepair,
                    enabled = !isRepairingSite,
                    modifier = Modifier.weight(1.25f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.surfaceVariant,
                        contentColor = palette.textPrimary,
                    ),
                ) {
                    if (isRepairingSite) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(6.dp))
                        Text("优化中", fontSize = 12.sp)
                    } else {
                        Icon(Icons.Rounded.AutoAwesome, null, modifier = Modifier.size(15.dp), tint = palette.accent)
                        Spacer(Modifier.width(4.dp))
                        Text("AI优化提取", fontSize = 12.sp, maxLines = 1)
                    }
                }
                OutlinedButton(
                    onClick = onRefetchChapter,
                    enabled = !isRepairingSite,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("重抓本章", fontSize = 12.sp, maxLines = 1)
                }
                TextButton(
                    onClick = onResetSiteRule,
                    enabled = !isRepairingSite,
                ) {
                    Text("恢复默认", fontSize = 12.sp, maxLines = 1)
                }
            }
        }
    }
}

private data class MeasuredPage(
    val blocks: List<ContentBlock>,
    val needsVerticalScroll: Boolean = false,
)

private fun findPageForBlockIndex(
    pages: List<MeasuredPage>,
    blockIndex: Int,
    pageCount: Int,
): Int {
    if (pages.isEmpty() || pageCount <= 0) return 0
    val found = pages.indexOfFirst { page ->
        page.blocks.any { it.index >= blockIndex }
    }
    val resolved = if (found >= 0) found else (pages.size - 1).coerceAtLeast(0)
    return resolved.coerceIn(0, pageCount - 1)
}

/** 基于 TextMeasurer 真实高度测量对章节进行分页（用于左右翻页模式） */
private fun paginateChapterMeasured(
    chapter: ChapterContent,
    textMeasurer: TextMeasurer,
    contentWidthPx: Int,
    availableHeightPx: Int,
    density: Density,
    fontFamily: FontFamily,
    readingPrefs: ReadingPrefs,
): List<MeasuredPage> {
    if (chapter.blocks.isEmpty()) return emptyList()

    val safeWidthPx = contentWidthPx.coerceAtLeast(100)
    val safeHeightPx = availableHeightPx.coerceAtLeast(160)
    val paragraphSpacingPx = with(density) { readingPrefs.paragraphSpacingDp.dp.toPx().toInt() }
    val dividerPadPx = with(density) { 20.dp.toPx().toInt() }
    val bilingualSpacerPx = with(density) { 6.dp.toPx().toInt() }
    val backupDotPx = with(density) { 10.dp.toPx().toInt() }
    val quoteBarPx = with(density) { 13.dp.toPx().toInt() }

    val bodyStyle = TextStyle(
        fontFamily = fontFamily,
        fontSize = readingPrefs.fontSizeSp.sp,
        lineHeight = (readingPrefs.fontSizeSp * readingPrefs.lineHeight).sp,
        fontWeight = FontWeight.Normal,
        textAlign = TextAlign.Start,
    )
    val headingStyle = TextStyle(
        fontFamily = fontFamily,
        fontSize = (readingPrefs.fontSizeSp + 3f).sp,
        lineHeight = ((readingPrefs.fontSizeSp + 3f) * 1.45f).sp,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center,
    )
    val origFontSp = (readingPrefs.fontSizeSp - 2f).coerceAtLeast(13f)
    val origLineHeightSp = origFontSp * 1.6f
    val bilingualOrigBodyStyle = TextStyle(
        fontFamily = fontFamily,
        fontSize = origFontSp.sp,
        lineHeight = origLineHeightSp.sp,
        fontWeight = FontWeight.Normal,
        textAlign = TextAlign.Start,
    )
    val bilingualOrigHeadingStyle = TextStyle(
        fontFamily = fontFamily,
        fontSize = origFontSp.sp,
        lineHeight = origLineHeightSp.sp,
        fontWeight = FontWeight.SemiBold,
        textAlign = TextAlign.Center,
    )
    val dividerHeightPx = textMeasurer.measure(
        text = "✦   ✦   ✦",
        style = TextStyle(fontSize = 14.sp, textAlign = TextAlign.Center),
        constraints = Constraints(maxWidth = safeWidthPx),
    ).size.height + dividerPadPx

    fun measureTextHeight(text: String, style: TextStyle, widthPx: Int): Int {
        if (text.isEmpty()) return 0
        return textMeasurer.measure(
            text = text,
            style = style,
            constraints = Constraints(maxWidth = widthPx.coerceAtLeast(1)),
        ).size.height
    }

    val pages = mutableListOf<MeasuredPage>()
    var current = mutableListOf<ContentBlock>()
    var usedHeightPx = 0

    for (block in chapter.blocks) {
        when (block) {
            is ContentBlock.Image -> {
                if (current.isNotEmpty()) {
                    pages.add(MeasuredPage(current, needsVerticalScroll = false))
                    current = mutableListOf()
                    usedHeightPx = 0
                }
                pages.add(MeasuredPage(listOf(block), needsVerticalScroll = true))
            }

            is ContentBlock.Text -> {
                val blockHeightPx = if (block.kind == TextKind.DIVIDER) {
                    dividerHeightPx
                } else {
                    val isHeading = block.kind == TextKind.HEADING
                    val mainStyle = if (isHeading) headingStyle else bodyStyle
                    val formattedZh = block.translation?.let {
                        ChineseTypesetter.format(
                            text = it,
                            indentFirstLine = readingPrefs.indentFirstLine,
                            smartPunctuation = readingPrefs.smartPunctuation,
                            isBody = !isHeading,
                        )
                    }
                    when (readingPrefs.displayMode) {
                        DisplayMode.ORIGINAL -> {
                            measureTextHeight(block.original, mainStyle, safeWidthPx)
                        }
                        DisplayMode.TRANSLATED -> {
                            val shown = formattedZh ?: block.original
                            val textW = if (formattedZh != null && block.viaBackup) {
                                (safeWidthPx - backupDotPx).coerceAtLeast(80)
                            } else {
                                safeWidthPx
                            }
                            measureTextHeight(shown, mainStyle, textW)
                        }
                        DisplayMode.BILINGUAL -> {
                            val origStyle = if (isHeading) bilingualOrigHeadingStyle else bilingualOrigBodyStyle
                            val origH = measureTextHeight(block.original, origStyle, safeWidthPx)
                            if (formattedZh != null) {
                                val zhW = if (!isHeading) {
                                    (safeWidthPx - quoteBarPx).coerceAtLeast(80)
                                } else {
                                    safeWidthPx
                                }
                                val zhH = measureTextHeight(formattedZh, mainStyle, zhW)
                                origH + bilingualSpacerPx + zhH
                            } else {
                                origH
                            }
                        }
                    }
                }

                val spacingNeeded = if (current.isEmpty()) 0 else paragraphSpacingPx
                if (current.isNotEmpty() && usedHeightPx + spacingNeeded + blockHeightPx > safeHeightPx) {
                    pages.add(MeasuredPage(current, needsVerticalScroll = false))
                    current = mutableListOf()
                    usedHeightPx = 0
                }

                val addedSpacing = if (current.isEmpty()) 0 else paragraphSpacingPx
                current.add(block)
                usedHeightPx += addedSpacing + blockHeightPx

                // 极端超长单段独自超出整屏高度时：单独成页并仅对该页开启纵向滚动
                if (current.size == 1 && blockHeightPx > safeHeightPx) {
                    pages.add(MeasuredPage(current, needsVerticalScroll = true))
                    current = mutableListOf()
                    usedHeightPx = 0
                }
            }
        }
    }
    if (current.isNotEmpty()) {
        pages.add(MeasuredPage(current, needsVerticalScroll = false))
    }
    return pages
}

/** 从当前段落提取已有词典匹配项及首字母大写/片假名专有名词候选，方便手机端一键点选改名 */
private fun extractTermCandidatesFromParagraph(
    paragraph: String,
    glossary: List<GlossaryEntry>,
): List<Pair<String, String>> {
    val out = linkedMapOf<String, Pair<String, String>>()
    for (g in glossary) {
        if (paragraph.contains(g.original, ignoreCase = true)) {
            out[g.original.lowercase()] = g.original to g.translation
        }
    }
    val stopWords = setOf(
        "the", "and", "but", "for", "with", "that", "this", "from", "have", "what", "when", "where",
        "which", "while", "there", "their", "they", "them", "then", "than", "into", "onto", "upon",
        "just", "only", "even", "still", "also", "very", "she", "her", "him", "his", "you", "your",
        "yes", "yeah", "okay", "sure", "maybe", "never", "always", "after", "before", "about",
    )
    for (m in Regex("""\b([A-Z][a-z]{2,18}(?:\s+[A-Z][a-z]{2,18})?)\b""").findAll(paragraph)) {
        val w = m.groupValues[1].trim()
        val key = w.lowercase()
        if (key !in stopWords && key !in out) {
            out[key] = w to ""
        }
    }
    for (km in Regex("""[\u30A0-\u30FFー]{2,14}""").findAll(paragraph)) {
        val kw = km.value
        if (kw !in out) out[kw] = kw to ""
    }
    return out.values.take(10).toList()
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

@Composable
private fun PreReadConfirmDialog(
    result: ChapterPreReadResult,
    hasExistingWorldview: Boolean,
    onConfirm: (
        selectedTerms: List<PreReadTermCandidate>,
        saveToBookGlossary: Boolean,
        applyWorldviewDelta: Boolean,
        editedWorldviewDelta: String,
    ) -> Unit,
    onSkip: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalYiYuePalette.current
    var itemsState by remember(result.terms) {
        mutableStateOf(result.terms.map { it to true })
    }
    var saveToBookGlossary by remember { mutableStateOf(true) }
    var applyDelta by remember(result.worldviewDelta) {
        mutableStateOf(result.worldviewDelta.isNotBlank())
    }
    var editedDelta by remember(result.worldviewDelta) {
        mutableStateOf(result.worldviewDelta)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text("开翻前语境与黑话预读", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    text = "扫一眼勾选认可的词条与设定，AI 将严格按此语境精翻本章",
                    fontSize = 11.5.sp,
                    color = palette.textSecondary,
                )
            }
        },
        text = {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(370.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (result.worldviewDelta.isNotBlank()) {
                    item(key = "preread_worldview_delta") {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = palette.surfaceVariant.copy(alpha = 0.72f),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(
                                        checked = applyDelta,
                                        onCheckedChange = { applyDelta = it },
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = if (hasExistingWorldview) "🌱 发现新设定 / 新角色口吻" else "🌍 初始化本书世界观与口吻设定",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = palette.textPrimary,
                                        )
                                        Text(
                                            text = if (hasExistingWorldview) "将浓缩合并进本书设定集（自动控长 ≤650字）" else "翻译每段时自动置顶参考",
                                            fontSize = 11.sp,
                                            color = palette.textSecondary,
                                        )
                                    }
                                }
                                OutlinedTextField(
                                    value = editedDelta,
                                    onValueChange = { editedDelta = it },
                                    minLines = 2,
                                    maxLines = 5,
                                    label = { Text("世界观 / 角色口吻内容（可微调）", fontSize = 11.5.sp) },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }

                if (itemsState.isNotEmpty()) {
                    item(key = "preread_scope_row") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilterChip(
                                selected = saveToBookGlossary,
                                onClick = { saveToBookGlossary = true },
                                label = { Text("存入本书词典", fontSize = 12.sp) },
                                modifier = Modifier.weight(1f),
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = palette.accent,
                                    selectedLabelColor = palette.onAccent,
                                ),
                            )
                            FilterChip(
                                selected = !saveToBookGlossary,
                                onClick = { saveToBookGlossary = false },
                                label = { Text("仅本章临时生效", fontSize = 12.sp) },
                                modifier = Modifier.weight(1f),
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = palette.accent,
                                    selectedLabelColor = palette.onAccent,
                                ),
                            )
                        }
                    }

                    items(itemsState.size) { idx ->
                        val (cand, checked) = itemsState[idx]
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = palette.surface,
                            tonalElevation = 1.dp,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(
                                        checked = checked,
                                        onCheckedChange = { c ->
                                            itemsState = itemsState.toMutableList().apply {
                                                this[idx] = cand to c
                                            }
                                        },
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Text(
                                                text = cand.original,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = palette.textPrimary,
                                            )
                                            Surface(
                                                shape = RoundedCornerShape(5.dp),
                                                color = palette.surfaceVariant,
                                            ) {
                                                Text(
                                                    text = cand.category.label,
                                                    fontSize = 10.5.sp,
                                                    color = palette.textSecondary,
                                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                                )
                                            }
                                        }
                                        if (cand.literalTrap.isNotBlank()) {
                                            Text(
                                                text = "勿直译为：${cand.literalTrap}",
                                                fontSize = 11.5.sp,
                                                color = palette.quoteBar,
                                            )
                                        }
                                    }
                                }
                                OutlinedTextField(
                                    value = cand.contextualMeaning,
                                    onValueChange = { newMeaning ->
                                        itemsState = itemsState.toMutableList().apply {
                                            this[idx] = cand.copy(contextualMeaning = newMeaning) to checked
                                        }
                                    },
                                    label = { Text("本章准确意思（可改）", fontSize = 11.5.sp) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                if (cand.explanation.isNotBlank()) {
                                    Text(
                                        text = cand.explanation,
                                        fontSize = 11.5.sp,
                                        color = palette.textSecondary,
                                    )
                                }
                                if (cand.sampleQuote.isNotBlank()) {
                                    Text(
                                        text = "原句：${cand.sampleQuote}",
                                        fontSize = 11.sp,
                                        color = palette.textSecondary.copy(alpha = 0.8f),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val chosen = itemsState.filter { it.second && it.first.contextualMeaning.isNotBlank() }.map { it.first }
                    onConfirm(chosen, saveToBookGlossary, applyDelta, editedDelta.trim())
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = palette.accent,
                    contentColor = palette.onAccent,
                ),
            ) {
                Text("采纳并开始精翻")
            }
        },
        dismissButton = {
            TextButton(onClick = onSkip) {
                Text("跳过直翻")
            }
        },
    )
}
