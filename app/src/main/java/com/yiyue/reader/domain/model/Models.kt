package com.yiyue.reader.domain.model

/**
 * 《译阅》统一数据结构（前后端共用）。
 *
 * 第一阶段（前端）只使用这些结构做界面展示；
 * 第二阶段（后端）负责用 Room 数据库 / 网络抓取 / AI 翻译把真实数据填进来。
 */

enum class BookLanguage(val label: String) { ENGLISH("英文"), JAPANESE("日文"), OTHER("其他") }

enum class BookStatus(val label: String) { SERIALIZING("连载中"), COMPLETED("已完结"), UNKNOWN("未知") }

data class Book(
    val id: String,
    /** AI 汉化后的中文书名；为空时界面显示外文原名 */
    val titleZh: String?,
    val titleOriginal: String,
    val author: String,
    /** 来源站点域名，例如 www.royalroad.com */
    val sourceSite: String,
    val sourceUrl: String,
    val coverUrl: String? = null,
    val language: BookLanguage,
    val status: BookStatus,
    val tags: List<String>,
    /** 是否位于「二楼私密书架」 */
    val isPrivate: Boolean,
    val totalChapters: Int,
    val translatedChapters: Int,
    val readingChapterIndex: Int,
    val readingParagraphIndex: Int,
    val readingChapterTitle: String?,
    val readingScrollOffset: Int = 0,
    /** 是否已被用户收进书架（仅点逛书【精读】而未点【收书架】为 false，可在设置中一键清理临时缓存） */
    val inShelf: Boolean = true,
    /** 本书专属《世界观背景、人物口吻与行文基调设定集》（建议精炼控制在 600 字以内） */
    val worldviewNote: String? = null,
    /** 下拉刷新发现更新且已自动翻好 —— 显示「熟肉就绪」 */
    val hasFreshTranslatedUpdate: Boolean = false,
    val newChapterCount: Int = 0,
    val lastReadAt: Long = 0L,
) {
    val displayTitle: String get() = titleZh?.takeIf { it.isNotBlank() } ?: titleOriginal
    val translatedFraction: Float
        get() = if (totalChapters <= 0) 0f else (translatedChapters.toFloat() / totalChapters).coerceIn(0f, 1f)
}

enum class ChapterTranslationState(val label: String) {
    NONE("未翻译"), PARTIAL("部分翻译"), TRANSLATING("翻译中"), DONE("已翻译")
}

data class ChapterInfo(
    val bookId: String,
    val index: Int,
    val titleOriginal: String,
    val titleZh: String?,
    val url: String,
    val state: ChapterTranslationState,
    val paragraphCount: Int,
    val translatedParagraphs: Int,
) {
    val displayTitle: String get() = titleZh?.takeIf { it.isNotBlank() } ?: titleOriginal
}

enum class TextKind { BODY, HEADING, DIVIDER }

/** 正文中的一个块：文字段落或插画 */
sealed interface ContentBlock {
    val index: Int

    data class Text(
        override val index: Int,
        val original: String,
        val translation: String? = null,
        val kind: TextKind = TextKind.BODY,
        /** 翻译该段所用模型名，例如 deepseek-chat */
        val translatedBy: String? = null,
        /** 是否由「备用兜底接口」补译 */
        val viaBackup: Boolean = false,
        val manuallyEdited: Boolean = false,
    ) : ContentBlock

    data class Image(
        override val index: Int,
        val url: String,
        val caption: String? = null,
    ) : ContentBlock
}

/** 互动分支小说（如 CHYOA）章末的剧情选项 */
data class ChoiceLink(val text: String, val textZh: String?, val url: String)

data class ChapterContent(
    val bookId: String,
    val chapterIndex: Int,
    val titleOriginal: String,
    val titleZh: String?,
    val url: String,
    val blocks: List<ContentBlock>,
    val choices: List<ChoiceLink> = emptyList(),
    val hasPrev: Boolean,
    val hasNext: Boolean,
) {
    val displayTitle: String get() = titleZh?.takeIf { it.isNotBlank() } ?: titleOriginal
}

