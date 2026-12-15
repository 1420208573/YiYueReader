package com.yiyue.reader.domain.contract

import android.net.Uri
import com.yiyue.reader.domain.model.ApiConfig
import com.yiyue.reader.domain.model.AppSettings
import com.yiyue.reader.domain.model.BatchJob
import com.yiyue.reader.domain.model.Book
import com.yiyue.reader.domain.model.BookSearchHit
import com.yiyue.reader.domain.model.Bookmark
import com.yiyue.reader.domain.model.CacheStats
import com.yiyue.reader.domain.model.ChapterContent
import com.yiyue.reader.domain.model.ChapterInfo
import com.yiyue.reader.domain.model.ChapterPreReadResult
import com.yiyue.reader.domain.model.ConnectionTestResult
import com.yiyue.reader.domain.model.ExportOptions
import com.yiyue.reader.domain.model.ExportResult
import com.yiyue.reader.domain.model.GlossaryCandidate
import com.yiyue.reader.domain.model.GlossaryEntry
import com.yiyue.reader.domain.model.GlossaryScanProgress
import com.yiyue.reader.domain.model.PageAnalysis
import com.yiyue.reader.domain.model.PreReadTermCandidate
import com.yiyue.reader.domain.model.ReaderTarget
import com.yiyue.reader.domain.model.RenameApplyResult
import com.yiyue.reader.domain.model.RenamePreview
import com.yiyue.reader.domain.model.TranslationEvent
import com.yiyue.reader.domain.model.UpdateCheckResult
import com.yiyue.reader.domain.model.UsageStats
import com.yiyue.reader.domain.model.WebDavPrefs
import com.yiyue.reader.domain.model.WebDavRemoteSnapshot
import com.yiyue.reader.domain.model.WebDavSyncResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/*
 * ============================================================================
 *  前后端「标准接口卡槽」
 *
 *  第一阶段：前端界面只依赖这些接口，并由 fake/ 目录下的演示实现驱动。
 *  第二阶段：后端在 backend/ 目录实现这些接口，然后在 AppContainer.init() 中替换掉演示实现。
 *  界面层代码无需任何改动。
 * ============================================================================
 */

/** 书架、章节目录与阅读进度 */
interface BookshelfRepository {
    /** 全部书籍（含私密书架与未入书架的临时精读缓存，界面按 isPrivate / inShelf 自行过滤） */
    fun observeBooks(): Flow<List<Book>>
    fun observeBook(bookId: String): Flow<Book?>
    suspend fun getBookSnapshot(bookId: String): Book?
    fun observeTags(): Flow<List<String>>
    fun observeChapters(bookId: String): Flow<List<ChapterInfo>>

    /** 书架下拉刷新：检查连载更新（仅用户手动触发） */
    suspend fun checkForUpdates(): UpdateCheckResult
    suspend fun setPrivate(bookId: String, private: Boolean)
    suspend fun setInShelf(bookId: String, inShelf: Boolean)
    suspend fun renameBook(bookId: String, newTitle: String)
    suspend fun recognizeBookTitleWithAi(bookId: String): Pair<String, String>
    suspend fun setTags(bookId: String, tags: List<String>)
    suspend fun createTag(name: String)
    suspend fun deleteTag(name: String)
    suspend fun removeBook(bookId: String)
    suspend fun markFreshUpdateSeen(bookId: String)
    suspend fun updateReadingProgress(bookId: String, chapterIndex: Int, paragraphIndex: Int, scrollOffset: Int = 0)

    /** 导入本地 EPUB / TXT 电子书并入库到书架 */
    suspend fun importLocalBook(uri: Uri): Book

    /** 全书检索（同时搜索本书已缓存章节的译文与外文原文） */
    suspend fun searchInBook(bookId: String, query: String, limit: Int = 80): List<BookSearchHit>

    /** 刷新指定书籍的远程目录（用于目录补全或单章书自愈），返回新增章节数 */
    suspend fun refreshBookCatalog(bookId: String): Int = 0
}

/** 章节正文加载（含插画、互动分支选项、已缓存译文） */
interface ReaderRepository {
    suspend fun loadChapter(bookId: String, chapterIndex: Int): ChapterContent
    /** 仅从本地数据库读取已缓存章节快照（不触发网络重抓），用于同步后台/既有译文 */
    suspend fun loadCachedChapter(bookId: String, chapterIndex: Int): ChapterContent? = null
    suspend fun refetchChapter(bookId: String, chapterIndex: Int): ChapterContent
    suspend fun repairSiteWithAi(bookId: String, chapterIndex: Int): Pair<ChapterContent, String>
    suspend fun resetSiteRule(bookId: String, chapterIndex: Int): ChapterContent
    suspend fun openOrAppendChapterUrl(bookId: String, targetUrl: String, fallbackTitle: String): Int
    suspend fun saveManualTranslation(bookId: String, chapterIndex: Int, paragraphIndex: Int, text: String)
}

