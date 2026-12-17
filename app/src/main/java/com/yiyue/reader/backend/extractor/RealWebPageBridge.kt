package com.yiyue.reader.backend.extractor

import android.content.Context
import android.net.Uri
import com.yiyue.reader.backend.db.AppJson
import com.yiyue.reader.backend.db.WebInlineCacheItem
import com.yiyue.reader.backend.db.YiYueDatabase
import com.yiyue.reader.backend.translator.RealTranslationEngine
import com.yiyue.reader.domain.contract.AppContainer
import com.yiyue.reader.domain.contract.JsEvaluator
import com.yiyue.reader.domain.contract.WebPageBridge
import com.yiyue.reader.domain.model.Book
import com.yiyue.reader.domain.model.ChoiceLink
import com.yiyue.reader.domain.model.ContentBlock
import com.yiyue.reader.domain.model.GlossaryEntry
import com.yiyue.reader.domain.model.PageAnalysis
import com.yiyue.reader.domain.model.ReaderTarget
import com.yiyue.reader.domain.model.TextKind
import com.yiyue.reader.domain.model.TranslationEvent
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

@Serializable
private data class BridgeAnalysisDto(
    val isNovelChapter: Boolean = false,
    val title: String? = null,
    val paragraphCount: Int = 0,
    val siteRuleId: String? = null,
    val supportsInline: Boolean = true,
    val bookTitle: String? = null,
    val isAgeGate: Boolean = false,
)

@Serializable
private data class SandboxTestDto(
    val oldParagraphs: Int = 0,
    val oldEffChars: Double = 0.0,
    val newParagraphs: Int = 0,
    val newEffChars: Double = 0.0,
)

@Serializable
private data class InlineScanItemDto(
    val index: Int = -1,
    val text: String = "",
)

@Serializable
private data class InlinePrepareDto(
    val firstVisibleIndex: Int = 0,
    val items: List<InlineScanItemDto> = emptyList(),
)

@Serializable
private data class InlineApplyItemDto(
    val idx: Int,
    val text: String,
    val isPreview: Boolean,
    val viaBackup: Boolean,
)

@Serializable
private data class BridgeBlockDto(
    val type: String = "TEXT",
    val url: String = "",
    val caption: String? = null,
    val text: String = "",
    val kind: String = "BODY",
)

@Serializable
private data class BridgeChoiceDto(
    val text: String = "",
    val url: String = "",
)

@Serializable
private data class BridgeChapterItemDto(
    val url: String = "",
    val title: String = "",
)

@Serializable
private data class BridgeExtractionDto(
    val title: String? = null,
    val bookTitle: String? = null,
    val author: String? = null,
    val blocks: List<BridgeBlockDto> = emptyList(),
    val choices: List<BridgeChoiceDto> = emptyList(),
    val chapterList: List<BridgeChapterItemDto> = emptyList(),
    val prevUrl: String? = null,
    val nextUrl: String? = null,
    val intraNextUrl: String? = null,
)

private fun jsQuote(raw: String): String =
    AppJson.lenient.encodeToString(raw)
        .replace("\u2028", "\\u2028")
        .replace("\u2029", "\\u2029")

/**
 * 真实内置浏览器桥接：
 * 1. O(1) 域名后缀拦截常见国外小说站横幅广告、弹窗与追踪域名；
 * 2. 注入夜间柔光护眼 CSS（保护直译译文条并防止吸顶导航/弹窗透底）；
 * 3. 向 WebView 按需注入 assets/js/yiyue_bridge.js 并下发单一内置规则源；
 * 4. 【精读】秒开 + 同章多页拼接；【直译 2.0】视口优先、120ms 批量 rAF 写回、批量落库与无限滚动增量补译；
 * 5. AI 站点自愈规则沙盒试跑对比门禁与一键版本回滚。
 */
