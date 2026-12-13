package com.yiyue.reader.backend.glossary

import com.yiyue.reader.backend.db.YiYueDatabase
import com.yiyue.reader.backend.extractor.RealWebPageBridge
import com.yiyue.reader.backend.translator.RealTranslationEngine
import com.yiyue.reader.domain.model.Book
import com.yiyue.reader.domain.model.BookLanguage
import com.yiyue.reader.domain.model.BookStatus
import com.yiyue.reader.domain.model.Gender
import com.yiyue.reader.domain.model.GlossaryCategory
import com.yiyue.reader.domain.model.GlossaryEntry
import com.yiyue.reader.domain.model.TranslationStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 覆盖 v1.7.2 四项核心优化的 JVM 单元测试：
 * 1. AI 补充扫描章节规划与均衡采样（避免串行回扫前几章、避免单章饿死当前章）；
 * 2. 「黑话」全局替换与历史 #黑话 标签导入向后兼容；
 * 3. 世界观设定在正文、标题、互动选项及网页直译全路径的全书作用域；
 * 4. 专业术语默认仅当前章节生效、章节术语编解码与合并不污染全书词典。
 */
class GlossaryAndScopeTest {

    @Test
    fun planScanChapterIndices_supplementalPrioritizesReadingAndCachedNeighbors() {
        val plan = RealGlossaryRepository.planScanChapterIndices(
            totalChapters = 30,
            readingChapterIndex = 14,
            chapterCount = 3,
            fetchedIndices = setOf(0, 1, 13, 14, 15),
            isSupplemental = true,
        )

        assertEquals(listOf(14, 15, 13), plan)
        assertFalse("补充扫描不应回扫已扫过的第 1 章", 0 in plan)
    }

    @Test
    fun planScanChapterIndices_initialIncludesReadingChapterAndEarlyChapters() {
        val plan = RealGlossaryRepository.planScanChapterIndices(
            totalChapters = 20,
            readingChapterIndex = 6,
            chapterCount = 3,
            fetchedIndices = setOf(0, 6),
            isSupplemental = false,
        )

        assertEquals(3, plan.size)
        assertEquals(6, plan.first())
        assertTrue("首次扫描应同时覆盖前几章以提炼全书世界观", 0 in plan)
    }

    @Test
    fun sampleMultiChapterParagraphs_neverStarvesReadingChapterWhenEarlierChapterIsHuge() {
        val hugeCh0 = (1..40).map { i -> "Chapter zero paragraph $i " + "alpha ".repeat(40) }
        val ch10 = (1..15).map { i -> "Current chapter paragraph $i with Kael and Greyzone " + "beta ".repeat(20) }

        val (sampled, scannedIndices) = RealGlossaryRepository.sampleMultiChapterParagraphs(
            chapterParagraphs = listOf(0 to hugeCh0, 10 to ch10),
            maxTotalChars = 4800,
            priorityChapterIndex = 10,
        )

        assertTrue("采样结果必须包含当前阅读章（第 11 章）", 10 in scannedIndices)
        assertTrue("采样结果应包含第 1 章", 0 in scannedIndices)
        assertTrue(sampled.any { it.contains("Current chapter paragraph") })
        assertTrue(sampled.any { it.contains("Chapter zero paragraph 1 ") })
        assertTrue("长章应采样到结尾段", sampled.any { it.contains("Chapter zero paragraph 40 ") })
        val totalLen = sampled.sumOf { it.length }
        assertTrue("总采样字符应控制在预算附近，实际=$totalLen", totalLen <= 5600)
    }

    @Test
    fun parseGlossaryImportText_supportsNewTerminologyTagsAndLegacyHeihuaBackwardCompatibility() {
        val input = """
            # 这是世界观注释行，应被忽略
            Alice = 爱丽丝 #女 // 说话简短冷酷
            Deck : 神经接入舱 #专业术语 // 勿直译为甲板
            Aether = 以太回路 #术语
            Greyzone = 灰域 #设定 // 无监管义体市场
            OldSlang = 老旧黑市代号 #黑话 // 兼容历史旧备份标签
            Too Blue = 筋疲力竭 #俚语
            Valoria = 瓦洛里亚 #地名
            Starfall = 星陨斩 #技能
            Nightwatch = 守夜人议会 #组织
            ChronoKey = 时序之钥 #物品
        """.trimIndent()

        val parsed = RealGlossaryRepository.parseGlossaryImportText(bookId = "b1", text = input)
        assertEquals(10, parsed.size)

        val byOrig = parsed.associateBy { it.original }
        assertEquals(GlossaryCategory.CHARACTER, byOrig["Alice"]?.category)
        assertEquals(Gender.FEMALE, byOrig["Alice"]?.gender)
        assertEquals("爱丽丝", byOrig["Alice"]?.translation)
        assertEquals("说话简短冷酷", byOrig["Alice"]?.note)

        assertEquals(GlossaryCategory.WORLDVIEW, byOrig["Deck"]?.category)
        assertEquals("神经接入舱", byOrig["Deck"]?.translation)
        assertEquals("勿直译为甲板", byOrig["Deck"]?.note)

        assertEquals(GlossaryCategory.WORLDVIEW, byOrig["Aether"]?.category)
        assertEquals("以太回路", byOrig["Aether"]?.translation)

        assertEquals(GlossaryCategory.WORLDVIEW, byOrig["Greyzone"]?.category)
        assertEquals("灰域", byOrig["Greyzone"]?.translation)

        // 历史 #黑话 标签必须保持 100% 向后兼容解析为 WORLDVIEW（专业术语）且标签被干净剔除
        assertEquals(GlossaryCategory.WORLDVIEW, byOrig["OldSlang"]?.category)
        assertEquals("老旧黑市代号", byOrig["OldSlang"]?.translation)
        assertEquals("兼容历史旧备份标签", byOrig["OldSlang"]?.note)

        assertEquals(GlossaryCategory.IDIOM, byOrig["Too Blue"]?.category)
        assertEquals(GlossaryCategory.PLACE, byOrig["Valoria"]?.category)
        assertEquals(GlossaryCategory.SKILL, byOrig["Starfall"]?.category)
        assertEquals(GlossaryCategory.ORGANIZATION, byOrig["Nightwatch"]?.category)
        assertEquals(GlossaryCategory.ITEM, byOrig["ChronoKey"]?.category)
    }

