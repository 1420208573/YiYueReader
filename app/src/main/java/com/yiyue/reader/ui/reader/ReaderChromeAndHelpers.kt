package com.yiyue.reader.ui.reader

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface as AndroidTypeface
import android.net.Uri
import android.os.BatteryManager
import android.provider.OpenableColumns
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yiyue.reader.domain.model.ChapterContent
import com.yiyue.reader.domain.model.ContentBlock
import com.yiyue.reader.ui.theme.LocalYiYuePalette
import com.yiyue.reader.ui.theme.YiYueIcons
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 阅读器沉浸状态覆盖层（顶部译文流光进度条、开翻前预读胶囊、底部状态小字条）、
 * 顶栏控制条、模态弹窗宿主及字体/电量/时钟工具函数。
 */
@Composable
internal fun BoxScope.ReaderStatusChromeOverlays(
    chapter: ChapterContent,
    uiState: ReaderUiState,
    progressFraction: Float,
    clockText: String,
    batteryPct: Int,
    navBottomPad: Dp,
    onSkipPreRead: () -> Unit,
    onToggleControls: () -> Unit,
) {
    val palette = LocalYiYuePalette.current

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
                    onClick = onSkipPreRead,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) {
                    Text("跳过直翻", fontSize = 12.sp, color = palette.accent)
                }
            }
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .align(Alignment.BottomCenter)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onToggleControls() }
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
            text = "${(progressFraction * 100).toInt()}% · $clockText · ${batteryPct}%",
            fontSize = 11.sp,
            color = palette.textSecondary.copy(alpha = 0.72f),
            maxLines = 1,
        )
    }
}

@Composable
internal fun BoxScope.ReaderTopControlBar(
    visible: Boolean,
    chapterTitle: String,
    bookTitle: String,
    isTranslating: Boolean,
    showAddToShelf: Boolean,
    onBack: () -> Unit,
    onToggleTranslate: () -> Unit,
    onAddToShelf: () -> Unit,
    onOpenGlossary: () -> Unit,
    onOpenCatalog: () -> Unit,
) {
    val palette = LocalYiYuePalette.current
    AnimatedVisibility(
        visible = visible,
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
                        text = chapterTitle,
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = bookTitle,
                        fontSize = 11.5.sp,
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = onToggleTranslate) {
                    Icon(
                        imageVector = if (isTranslating) YiYueIcons.Pause else YiYueIcons.Translate,
                        contentDescription = if (isTranslating) "暂停翻译" else "翻译本章",
                        tint = palette.accent,
                    )
                }
                if (showAddToShelf) {
                    IconButton(onClick = onAddToShelf) {
                        Icon(YiYueIcons.BookmarkAdd, "收入书架", tint = palette.accent)
                    }
                }
                IconButton(onClick = onOpenGlossary) {
                    Icon(YiYueIcons.Book, "世界观与词典", tint = palette.textPrimary)
                }
                IconButton(onClick = onOpenCatalog) {
                    Icon(Icons.AutoMirrored.Rounded.List, "章节目录", tint = palette.textPrimary)
                }
            }
        }
    }
}

@Composable
internal fun ReaderModalHosts(
    context: Context,
    vm: ReaderViewModel,
    uiState: ReaderUiState,
    scope: CoroutineScope,
    snackbarHostState: SnackbarHostState,
    actionTargetBlock: ContentBlock.Text?,
    onSetActionTarget: (ContentBlock.Text?) -> Unit,
    editingBlock: ContentBlock.Text?,
    onSetEditingBlock: (ContentBlock.Text?) -> Unit,
    renamingBlock: ContentBlock.Text?,
    onSetRenamingBlock: (ContentBlock.Text?) -> Unit,
    zoomedImage: ContentBlock.Image?,
    onSetZoomedImage: (ContentBlock.Image?) -> Unit,
) {
    actionTargetBlock?.let { block ->
        ParagraphActionSheet(
            block = block,
            onDismiss = { onSetActionTarget(null) },
            onRetranslate = {
                onSetActionTarget(null)
                vm.retranslateSingle(block.index, forceBackup = false)
            },
            onRetranslateBackup = {
                onSetActionTarget(null)
                vm.retranslateSingle(block.index, forceBackup = true)
            },
            onEdit = {
                onSetEditingBlock(block)
                onSetActionTarget(null)
            },
            onRename = {
                onSetRenamingBlock(block)
                onSetActionTarget(null)
            },
            onCopy = {
                val txt = buildString {
                    if (!block.translation.isNullOrBlank()) appendLine(block.translation)
                    append(block.original)
                }
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.setPrimaryClip(ClipData.newPlainText("yiyue", txt))
                onSetActionTarget(null)
                scope.launch { snackbarHostState.showSnackbar("已复制到剪贴板") }
            },
        )
    }

    editingBlock?.let { block ->
        EditTranslationDialog(
            block = block,
            onSave = { editedText ->
                vm.saveManualEdit(block.index, editedText)
                onSetEditingBlock(null)
            },
            onDismiss = { onSetEditingBlock(null) },
        )
    }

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
                onSetRenamingBlock(null)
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
            onDismiss = { onSetRenamingBlock(null) },
        )
    }

    zoomedImage?.let { img ->
        ZoomedImageDialog(
            image = img,
            onDismiss = { onSetZoomedImage(null) },
        )
    }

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

private val clockFormatterThreadLocal = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
}

internal fun formatClock(): String =
    (clockFormatterThreadLocal.get() ?: SimpleDateFormat("HH:mm", Locale.getDefault())).format(Date())

internal fun readBatteryPercent(context: Context): Int {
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

internal suspend fun copyFontToPrivateDir(context: Context, uri: Uri): Pair<String, String>? = withContext(Dispatchers.IO) {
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
