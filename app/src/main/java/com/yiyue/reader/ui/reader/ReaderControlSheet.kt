package com.yiyue.reader.ui.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yiyue.reader.domain.model.ChapterContent
import com.yiyue.reader.domain.model.DisplayMode
import com.yiyue.reader.domain.model.PageMode
import com.yiyue.reader.domain.model.ReaderFont
import com.yiyue.reader.domain.model.ReaderThemeMode
import com.yiyue.reader.domain.model.ReadingPrefs
import com.yiyue.reader.ui.theme.LocalYiYuePalette
import com.yiyue.reader.ui.theme.YiYueIcons
import java.util.Locale

@Composable
internal fun ReaderControlSheet(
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

            // 第一步语境预读快捷栏：手动预读本章专业术语/特色用语/世界观增量 + 新章自动预读开关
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
                    Icon(YiYueIcons.AutoAwesome, null, modifier = Modifier.size(15.dp), tint = palette.accent)
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = if (isPreReading) "预读提取中…" else "预读本章术语与设定",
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
                    Icon(YiYueIcons.FontDownload, "从手机导入字体文件", tint = palette.accent, modifier = Modifier.size(18.dp))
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
                        Icon(YiYueIcons.AutoAwesome, null, modifier = Modifier.size(15.dp), tint = palette.accent)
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