/** AI 翻译过程中推送给界面的事件流 */
sealed interface TranslationEvent {
    data class Started(val totalParagraphs: Int) : TranslationEvent
    data class Progress(val done: Int, val total: Int) : TranslationEvent
    /** 流式预览（未完成的半截译文） */
    data class Preview(val paragraphIndex: Int, val text: String) : TranslationEvent
    data class ParagraphDone(
        val paragraphIndex: Int,
        val text: String,
        val modelName: String,
        val viaBackup: Boolean,
    ) : TranslationEvent
    data class TitleTranslated(val titleZh: String) : TranslationEvent
    data class ChoicesTranslated(val choices: List<ChoiceLink>) : TranslationEvent
    data object Finished : TranslationEvent
    data class Failed(val message: String, val recoverable: Boolean = true) : TranslationEvent
}

enum class GlossaryCategory(val label: String) {
    CHARACTER("人物"),
    PLACE("地名"),
    IDIOM("俚语/双关"),
    WORLDVIEW("专业术语"),
    SKILL("技能招式"),
    ORGANIZATION("组织势力"),
    ITEM("物品"),
    OTHER("其他");

    /** 专业术语与俚语/双关默认仅在当前章节生效，用户可手动选择「存入本书词典」以跨章复用 */
    val defaultsToChapterScope: Boolean
        get() = this == WORLDVIEW || this == IDIOM
}

enum class Gender(val label: String) { MALE("男"), FEMALE("女"), UNKNOWN("未知") }

data class GlossaryEntry(
    val id: String,
    val bookId: String,
    val original: String,
    val translation: String,
    val category: GlossaryCategory = GlossaryCategory.CHARACTER,
    val gender: Gender? = null,
    val note: String = "",
    /** 是否是翻译新章节时 AI 自动追记的词条 */
    val autoAdded: Boolean = false,
)

/** 「开翻前 AI 扫描」得到的待确认词条 */
data class GlossaryCandidate(
    val original: String,
    val suggestedTranslation: String,
    val category: GlossaryCategory,
    val gender: Gender?,
    val occurrences: Int,
    val evidence: String,
)

/** AI 词典与世界观扫描的实时阶段反馈 */
data class GlossaryScanProgress(
    val stage: String,
    val detail: String = "",
    val completedSteps: Int = 0,
    val totalSteps: Int = 0,
)

/** 新章节开翻前「第一步：AI 全章预读提取」识别出的非字面俚语、双关语或特定世界观语境词 */
data class PreReadTermCandidate(
    val original: String,
    val contextualMeaning: String,
    val literalTrap: String = "",
    val explanation: String = "",
    val category: GlossaryCategory = GlossaryCategory.IDIOM,
    val sampleQuote: String = "",
) {
    fun buildNote(): String = buildList {
        if (explanation.isNotBlank()) add("语境/口吻：$explanation")
        if (literalTrap.isNotBlank()) add("勿直译为：$literalTrap")
    }.joinToString("；")
}

/** 单章开翻前「全章预读」输出：包含非字面俚语/术语候选 + 世界观/新角色口吻增量生长建议 */
data class ChapterPreReadResult(
    val terms: List<PreReadTermCandidate> = emptyList(),
    val worldviewDelta: String = "",
) {
    val isEmpty: Boolean get() = terms.isEmpty() && worldviewDelta.isBlank()
}

/** 全书统一改译名预览结果：仅统计原文确实命中该外文词的安全段落 */
data class RenamePreview(
    val bookId: String,
    val original: String,
    val oldTranslation: String,
    val newTranslation: String,
    val matchedBlockCount: Int,
    val matchedChapterTitleCount: Int,
    val worldviewMatched: Boolean,
    val skippedNonOriginalCount: Int,
    val sampleSnippets: List<String> = emptyList(),
) {
    val totalHits: Int get() = matchedBlockCount + matchedChapterTitleCount + if (worldviewMatched) 1 else 0
}

