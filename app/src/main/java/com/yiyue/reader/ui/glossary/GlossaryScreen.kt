package com.yiyue.reader.ui.glossary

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DeleteOutline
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yiyue.reader.domain.contract.AppContainer
import com.yiyue.reader.domain.model.Gender
import com.yiyue.reader.domain.model.GlossaryCandidate
import com.yiyue.reader.domain.model.GlossaryCategory
import com.yiyue.reader.domain.model.GlossaryEntry
import com.yiyue.reader.ui.theme.LocalYiYuePalette
import java.util.UUID
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlossaryScreen(
    bookId: String,
    onBack: () -> Unit,
) {
    val palette = LocalYiYuePalette.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val snackbarHostState = remember { SnackbarHostState() }

    val book by AppContainer.bookshelf.observeBook(bookId).collectAsState(initial = null)
    val entries by AppContainer.glossary.observeEntries(bookId).collectAsState(initial = emptyList())

    var selectedCategory by remember { mutableStateOf<GlossaryCategory?>(null) }
    var isScanning by remember { mutableStateOf(false) }
    var isGeneratingWorldview by remember { mutableStateOf(false) }
    var worldviewExpanded by remember { mutableStateOf(false) }
    var showWorldviewEditor by remember { mutableStateOf(false) }
    var scannedCandidates by remember { mutableStateOf<List<GlossaryCandidate>?>(null) }
    var editingEntry by remember { mutableStateOf<GlossaryEntry?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }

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
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = {
                        if (isScanning) return@Button
                        scope.launch {
                            isScanning = true
                            try {
                                val found = AppContainer.glossary.scanCandidates(bookId, 3)
                                if (found.isEmpty()) {
                                    snackbarHostState.showSnackbar("未发现新的角色或专有名词（可能已全部在词典中）")
                                } else {
                                    scannedCandidates = found
                                }
                            } catch (e: Exception) {
                                snackbarHostState.showSnackbar("扫描未完成：${e.message ?: "请检查网络或设置中的备用接口"}")
                            } finally {
                                isScanning = false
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
                        Text("AI 正在扫描前几章人物与世界观…")
                    } else {
                        Icon(Icons.Rounded.AutoAwesome, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("AI 扫描前几章提取角色译名与世界观")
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
                        Icon(Icons.Rounded.ContentPaste, null, modifier = Modifier.size(16.dp))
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
                                    clipboard.setText(AnnotatedString(text))
                                    snackbarHostState.showSnackbar("已复制本书世界观与词典（共 ${entries.size} 条词条）")
                                }
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.ContentCopy, null, modifier = Modifier.size(16.dp))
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
                                Text(
                                    text = "🌍 世界观与人物口吻设定集",
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.textPrimary,
                                )
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = palette.surfaceVariant,
                                ) {
                                    Text(
                                        text = if (wvText.isEmpty()) "未建立" else "${wvText.length}/650字",
                                        fontSize = 11.sp,
                                        color = palette.textSecondary,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                    )
                                }
                            }

                            if (wvText.isEmpty()) {
                                Text(
                                    text = "记录本书【世界观背景 + 主角说话口吻 + 行文基调】，每次翻译自动顶在系统提示词最前面，并随后续章节自动浓缩生长，彻底告别机翻感。",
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
                                        Icon(Icons.Rounded.AutoAwesome, null, modifier = Modifier.size(15.dp), tint = palette.accent)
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

                if (filtered.isEmpty()) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 42.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "暂无词条，可点上方「AI 扫描提取」或开启新章俚语自动预读",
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
                                        imageVector = Icons.Rounded.DeleteOutline,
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

    // AI 预扫描待确认弹窗
    scannedCandidates?.let { candidates ->
        CandidateConfirmDialog(
            candidates = candidates,
            onConfirm = { accepted ->
                scope.launch {
                    AppContainer.glossary.acceptCandidates(bookId, accepted)
                    snackbarHostState.showSnackbar("已锁定 ${accepted.size} 个角色/专有名词译名")
                }
                scannedCandidates = null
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

    // 编辑词条弹窗（支持全书已译章节同步改名）
    editingEntry?.let { entry ->
        EntryEditorDialog(
            initial = entry,
            bookId = bookId,
            onSave = { updated, syncAcrossBook ->
                scope.launch {
                    if (syncAcrossBook && updated.translation != entry.translation) {
                        val count = AppContainer.glossary.renameAcrossBook(
                            bookId = bookId,
                            original = updated.original,
                            newTranslation = updated.translation,
                        )
                        AppContainer.glossary.upsert(updated)
                        snackbarHostState.showSnackbar("已更新词条并同步替换全书 $count 处译文")
                    } else {
                        AppContainer.glossary.upsert(updated)
                    }
                }
                editingEntry = null
            },
            onDismiss = { editingEntry = null },
        )
    }

    // 粘贴导入译名表弹窗
    if (showImportDialog) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showImportDialog = false },
            title = { Text("一键粘贴导入词典") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "每行一条，支持格式：\nAlice = 爱丽丝 #女 // 说话简短冷酷\nToo Blue = 筋疲力竭 #俚语 // 神经连接过载\nDeck : 神经接入舱 #设定",
                        fontSize = 12.sp,
                        color = palette.textSecondary,
                    )
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        minLines = 5,
                        maxLines = 10,
                        placeholder = { Text("粘贴角色译名或黑话俚语对照表…") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            val n = AppContainer.glossary.importFromText(bookId, text)
                            snackbarHostState.showSnackbar("成功导入 $n 条词条")
                        }
                        showImportDialog = false
                    },
                    enabled = text.isNotBlank(),
                ) { Text("导入") }
            },
            dismissButton = {
                TextButton(onClick = { showImportDialog = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun WorldviewEditorDialog(
    initialText: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalYiYuePalette.current
    var draft by remember(initialText) { mutableStateOf(initialText) }
    val template = """
        1. 世界观背景：（例如：近未来赛博朋克世界，人类与脑机接口高度结合，底层黑客在夹缝求生）
        2. 人物口吻：（例如：主角 Leo 疲惫愤世嫉俗，对话简短粗糙；AI Seraph 用词极度精确冰冷）
        3. 行文基调：（例如：冷峻、充满科技疏离感，对话自然接地气）
    """.trimIndent()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("编辑世界观与人物口吻设定集") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "建议控制在 500~700 字内（当前 ${draft.length} 字）",
                        fontSize = 12.sp,
                        color = if (draft.length > 750) palette.quoteBar else palette.textSecondary,
                    )
                    if (draft.isBlank()) {
                        TextButton(
                            onClick = { draft = template },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        ) {
                            Text("填入模板", fontSize = 12.sp)
                        }
                    }
                }
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    minLines = 7,
                    maxLines = 12,
                    placeholder = { Text(template, fontSize = 12.sp) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(draft) }) { Text("保存设定") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun CandidateConfirmDialog(
    candidates: List<GlossaryCandidate>,
    onConfirm: (List<GlossaryCandidate>) -> Unit,
    onDismiss: () -> Unit,
) {
    var itemsState by remember(candidates) {
        mutableStateOf(candidates.map { it to true })
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("扫出一批新角色/名词，请确认") },
        text = {
            LazyColumn(
                modifier = Modifier.height(300.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(itemsState.size) { idx ->
                    val (cand, checked) = itemsState[idx]
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        tonalElevation = 1.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { c ->
                                        itemsState = itemsState.toMutableList().apply { this[idx] = cand to c }
                                    },
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${cand.original}（出现 ${cand.occurrences} 次）",
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = buildString {
                                            append(cand.category.label)
                                            cand.gender?.let { append(" · ${it.label}") }
                                            if (cand.evidence.isNotBlank()) append(" · ${cand.evidence}")
                                        },
                                        fontSize = 11.5.sp,
                                    )
                                }
                            }
                            OutlinedTextField(
                                value = cand.suggestedTranslation,
                                onValueChange = { newVal ->
                                    itemsState = itemsState.toMutableList().apply {
                                        this[idx] = cand.copy(suggestedTranslation = newVal) to checked
                                    }
                                },
                                label = { Text("锁定译名") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onConfirm(itemsState.filter { it.second }.map { it.first })
            }) { Text("确认锁定") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("暂不") }
        },
    )
}

@Composable
private fun EntryEditorDialog(
    initial: GlossaryEntry?,
    bookId: String,
    onSave: (entry: GlossaryEntry, syncAcrossBook: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var original by remember(initial) { mutableStateOf(initial?.original ?: "") }
    var translation by remember(initial) { mutableStateOf(initial?.translation ?: "") }
    var category by remember(initial) { mutableStateOf(initial?.category ?: GlossaryCategory.CHARACTER) }
    var gender by remember(initial) { mutableStateOf(initial?.gender) }
    var note by remember(initial) { mutableStateOf(initial?.note ?: "") }
    var syncAcrossBook by remember { mutableStateOf(initial != null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "添加词条" else "编辑词条") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = original,
                    onValueChange = { original = it },
                    label = { Text("外文原词 / 原名（如 Too Blue / Leo）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = translation,
                    onValueChange = { translation = it },
                    label = { Text("中文译名 / 语境真实含义") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(GlossaryCategory.entries) { cat ->
                        FilterChip(
                            selected = category == cat,
                            onClick = { category = cat },
                            label = { Text(cat.label, fontSize = 11.5.sp) },
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(null to "不限", Gender.MALE to "男", Gender.FEMALE to "女").forEach { (g, lbl) ->
                        FilterChip(
                            selected = gender == g,
                            onClick = { gender = g },
                            label = { Text(lbl, fontSize = 12.sp) },
                        )
                    }
                }
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("口吻或语境备注（如：说话简短冷酷 / 勿直译为甲板）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (initial != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("同步替换全书已译章节", fontSize = 13.sp)
                        Switch(checked = syncAcrossBook, onCheckedChange = { syncAcrossBook = it })
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val entry = GlossaryEntry(
                        id = initial?.id ?: UUID.randomUUID().toString(),
                        bookId = bookId,
                        original = original.trim(),
                        translation = translation.trim(),
                        category = category,
                        gender = gender,
                        note = note.trim(),
                        autoAdded = initial?.autoAdded ?: false,
                    )
                    onSave(entry, syncAcrossBook)
                },
                enabled = original.isNotBlank() && translation.isNotBlank(),
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
