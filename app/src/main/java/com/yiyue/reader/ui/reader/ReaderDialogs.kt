package com.yiyue.reader.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Refresh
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
import androidx.compose.material3.ListItem
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.yiyue.reader.domain.model.ChapterPreReadResult
import com.yiyue.reader.domain.model.ContentBlock
import com.yiyue.reader.domain.model.GlossaryEntry
import com.yiyue.reader.domain.model.PreReadTermCandidate
import com.yiyue.reader.domain.model.RenamePreview
import com.yiyue.reader.ui.theme.LocalYiYuePalette
import com.yiyue.reader.ui.theme.YiYueIcons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ParagraphActionSheet(
    block: ContentBlock.Text,
    onDismiss: () -> Unit,
    onRetranslate: () -> Unit,
    onRetranslateBackup: () -> Unit,
    onEdit: () -> Unit,
    onRename: () -> Unit,
    onCopy: () -> Unit,
) {
    val palette = LocalYiYuePalette.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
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
                modifier = Modifier.clickable(onClick = onRetranslate),
            )
            ListItem(
                leadingContent = { Icon(YiYueIcons.AutoAwesome, null, tint = palette.quoteBar) },
                headlineContent = { Text("强制使用备用接口补翻此段") },
                supportingContent = { Text("适合主力接口拒翻、漏细节或语句僵硬时") },
                modifier = Modifier.clickable(onClick = onRetranslateBackup),
            )
            ListItem(
                leadingContent = { Icon(Icons.Rounded.Edit, null, tint = palette.textPrimary) },
                headlineContent = { Text("手动微调这句译文") },
                modifier = Modifier.clickable(onClick = onEdit),
            )
            ListItem(
                leadingContent = { Icon(YiYueIcons.MenuBook, null, tint = palette.textPrimary) },
                headlineContent = { Text("修改角色/名词译名并全书统一") },
                supportingContent = { Text("改完后自动记入本书词典并同步更新已译章节") },
                modifier = Modifier.clickable(onClick = onRename),
            )
            ListItem(
                leadingContent = { Icon(YiYueIcons.ContentCopy, null, tint = palette.textSecondary) },
                headlineContent = { Text("复制译文与原文") },
                modifier = Modifier.clickable(onClick = onCopy),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditTranslationDialog(
    block: ContentBlock.Text,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalYiYuePalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var text by remember(block) { mutableStateOf(block.translation ?: block.original) }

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
                text = "微调本段译文",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary,
            )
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(0.85f),
                ) { Text("取消") }
                Button(
                    onClick = { onSave(text.trim()) },
                    modifier = Modifier.weight(1.35f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.accent,
                        contentColor = palette.onAccent,
                    ),
                ) { Text("保存译文") }
            }
        }
    }
}