/** 全书统一改译名执行结果（含 undoId 支持一键撤销） */
data class RenameApplyResult(
    val undoId: String?,
    val replacedBlocks: Int,
    val replacedTitles: Int,
    val worldviewUpdated: Boolean,
    val skippedNonOriginalCount: Int,
) {
    val totalReplaced: Int get() = replacedBlocks + replacedTitles + if (worldviewUpdated) 1 else 0
}

enum class BatchStatus(val label: String) {
    QUEUED("排队中"), RUNNING("翻译中"), PAUSED("已暂停"), DONE("已完成"), FAILED("有失败"), CANCELLED("已取消")
}

data class BatchJob(
    val id: String,
    val bookId: String,
    val bookTitle: String,
    val totalChapters: Int,
    val doneChapters: Int,
    val failedChapters: Int,
    val currentChapterTitle: String?,
    val status: BatchStatus,
    val startedAt: Long,
) {
    val fraction: Float get() = if (totalChapters == 0) 0f else doneChapters.toFloat() / totalChapters
}

enum class ExportFormat(val label: String, val extension: String, val mime: String) {
    TXT("TXT 文本", "txt", "text/plain"),
    EPUB("EPUB 电子书", "epub", "application/epub+zip"),
}

enum class ExportContent(val label: String) { TRANSLATED("纯中文"), BILINGUAL("中外双语"), ORIGINAL("仅原文") }

data class ExportOptions(
    val format: ExportFormat = ExportFormat.EPUB,
    val content: ExportContent = ExportContent.TRANSLATED,
    /** EPUB 扉页附带「本书主要角色与译名表」 */
    val includeGlossaryPage: Boolean = true,
    /** 打包章节插画 */
    val includeImages: Boolean = true,
    /** null 表示全书 */
    val chapterIndices: List<Int>? = null,
)

data class ExportResult(val success: Boolean, val message: String)

data class Bookmark(val id: String, val title: String, val url: String, val createdAt: Long)

/** 内置浏览器对当前网页的识别结果 */
data class PageAnalysis(
    val isNovelChapter: Boolean,
    val title: String? = null,
    val paragraphCount: Int = 0,
    /** 命中的内置站点规则，例如 royalroad / ao3 / syosetu */
    val siteRuleId: String? = null,
    /** 是否支持「原网页直译」模式 */
    val supportsInline: Boolean = true,
    val bookTitle: String? = null,
    val hasCustomPatch: Boolean = false,
    val isAgeGate: Boolean = false,
)

data class CacheStats(
    val shelfBooks: Int = 0,
    val shelfTranslatedChapters: Int = 0,
    val tempWebBooks: Int = 0,
    val tempWebParagraphs: Int = 0,
    val inlineCachedParagraphs: Int = 0,
    val estimatedTempBytes: Long = 0L,
)

data class ReaderTarget(val bookId: String, val chapterIndex: Int)

data class UpdateCheckResult(
    val checkedBooks: Int,
    val booksWithUpdates: Int,
    val newChapters: Int,
    val autoTranslateQueued: Int,
)

data class BookUsage(val bookId: String, val title: String, val translatedChars: Long, val costCny: Double)

data class UsageStats(
    val sourceChars: Long,
    val translatedChars: Long,
    val inputTokens: Long,
    val outputTokens: Long,
    val estimatedCostCny: Double,
    val perBook: List<BookUsage>,
    val sinceMillis: Long,
)

data class ConnectionTestResult(val ok: Boolean, val latencyMs: Long, val message: String)

/** 全书正文检索命中记录（同时支持译文与外文原文匹配） */
data class BookSearchHit(
    val bookId: String,
    val chapterIndex: Int,
    val chapterTitle: String,
    val paragraphIndex: Int,
    val snippet: String,
    val matchedInTranslation: Boolean,
)

/** WebDAV 云端历史快照条目 */
data class WebDavRemoteSnapshot(
    val fileName: String,
    val href: String,
    val sizeBytes: Long,
    val lastModifiedMillis: Long,
)

/** WebDAV 云同步执行结果 */
data class WebDavSyncResult(
    val ok: Boolean,
    val message: String,
    val syncedAt: Long = System.currentTimeMillis(),
)