/** 「主力 + 备用」双接口 AI 翻译引擎 */
interface TranslationEngine {
    /**
     * 翻译整章。startParagraph 用于「滑到哪先翻哪」；onlyMissing=true 时只补译未完成段落。
     * 取消收集该 Flow 即视为「暂停翻译」，已完成段落必须已保存。
     */
    fun translateChapter(
        bookId: String,
        chapterIndex: Int,
        startParagraph: Int = 0,
        onlyMissing: Boolean = true,
        extraTerms: List<GlossaryEntry> = emptyList(),
        forceRetranslateTerms: List<String> = emptyList(),
    ): Flow<TranslationEvent>

    /** 单独重翻一段；forceBackup=true 时强制使用备用接口；extraTerms 用于保持本章生效的专业术语 */
    fun retranslateParagraph(
        bookId: String,
        chapterIndex: Int,
        paragraphIndex: Int,
        forceBackup: Boolean,
        extraTerms: List<GlossaryEntry> = emptyList(),
    ): Flow<TranslationEvent>

    /** 阅读进度回报（0~1）。后端在超过约 70% 时静默预翻下一章 */
    fun onReadingProgress(bookId: String, chapterIndex: Int, fraction: Float)
}

/** 单书角色与专有名词词典 */
interface GlossaryRepository {
    fun observeEntries(bookId: String): Flow<List<GlossaryEntry>>
    suspend fun upsert(entry: GlossaryEntry)
    suspend fun delete(entryId: String)

    /** AI 扫描章节，列出主要角色 / 专有名词 / 专业术语及建议译名，支持阶段进度回调 */
    suspend fun scanCandidates(
        bookId: String,
        chapterCount: Int = 3,
        onProgress: ((GlossaryScanProgress) -> Unit)? = null,
    ): List<GlossaryCandidate>
    suspend fun acceptCandidates(bookId: String, candidates: List<GlossaryCandidate>)

    /** 仅在指定章节生效的临时专业术语/特色用语（不污染全书词典，支持手动一键提升为全书词条） */
    fun observeChapterTerms(bookId: String, chapterIndex: Int): Flow<List<GlossaryEntry>>
    suspend fun getChapterTerms(bookId: String, chapterIndex: Int): List<GlossaryEntry>
    suspend fun saveChapterTerms(bookId: String, chapterIndex: Int, terms: List<GlossaryEntry>)
    suspend fun deleteChapterTerm(bookId: String, chapterIndex: Int, original: String)
    suspend fun promoteChapterTermToBookGlossary(bookId: String, chapterIndex: Int, entry: GlossaryEntry)

    /** 第一步（预读提取）：通读单章全文，提取非字面俚语、双关语、专业术语及世界观增量建议 */
    suspend fun preReadChapter(bookId: String, chapterIndex: Int, forceRefresh: Boolean = false): ChapterPreReadResult
    suspend fun acceptPreReadTerms(bookId: String, terms: List<PreReadTermCandidate>)
    suspend fun markChapterPreReadReviewed(bookId: String, chapterIndex: Int)

    /** 本书《世界观、人物口吻与基调设定集》：AI 扫描生成 / 随章节浓缩生长（控长 <= 650字）/ 手动编辑保存 */
    suspend fun generateOrRefreshWorldview(bookId: String, chapterCount: Int = 3): String
    suspend fun evolveWorldviewWithDelta(bookId: String, delta: String): String
    suspend fun saveWorldview(bookId: String, worldview: String)

    /** 粘贴导入，支持「Alice = 爱丽丝 #女」等常见格式，返回导入条数 */
    suspend fun importFromText(bookId: String, text: String): Int
    suspend fun exportAsText(bookId: String): String

    /** 修改某个原名的译名并同步替换全书已缓存译文，返回受影响段落数 */
    suspend fun renameAcrossBook(bookId: String, original: String, newTranslation: String): Int

    /** 预览全书安全改译名（核对原文命中，避免无关词误替换） */
    suspend fun previewRenameAcrossBook(
        bookId: String,
        original: String,
        oldTranslation: String?,
        newTranslation: String,
    ): RenamePreview