@Composable
internal fun SafeRenameAcrossBookDialog(
    block: ContentBlock.Text,
    glossaryEntries: List<GlossaryEntry>,
    onPreviewRename: suspend (original: String, oldTranslation: String?, newTranslation: String) -> RenamePreview,
    onConfirmRename: (original: String, oldTranslation: String?, newTranslation: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalYiYuePalette.current
    val dialogScope = rememberCoroutineScope()

    val candidates = remember(block.original, glossaryEntries) {
        extractTermCandidatesFromParagraph(block.original, glossaryEntries)
    }
    var originalTerm by remember(block) { mutableStateOf(candidates.firstOrNull()?.first ?: "") }
    var oldTranslation by remember(block) { mutableStateOf(candidates.firstOrNull()?.second ?: "") }
    var newTranslation by remember(block) { mutableStateOf("") }
    var isPreviewLoading by remember(block) { mutableStateOf(false) }
    var previewResult by remember(block) { mutableStateOf<RenamePreview?>(null) }
    var previewError by remember(block) { mutableStateOf<String?>(null) }

    val matchedGlossary = remember(originalTerm, glossaryEntries) {
        val clean = originalTerm.trim()
        if (clean.isEmpty()) null else glossaryEntries.firstOrNull { it.original.equals(clean, ignoreCase = true) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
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
                        val hit = glossaryEntries.firstOrNull { g -> g.original.equals(it.trim(), ignoreCase = true) }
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
                        dialogScope.launch {
                            runCatching {
                                onPreviewRename(
                                    originalTerm.trim(),
                                    oldTranslation.trim().ifBlank { null },
                                    newTranslation.trim(),
                                )
                            }.onSuccess { res ->
                                previewResult = res
                                if (oldTranslation.isBlank() && res.oldTranslation.isNotBlank()) {
                                    oldTranslation = res.oldTranslation
                                }
                            }.onFailure { err ->
                                if (err is CancellationException) throw err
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
                        onConfirmRename(
                            originalTerm.trim(),
                            oldTranslation.trim().ifBlank { null },
                            newTranslation.trim(),
                        )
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
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
internal fun ZoomedImageDialog(
    image: ContentBlock.Image,
    onDismiss: () -> Unit,
) {
    var scale by remember(image) { mutableFloatStateOf(1f) }
    var offset by remember(image) { mutableStateOf(Offset.Zero) }
    val transformState = rememberTransformableState { zoomChange, offsetChange, _ ->
        scale = (scale * zoomChange).coerceIn(1f, 4f)
        offset = if (scale > 1f) offset + offsetChange else Offset.Zero
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.94f))
                .clickable(onClick = onDismiss),
            contentAlignment = Alignment.Center,
        ) {
            AsyncImage(
                model = image.url,
                contentDescription = image.caption,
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
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(16.dp)
                    .background(Color.Black.copy(alpha = 0.5f), CircleShape),
            ) {
                Icon(Icons.Rounded.Close, "关闭图片", tint = Color.White)
            }
            image.caption?.let { cap ->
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PreReadConfirmDialog(
    result: ChapterPreReadResult,
    hasExistingWorldview: Boolean,
    onConfirm: (
        bookGlossaryTerms: List<PreReadTermCandidate>,
        chapterOnlyTerms: List<PreReadTermCandidate>,
        applyWorldviewDelta: Boolean,
        editedWorldviewDelta: String,
    ) -> Unit,
    onSkip: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalYiYuePalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    // 默认：勾选启用但仅在当前章节生效（saveToBook = false），保留手动切换「存入本书词典」以跨章复用
    var itemsState by remember(result.terms) {
        mutableStateOf(result.terms.map { Triple(it, true, false) })
    }
    var applyDelta by remember(result.worldviewDelta) {
        mutableStateOf(result.worldviewDelta.isNotBlank())
    }
    var editedDelta by remember(result.worldviewDelta) {
        mutableStateOf(result.worldviewDelta)
    }

    val checkedItems = itemsState.filter { it.second }
    val allChapterOnly = checkedItems.none { it.third }
    val allSavedToBook = checkedItems.isNotEmpty() && checkedItems.all { it.third }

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
                    text = "开翻前语境与术语预读",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.textPrimary,
                )
                Text(
                    text = "专业术语默认仅本章生效，可按需切为「存入本书词典」跨章复用",
                    fontSize = 12.sp,
                    color = palette.textSecondary,
                )
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(380.dp),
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
                                            text = if (hasExistingWorldview) "🌱 发现新设定 / 角色口吻（全书生效）" else "🌍 初始化本书世界观设定（全书生效）",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = palette.textPrimary,
                                        )
                                        Text(
                                            text = if (hasExistingWorldview) "将浓缩合并进本书设定集，对全书所有章节生效（控长 ≤650字）" else "存入本书设定集，对全书所有章节的各类翻译一致生效",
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
                                selected = allChapterOnly,
                                onClick = {
                                    itemsState = itemsState.map { Triple(it.first, it.second, false) }
                                },
                                label = { Text("仅本章生效", fontSize = 12.sp) },
                                modifier = Modifier.weight(1f),
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = palette.accent,
                                    selectedLabelColor = palette.onAccent,
                                ),
                            )
                            FilterChip(
                                selected = allSavedToBook,
                                onClick = {
                                    itemsState = itemsState.map { Triple(it.first, it.second, true) }
                                },
                                label = { Text("全部存入本书词典", fontSize = 12.sp) },
                                modifier = Modifier.weight(1f),
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = palette.accent,
                                    selectedLabelColor = palette.onAccent,
                                ),
                            )
                        }
                    }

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
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Text(
                                                text = cand.original,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = palette.textPrimary,
                                                modifier = Modifier.weight(1f, fill = false),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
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
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = if (saveToBook) palette.accent else palette.surfaceVariant,
                                        modifier = Modifier.clickable {
                                            itemsState = itemsState.toMutableList().apply {
                                                this[idx] = Triple(cand, checked, !saveToBook)
                                            }
                                        },
                                    ) {
                                        Text(
                                            text = if (saveToBook) "存入本书词典" else "仅本章",
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = if (saveToBook) palette.onAccent else palette.textSecondary,
                                            maxLines = 1,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                        )
                                    }
                                }
                                OutlinedTextField(
                                    value = cand.contextualMeaning,
                                    onValueChange = { newMeaning ->
                                        itemsState = itemsState.toMutableList().apply {
                                            this[idx] = Triple(cand.copy(contextualMeaning = newMeaning), checked, saveToBook)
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

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onSkip,
                    modifier = Modifier.weight(0.85f),
                ) { Text("跳过直翻") }
                Button(
                    onClick = {
                        val chosen = itemsState.filter { it.second && it.first.contextualMeaning.isNotBlank() }
                        onConfirm(
                            chosen.filter { it.third }.map { it.first },
                            chosen.filterNot { it.third }.map { it.first },
                            applyDelta,
                            editedDelta.trim(),
                        )
                    },
                    modifier = Modifier.weight(1.45f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.accent,
                        contentColor = palette.onAccent,
                    ),
                ) { Text("采纳并开始精翻") }
            }
        }
    }
}

/** 从当前段落提取已有词典匹配项及首字母大写/片假名专有名词候选，方便手机端一键点选改名 */
internal fun extractTermCandidatesFromParagraph(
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
