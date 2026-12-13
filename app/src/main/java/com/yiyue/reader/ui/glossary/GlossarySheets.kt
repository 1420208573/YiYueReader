package com.yiyue.reader.ui.glossary

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yiyue.reader.backend.glossary.RealGlossaryRepository
import com.yiyue.reader.domain.model.Gender
import com.yiyue.reader.domain.model.GlossaryCandidate
import com.yiyue.reader.domain.model.GlossaryCategory
import com.yiyue.reader.domain.model.GlossaryEntry
import com.yiyue.reader.domain.model.RenamePreview
import com.yiyue.reader.ui.theme.LocalYiYuePalette
import java.util.UUID

internal data class PendingSafeRename(
    val originalEntry: GlossaryEntry,
    val updatedEntry: GlossaryEntry,
    val preview: RenamePreview,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ImportGlossarySheet(
    onImport: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalYiYuePalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var text by remember { mutableStateOf("") }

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
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "一键粘贴导入词典",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary,
            )
            Text(
                text = "每行一条，支持格式：\nAlice = 爱丽丝 #女 // 说话简短冷酷\nToo Blue = 筋疲力竭 #俚语 // 神经连接过载\nDeck : 神经接入舱 #专业术语（兼容 #设定）",
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = palette.textSecondary,
            )
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                minLines = 5,
                maxLines = 10,
                placeholder = { Text("粘贴角色译名或专业术语/特色用语对照表…") },
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(0.85f),
                ) { Text("取消") }
                Button(
                    onClick = { onImport(text) },
                    enabled = text.isNotBlank(),
                    modifier = Modifier.weight(1.35f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.accent,
                        contentColor = palette.onAccent,
                    ),
                ) { Text("导入词典") }
            }
        }
    }
}

