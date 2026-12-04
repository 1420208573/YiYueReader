package com.yiyue.reader.ui.reader

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yiyue.reader.domain.model.ChapterContent
import com.yiyue.reader.domain.model.ContentBlock
import com.yiyue.reader.domain.model.DisplayMode
import com.yiyue.reader.domain.model.ReadingPrefs
import com.yiyue.reader.domain.model.TextKind
import com.yiyue.reader.ui.theme.ChineseTypesetter

internal data class MeasuredPage(
    val blocks: List<ContentBlock>,
    val needsVerticalScroll: Boolean = false,
)

internal fun findPageForBlockIndex(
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
internal fun paginateChapterMeasured(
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
