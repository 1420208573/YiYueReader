package com.yiyue.reader.ui.bookshelf

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yiyue.reader.domain.contract.AppContainer
import com.yiyue.reader.domain.model.Book
import com.yiyue.reader.ui.theme.LocalYiYuePalette
import com.yiyue.reader.ui.theme.YiYueIcons
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BookActionSheet(
    book: Book,
    onOpenDetail: () -> Unit,
    onOpenGlossary: () -> Unit,
    onRename: () -> Unit,
    onEditTags: () -> Unit,
    onTogglePrivate: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalYiYuePalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 24.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = book.displayTitle,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${book.author.ifBlank { "未知作者" }} · ${book.sourceSite} · 已译 ${book.translatedChapters}/${book.totalChapters} 章",
                    fontSize = 12.sp,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(6.dp))
            HorizontalDivider(color = palette.divider)

            val itemColors = ListItemDefaults.colors(containerColor = Color.Transparent)
            ListItem(
                colors = itemColors,
                leadingContent = { Icon(YiYueIcons.AutoStories, null, tint = palette.accent) },
                headlineContent = { Text("章节目录、全书检索与导出", color = palette.textPrimary) },
                modifier = Modifier.clickable { onDismiss(); onOpenDetail() },
            )
            ListItem(
                colors = itemColors,
                leadingContent = { Icon(YiYueIcons.Book, null, tint = palette.accent) },
                headlineContent = { Text("世界观与专属词典", color = palette.textPrimary) },
                modifier = Modifier.clickable { onDismiss(); onOpenGlossary() },
            )
            ListItem(
                colors = itemColors,
                leadingContent = { Icon(Icons.Rounded.Edit, null, tint = palette.textPrimary) },
                headlineContent = { Text("AI 识别 / 修改书名", color = palette.textPrimary) },
                modifier = Modifier.clickable { onDismiss(); onRename() },
            )
            ListItem(
                colors = itemColors,
                leadingContent = { Icon(YiYueIcons.LocalOffer, null, tint = palette.textPrimary) },
                headlineContent = { Text("编辑分类标签", color = palette.textPrimary) },
                modifier = Modifier.clickable { onDismiss(); onEditTags() },
            )
            ListItem(
                colors = itemColors,
                leadingContent = { Icon(YiYueIcons.VisibilityOff, null, tint = palette.textSecondary) },
                headlineContent = {
                    Text(
                        text = if (book.isPrivate) "移回一楼书架" else "移入二楼私密书架",
                        color = palette.textPrimary,
                    )
                },
                modifier = Modifier.clickable { onDismiss(); onTogglePrivate() },
            )
            HorizontalDivider(color = palette.divider, modifier = Modifier.padding(vertical = 4.dp))
            ListItem(
                colors = itemColors,
                leadingContent = { Icon(YiYueIcons.DeleteOutline, null, tint = palette.quoteBar) },
                headlineContent = { Text("删除书籍与本地缓存", color = palette.quoteBar) },
                modifier = Modifier.clickable { onDismiss(); onDelete() },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookTitleEditorDialog(
    book: Book,
    onSaved: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalYiYuePalette.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var origTitle by remember(book.id) { mutableStateOf(book.titleOriginal) }
    var titleInput by remember(book.id) { mutableStateOf(book.titleZh ?: book.titleOriginal) }
    var isRecognizing by remember { mutableStateOf(false) }
    var hintMsg by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(
        onDismissRequest = { if (!isRecognizing) onDismiss() },
        sheetState = sheetState,
        containerColor = palette.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "AI 识别与修改书名",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary,
            )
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
                    Icon(YiYueIcons.AutoAwesome, null, modifier = Modifier.size(16.dp))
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    enabled = !isRecognizing,
                    modifier = Modifier.weight(0.9f),
                ) { Text("取消") }
                Button(
                    onClick = {
                        scope.launch {
                            runCatching { AppContainer.bookshelf.renameBook(book.id, titleInput) }
                            onSaved("书名已更新")
                        }
                    },
                    enabled = !isRecognizing,
                    modifier = Modifier.weight(1.3f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.accent,
                        contentColor = palette.onAccent,
                    ),
                ) { Text("保存书名") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TagManagerSheet(
    tags: List<String>,
    onCreateTag: (String) -> Unit,
    onDeleteTag: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalYiYuePalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var input by remember { mutableStateOf("") }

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
                text = "管理书架标签",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary,
            )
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
                    Icon(Icons.Rounded.Add, contentDescription = "添加标签", tint = palette.accent)
                }
            }
            if (tags.isEmpty()) {
                Text("暂无自定义标签", fontSize = 13.sp, color = palette.textSecondary)
            } else {
                tags.forEach { tag ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(tag, fontSize = 14.5.sp, color = palette.textPrimary)
                        IconButton(onClick = { onDeleteTag(tag) }, modifier = Modifier.size(32.dp)) {
                            Icon(
                                YiYueIcons.DeleteOutline,
                                contentDescription = "删除",
                                tint = palette.textSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            Button(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = palette.accent,
                    contentColor = palette.onAccent,
                ),
            ) { Text("完成") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditBookTagsSheet(
    book: Book,
    allTags: List<String>,
    onSave: (List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalYiYuePalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selected by remember(book) { mutableStateOf(book.tags.toSet()) }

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
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "设置《${book.displayTitle}》标签",
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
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
                    Text(tag, fontSize = 14.5.sp, color = palette.textPrimary)
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(0.9f),
                ) { Text("取消") }
                Button(
                    onClick = { onSave(selected.toList()) },
                    modifier = Modifier.weight(1.3f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.accent,
                        contentColor = palette.onAccent,
                    ),
                ) { Text("保存标签") }
            }
        }
    }
}