    /** 执行全书安全改译名（同步正文、直译缓存、章节中文标题与设定集），返回含撤销 ID 的结果 */
    suspend fun applySafeRenameAcrossBook(
        bookId: String,
        original: String,
        oldTranslation: String?,
        newTranslation: String,
    ): RenameApplyResult

    /** 一键撤销最近一次全书改译名操作，返回恢复条数 */
    suspend fun undoRenameAcrossBook(undoId: String): Int
}

/** 锁屏 / 后台批量翻译任务 */
interface BatchTranslationScheduler {
    fun observeJobs(): Flow<List<BatchJob>>
    suspend fun enqueue(bookId: String, chapterIndices: List<Int>, skipTranslated: Boolean): String
    suspend fun pause(jobId: String)
    suspend fun resume(jobId: String)
    suspend fun cancel(jobId: String)
}

/** TXT / EPUB 导出（target 为用户在系统文件选择器中选好的位置） */
interface ExportService {
    suspend fun export(bookId: String, options: ExportOptions, target: Uri): ExportResult
}

/** 设置、接口测试、用量账单、备份 */
interface SettingsRepository {
    val settings: StateFlow<AppSettings>
    /** 是否因系统硬件 Keystore 不可用而退化为应用私有目录混淆存储 */
    val isUsingFallbackKeyStorage: StateFlow<Boolean>
    suspend fun update(transform: (AppSettings) -> AppSettings)
    suspend fun fetchModels(config: ApiConfig): List<String>
    suspend fun testConnection(config: ApiConfig): ConnectionTestResult
    fun observeUsage(): Flow<UsageStats>
    suspend fun resetUsage()
    fun observeCacheStats(): Flow<CacheStats>
    suspend fun clearUncollectedCache(): String

    /** 脱敏分享包：只含站点适配规则与词典，剔除 API Key / 私密书架 / 浏览记录 */
    suspend fun exportShareable(target: Uri): String
    suspend fun exportFullBackup(target: Uri): String
    suspend fun importBackup(source: Uri): String
}

/** 内置浏览器书签 */
interface BookmarkRepository {
    fun observeBookmarks(): Flow<List<Bookmark>>
    suspend fun add(title: String, url: String)
    suspend fun remove(url: String)
}

/** 在当前 WebView 页面中执行 JS 并返回结果（evaluateJavascript 的原始返回值） */
fun interface JsEvaluator {
    suspend fun evaluate(script: String): String
}

/** 内置浏览器与采集 / 直译引擎之间的桥 */
interface WebPageBridge {
    /** 广告与弹窗拦截（在 WebView 的 IO 线程调用，须快速返回） */
    fun shouldBlockRequest(url: String): Boolean

    /** 夜间柔光暗色注入的 CSS */
    fun nightModeCss(): String

    /** 判断当前页是否为小说正文页（决定底部【精读】按钮是否亮起） */
    suspend fun analyzePage(url: String, js: JsEvaluator): PageAnalysis

    /** 【精读】：提取正文并建立（或找到）对应书籍，返回要打开的章节 */
    suspend fun openForReading(url: String, js: JsEvaluator): ReaderTarget

    /** 【收书架】 */
    suspend fun addToBookshelf(url: String, js: JsEvaluator): Book

    /** 【直译】：在原网页每段下方插入译文，事件流用于顶部流光进度线 */
    fun startInlineTranslation(url: String, js: JsEvaluator): Flow<TranslationEvent>
    suspend fun stopInlineTranslation(js: JsEvaluator)

    /** 【AI 修复提取】：诊断当前网页 DOM 并生成站点适配补丁 */
    suspend fun repairSiteWithAi(url: String, js: JsEvaluator): String
    suspend fun resetSiteRule(url: String, js: JsEvaluator): String
}

/** WebDAV 云同步服务（兼容坚果云、InfiniCLOUD、Koofr、Nextcloud 与自建 NAS） */
interface WebDavSyncService {
    suspend fun testConnection(config: WebDavPrefs): ConnectionTestResult
    suspend fun listSnapshots(config: WebDavPrefs): List<WebDavRemoteSnapshot>
    /** 智能双向同步：先拉取云端最新快照无损合并到本地，再将合并结果压缩上传 */
    suspend fun smartSync(config: WebDavPrefs): WebDavSyncResult
    /** 将本地全量书架、进度、译文、世界观与词典压缩上传到 WebDAV */
    suspend fun pushToCloud(config: WebDavPrefs): WebDavSyncResult
    /** 从 WebDAV 拉取指定快照（fileName=null 时自动取最新快照）并无损合并入本地 */
    suspend fun pullFromCloud(config: WebDavPrefs, fileName: String? = null): WebDavSyncResult
}