    @Test
    fun glossaryCategory_worldviewLabelIsProfessionalTermAndDefaultsToChapterScope() {
        assertEquals("WORLDVIEW", GlossaryCategory.WORLDVIEW.name)
        assertEquals("专业术语", GlossaryCategory.WORLDVIEW.label)
        assertFalse(GlossaryCategory.entries.any { it.label.contains("黑话") })

        assertTrue(GlossaryCategory.WORLDVIEW.defaultsToChapterScope)
        assertTrue(GlossaryCategory.IDIOM.defaultsToChapterScope)
        assertFalse(GlossaryCategory.CHARACTER.defaultsToChapterScope)
        assertFalse(GlossaryCategory.PLACE.defaultsToChapterScope)
        assertFalse(GlossaryCategory.SKILL.defaultsToChapterScope)
        assertFalse(GlossaryCategory.ORGANIZATION.defaultsToChapterScope)
        assertFalse(GlossaryCategory.ITEM.defaultsToChapterScope)
        assertFalse(GlossaryCategory.OTHER.defaultsToChapterScope)
    }

    @Test
    fun chapterScopedTermsCodecAndMerge_roundTripsAndOverridesWithoutMutatingBookGlossary() {
        val chapterTerms = listOf(
            GlossaryEntry(
                id = "ch-1",
                bookId = "book-1",
                original = "Deck",
                translation = "神经接入舱",
                category = GlossaryCategory.WORLDVIEW,
                note = "本章赛博潜行语境",
            ),
            GlossaryEntry(
                id = "ch-2",
                bookId = "book-1",
                original = "deck",
                translation = "重复项应去重",
                category = GlossaryCategory.WORLDVIEW,
            ),
        )
        val encoded = YiYueDatabase.encodeChapterTermsJson(chapterTerms)
        val decoded = YiYueDatabase.decodeChapterTermsJson("book-1", encoded)
        assertEquals(1, decoded.size)
        assertEquals("Deck", decoded.first().original)
        assertEquals("神经接入舱", decoded.first().translation)
        assertEquals(GlossaryCategory.WORLDVIEW, decoded.first().category)
        assertEquals("本章赛博潜行语境", decoded.first().note)
        assertEquals(emptyList<GlossaryEntry>(), YiYueDatabase.decodeChapterTermsJson("book-1", "{broken"))

        val bookGlossary = listOf(
            GlossaryEntry("g-1", "book-1", "Deck", "甲板", GlossaryCategory.ITEM),
            GlossaryEntry("g-2", "book-1", "Kael", "凯尔", GlossaryCategory.CHARACTER, Gender.MALE),
        )
        val mergedChapter1 = RealTranslationEngine.mergeGlossaryWithChapterScope(decoded, bookGlossary)
        assertEquals(2, mergedChapter1.size)
        assertEquals("神经接入舱", mergedChapter1.first { it.original.equals("Deck", ignoreCase = true) }.translation)
        assertEquals("凯尔", mergedChapter1.first { it.original == "Kael" }.translation)

        // 切到下一章（无本章临时术语）时，全书词典仍完好无损，不被上一章临时专业术语污染
        val mergedChapter2 = RealTranslationEngine.mergeGlossaryWithChapterScope(emptyList(), bookGlossary)
        assertEquals("甲板", mergedChapter2.first { it.original == "Deck" }.translation)
    }