class RealWebPageBridge(
    private val context: Context,
    private val db: YiYueDatabase,
    private val extractor: NovelExtractorService,
    private val translator: RealTranslationEngine,
    private val backgroundScope: CoroutineScope = AppContainer.appScope,
) : WebPageBridge {

    companion object {
        internal fun stripPageQueryParam(rawUrl: String): String? {
            val parsed = parseHttpUrl(rawUrl) ?: return null
            val params = parsed.queryParameters()
            if (params.none { it.first.equals("page", ignoreCase = true) }) return null
            val filtered = params.filterNot { it.first.equals("page", ignoreCase = true) }
            return SiteRules.cleanUrl(parsed.buildUrl(queryParams = filtered))
        }

        /**
         * 为原网页直译解析所属书籍与章节索引：
         * 依次尝试精确章节 URL、去分页参数的章节 URL、规范化 storyKey 对应的 sourceUrl 及全库 storyKey 兜底，
         * 确保同书任意章节（即使未提前入目录或处于 ?page=2 分页）都能一致继承本书全书世界观与词典。
         */
        internal fun resolveBookForInlineUrl(
            cleanUrl: String,
            exactChapterMatch: Pair<Book, Int>?,
            withoutPageChapterMatch: Pair<Book, Int>?,
            sourceUrlMatch: Book?,
            allBooks: List<Book>,
        ): Pair<Book?, Int?> {
            if (exactChapterMatch != null) return exactChapterMatch.first to exactChapterMatch.second
            if (withoutPageChapterMatch != null) return withoutPageChapterMatch.first to withoutPageChapterMatch.second
            if (sourceUrlMatch != null) return sourceUrlMatch to null
            val storyKey = SiteRules.chapterStoryKey(cleanUrl)
            val matchedByStoryKey = allBooks.firstOrNull { book ->
                book.sourceUrl.startsWith("http") && SiteRules.chapterStoryKey(book.sourceUrl) == storyKey
            }
            return matchedByStoryKey to null
        }
    }

    internal data class PendingDomUpdate(
        val idx: Int,
        val text: String,
        val isPreview: Boolean,
        val viaBackup: Boolean,
    )

    /**
     * 原网页内联 DOM 更新合并器：
     * - 持久记录已落地的 ParagraphDone 段落索引（跨多次 120ms 冲刷清空 `pending` 依然有效），
     *   彻底拦截任何晚到或乱序的 Preview 覆盖已落地的最终译文节点。
     */
    internal class InlineDomUpdateMerger(
        initialFinalizedIndices: Collection<Int> = emptyList(),
    ) {
        private val lock = Any()
        private val finalizedIndices = HashSet<Int>(initialFinalizedIndices)
        private val pending = LinkedHashMap<Int, PendingDomUpdate>()

        fun onPreview(idx: Int, text: String) {
            synchronized(lock) {
                if (idx in finalizedIndices) return
                val existing = pending[idx]
                if (existing == null || existing.isPreview) {
                    pending[idx] = PendingDomUpdate(
                        idx = idx,
                        text = text,
                        isPreview = true,
                        viaBackup = false,
                    )
                }
            }
        }

        fun onParagraphDone(idx: Int, text: String, viaBackup: Boolean) {
            synchronized(lock) {
                finalizedIndices.add(idx)
                pending[idx] = PendingDomUpdate(
                    idx = idx,
                    text = text,
                    isPreview = false,
                    viaBackup = viaBackup,
                )
            }
        }

        fun drain(): List<PendingDomUpdate> = synchronized(lock) {
            if (pending.isEmpty()) return emptyList()
            val snapshot = pending.values.toList()
            pending.clear()
            snapshot
        }
    }

    private val inlineSessionSeq = AtomicLong(1L)

    @Volatile
    private var cachedBridgeScript: String? = null

    private suspend fun loadBridgeScript(): String {
        cachedBridgeScript?.let { return it }
        return withContext(Dispatchers.IO) {
            cachedBridgeScript ?: context.assets
                .open("js/yiyue_bridge.js")
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
                .also { cachedBridgeScript = it }
        }
    }

    private val adDomainSet: HashSet<String> = hashSetOf(
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "adservice.google.com",
        "pagead2.googlesyndication.com",
        "adnxs.com",
        "pubmatic.com",
        "rubiconproject.com",
        "criteo.com",
        "criteo.net",
        "taboola.com",
        "outbrain.com",
        "mgid.com",
        "popads.net",
        "popcash.net",
        "propellerads.com",
        "exoclick.com",
        "exosrv.com",
        "juicyads.com",
        "trafficjunky.com",
        "trafficjunky.net",
        "trafficstars.com",
        "adsterra.com",
        "highperformanceformat.com",
        "hilltopads.net",
        "monetag.com",
        "clickadu.com",
        "revcontent.com",
        "amazon-adsystem.com",
        "adsafeprotected.com",
        "moatads.com",
        "quantserve.com",
        "scorecardresearch.com",
        "hotjar.com",
        "openx.net",
        "casalemedia.com",
        "bidswitch.net",
        "sharethrough.com",
        "indexww.com",
        "lijit.com",
        "yieldmo.com",
        "mediavine.com",
        "adthrive.com",
        "ezoic.net",
        "freestar.com",
        "nitropay.com",
        "snigelweb.com",
        "adrecover.com",
        "pushwoosh.com",
        "onesignal.com",
        "2mdn.net",
        "adsrvr.org",
        "smartadserver.com",
        "teads.tv",
        "spotxchange.com",
    )

    override fun shouldBlockRequest(url: String): Boolean {
        val host = runCatching { Uri.parse(url).host?.lowercase()?.trimEnd('.') }.getOrNull()
            ?: return false
        if (host.isEmpty()) return false
        var cur = host
        while (true) {
            if (cur in adDomainSet) return true
            if (cur.startsWith("adservice.google.")) return true
            val dot = cur.indexOf('.')
            if (dot < 0 || dot == cur.length - 1) return false
            cur = cur.substring(dot + 1)
        }
    }

    override fun nightModeCss(): String = """
        html, body { background: #14161a !important; color: #cfd5df !important; }
        a { color: #7aa7ff !important; }
        div:not(.yiyue-inline-trans), section, article, main, footer, li, p, span, pre {
            background-color: transparent !important;
            color: inherit !important;
            border-color: rgba(255,255,255,0.12) !important;
        }
        nav, header, [role="navigation"], [role="dialog"], [class*="modal"], [class*="dropdown"] {
            background-color: #1b1e24 !important;
            color: #cfd5df !important;
            border-color: rgba(255,255,255,0.14) !important;
        }
        .yiyue-inline-trans {
            color: #dce2ec !important;
        }
        img, video { filter: brightness(0.84) !important; }
    """.trimIndent()

    private suspend fun ensureInjected(url: String, js: JsEvaluator): Boolean {
        val ready = unquoteJs(js.evaluate("typeof window.__YiYue === 'object' && window.__YiYue.__version === '1.5'"))
        if (ready != "true") {
            js.evaluate(loadBridgeScript())
            js.evaluate("window.__YiYue && window.__YiYue.setBuiltinRules(${jsQuote(SiteRules.builtinRulesJson())});")
        }
        val host = runCatching { Uri.parse(url).host.orEmpty().lowercase() }.getOrDefault("")
        val patch = if (host.isNotEmpty()) {
            withContext(Dispatchers.IO) { db.getSitePatch(host) }
        } else {
            null
        }
        if (patch != null) {
            js.evaluate("window.__YiYue && window.__YiYue.setCustomRule(${jsQuote(patch.ruleJson)});")
        } else {
            js.evaluate("window.__YiYue && window.__YiYue.setCustomRule(null);")
        }
        return patch != null
    }

    override suspend fun analyzePage(url: String, js: JsEvaluator): PageAnalysis {
        if (!url.startsWith("http")) return PageAnalysis(isNovelChapter = false)
        return runCatching {
            val hasPatch = ensureInjected(url, js)
            val raw = unquoteJs(js.evaluate("window.__YiYue.analyze()"))
            val dto = AppJson.lenient.decodeFromString<BridgeAnalysisDto>(raw)
            PageAnalysis(
                isNovelChapter = dto.isNovelChapter,
                title = dto.title?.takeIf { it.isNotBlank() },
                paragraphCount = dto.paragraphCount,
                siteRuleId = dto.siteRuleId?.takeIf { it.isNotBlank() },
                supportsInline = dto.supportsInline,
                bookTitle = dto.bookTitle?.takeIf { it.isNotBlank() },
                hasCustomPatch = hasPatch,
                isAgeGate = dto.isAgeGate,
            )
        }.getOrDefault(PageAnalysis(isNovelChapter = false))
    }

    override suspend fun openForReading(url: String, js: JsEvaluator): ReaderTarget {
        val (book, chapterIndex) = saveLivePageToLibrary(url, js, addToShelf = false)
        return ReaderTarget(book.id, chapterIndex)
    }

    override suspend fun addToBookshelf(url: String, js: JsEvaluator): Book {
        val (book, _) = saveLivePageToLibrary(url, js, addToShelf = true)
        return book
    }

    private suspend fun saveLivePageToLibrary(url: String, js: JsEvaluator, addToShelf: Boolean): Pair<Book, Int> {
        ensureInjected(url, js)
        val raw = unquoteJs(js.evaluate("window.__YiYue.extract()"))
        val rawPayload = parseJsExtraction(raw, url)
        return withContext(Dispatchers.IO) {
            val payload = if (rawPayload.intraNextUrl != null) {
                runCatching { extractor.stitchIntraPages(url, rawPayload) }.getOrDefault(rawPayload)
            } else {
                rawPayload
            }
            val result = extractor.discoverAndSaveBook(url, payload, inShelf = addToShelf)
            val book = result.first
            val cleanUrl = SiteRules.cleanUrl(url)
            val updatedIdx = db.listChapters(book.id).indexOfFirst { SiteRules.cleanUrl(it.url) == cleanUrl }
                .takeIf { it >= 0 } ?: result.second

            // 后台静默补全章节目录与中文书名（禁用后台章节序号重排，避免阅读器已打开当前章并开翻时 chapterIndex 被并发挪移）
            backgroundScope.launch {
                if (book.totalChapters <= 3) {
                    runCatching { extractor.refreshBookChapters(book.id, url, allowRealign = false) }
                }
                if (book.titleZh.isNullOrBlank()) {
                    runCatching { translator.translateBookTitleIfNeeded(book.id) }
                }
            }
            book to updatedIdx
        }
    }

    override suspend fun repairSiteWithAi(url: String, js: JsEvaluator): String {
        if (!url.startsWith("http")) throw IllegalArgumentException("请先打开具体的网页再使用 AI 修复")
        ensureInjected(url, js)
        val analysis = analyzePage(url, js)
        var fetchedDoc: Document? = null
        val hintsJson = if (analysis.isAgeGate) {
            withContext(Dispatchers.IO) {
                val html = extractor.fetchHtml(url)
                val doc = Jsoup.parse(html, url)
                fetchedDoc = doc
                val rule = SiteRules.match(url, db)
                extractor.collectDomHintsFromDoc(doc, url, rule)
            }
        } else {
            unquoteJs(js.evaluate("window.__YiYue.collectDomHints()"))
        }

        val patch = extractor.proposeSitePatchWithAi(url, hintsJson)

        // 落库前沙盒试跑对比门禁，拦截无效或退化规则
        val oldParagraphs: Int
        val oldEffChars: Double
        val newParagraphs: Int
        val newEffChars: Double

        if (analysis.isAgeGate && fetchedDoc != null) {
            val doc = fetchedDoc!!
            val host = runCatching { Uri.parse(url).host.orEmpty().lowercase() }.getOrDefault("")
            val (oldScore, newScore) = withContext(Dispatchers.IO) {
                val curPatchJson = if (host.isNotEmpty()) db.getSitePatch(host)?.ruleJson else null
                extractor.scoreRuleOnDocument(doc, url, curPatchJson) to
                    extractor.scoreRuleOnDocument(doc, url, patch.ruleJson)
            }
            oldParagraphs = oldScore.first
            oldEffChars = oldScore.second
            newParagraphs = newScore.first
            newEffChars = newScore.second
        } else {
            val sandboxRaw = unquoteJs(
                js.evaluate("window.__YiYue ? window.__YiYue.sandboxTestRule(${jsQuote(patch.ruleJson)}) : '{}'"),
            )
            val sb = runCatching { AppJson.lenient.decodeFromString<SandboxTestDto>(sandboxRaw) }
                .getOrDefault(SandboxTestDto())
            oldParagraphs = sb.oldParagraphs
            oldEffChars = sb.oldEffChars
            newParagraphs = sb.newParagraphs
            newEffChars = sb.newEffChars
        }

        if (newParagraphs <= 0 || (oldParagraphs >= 3 && newParagraphs < oldParagraphs && newEffChars < oldEffChars * 0.75)) {
            throw IllegalStateException(
                "AI 新规则试跑效果不如原规则（旧 ${oldParagraphs} 段 → 新 ${newParagraphs} 段），已拦截未覆盖，原规则完好无损",
            )
        }

        withContext(Dispatchers.IO) { db.upsertSitePatch(patch) }
        js.evaluate("window.__YiYue && window.__YiYue.setCustomRule(${jsQuote(patch.ruleJson)});")
        val updated = analyzePage(url, js)
        return if (updated.paragraphCount > 0) {
            "AI 优化已通过沙盒验证并生效（${patch.reason}）：识别到 ${updated.paragraphCount} 段正文"
        } else {
            "已保存站点规则（${patch.reason}）：可点「精读」或刷新网页查看效果"
        }
    }

    override suspend fun resetSiteRule(url: String, js: JsEvaluator): String {
        val host = runCatching { Uri.parse(url).host.orEmpty().lowercase() }.getOrDefault("")
        if (host.isEmpty()) {
            runCatching { js.evaluate("window.__YiYue && window.__YiYue.setCustomRule(null);") }
            return "已恢复默认提取规则"
        }
        val rolledBack = withContext(Dispatchers.IO) { db.rollbackSitePatch(host) }
        return if (rolledBack != null) {
            runCatching {
                js.evaluate("window.__YiYue && window.__YiYue.setCustomRule(${jsQuote(rolledBack.ruleJson)});")
            }
            "已回滚 $host 至上一版可用规则"
        } else {
            runCatching { js.evaluate("window.__YiYue && window.__YiYue.setCustomRule(null);") }
            "已恢复 $host 的默认提取规则"
        }
    }

    override fun startInlineTranslation(url: String, js: JsEvaluator): Flow<TranslationEvent> = channelFlow {
        try {
            val sessionId = inlineSessionSeq.incrementAndGet()
            ensureInjected(url, js)
            val raw = unquoteJs(js.evaluate("window.__YiYue.prepareInline($sessionId)")).trim()
            var firstVisibleIndex = 0
            val scanItems: List<InlineScanItemDto> = when {
                raw.startsWith("{") -> {
                    val dto = runCatching { AppJson.lenient.decodeFromString<InlinePrepareDto>(raw) }.getOrNull()
                    firstVisibleIndex = dto?.firstVisibleIndex ?: 0
                    dto?.items.orEmpty()
                }
                raw.startsWith("[") -> {
                    runCatching { AppJson.lenient.decodeFromString<List<InlineScanItemDto>>(raw) }.getOrDefault(emptyList())
                }
                else -> emptyList()
            }

            if (scanItems.isEmpty()) {
                val isGate = analyzePage(url, js).isAgeGate
                send(
                    TranslationEvent.Failed(
                        if (isGate) "当前处于年龄确认页，请先点页面里的确认按钮进入正文（或直接点底部「精读」自动穿透）"
                        else "当前网页未识别到可原地翻译的正文段落，可点「✨ AI修复」优化提取或点「精读」阅读",
                    ),
                )
                return@channelFlow
            }

            val allItems = scanItems.mapNotNull { item ->
                val txt = item.text.trim()
                if (item.index >= 0 && txt.isNotEmpty()) item.index to txt else null
            }

            val cleanUrl = SiteRules.cleanUrl(url)
            val (matchedBook, matchedChapterIdx) = withContext(Dispatchers.IO) {
                val exactMatch = db.findBookByChapterUrl(cleanUrl)
                val withoutPageMatch = if (exactMatch == null) {
                    stripPageQueryParam(cleanUrl)?.let { db.findBookByChapterUrl(it) }
                } else {
                    null
                }
                val storyKey = SiteRules.chapterStoryKey(cleanUrl)
                val sourceMatch = if (exactMatch == null && withoutPageMatch == null) {
                    db.findBookBySourceUrl(storyKey)
                } else {
                    null
                }
                val allBooks = if (exactMatch == null && withoutPageMatch == null && sourceMatch == null) {
                    db.listBooks()
                } else {
                    emptyList()
                }
                resolveBookForInlineUrl(
                    cleanUrl = cleanUrl,
                    exactChapterMatch = exactMatch,
                    withoutPageChapterMatch = withoutPageMatch,
                    sourceUrlMatch = sourceMatch,
                    allBooks = allBooks,
                )
            }
            val bookId = matchedBook?.id
            val chapterScopedTerms = if (bookId != null && matchedChapterIdx != null) {
                withContext(Dispatchers.IO) { db.getChapterScopedTerms(bookId, matchedChapterIdx) }
            } else {
                emptyList()
            }
            val cachedMap = withContext(Dispatchers.IO) {
                val webMap = db.getWebInlineTranslations(cleanUrl).toMutableMap()
                if (matchedBook != null && matchedChapterIdx != null) {
                    db.loadChapterContent(matchedBook.id, matchedChapterIdx)?.blocks
                        ?.filterIsInstance<ContentBlock.Text>()
                        ?.forEach { blk ->
                            if (!blk.translation.isNullOrBlank() && blk.original.isNotBlank()) {
                                webMap.putIfAbsent(blk.original.trim(), Triple(blk.translation, blk.translatedBy, blk.viaBackup))
                            }
                        }
                }
                webMap
            }

            // 单次批量写回已缓存译文，秒级渲染且零重复扣费
            val cachedBatch = mutableListOf<InlineApplyItemDto>()
            val uncachedItems = mutableListOf<Pair<Int, String>>()
            for ((idx, txt) in allItems) {
                val hit = cachedMap[txt]
                if (hit != null) {
                    cachedBatch.add(
                        InlineApplyItemDto(
                            idx = idx,
                            text = hit.first,
                            isPreview = false,
                            viaBackup = hit.third,
                        ),
                    )
                } else {
                    uncachedItems.add(idx to txt)
                }
            }
            if (cachedBatch.isNotEmpty()) {
                val batchJson = AppJson.lenient.encodeToString(cachedBatch)
                js.evaluate("window.__YiYue && window.__YiYue.applyInlineBatch($sessionId, ${jsQuote(batchJson)});")
            }

            if (uncachedItems.isEmpty()) {
                send(TranslationEvent.Progress(allItems.size, allItems.size))
                send(TranslationEvent.Finished)
            } else {
                val cachedCount = allItems.size - uncachedItems.size
                val failed = streamInlineBatchToPage(
                    sessionId = sessionId,
                    cleanUrl = cleanUrl,
                    bookId = bookId,
                    extraTerms = chapterScopedTerms,
                    items = uncachedItems,
                    startIndex = firstVisibleIndex,
                    js = js,
                    onProgress = { done -> send(TranslationEvent.Progress(cachedCount + done, allItems.size)) },
                    onFailed = { ev -> send(ev) },
                    onParagraphDone = { ev -> send(ev) },
                )
                if (failed) return@channelFlow
                send(TranslationEvent.Finished)
            }

            // 初始段落全部翻完且已发出 Finished 结束顶部进度条后，轻量监测无限滚动动态追加的新段落
            var polls = 0
            while (isActive && polls < 40) {
                delay(2_500L)
                polls++
                val scanRaw = runCatching {
                    unquoteJs(
                        js.evaluate(
                            "window.__YiYue && window.__YiYue._inlineSessionId === $sessionId ? window.__YiYue.scanNewInlineItems($sessionId) : '__STOP__'",
                        ),
                    )
                }.getOrDefault("__STOP__")
                if (scanRaw == "__STOP__") break
                val newScan = runCatching {
                    AppJson.lenient.decodeFromString<List<InlineScanItemDto>>(scanRaw)
                }.getOrNull() ?: continue
                if (newScan.isEmpty()) continue

                val newItems = newScan.mapNotNull { item ->
                    val txt = item.text.trim()
                    if (item.index >= 0 && txt.isNotEmpty()) item.index to txt else null
                }
                if (newItems.isEmpty()) continue

                val latestCache = withContext(Dispatchers.IO) { db.getWebInlineTranslations(cleanUrl) }
                val hitBatch = mutableListOf<InlineApplyItemDto>()
                val toTranslate = mutableListOf<Pair<Int, String>>()
                for ((idx, txt) in newItems) {
                    val hit = latestCache[txt]
                    if (hit != null) {
                        hitBatch.add(
                            InlineApplyItemDto(
                                idx = idx,
                                text = hit.first,
                                isPreview = false,
                                viaBackup = hit.third,
                            ),
                        )
                    } else {
                        toTranslate.add(idx to txt)
                    }
                }
                if (hitBatch.isNotEmpty()) {
                    val hitJson = AppJson.lenient.encodeToString(hitBatch)
                    js.evaluate("window.__YiYue && window.__YiYue.applyInlineBatch($sessionId, ${jsQuote(hitJson)});")
                }
                if (toTranslate.isNotEmpty()) {
                    streamInlineBatchToPage(
                        sessionId = sessionId,
                        cleanUrl = cleanUrl,
                        bookId = bookId,
                        extraTerms = chapterScopedTerms,
                        items = toTranslate,
                        startIndex = toTranslate.first().first,
                        js = js,
                        onProgress = null,
                        onFailed = null,
                        onParagraphDone = null,
                    )
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            trySend(TranslationEvent.Failed(e.message ?: "原网页直译异常，请刷新页面后重试"))
        }
    }

    /**
     * 聚合一批待翻段落：120ms 定时批量 rAF 写回 WebView + 6 段/600ms 批量事务写库。
     * 返回 true 表示翻译流发生致命失败。
     */
    private suspend fun streamInlineBatchToPage(
        sessionId: Long,
        cleanUrl: String,
        bookId: String?,
        extraTerms: List<GlossaryEntry>,
        items: List<Pair<Int, String>>,
        startIndex: Int,
        js: JsEvaluator,
        onProgress: (suspend (Int) -> Unit)?,
        onFailed: (suspend (TranslationEvent.Failed) -> Unit)?,
        onParagraphDone: (suspend (TranslationEvent.ParagraphDone) -> Unit)?,
    ): Boolean = coroutineScope {
        val textByIdx = items.toMap()
        val domMerger = InlineDomUpdateMerger()
        val dbLock = Any()
        val pendingDb = mutableListOf<WebInlineCacheItem>()

        suspend fun flushDom() {
            val snapshot = domMerger.drain()
            if (snapshot.isEmpty()) return
            val batchJson = AppJson.lenient.encodeToString(
                snapshot.map { u ->
                    InlineApplyItemDto(
                        idx = u.idx,
                        text = u.text,
                        isPreview = u.isPreview,
                        viaBackup = u.viaBackup,
                    )
                },
            )
            js.evaluate("window.__YiYue && window.__YiYue.applyInlineBatch($sessionId, ${jsQuote(batchJson)});")
        }

        suspend fun flushDb() {
            val snapshot = synchronized(dbLock) {
                if (pendingDb.isEmpty()) return@synchronized emptyList<WebInlineCacheItem>()
                val list = pendingDb.toList()
                pendingDb.clear()
                list
            }
            if (snapshot.isEmpty()) return
            withContext(Dispatchers.IO) {
                db.saveWebInlineTranslationsBatch(cleanUrl, snapshot)
            }
        }

        var tickCount = 0
        val flusherJob = launch {
            while (isActive) {
                delay(120L)
                runCatching { flushDom() }
                tickCount++
                if (tickCount >= 5) { // 5 * 120ms = 600ms
                    tickCount = 0
                    runCatching { flushDb() }
                }
            }
        }

        var failed = false
        try {
            translator.translateInlineParagraphs(
                items = items,
                bookId = bookId,
                startIndex = startIndex,
                extraTerms = extraTerms,
            ).collect { ev ->
                when (ev) {
                    is TranslationEvent.Preview -> {
                        domMerger.onPreview(ev.paragraphIndex, ev.text)
                    }
                    is TranslationEvent.ParagraphDone -> {
                        domMerger.onParagraphDone(ev.paragraphIndex, ev.text, ev.viaBackup)
                        val orig = textByIdx[ev.paragraphIndex]
                        if (!orig.isNullOrBlank()) {
                            val shouldFlushDb = synchronized(dbLock) {
                                pendingDb.add(
                                    WebInlineCacheItem(
                                        original = orig,
                                        translation = ev.text,
                                        modelName = ev.modelName,
                                        viaBackup = ev.viaBackup,
                                    ),
                                )
                                pendingDb.size >= 6
                            }
                            if (shouldFlushDb) {
                                flushDb()
                            }
                        }
                        onParagraphDone?.invoke(ev)
                    }
                    is TranslationEvent.Progress -> {
                        onProgress?.invoke(ev.done)
                    }
                    is TranslationEvent.Failed -> {
                        failed = true
                        onFailed?.invoke(ev)
                    }
                    else -> Unit
                }
            }
        } finally {
            flusherJob.cancelAndJoin()
            if (isActive) {
                runCatching { flushDom() }
            }
            withContext(NonCancellable) {
                runCatching { flushDb() }
            }
        }
        failed
    }

    override suspend fun stopInlineTranslation(js: JsEvaluator) {
        runCatching { js.evaluate("window.__YiYue && window.__YiYue.clearInline();") }
    }

    private fun parseJsExtraction(rawJson: String, fallbackUrl: String): ExtractedChapterPayload {
        val dto = AppJson.lenient.decodeFromString<BridgeExtractionDto>(rawJson)
        val title = dto.title?.takeIf { it.isNotBlank() } ?: "未命名章节"
        val bookTitle = dto.bookTitle?.takeIf { it.isNotBlank() } ?: title
        val author = dto.author?.takeIf { it.isNotBlank() } ?: (Uri.parse(fallbackUrl).host ?: "unknown")

        val blocks = buildList {
            for (b in dto.blocks) {
                if (b.type == "IMAGE") {
                    if (b.url.isNotBlank()) {
                        add(ContentBlock.Image(size, b.url, b.caption?.takeIf { it.isNotBlank() }))
                    }
                } else {
                    val text = b.text.trim()
                    if (text.isNotEmpty()) {
                        val kind = runCatching { TextKind.valueOf(b.kind) }.getOrDefault(TextKind.BODY)
                        if (kind == TextKind.DIVIDER) {
                            add(ContentBlock.Text(size, text, text, TextKind.DIVIDER))
                        } else {
                            val parts = SiteRules.splitGluedParagraphs(text)
                            if (parts.size <= 1) {
                                val single = parts.firstOrNull() ?: text
                                val resolvedKind = if (SiteRules.sceneBreakRegex.matches(single)) TextKind.DIVIDER else kind
                                add(ContentBlock.Text(size, single, if (resolvedKind == TextKind.DIVIDER) single else null, resolvedKind))
                            } else {
                                for (part in parts) {
                                    val resolvedKind = if (SiteRules.sceneBreakRegex.matches(part)) TextKind.DIVIDER else TextKind.BODY
                                    add(ContentBlock.Text(size, part, if (resolvedKind == TextKind.DIVIDER) part else null, resolvedKind))
                                }
                            }
                        }
                    }
                }
            }
        }

        val choices = dto.choices.mapNotNull { c ->
            val t = c.text.trim()
            val u = c.url.trim()
            if (t.isNotEmpty() && u.isNotEmpty()) ChoiceLink(t, null, u) else null
        }

        val chapterList = dto.chapterList.mapIndexedNotNull { i, item ->
            val u = item.url.trim()
            val t = item.title.trim()
            if (u.isNotEmpty()) u to t.ifEmpty { "Chapter ${i + 1}" } else null
        }

        return ExtractedChapterPayload(
            titleOriginal = title,
            bookTitleOriginal = bookTitle,
            author = author,
            blocks = blocks,
            choices = choices,
            prevUrl = dto.prevUrl?.takeIf { it.isNotBlank() },
            nextUrl = dto.nextUrl?.takeIf { it.isNotBlank() },
            intraNextUrl = dto.intraNextUrl?.takeIf { it.isNotBlank() },
            chapterList = chapterList,
        )
    }

    private fun unquoteJs(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed == "null" || trimmed == "undefined") return ""
        return if (trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            runCatching { AppJson.lenient.decodeFromString<String>(trimmed) }.getOrDefault(trimmed)
        } else {
            trimmed
        }
    }
}