@Composable
internal fun SafeRenameConfirmDialog(
    preview: RenamePreview,
    isApplying: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalYiYuePalette.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("全书安全改译名确认") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = palette.surfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "外文原词：${preview.original}",
                            fontSize = 12.5.sp,
                            color = palette.textSecondary,
                        )
                        Text(
                            text = "「${preview.oldTranslation}」 → 「${preview.newTranslation}」",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary,
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "本次精准替换范围：",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.textPrimary,
                    )
                    Text(
                        text = "• 正文段落：${preview.matchedBlockCount} 段",
                        fontSize = 13.sp,
                        color = palette.textPrimary,
                    )
                    Text(
                        text = "• 章节标题：${preview.matchedChapterTitleCount} 个",
                        fontSize = 13.sp,
                        color = palette.textPrimary,
                    )
                    Text(
                        text = "• 世界观设定集：${if (preview.worldviewMatched) "将同步更新" else "未包含旧译名（无需更新）"}",
                        fontSize = 13.sp,
                        color = palette.textPrimary,
                    )
                }

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = palette.badgeBg,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "🛡️ 已自动跳过 ${preview.skippedNonOriginalCount} 处不含该外文原词的段落（防止误伤无关汉字）",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        lineHeight = 17.sp,
                        color = palette.badgeFg,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }

                if (preview.oldTranslation.length == 1) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = palette.quoteBar.copy(alpha = 0.14f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "⚠️ 温和提醒：旧译名「${preview.oldTranslation}」为单字。即便段落包含外文原词，段内同字普通词语也可能被一并替换，请先核对下方例句；确认后仍可随时点「撤销」恢复。",
                            fontSize = 11.5.sp,
                            lineHeight = 16.5.sp,
                            color = palette.textPrimary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        )
                    }
                }

                val snippets = preview.sampleSnippets.take(3)
                if (snippets.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "替换前后例句对比（展示 ${snippets.size} 条）：",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.textSecondary,
                        )
                        snippets.forEachIndexed { idx, snippet ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = palette.surfaceVariant,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                val parts = snippet.split(" → ", limit = 2)
                                Column(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    if (parts.size == 2) {
                                        Text(
                                            text = "例${idx + 1} 前：${parts[0]}",
                                            fontSize = 11.5.sp,
                                            lineHeight = 16.sp,
                                            color = palette.textSecondary,
                                        )
                                        Text(
                                            text = "例${idx + 1} 后：${parts[1]}",
                                            fontSize = 12.sp,
                                            lineHeight = 17.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = palette.textPrimary,
                                        )
                                    } else {
                                        Text(
                                            text = "例${idx + 1}：$snippet",
                                            fontSize = 12.sp,
                                            lineHeight = 17.sp,
                                            color = palette.textPrimary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = !isApplying,
            ) {
                if (isApplying) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(6.dp))
                    Text("替换中…")
                } else {
                    Text(if (preview.totalHits > 0) "确认替换 (${preview.totalHits} 处)" else "仅保存词条")
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isApplying,
            ) { Text("取消") }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WorldviewEditorDialog(
    initialText: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalYiYuePalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val maxChars = RealGlossaryRepository.MAX_WORLDVIEW_CHARS
    var draft by remember(initialText) { mutableStateOf(initialText.take(maxChars)) }
    val template = """
        1. 世界观背景：（例如：近未来赛博朋克世界，人类与脑机接口高度结合，底层黑客在夹缝求生）
        2. 人物口吻：（例如：主角 Leo 疲惫愤世嫉俗，对话简短粗糙；AI Seraph 用词极度精确冰冷）
        3. 行文基调：（例如：冷峻、充满科技疏离感，对话自然接地气）
    """.trimIndent()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 26.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "编辑世界观与人物口吻设定集",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "推荐 ≤650 字，上限 $maxChars 字（${draft.length}/$maxChars）",
                    fontSize = 12.sp,
                    color = if (draft.length > 650) palette.quoteBar else palette.textSecondary,
                )
                if (draft.isBlank()) {
                    TextButton(
                        onClick = { draft = template.take(maxChars) },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                    ) {
                        Text("填入模板", fontSize = 12.sp)
                    }
                }
            }
            OutlinedTextField(
                value = draft,
                onValueChange = { next ->
                    draft = if (next.length <= maxChars) next else next.take(maxChars)
                },
                minLines = 6,
                maxLines = 12,
                placeholder = { Text(template, fontSize = 12.sp) },
                supportingText = {
                    Text(
                        text = when {
                            draft.length >= maxChars -> "已达翻译系统提示词注入上限 $maxChars 字（超出内容无法生效）"
                            draft.length > 650 -> "已超出推荐 650 字，建议保持精炼以突出核心设定"
                            else -> "保存后对全书所有章节的整章/单段/批量/网页直译一致生效（上限 $maxChars 字）"
                        },
                        fontSize = 11.sp,
                        color = if (draft.length > 650) palette.quoteBar else palette.textSecondary,
                    )
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(0.85f),
                ) { Text("取消") }
                Button(
                    onClick = { onSave(draft.trim().take(maxChars)) },
                    modifier = Modifier.weight(1.35f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.accent,
                        contentColor = palette.onAccent,
                    ),
                ) { Text("保存设定") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CandidateConfirmDialog(
    candidates: List<GlossaryCandidate>,
    currentChapterNumber: Int,
    onConfirm: (bookCandidates: List<GlossaryCandidate>, chapterCandidates: List<GlossaryCandidate>) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalYiYuePalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var itemsState by remember(candidates) {
        mutableStateOf(
            candidates.map { cand ->
                Triple(cand, true, !cand.category.defaultsToChapterScope)
            },
        )
    }
    val hasChapterDefaultTerms = remember(candidates) {
        candidates.any { it.category.defaultsToChapterScope }
    }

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
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "扫出一批新角色/术语，请确认",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.textPrimary,
                )
                if (hasChapterDefaultTerms) {
                    Text(
                        text = "专业术语/俚语默认仅第 $currentChapterNumber 章生效，可点标签切为「存入本书词典」跨章复用",
                        fontSize = 12.sp,
                        color = palette.textSecondary,
                    )
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(370.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(itemsState.size) { idx ->
                    val (cand, checked, saveToBook) = itemsState[idx]
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = palette.surfaceContainerLow,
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
                                            this[idx] = Triple(cand, c, saveToBook)
                                        }
                                    },
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${cand.original}（出现 ${cand.occurrences} 次）",
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = palette.textPrimary,
                                    )
                                    Text(
                                        text = buildString {
                                            append(cand.category.label)
                                            cand.gender?.let { append(" · ${it.label}") }
                                            if (cand.evidence.isNotBlank()) append(" · ${cand.evidence}")
                                        },
                                        fontSize = 11.5.sp,
                                        color = palette.textSecondary,
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                FilterChip(
                                    selected = !saveToBook,
                                    onClick = {
                                        itemsState = itemsState.toMutableList().apply {
                                            this[idx] = Triple(cand, checked, false)
                                        }
                                    },
                                    label = {
                                        Text(
                                            text = "仅本章生效",
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = palette.accent,
                                        selectedLabelColor = palette.onAccent,
                                    ),
                                )
                                FilterChip(
                                    selected = saveToBook,
                                    onClick = {
                                        itemsState = itemsState.toMutableList().apply {
                                            this[idx] = Triple(cand, checked, true)
                                        }
                                    },
                                    label = {
                                        Text(
                                            text = "存入本书词典",
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = palette.accent,
                                        selectedLabelColor = palette.onAccent,
                                    ),
                                )
                            }
                            OutlinedTextField(
                                value = cand.suggestedTranslation,
                                onValueChange = { newVal ->
                                    itemsState = itemsState.toMutableList().apply {
                                        this[idx] = Triple(cand.copy(suggestedTranslation = newVal), checked, saveToBook)
                                    }
                                },
                                label = { Text(if (saveToBook) "全书锁定译名" else "本章译名/释义") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(0.85f),
                ) { Text("暂不") }
                Button(
                    onClick = {
                        val chosen = itemsState.filter { it.second && it.first.suggestedTranslation.isNotBlank() }
                        onConfirm(
                            chosen.filter { it.third }.map { it.first },
                            chosen.filterNot { it.third }.map { it.first },
                        )
                    },
                    modifier = Modifier.weight(1.45f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.accent,
                        contentColor = palette.onAccent,
                    ),
                ) { Text("确认应用") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EntryEditorDialog(
    initial: GlossaryEntry?,
    bookId: String,
    onSave: (entry: GlossaryEntry, syncAcrossBook: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalYiYuePalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var original by remember(initial) { mutableStateOf(initial?.original ?: "") }
    var translation by remember(initial) { mutableStateOf(initial?.translation ?: "") }
    var category by remember(initial) { mutableStateOf(initial?.category ?: GlossaryCategory.CHARACTER) }
    var gender by remember(initial) { mutableStateOf(initial?.gender) }
    var note by remember(initial) { mutableStateOf(initial?.note ?: "") }
    var syncAcrossBook by remember { mutableStateOf(initial != null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 26.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = if (initial == null) "添加词条" else "编辑词条",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary,
            )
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
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = palette.accent,
                            selectedLabelColor = palette.onAccent,
                        ),
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(null to "不限", Gender.MALE to "男", Gender.FEMALE to "女").forEach { (g, lbl) ->
                    FilterChip(
                        selected = gender == g,
                        onClick = { gender = g },
                        label = { Text(lbl, fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = palette.accent,
                            selectedLabelColor = palette.onAccent,
                        ),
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
                    Column(modifier = Modifier.weight(1f)) {
                        Text("同时替换全书已译章节中的旧译名", fontSize = 13.sp, color = palette.textPrimary)
                        Text(
                            text = "核对原文命中后安全替换，支持预览与一键撤销",
                            fontSize = 11.sp,
                            color = palette.textSecondary,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(checked = syncAcrossBook, onCheckedChange = { syncAcrossBook = it })
                }
            }
            Spacer(Modifier.height(2.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(0.85f),
                ) { Text("取消") }
                Button(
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
                    modifier = Modifier.weight(1.35f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.accent,
                        contentColor = palette.onAccent,
                    ),
                ) { Text("保存词条") }
            }
        }
    }
}