    @Test
    fun translationPrompts_applyFullBookWorldviewConsistentlyWithoutHeihuaWording() {
        val worldview = "1. 世界观背景：蒸汽朋克天空之城。\n2. 人物口吻：凯尔沉稳克制。\n3. 行文基调：冷峻细腻。"
        val glossary = listOf(
            GlossaryEntry("1", "b1", "Kael", "凯尔", GlossaryCategory.CHARACTER, Gender.MALE),
            GlossaryEntry("2", "b1", "Deck", "神经接入舱", GlossaryCategory.WORLDVIEW, note = "勿直译为甲板"),
        )

        val bodyPrompt = RealTranslationEngine.buildSystemPrompt(
            style = TranslationStyle.LITERARY,
            worldviewNote = worldview,
            glossary = glossary,
            chunkText = "Kael jacked into the Deck silently.",
            numbered = true,
        )
        assertTrue(bodyPrompt.contains("全书通用"))
        assertTrue(bodyPrompt.contains("蒸汽朋克天空之城"))
        assertTrue(bodyPrompt.contains("专业术语、特色用语与双关语对照表"))
        assertTrue(bodyPrompt.contains("神经接入舱"))
        assertFalse(bodyPrompt.contains("黑话"))

        val titlePrompt = RealTranslationEngine.buildTitleSystemPrompt(
            worldviewNote = worldview,
            glossary = glossary,
            title = "Kael and the Deck",
        )
        assertTrue(titlePrompt.contains("蒸汽朋克天空之城"))
        assertTrue(titlePrompt.contains("Kael -> 凯尔"))
        assertTrue(titlePrompt.contains("Deck -> 神经接入舱"))

        val choicesPrompt = RealTranslationEngine.buildChoicesSystemPrompt(
            worldviewNote = worldview,
            glossary = glossary,
            choicesPrompt = "[[P1]]\nFollow Kael to the Deck.",
        )
        assertTrue(choicesPrompt.contains("蒸汽朋克天空之城"))
        assertTrue(choicesPrompt.contains("Kael -> 凯尔"))
    }

    @Test
    fun resolveBookForInlineUrl_inheritsBookWorldviewAcrossUnindexedAndPaginatedChapters() {
        val royalRoadBook = sampleBook(
            id = "rr-1",
            sourceUrl = "https://www.royalroad.com/fiction/21220",
            worldviewNote = "时间循环魔法学院世界观",
        )
        val literoticaBook = sampleBook(
            id = "lit-1",
            sourceUrl = "https://www.literotica.com/s/clockwork-tale",
            worldviewNote = "维多利亚机械设定",
        )
        val otherLiteroticaBook = sampleBook(
            id = "lit-2",
            sourceUrl = "https://www.literotica.com/s/completely-other-story",
            worldviewNote = "另一本书设定",
        )

        // 1. 尚未入库 chapters 表的新章节 URL 也能通过 storyKey 继承全书世界观
        val (rrMatched, rrIdx) = RealWebPageBridge.resolveBookForInlineUrl(
            cleanUrl = "https://www.royalroad.com/fiction/21220/mother-of-learning/chapter/999999",
            exactChapterMatch = null,
            withoutPageChapterMatch = null,
            sourceUrlMatch = null,
            allBooks = listOf(royalRoadBook, literoticaBook),
        )
        assertNotNull(rrMatched)
        assertEquals("rr-1", rrMatched?.id)
        assertNull(rrIdx)

        // 2. 同章分页 ?page=2 去除页码后可精确匹配原章节，同时继承全书世界观与本章临时术语
        val stripped = RealWebPageBridge.stripPageQueryParam("https://www.literotica.com/s/clockwork-tale-ch-02?page=2")
        assertEquals("https://www.literotica.com/s/clockwork-tale-ch-02", stripped)
        val (litMatched, litIdx) = RealWebPageBridge.resolveBookForInlineUrl(
            cleanUrl = "https://www.literotica.com/s/clockwork-tale-ch-02?page=2",
            exactChapterMatch = null,
            withoutPageChapterMatch = literoticaBook to 1,
            sourceUrlMatch = null,
            allBooks = listOf(literoticaBook, otherLiteroticaBook),
        )
        assertEquals("lit-1", litMatched?.id)
        assertEquals(1, litIdx)

        // 3. 同站不同书绝不误匹配
        val (unrelated, _) = RealWebPageBridge.resolveBookForInlineUrl(
            cleanUrl = "https://www.literotica.com/s/brand-new-novel-ch-01",
            exactChapterMatch = null,
            withoutPageChapterMatch = null,
            sourceUrlMatch = null,
            allBooks = listOf(literoticaBook, otherLiteroticaBook),
        )
        assertNull(unrelated)
    }

    private fun sampleBook(id: String, sourceUrl: String, worldviewNote: String?): Book = Book(
        id = id,
        titleZh = null,
        titleOriginal = "Sample",
        author = "Author",
        sourceSite = "example.com",
        sourceUrl = sourceUrl,
        language = BookLanguage.ENGLISH,
        status = BookStatus.SERIALIZING,
        tags = emptyList(),
        isPrivate = false,
        totalChapters = 10,
        translatedChapters = 0,
        readingChapterIndex = 0,
        readingParagraphIndex = 0,
        readingChapterTitle = null,
        worldviewNote = worldviewNote,
    )
}
