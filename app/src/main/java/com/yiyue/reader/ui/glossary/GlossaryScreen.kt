package com.yiyue.reader.ui.glossary

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yiyue.reader.backend.glossary.RealGlossaryRepository
import com.yiyue.reader.domain.contract.AppContainer
import com.yiyue.reader.domain.model.Gender
import com.yiyue.reader.domain.model.GlossaryCandidate
import com.yiyue.reader.domain.model.GlossaryCategory
import com.yiyue.reader.domain.model.GlossaryEntry
import com.yiyue.reader.domain.model.GlossaryScanProgress
import com.yiyue.reader.domain.model.RenamePreview
import com.yiyue.reader.ui.theme.LocalYiYuePalette
import com.yiyue.reader.ui.theme.YiYueIcons
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlossaryScreen(
    bookId: String,
    onBack: () -> Unit,
) {
    val palette = LocalYiYuePalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = remember(context) {
        context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    }
    val snackbarHostState = remember { SnackbarHostState() }

    val bookFlow = remember(bookId) { AppContainer.bookshelf.observeBook(bookId) }
    val entriesFlow = remember(bookId) { AppContainer.glossary.observeEntries(bookId) }
    val book by bookFlow.collectAsStateWithLifecycle(initialValue = null)
    val entries by entriesFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val currentChapterIndex = (book?.readingChapterIndex ?: 0).coerceAtLeast(0)
    val chapterTermsFlow = remember(bookId, currentChapterIndex) {
        AppContainer.glossary.observeChapterTerms(bookId, currentChapterIndex)
    }
    val chapterTerms by chapterTermsFlow.collectAsStateWithLifecycle(initialValue = emptyList())

    var selectedCategory by remember { mutableStateOf<GlossaryCategory?>(null) }
    var isScanning by remember { mutableStateOf(false) }
    var scanJob by remember { mutableStateOf<Job?>(null) }
    val scanProgressFlow = remember { MutableStateFlow<GlossaryScanProgress?>(null) }
    val scanProgress by scanProgressFlow.collectAsStateWithLifecycle()
    var scanElapsedSec by remember { mutableIntStateOf(0) }
    var isGeneratingWorldview by remember { mutableStateOf(false) }
    var worldviewExpanded by remember { mutableStateOf(false) }
    var showWorldviewEditor by remember { mutableStateOf(false) }
    var scannedCandidates by remember { mutableStateOf<List<GlossaryCandidate>?>(null) }
    var editingEntry by remember { mutableStateOf<GlossaryEntry?>(null) }
    var pendingSafeRename by remember { mutableStateOf<PendingSafeRename?>(null) }
    var isApplyingRename by remember { mutableStateOf(false) }
    var showAddDialog by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }

    LaunchedEffect(isScanning) {
        if (isScanning) {
            scanElapsedSec = 0
            while (true) {
                delay(1000L)
                scanElapsedSec += 1
            }
        } else {
            scanElapsedSec = 0
        }
    }

    val filtered = remember(entries, selectedCategory) {
        entries.filter { selectedCategory == null || it.category == selectedCategory }
    }

    Scaffold(
        containerColor = palette.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("世界观与专属词典", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                        book?.let {
                            Text(
                                text = it.displayTitle,
                                fontSize = 12.sp,
                                color = palette.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = palette.background,
                    titleContentColor = palette.textPrimary,
                ),
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { showAddDialog = true },
                containerColor = palette.accent,
                contentColor = palette.onAccent,
            ) {
                Icon(Icons.Rounded.Add, "手动添加词条")
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            // 省心操作行：AI 扫描前几章 / 一键粘贴导入 / 复制整套词典
            val hasWorldview = !book?.worldviewNote.isNullOrBlank()
            val hasInitialSetup = entries.isNotEmpty() && hasWorldview
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = {
                        if (isScanning) return@Button
                        scanJob?.cancel()
                        scanJob = scope.launch {
                            isScanning = true
                            scanProgressFlow.value = GlossaryScanProgress(
                                stage = "正在准备章节样本",
                                detail = if (hasInitialSetup) "优先读取当前第 ${currentChapterIndex + 1} 章本地缓存…" else "正在准备前几章与当前章样本…",
                                completedSteps = 0,
                                totalSteps = 3,
                            )
                            try {
                                val hadWorldviewBefore = !AppContainer.bookshelf.getBookSnapshot(bookId)?.worldviewNote.isNullOrBlank()
                                val found = AppContainer.glossary.scanCandidates(
                                    bookId = bookId,
                                    chapterCount = 3,
                                    onProgress = { progress -> scanProgressFlow.value = progress },
                                )
                                val hasWorldviewAfter = !AppContainer.bookshelf.getBookSnapshot(bookId)?.worldviewNote.isNullOrBlank()
                                if (found.isEmpty()) {
                                    val emptyMsg = if (!hadWorldviewBefore && hasWorldviewAfter) {
                                        "已建立全书世界观设定，未发现新的未入库词条（当前章免重复预读）"
                                    } else {
                                        "第 ${currentChapterIndex + 1} 章附近未发现新词条（当前章已同步免重复预读）"
                                    }
                                    val action = snackbarHostState.showSnackbar(
                                        message = emptyMsg,
                                        actionLabel = "返回",
                                        duration = SnackbarDuration.Short,
                                    )
                                    if (action == SnackbarResult.ActionPerformed) onBack()
                                } else {
                                    scannedCandidates = found
                                }
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (e: Exception) {
                                snackbarHostState.showSnackbar("扫描未完成：${e.message ?: "请检查网络或设置中的备用接口"}")
                            } finally {
                                isScanning = false
                                scanProgressFlow.value = null
                                scanJob = null
                            }
                        }
                    },
                    enabled = !isScanning,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.accent,
                        contentColor = palette.onAccent,
                    ),
                ) {
                    if (isScanning) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = palette.onAccent,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (hasInitialSetup) {
                                "AI 补充扫描中（${scanElapsedSec}s）…"
                            } else {
                                "AI 扫描角色与世界观（${scanElapsedSec}s）…"
                            },
                        )
                    } else {
                        Icon(YiYueIcons.AutoAwesome, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (hasInitialSetup) "AI 补充扫描新角色与术语" else "AI 一键扫描前几章角色与世界观")
                    }
                }

                if (isScanning) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = palette.surface,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "${scanProgress?.stage ?: "准备中"} · ${scanElapsedSec}s",
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = palette.textPrimary,
                                )
                                TextButton(
                                    onClick = {
                                        scanJob?.cancel()
                                        scope.launch { snackbarHostState.showSnackbar("已取消扫描") }
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                ) {
                                    Text("取消扫描", fontSize = 12.sp, color = palette.quoteBar)
                                }
                            }
                            val detail = scanProgress?.detail.orEmpty()
                            if (detail.isNotBlank()) {
                                Text(
                                    text = detail,
                                    fontSize = 11.5.sp,
                                    lineHeight = 16.sp,
                                    color = palette.textSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth(),
                                color = palette.accent,
                                trackColor = palette.surfaceVariant,
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { showImportDialog = true },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(YiYueIcons.ContentPaste, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("粘贴导入")
                    }
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                val text = AppContainer.glossary.exportAsText(bookId)
                                if (text.isBlank()) {
                                    snackbarHostState.showSnackbar("当前设定与词典为空")
                                } else {
                                    clipboard.setPrimaryClip(ClipData.newPlainText("yiyue_glossary", text))
                                    snackbarHostState.showSnackbar("已复制本书世界观与词典（共 ${entries.size} 条词条）")
                                }
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(YiYueIcons.ContentCopy, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("复制全表")
                    }
                }
            }

            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                item {
                    FilterChip(
                        selected = selectedCategory == null,
                        onClick = { selectedCategory = null },
                        label = { Text("全部 (${entries.size})") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = palette.accent,
                            selectedLabelColor = palette.onAccent,
                        ),
                    )
                }
                items(GlossaryCategory.entries) { cat ->
                    FilterChip(
                        selected = selectedCategory == cat,
                        onClick = { selectedCategory = if (selectedCategory == cat) null else cat },
                        label = { Text(cat.label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = palette.accent,
                            selectedLabelColor = palette.onAccent,
                        ),
                    )
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 84.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // 置顶卡片：本书专属《世界观背景、人物口吻与行文基调设定集》
                item(key = "worldview_bible_card") {
                    val wvText = book?.worldviewNote?.trim().orEmpty()
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = palette.surface),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(
                                        text = "🌍 世界观与人物口吻设定集",
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = palette.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = palette.badgeBg,
                                    ) {
                                        Text(
                                            text = "全书生效",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = palette.badgeFg,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = palette.surfaceVariant,
                                ) {
                                    Text(
                                        text = if (wvText.isEmpty()) "未建立" else "${wvText.length}/${RealGlossaryRepository.MAX_WORLDVIEW_CHARS}字",
                                        fontSize = 11.sp,
                                        color = if (wvText.length > 650) palette.quoteBar else palette.textSecondary,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                    )
                                }
                            }

                            if (wvText.isEmpty()) {
                                Text(
                                    text = "本书全书通用设定：记录【世界观背景 + 主角说话口吻 + 行文基调】，对全书所有章节的整章翻译、单段重翻、后台批量与网页直译一致生效。",
                                    fontSize = 12.5.sp,
                                    lineHeight = 18.sp,
                                    color = palette.textSecondary,
                                )
                            } else {
                                Text(
                                    text = wvText,
                                    fontSize = 13.sp,
                                    lineHeight = 19.sp,
                                    color = palette.textPrimary,
                                    maxLines = if (worldviewExpanded) Int.MAX_VALUE else 5,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { worldviewExpanded = !worldviewExpanded },
                                )
                                if (wvText.lines().size > 4 || wvText.length > 140) {
                                    Text(
                                        text = if (worldviewExpanded) "收起 ▲" else "点击展开完整设定 ▼",
                                        fontSize = 11.5.sp,
                                        color = palette.accent,
                                        modifier = Modifier.clickable { worldviewExpanded = !worldviewExpanded },
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        if (isGeneratingWorldview) return@OutlinedButton
                                        scope.launch {
                                            isGeneratingWorldview = true
                                            try {
                                                AppContainer.glossary.generateOrRefreshWorldview(bookId, 3)
                                                worldviewExpanded = true
                                                snackbarHostState.showSnackbar("已提炼本书世界观与人物口吻设定集")
                                            } catch (e: Exception) {
                                                snackbarHostState.showSnackbar("生成失败：${e.message ?: "请先打开正文或检查接口配置"}")
                                            } finally {
                                                isGeneratingWorldview = false
                                            }
                                        }
                                    },
                                    enabled = !isGeneratingWorldview,
                                    modifier = Modifier.weight(1.2f),
                                ) {
                                    if (isGeneratingWorldview) {
                                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                        Spacer(Modifier.width(6.dp))
                                        Text("提炼中…", fontSize = 12.5.sp)
                                    } else {
                                        Icon(YiYueIcons.AutoAwesome, null, modifier = Modifier.size(15.dp), tint = palette.accent)
                                        Spacer(Modifier.width(4.dp))
                                        Text(if (wvText.isEmpty()) "AI 自动提取设定" else "AI 刷新设定", fontSize = 12.5.sp)
                                    }
                                }
                                OutlinedButton(
                                    onClick = { showWorldviewEditor = true },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Rounded.Edit, null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("手动编辑", fontSize = 12.5.sp)
                                }
                            }
                        }
                    }
                }

                // 当前章节生效的临时专业术语（默认仅本章生效，支持手动一键「存入本书词典」跨章复用）
                if (chapterTerms.isNotEmpty()) {
                    item(key = "chapter_scoped_terms_card") {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = palette.surface),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "📌 当前章节生效术语（第 ${currentChapterIndex + 1} 章）",
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = palette.textPrimary,
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = palette.surfaceVariant,
                                    ) {
                                        Text(
                                            text = "仅本章 · ${chapterTerms.size}条",
                                            fontSize = 10.5.sp,
                                            color = palette.textSecondary,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                                Text(
                                    text = "预读/提取的专业术语默认仅在当前章节生效；如需全书跨章复用，点击右侧「存入词典」。",
                                    fontSize = 11.5.sp,
                                    lineHeight = 16.sp,
                                    color = palette.textSecondary,
                                )
                                chapterTerms.forEach { term ->
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = palette.surfaceVariant.copy(alpha = 0.55f),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = "${term.original} → ${term.translation}",
                                                    fontSize = 13.5.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = palette.textPrimary,
                                                )
                                                if (term.note.isNotBlank()) {
                                                    Text(
                                                        text = term.note,
                                                        fontSize = 11.sp,
                                                        color = palette.textSecondary,
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                            }
                                            TextButton(
                                                onClick = {
                                                    scope.launch {
                                                        withContext(NonCancellable) {
                                                            AppContainer.glossary.promoteChapterTermToBookGlossary(
                                                                bookId = bookId,
                                                                chapterIndex = currentChapterIndex,
                                                                entry = term,
                                                            )
                                                        }
                                                        snackbarHostState.showSnackbar("已将「${term.original}」存入本书词典（全书跨章生效）")
                                                    }
                                                },
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                            ) {
                                                Text("存入词典", fontSize = 11.5.sp, color = palette.accent)
                                            }
                                            IconButton(
                                                onClick = {
                                                    scope.launch {
                                                        AppContainer.glossary.deleteChapterTerm(
                                                            bookId = bookId,
                                                            chapterIndex = currentChapterIndex,
                                                            original = term.original,
                                                        )
                                                    }
                                                },
                                                modifier = Modifier.size(32.dp),
                                            ) {
                                                Icon(
                                                    imageVector = YiYueIcons.DeleteOutline,
                                                    contentDescription = "移除本章术语",
                                                    tint = palette.textSecondary,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (filtered.isEmpty()) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 42.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "暂无全书词条，可点上方「AI 扫描提取」或开启新章术语自动预读",
                                fontSize = 13.5.sp,
                                color = palette.textSecondary,
                            )
                        }
                    }
                } else {
                    items(filtered, key = { it.id }) { entry ->
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { editingEntry = entry },
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(containerColor = palette.surface),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = "${entry.original} → ${entry.translation}",
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = palette.textPrimary,
                                        )
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = palette.surfaceVariant,
                                        ) {
                                            Text(
                                                text = buildString {
                                                    append(entry.category.label)
                                                    entry.gender?.let { append("·${it.label}") }
                                                },
                                                fontSize = 10.5.sp,
                                                color = palette.textSecondary,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                            )
                                        }
                                        if (entry.autoAdded) {
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = palette.badgeBg,
                                            ) {
                                                Text(
                                                    text = "自动追记",
                                                    fontSize = 10.sp,
                                                    color = palette.badgeFg,
                                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                                )
                                            }
                                        }
                                    }
                                    if (entry.note.isNotBlank()) {
                                        Spacer(Modifier.height(4.dp))
                                        Text(entry.note, fontSize = 12.sp, color = palette.textSecondary)
                                    }
                                }
                                IconButton(onClick = {
                                    scope.launch { AppContainer.glossary.delete(entry.id) }
                                }) {
                                    Icon(
                                        imageVector = YiYueIcons.DeleteOutline,
                                        contentDescription = "删除词条",
                                        tint = palette.textSecondary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // 手动编辑本书《世界观与人物口吻设定集》弹窗
    if (showWorldviewEditor) {
        WorldviewEditorDialog(
            initialText = book?.worldviewNote.orEmpty(),
            onSave = { updated ->
                scope.launch {
                    AppContainer.glossary.saveWorldview(bookId, updated)
                    snackbarHostState.showSnackbar("已保存本书世界观与人物口吻设定集")
                }
                showWorldviewEditor = false
            },
            onDismiss = { showWorldviewEditor = false },
        )
    }

    // AI 预扫描待确认弹窗（专业术语与俚语默认仅当前章生效，可单独切换「存入本书词典」跨章复用）
    scannedCandidates?.let { candidates ->
        CandidateConfirmDialog(
            candidates = candidates,
            currentChapterNumber = currentChapterIndex + 1,
            onConfirm = { bookCandidates, chapterCandidates ->
                scannedCandidates = null
                scope.launch {
                    withContext(NonCancellable) {
                        if (bookCandidates.isNotEmpty()) {
                            AppContainer.glossary.acceptCandidates(bookId, bookCandidates)
                        }
                        if (chapterCandidates.isNotEmpty()) {
                            val chapterEntries = chapterCandidates.map { c ->
                                GlossaryEntry(
                                    id = "ch-${UUID.randomUUID()}",
                                    bookId = bookId,
                                    original = c.original.trim(),
                                    translation = c.suggestedTranslation.trim(),
                                    category = c.category,
                                    gender = c.gender,
                                    note = c.evidence.trim().take(60),
                                    autoAdded = false,
                                )
                            }
                            AppContainer.glossary.saveChapterTerms(bookId, currentChapterIndex, chapterEntries)
                        }
                    }
                    val parts = buildList {
                        if (bookCandidates.isNotEmpty()) add("存入本书词典 ${bookCandidates.size} 项")
                        if (chapterCandidates.isNotEmpty()) add("仅第 ${currentChapterIndex + 1} 章生效 ${chapterCandidates.size} 项")
                    }
                    val msg = if (parts.isEmpty()) {
                        "未勾选词条（当前章已同步免重复预读）"
                    } else {
                        "已应用：${parts.joinToString("，")}（当前章免重复预读）"
                    }
                    val action = snackbarHostState.showSnackbar(
                        message = msg,
                        actionLabel = "返回",
                        duration = SnackbarDuration.Short,
                    )
                    if (action == SnackbarResult.ActionPerformed) onBack()
                }
            },
            onDismiss = { scannedCandidates = null },
        )
    }

    // 新增词条弹窗
    if (showAddDialog) {
        EntryEditorDialog(
            initial = null,
            bookId = bookId,
            onSave = { entry, _ ->
                scope.launch { AppContainer.glossary.upsert(entry) }
                showAddDialog = false
            },
            onDismiss = { showAddDialog = false },
        )
    }

    // 编辑词条弹窗（支持全书已译章节安全同步改名 + 预览确认 + 一键撤销）
    editingEntry?.let { entry ->
        EntryEditorDialog(
            initial = entry,
            bookId = bookId,
            onSave = { updated, syncAcrossBook ->
                editingEntry = null
                scope.launch {
                    if (syncAcrossBook && updated.translation != entry.translation) {
                        try {
                            val preview = AppContainer.glossary.previewRenameAcrossBook(
                                bookId = bookId,
                                original = updated.original,
                                oldTranslation = entry.translation,
                                newTranslation = updated.translation,
                            )
                            pendingSafeRename = PendingSafeRename(
                                originalEntry = entry,
                                updatedEntry = updated,
                                preview = preview,
                            )
                        } catch (e: Exception) {
                            snackbarHostState.showSnackbar("预览全书替换失败：${e.message ?: "请稍后重试"}")
                        }
                    } else {
                        AppContainer.glossary.upsert(updated)
                        snackbarHostState.showSnackbar("已保存词条修改")
                    }
                }
            },
            onDismiss = { editingEntry = null },
        )
    }

    // 全书安全改译名确认弹窗
    pendingSafeRename?.let { pending ->
        SafeRenameConfirmDialog(
            preview = pending.preview,
            isApplying = isApplyingRename,
            onConfirm = {
                if (isApplyingRename) return@SafeRenameConfirmDialog
                scope.launch {
                    isApplyingRename = true
                    try {
                        // 先按原 ID 原地更新词条（即使同时改了 original 也不会残留重复旧行），再显式传入 oldTranslation 执行安全全书替换
                        AppContainer.glossary.upsert(pending.updatedEntry)
                        val result = AppContainer.glossary.applySafeRenameAcrossBook(
                            bookId = bookId,
                            original = pending.updatedEntry.original,
                            oldTranslation = pending.originalEntry.translation,
                            newTranslation = pending.updatedEntry.translation,
                        )
                        AppContainer.glossary.upsert(pending.updatedEntry)
                        pendingSafeRename = null

                        val undoId = result.undoId
                        val summary = buildString {
                            if (result.totalReplaced > 0) {
                                append("已精准替换 ")
                                val parts = buildList {
                                    if (result.replacedBlocks > 0) add("${result.replacedBlocks} 段正文")
                                    if (result.replacedTitles > 0) add("${result.replacedTitles} 个标题")
                                    if (result.worldviewUpdated) add("世界观设定集")
                                }
                                append(parts.joinToString("、"))
                                if (result.skippedNonOriginalCount > 0) {
                                    append("（跳过 ${result.skippedNonOriginalCount} 处无关段）")
                                }
                            } else if (!undoId.isNullOrBlank()) {
                                append("已更新词条并同步替换网页直译缓存")
                            } else {
                                append("已更新词条（全书暂无匹配段落需替换）")
                            }
                        }

                        if (!undoId.isNullOrBlank()) {
                            val action = snackbarHostState.showSnackbar(
                                message = summary,
                                actionLabel = "撤销",
                                duration = SnackbarDuration.Long,
                            )
                            if (action == SnackbarResult.ActionPerformed) {
                                val restored = AppContainer.glossary.undoRenameAcrossBook(undoId)
                                AppContainer.glossary.upsert(
                                    pending.updatedEntry.copy(translation = pending.originalEntry.translation),
                                )
                                snackbarHostState.showSnackbar("已撤销全书改名，恢复 $restored 处译文与原词条译名")
                            }
                        } else {
                            snackbarHostState.showSnackbar(summary)
                        }
                    } catch (e: Exception) {
                        snackbarHostState.showSnackbar("全书替换失败：${e.message ?: "请稍后重试"}")
                    } finally {
                        isApplyingRename = false
                    }
                }
            },
            onDismiss = {
                if (!isApplyingRename) pendingSafeRename = null
            },
        )
    }

    // 粘贴导入译名表抽屉
    if (showImportDialog) {
        ImportGlossarySheet(
            onImport = { text ->
                scope.launch {
                    val n = AppContainer.glossary.importFromText(bookId, text)
                    snackbarHostState.showSnackbar("成功导入 $n 条词条")
                }
                showImportDialog = false
            },
            onDismiss = { showImportDialog = false },
        )
    }
}
