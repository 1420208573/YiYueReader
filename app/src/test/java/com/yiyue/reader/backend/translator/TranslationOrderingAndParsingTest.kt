package com.yiyue.reader.backend.translator

import com.yiyue.reader.backend.extractor.RealWebPageBridge
import com.yiyue.reader.domain.model.ChapterContent
import com.yiyue.reader.domain.model.ChoiceLink
import com.yiyue.reader.domain.model.ContentBlock
import com.yiyue.reader.domain.model.TextKind
import com.yiyue.reader.domain.model.TranslationEvent
import com.yiyue.reader.ui.reader.ReaderViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationOrderingAndParsingTest {

    @Test
    fun parseTranslatedParts_recoversDuplicateMarkersAndLeadingUnmarkedP1() {
        // 1. 模型重复输出 [[P2]]（含空回显）时绝不清空该段译文，保留更完整的一份
        val duplicateEcho = "[[P1]] 第一段译文。\n[[P2]]\n[[P2]] 第二段完整译文。\n[[P3]] 第三段译文。"
        assertEquals(
            listOf("第一段译文。", "第二段完整译文。", "第三段译文。"),
            TranslationChunkingAndParsing.parseTranslatedParts(
                text = duplicateEcho,
                count = 3,
                cutOff = false,
                preview = false,
            ),
        )

        val duplicateLongerFirst = "[[P1]] 第一段完整译文，包含完整句意。\n[[P1]] 简短重复\n[[P2]] 第二段译文。"
        assertEquals(
            listOf("第一段完整译文，包含完整句意。", "第二段译文。"),
            TranslationChunkingAndParsing.parseTranslatedParts(
                text = duplicateLongerFirst,
                count = 2,
                cutOff = false,
                preview = false,
            ),
        )

        // 2. 模型遗漏 [[P1]] 标记、直接输出首段后接 [[P2]] 时自动挽回第一段
        val missingP1 = "黎明前的海面静得像一面镜子。\n\n[[P2]] 她推开木门走了出去。"
        assertEquals(
            listOf("黎明前的海面静得像一面镜子。", "她推开木门走了出去。"),
            TranslationChunkingAndParsing.parseTranslatedParts(
                text = missingP1,
                count = 2,
                cutOff = false,
                preview = false,
            ),
        )

        // 3. cutOff = true 且非预览时丢弃末段不完整内容触发重试；预览模式保留并清理尾部半截 [[P
        val truncated = "[[P1]] 第一段已完成。\n[[P2]] 第二段只翻到一半[[P"
        assertEquals(
            listOf("第一段已完成。", ""),
            TranslationChunkingAndParsing.parseTranslatedParts(
                text = truncated,
                count = 2,
                cutOff = true,
                preview = false,
            ),
        )
        assertEquals(
            listOf("第一段已完成。", "第二段只翻到一半"),
            TranslationChunkingAndParsing.parseTranslatedParts(
                text = truncated,
                count = 2,
                cutOff = true,
                preview = true,
            ),
        )
    }

    @Test
    fun buildViewportOrderedChunks_prioritizesViewportWithFastLaneAndKeepsOrder() {
        val units = (0 until 10).map { idx -> ParagraphUnit(idx, "Sentence $idx. ".repeat(15)) }

        // 从章首开始：首块走 <= 4 段快车道，全局严格升序
        val fromStart = TranslationChunkingAndParsing.buildViewportOrderedChunks(
            targets = units,
            chunkSize = 1500,
            startParagraph = 0,
        )
        assertTrue(fromStart.first().size <= 4)
        assertEquals((0 until 10).toList(), fromStart.flatten().map { it.index })

        // 从第 6 段开始：>= 6 段排在最前且首块走快车道，随后按正序补齐 0..5
        val fromMid = TranslationChunkingAndParsing.buildViewportOrderedChunks(
            targets = units,
            chunkSize = 1500,
            startParagraph = 6,
        )
        assertEquals(6, fromMid.first().first().index)
        assertEquals(listOf(6, 7, 8, 9, 0, 1, 2, 3, 4, 5), fromMid.flatten().map { it.index })
    }

    @Test
    fun orderedChunkDispatcher_releasesOutOfOrderConcurrentChunksInStrictSlotOrder() = runBlocking {
        val emittedPreviews = mutableListOf<Pair<Int, String>>()
        val emittedDone = mutableListOf<Int>()
        val dispatcher = OrderedChunkDispatcher(
            totalSlots = 3,
            onPreview = { idx, text -> emittedPreviews.add(idx to text) },
            onParagraphDone = { ev -> emittedDone.add(ev.paragraphIndex) },
        )

        // 模拟并发场景：slot 2 最先完成、slot 1 次之，slot 0 最后流式输出并完成
        dispatcher.publishPreview(slot = 2, paragraphIndex = 4, text = "后块预览")
        dispatcher.publishParagraphDone(slot = 2, TranslationEvent.ParagraphDone(5, "五", "m", false))
        dispatcher.publishParagraphDone(slot = 2, TranslationEvent.ParagraphDone(4, "四", "m", false))
        dispatcher.markSlotFinished(slot = 2)

        dispatcher.publishParagraphDone(slot = 1, TranslationEvent.ParagraphDone(3, "三", "m", false))
        dispatcher.publishParagraphDone(slot = 1, TranslationEvent.ParagraphDone(2, "二", "m", false))
        dispatcher.markSlotFinished(slot = 1)

        // slot 0 尚未完成前，后块不得抢先上屏或乱序闪烁预览
        assertTrue(emittedDone.isEmpty())
        assertTrue(emittedPreviews.isEmpty())

        dispatcher.publishPreview(slot = 0, paragraphIndex = 0, text = "零-预览")
        assertEquals(listOf(0 to "零-预览"), emittedPreviews)

        dispatcher.publishParagraphDone(slot = 0, TranslationEvent.ParagraphDone(0, "零", "m", false))
        dispatcher.publishParagraphDone(slot = 0, TranslationEvent.ParagraphDone(1, "一", "m", false))
        dispatcher.markSlotFinished(slot = 0)
        dispatcher.drainAllRemaining()

        // 最终严格按 0, 1, 2, 3, 4, 5 顺序完整发布
        assertEquals(listOf(0, 1, 2, 3, 4, 5), emittedDone)
    }

    @Test
    fun orderedChunkDispatcher_doesNotDeadlockWhenLeadingSlotFails() = runBlocking {
        val emittedDone = mutableListOf<Int>()
        val dispatcher = OrderedChunkDispatcher(
            totalSlots = 3,
            onPreview = { _, _ -> },
            onParagraphDone = { ev -> emittedDone.add(ev.paragraphIndex) },
        )

        // slot 1 与 slot 2 先完成，随后 slot 0 异常结束（零段落完成）
        dispatcher.publishParagraphDone(slot = 1, TranslationEvent.ParagraphDone(2, "二", "m", false))
        dispatcher.markSlotFinished(slot = 1)
        dispatcher.publishParagraphDone(slot = 2, TranslationEvent.ParagraphDone(3, "三", "m", false))
        dispatcher.markSlotFinished(slot = 2)

        dispatcher.markSlotFinished(slot = 0)
        dispatcher.drainAllRemaining()

        assertEquals(listOf(2, 3), emittedDone)
    }

    @Test
    fun inlineDomUpdateMerger_blocksLatePreviewEvenAfterFlushDrain() {
        val merger = RealWebPageBridge.InlineDomUpdateMerger()

        merger.onPreview(idx = 2, text = "流式预览中")
        merger.onParagraphDone(idx = 2, text = "完整终稿译文", viaBackup = false)
        val firstBatch = merger.drain()
        assertEquals(1, firstBatch.size)
        assertFalse(firstBatch[0].isPreview)
        assertEquals("完整终稿译文", firstBatch[0].text)

        // drain 清空 pending 后，即便收到晚到的 Preview 也绝不可覆盖已落地的终稿 DOM
        merger.onPreview(idx = 2, text = "晚到的旧预览")
        assertTrue(merger.drain().isEmpty())

        // 其他未终稿段落仍正常接收预览
        merger.onPreview(idx = 3, text = "第 3 段预览")
        val secondBatch = merger.drain()
        assertEquals(1, secondBatch.size)
        assertTrue(secondBatch[0].isPreview)
        assertEquals(3, secondBatch[0].idx)
    }

    @Test
    fun readerViewModelHelpers_countTrueRenderedBlocksAndDetectBlockLevelCacheDiffs() {
        val uiChapter = ChapterContent(
            bookId = "bk-1",
            chapterIndex = 0,
            titleOriginal = "Chapter 1",
            titleZh = null,
            url = "https://example.com/1",
            blocks = listOf(
                ContentBlock.Text(0, "Line 0", "第零段", TextKind.BODY),
                ContentBlock.Text(1, "***", "***", TextKind.DIVIDER),
                ContentBlock.Text(2, "Line 2", null, TextKind.BODY),
            ),
            choices = listOf(ChoiceLink("Go left", null, "https://example.com/left")),
            hasPrev = false,
            hasNext = true,
        )
        assertEquals(1 to 2, ReaderViewModel.countRenderedTranslatedBlocks(uiChapter))

        // 数据库已保存第 2 段译文时，即使界面外部计数虚高，逐段比对仍必须识别出缺失译文
        val cachedWithMissingFilled = uiChapter.copy(
            blocks = listOf(
                ContentBlock.Text(0, "Line 0", "第零段", TextKind.BODY),
                ContentBlock.Text(1, "***", "***", TextKind.DIVIDER),
                ContentBlock.Text(2, "Line 2", "第二段译文", TextKind.BODY),
            ),
        )
        assertTrue(ReaderViewModel.hasCacheTranslationUpdates(uiChapter, cachedWithMissingFilled))

        // 重翻场景下已译段数相同但译文文本已更新，逐段比对同样应识别更新
        val cachedRetranslated = cachedWithMissingFilled.copy(
            blocks = listOf(
                ContentBlock.Text(0, "Line 0", "第零段精修版", TextKind.BODY),
                ContentBlock.Text(1, "***", "***", TextKind.DIVIDER),
                ContentBlock.Text(2, "Line 2", "第二段译文", TextKind.BODY),
            ),
        )
        assertTrue(ReaderViewModel.hasCacheTranslationUpdates(cachedWithMissingFilled, cachedRetranslated))
        assertFalse(ReaderViewModel.hasCacheTranslationUpdates(cachedRetranslated, cachedRetranslated))
    }
}
