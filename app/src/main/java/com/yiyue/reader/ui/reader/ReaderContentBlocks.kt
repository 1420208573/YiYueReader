package com.yiyue.reader.ui.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.yiyue.reader.domain.model.ChapterContent
import com.yiyue.reader.domain.model.ChoiceLink
import com.yiyue.reader.domain.model.ContentBlock
import com.yiyue.reader.domain.model.DisplayMode
import com.yiyue.reader.domain.model.ReadingPrefs
import com.yiyue.reader.domain.model.TextKind
import com.yiyue.reader.ui.theme.ChineseTypesetter
import com.yiyue.reader.ui.theme.LocalReaderFontFamily
import com.yiyue.reader.ui.theme.LocalYiYuePalette

/**
 * 阅读器正文段落、插画、分隔符与章末互动分支/切章页脚组件。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ReaderBlockItem(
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
internal fun ChapterFooterSection(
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
