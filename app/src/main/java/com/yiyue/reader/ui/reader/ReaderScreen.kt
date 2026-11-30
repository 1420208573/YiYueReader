package com.yiyue.reader.ui.reader

import android.app.Activity
import android.content.Context
import android.content.Intent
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
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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
import com.yiyue.reader.domain.model.TextKind
import com.yiyue.reader.ui.theme.ChineseTypesetter
import com.yiyue.reader.ui.theme.LocalReaderFontFamily
import com.yiyue.reader.ui.theme.LocalYiYuePalette
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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
    val config = LocalConfiguration.current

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

    // 根据屏幕宽高、字号、行距与双语模式动态估算每页容量（避免大字溢出或小字留白）
    val dynamicMaxChars = remember(
        config.screenWidthDp,
        config.screenHeightDp,
        readingPrefs.fontSizeSp,
        readingPrefs.lineHeight,
        readingPrefs.paragraphSpacingDp,
    ) {
        val usableWidth = (config.screenWidthDp - 44).coerceAtLeast(240)
        val usableHeight = (config.screenHeightDp - 88).coerceAtLeast(380)
        val charsPerLine = (usableWidth / readingPrefs.fontSizeSp).toInt().coerceAtLeast(12)
        val lineHeightDp = (readingPrefs.fontSizeSp * readingPrefs.lineHeight).coerceAtLeast(18f)
        val linesPerScreen = (usableHeight / lineHeightDp).toInt().coerceAtLeast(9)
        (charsPerLine * linesPerScreen * 0.76f).toInt().coerceIn(220, 1400)
    }

    // 构建左右翻页模式的分页数据（最后一页为章末导航 / 互动剧情选项）
    val pages = remember(chapter, dynamicMaxChars, readingPrefs.displayMode) {
        if (chapter == null) emptyList() else paginateChapter(chapter, dynamicMaxChars, readingPrefs.displayMode)
    }
    val pagerState = rememberPagerState(pageCount = { (pages.size + 1).coerceAtLeast(1) })
    var restoredToken by remember { mutableStateOf(0L) }

    // 精准恢复上次阅读位置（按当前翻页模式只滚动已挂载的容器，避免 pagerState 挂起阻断还原）
    LaunchedEffect(uiState.restoreToken, readingPrefs.pageMode) {
        val token = uiState.restoreToken
        val ch = uiState.chapter
        if (token == 0L || ch == null || uiState.isLoading) return@LaunchedEffect

        if (readingPrefs.pageMode == PageMode.PAGED) {
            if (pagerState.pageCount > 0) {
                val targetPage = pages.indexOfFirst { page ->
                    page.any { it.index >= uiState.initialParagraphIndex }
                }.coerceAtLeast(0).coerceIn(0, pagerState.pageCount - 1)
                pagerState.scrollToPage(targetPage)
            }
        } else {
            val targetIdx = ch.blocks.indexOfFirst { it.index >= uiState.initialParagraphIndex }.coerceAtLeast(0)
            val safeOffset = uiState.initialScrollOffset.coerceAtLeast(0)
            listState.scrollToItem(targetIdx, safeOffset)
        }
        restoredToken = token
    }

    // 导入手机本地字体文件（.ttf / .otf）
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
                    snackbarHostState.showSnackbar("字体导入失败，请选择有效的 TTF/OTF 字体文件")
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

    BackHandler {
        if (showControls) showControls = false else onBack()
    }

    LaunchedEffect(uiState.statusHint) {
        val msg = uiState.statusHint ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        vm.clearStatusHint()
    }

    // 当前可读进度（段落索引, 像素偏移, 百分比）—— 仅在位置恢复完成后上报，防止初帧覆写 0
    val currentProgress by remember(chapter, readingPrefs.pageMode, pages.size) {
        derivedStateOf {
            if (chapter == null || chapter.blocks.isEmpty()) {
                Triple(0, 0, 0f)
            } else if (readingPrefs.pageMode == PageMode.PAGED) {
                val p = pagerState.currentPage
                val total = pagerState.pageCount.coerceAtLeast(1)
                val firstPara = pages.getOrNull(p)?.firstOrNull()?.index ?: chapter.blocks.last().index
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

    LaunchedEffect(currentProgress, restoredToken, uiState.restoreToken, uiState.isLoading) {
        if (!uiState.isLoading && uiState.restoreToken != 0L && restoredToken == uiState.restoreToken) {
            vm.reportScrollProgress(currentProgress.first, currentProgress.second, currentProgress.third)
        }
    }

    val latestProgress by rememberUpdatedState(currentProgress)
    val latestRestored by rememberUpdatedState(!uiState.isLoading && uiState.restoreToken != 0L && restoredToken == uiState.restoreToken)
    DisposableEffect(chapter?.chapterIndex) {
        val chIdx = chapter?.chapterIndex
        onDispose {
            if (chIdx != null && latestRestored) {
                vm.flushProgress(chIdx, latestProgress.first, latestProgress.second)
            }
        }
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

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background),
    ) {
        if (uiState.isLoading || chapter == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = palette.accent)
            }
        } else {
            val navBottomPad = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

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
                // 左右点击或滑动翻页模式
                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val widthPx = with(LocalDensity.current) { maxWidth.toPx() }
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(pages.size, chapter.chapterIndex) {
                                detectTapGestures { offset ->
                                    when {
                                        offset.x < widthPx * 0.28f -> {
                                            scope.launch {
                                                if (pagerState.currentPage > 0) {
                                                    pagerState.animateScrollToPage(pagerState.currentPage - 1)
                                                } else if (chapter.hasPrev) {
                                                    vm.openChapter(chapter.chapterIndex - 1)
                                                }
                                            }
                                        }
                                        offset.x > widthPx * 0.72f -> {
                                            scope.launch {
                                                if (pagerState.currentPage < pagerState.pageCount - 1) {
                                                    pagerState.animateScrollToPage(pagerState.currentPage + 1)
                                                } else if (chapter.hasNext) {
                                                    vm.openChapter(chapter.chapterIndex + 1)
                                                }
                                            }
                                        }
                                        else -> showControls = !showControls
                                    }
                                }
                            },
                    ) { pageIdx ->
                        if (pageIdx < pages.size) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .padding(
                                        start = 22.dp,
                                        end = 22.dp,
                                        top = 28.dp,
                                        bottom = 44.dp + navBottomPad,
                                    ),
                                verticalArrangement = Arrangement.spacedBy(readingPrefs.paragraphSpacingDp.dp),
                            ) {
                                pages[pageIdx].forEach { block ->
                                    ReaderBlockItem(
                                        block = block,
                                        readingPrefs = readingPrefs,
                                        previewText = uiState.previewMap[block.index],
                                        isOriginalExpanded = block.index in uiState.expandedOriginalIndices,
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
                            pagerState.scrollToPage(targetPage)
                        } else {
                            val targetItem = ((chapter.blocks.size - 1) * targetFraction).toInt()
                                .coerceIn(0, (chapter.blocks.size - 1).coerceAtLeast(0))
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

    // 全书统一修改角色译名弹窗（支持一键点选本段出现的专有名词与已有词条）
    renamingBlock?.let { block ->
        val candidates = remember(block.original, uiState.glossaryEntries) {
            extractTermCandidatesFromParagraph(block.original, uiState.glossaryEntries)
        }
        var originalTerm by remember(block) { mutableStateOf(candidates.firstOrNull()?.first ?: "") }
        var newTranslation by remember(block) { mutableStateOf(candidates.firstOrNull()?.second ?: "") }
        AlertDialog(
            onDismissRequest = { renamingBlock = null },
            title = { Text("全书统一角色 / 名词译名") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "原文参考：${block.original.take(110)}",
                        fontSize = 12.sp,
                        color = palette.textSecondary,
                    )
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
                                        if (existingZh.isNotBlank()) newTranslation = existingZh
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
                        onValueChange = { originalTerm = it },
                        label = { Text("外文原名（例如 Kael）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = newTranslation,
                        onValueChange = { newTranslation = it },
                        label = { Text("统一改成的中文译名") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.renameTermAcrossBook(originalTerm.trim(), newTranslation.trim())
                        renamingBlock = null
                    },
                    enabled = originalTerm.isNotBlank() && newTranslation.isNotBlank(),
                ) { Text("全书统一") }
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
    onTapText: (ContentBlock.Text) -> Unit,
    onLongPressText: (ContentBlock.Text) -> Unit,
    onTapImage: (ContentBlock.Image) -> Unit,
) {
    val palette = LocalYiYuePalette.current
    val fontFamily = LocalReaderFontFamily.current

    when (block) {
        is ContentBlock.Image -> {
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
                        .clickable { onTapImage(block) },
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
                Text(
                    text = "✦   ✦   ✦",
                    fontSize = 14.sp,
                    color = palette.textSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 10.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { onTapText(block) },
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

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .combinedClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { onTapText(block) },
                        onLongClick = { onLongPressText(block) },
                    ),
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

            // 字号与行距滑块
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("字号 ${readingPrefs.fontSizeSp.toInt()}", fontSize = 12.5.sp, color = palette.textSecondary, modifier = Modifier.width(64.dp))
                Slider(
                    value = readingPrefs.fontSizeSp,
                    onValueChange = { v -> onUpdateReading { it.copy(fontSizeSp = v) } },
                    valueRange = 14f..32f,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("行距 ${String.format(Locale.US, "%.1f", readingPrefs.lineHeight)}", fontSize = 12.5.sp, color = palette.textSecondary, modifier = Modifier.width(64.dp))
                Slider(
                    value = readingPrefs.lineHeight,
                    onValueChange = { v -> onUpdateReading { it.copy(lineHeight = v) } },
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

/** 按屏幕与字号动态字数预算对章节切分预览页（用于左右翻页模式） */
private fun paginateChapter(
    chapter: ChapterContent,
    maxCharsPerPage: Int = 520,
    displayMode: DisplayMode = DisplayMode.TRANSLATED,
): List<List<ContentBlock>> {
    val pages = mutableListOf<List<ContentBlock>>()
    var current = mutableListOf<ContentBlock>()
    var charCount = 0

    for (block in chapter.blocks) {
        when (block) {
            is ContentBlock.Image -> {
                if (current.isNotEmpty()) {
                    pages.add(current)
                    current = mutableListOf()
                    charCount = 0
                }
                pages.add(listOf(block))
            }
            is ContentBlock.Text -> {
                val len = when (displayMode) {
                    DisplayMode.BILINGUAL -> {
                        val origWeight = (block.original.length * 0.55f).toInt()
                        val zhWeight = block.translation?.length ?: 0
                        (origWeight + zhWeight + 28).coerceAtLeast(40)
                    }
                    DisplayMode.ORIGINAL -> {
                        ((block.original.length * 0.55f).toInt() + 20).coerceAtLeast(28)
                    }
                    DisplayMode.TRANSLATED -> {
                        val shown = block.translation ?: block.original
                        val weight = if (block.translation != null) shown.length else (shown.length * 0.58f).toInt()
                        (weight + 22).coerceAtLeast(28)
                    }
                }
                if (current.isNotEmpty() && charCount + len > maxCharsPerPage) {
                    pages.add(current)
                    current = mutableListOf()
                    charCount = 0
                }
                current.add(block)
                charCount += len
            }
        }
    }
    if (current.isNotEmpty()) pages.add(current)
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

private fun formatClock(): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

private fun readBatteryPercent(context: Context): Int {
    val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager ?: return 100
    val lvl = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    return if (lvl in 1..100) lvl else 100
}

private fun copyFontToPrivateDir(context: Context, uri: Uri): Pair<String, String>? {
    return runCatching {
        val fontsDir = File(context.filesDir, "fonts").apply { mkdirs() }
        var displayName = "自定义字体.ttf"
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                displayName = cursor.getString(0) ?: displayName
            }
        }
        val safeName = displayName.replace(Regex("""[^A-Za-z0-9._\-\u4e00-\u9fa5]"""), "_")
        val dest = File(fontsDir, safeName)
        context.contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { output -> input.copyTo(output) }
        } ?: return null
        dest.absolutePath to displayName.substringBeforeLast('.')
    }.getOrNull()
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
