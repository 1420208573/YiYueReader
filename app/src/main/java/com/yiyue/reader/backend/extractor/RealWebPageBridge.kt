package com.yiyue.reader.backend.extractor

import android.content.Context
import android.net.Uri
import com.yiyue.reader.backend.db.WebInlineCacheItem
import com.yiyue.reader.backend.db.YiYueDatabase
import com.yiyue.reader.backend.db.optNullableString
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
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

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

    private data class PendingDomUpdate(
        val idx: Int,
        val text: String,
        val isPreview: Boolean,
        val viaBackup: Boolean,
    )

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
            js.evaluate("window.__YiYue && window.__YiYue.setBuiltinRules(${JSONObject.quote(SiteRules.builtinRulesJson())});")
        }
        val host = runCatching { Uri.parse(url).host.orEmpty().lowercase() }.getOrDefault("")
        val patch = if (host.isNotEmpty()) {
            withContext(Dispatchers.IO) { db.getSitePatch(host) }
        } else {
            null
        }
        if (patch != null) {
            js.evaluate("window.__YiYue && window.__YiYue.setCustomRule(${JSONObject.quote(patch.ruleJson)});")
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
            val obj = JSONObject(raw)
            PageAnalysis(
                isNovelChapter = obj.optBoolean("isNovelChapter", false),
                title = obj.optNullableString("title"),
                paragraphCount = obj.optInt("paragraphCount", 0),
                siteRuleId = obj.optNullableString("siteRuleId"),
                supportsInline = obj.optBoolean("supportsInline", true),
                bookTitle = obj.optNullableString("bookTitle"),
                hasCustomPatch = hasPatch,
                isAgeGate = obj.optBoolean("isAgeGate", false),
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

            // 后台静默补全章节目录与中文书名，避免阻塞点击「精读」秒开阅读器
            backgroundScope.launch {
                if (book.totalChapters <= 3) {
                    runCatching { extractor.refreshBookChapters(book.id, url) }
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
                js.evaluate("window.__YiYue ? window.__YiYue.sandboxTestRule(${JSONObject.quote(patch.ruleJson)}) : '{}'"),
            )
            val sb = runCatching { JSONObject(sandboxRaw) }.getOrNull() ?: JSONObject()
            oldParagraphs = sb.optInt("oldParagraphs", 0)
            oldEffChars = sb.optDouble("oldEffChars", 0.0)
            newParagraphs = sb.optInt("newParagraphs", 0)
            newEffChars = sb.optDouble("newEffChars", 0.0)
        }

        if (newParagraphs <= 0 || (oldParagraphs >= 3 && newParagraphs < oldParagraphs && newEffChars < oldEffChars * 0.75)) {
            throw IllegalStateException(
                "AI 新规则试跑效果不如原规则（旧 ${oldParagraphs} 段 → 新 ${newParagraphs} 段），已拦截未覆盖，原规则完好无损",
            )
        }

        withContext(Dispatchers.IO) { db.upsertSitePatch(patch) }
        js.evaluate("window.__YiYue && window.__YiYue.setCustomRule(${JSONObject.quote(patch.ruleJson)});")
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
                js.evaluate("window.__YiYue && window.__YiYue.setCustomRule(${JSONObject.quote(rolledBack.ruleJson)});")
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
            val arr: JSONArray = when {
                raw.startsWith("{") -> {
                    val obj = runCatching { JSONObject(raw) }.getOrNull()
                    firstVisibleIndex = obj?.optInt("firstVisibleIndex", 0) ?: 0
                    obj?.optJSONArray("items") ?: JSONArray()
                }
                raw.startsWith("[") -> {
                    runCatching { JSONArray(raw) }.getOrNull() ?: JSONArray()
                }
                else -> JSONArray()
            }

            if (arr.length() == 0) {
                val isGate = analyzePage(url, js).isAgeGate
                send(
                    TranslationEvent.Failed(
                        if (isGate) "当前处于年龄确认页，请先点页面里的确认按钮进入正文（或直接点底部「精读」自动穿透）"
                        else "当前网页未识别到可原地翻译的正文段落，可点「✨ AI修复」优化提取或点「精读」阅读",
                    ),
                )
                return@channelFlow
            }

            val allItems = buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val idx = obj.optInt("index", -1)
                    val txt = obj.optString("text", "").trim()
                    if (idx >= 0 && txt.isNotEmpty()) add(idx to txt)
                }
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
            val cachedBatch = JSONArray()
            val uncachedItems = mutableListOf<Pair<Int, String>>()
            for ((idx, txt) in allItems) {
                val hit = cachedMap[txt]
                if (hit != null) {
                    cachedBatch.put(
                        JSONObject()
                            .put("idx", idx)
                            .put("text", hit.first)
                            .put("isPreview", false)
                            .put("viaBackup", hit.third),
                    )
                } else {
                    uncachedItems.add(idx to txt)
                }
            }
            if (cachedBatch.length() > 0) {
                js.evaluate("window.__YiYue && window.__YiYue.applyInlineBatch($sessionId, ${JSONObject.quote(cachedBatch.toString())});")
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
                val newArr = runCatching { JSONArray(scanRaw) }.getOrNull() ?: continue
                if (newArr.length() == 0) continue

                val newItems = buildList {
                    for (i in 0 until newArr.length()) {
                        val obj = newArr.optJSONObject(i) ?: continue
                        val idx = obj.optInt("index", -1)
                        val txt = obj.optString("text", "").trim()
                        if (idx >= 0 && txt.isNotEmpty()) add(idx to txt)
                    }
                }
                if (newItems.isEmpty()) continue

                val latestCache = withContext(Dispatchers.IO) { db.getWebInlineTranslations(cleanUrl) }
                val hitBatch = JSONArray()
                val toTranslate = mutableListOf<Pair<Int, String>>()
                for ((idx, txt) in newItems) {
                    val hit = latestCache[txt]
                    if (hit != null) {
                        hitBatch.put(
                            JSONObject()
                                .put("idx", idx)
                                .put("text", hit.first)
                                .put("isPreview", false)
                                .put("viaBackup", hit.third),
                        )
                    } else {
                        toTranslate.add(idx to txt)
                    }
                }
                if (hitBatch.length() > 0) {
                    js.evaluate("window.__YiYue && window.__YiYue.applyInlineBatch($sessionId, ${JSONObject.quote(hitBatch.toString())});")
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
        val domLock = Any()
        val pendingDom = LinkedHashMap<Int, PendingDomUpdate>()
        val dbLock = Any()
        val pendingDb = mutableListOf<WebInlineCacheItem>()

        suspend fun flushDom() {
            val snapshot = synchronized(domLock) {
                if (pendingDom.isEmpty()) return@synchronized emptyList<PendingDomUpdate>()
                val list = pendingDom.values.toList()
                pendingDom.clear()
                list
            }
            if (snapshot.isEmpty()) return
            val batchArr = JSONArray()
            for (u in snapshot) {
                batchArr.put(
                    JSONObject()
                        .put("idx", u.idx)
                        .put("text", u.text)
                        .put("isPreview", u.isPreview)
                        .put("viaBackup", u.viaBackup),
                )
            }
            js.evaluate("window.__YiYue && window.__YiYue.applyInlineBatch($sessionId, ${JSONObject.quote(batchArr.toString())});")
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
                        synchronized(domLock) {
                            val existing = pendingDom[ev.paragraphIndex]
                            if (existing == null || existing.isPreview) {
                                pendingDom[ev.paragraphIndex] = PendingDomUpdate(
                                    idx = ev.paragraphIndex,
                                    text = ev.text,
                                    isPreview = true,
                                    viaBackup = false,
                                )
                            }
                        }
                    }
                    is TranslationEvent.ParagraphDone -> {
                        synchronized(domLock) {
                            pendingDom[ev.paragraphIndex] = PendingDomUpdate(
                                idx = ev.paragraphIndex,
                                text = ev.text,
                                isPreview = false,
                                viaBackup = ev.viaBackup,
                            )
                        }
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
        val obj = JSONObject(rawJson)
        val title = obj.optNullableString("title") ?: "未命名章节"
        val bookTitle = obj.optNullableString("bookTitle") ?: title
        val author = obj.optNullableString("author") ?: (Uri.parse(fallbackUrl).host ?: "unknown")

        val blocksArr = obj.optJSONArray("blocks") ?: JSONArray()
        val blocks = buildList {
            for (i in 0 until blocksArr.length()) {
                val b = blocksArr.optJSONObject(i) ?: continue
                val type = b.optString("type", "TEXT")
                if (type == "IMAGE") {
                    val imgUrl = b.optString("url", "")
                    if (imgUrl.isNotBlank()) {
                        add(ContentBlock.Image(size, imgUrl, b.optNullableString("caption")))
                    }
                } else {
                    val text = b.optString("text", "").trim()
                    if (text.isNotEmpty()) {
                        val kind = runCatching { TextKind.valueOf(b.optString("kind", "BODY")) }.getOrDefault(TextKind.BODY)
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

        val choicesArr = obj.optJSONArray("choices") ?: JSONArray()
        val choices = buildList {
            for (i in 0 until choicesArr.length()) {
                val c = choicesArr.optJSONObject(i) ?: continue
                val t = c.optString("text", "").trim()
                val u = c.optString("url", "").trim()
                if (t.isNotEmpty() && u.isNotEmpty()) add(ChoiceLink(t, null, u))
            }
        }

        val listArr = obj.optJSONArray("chapterList") ?: JSONArray()
        val chapterList = buildList {
            for (i in 0 until listArr.length()) {
                val item = listArr.optJSONObject(i) ?: continue
                val u = item.optString("url", "").trim()
                val t = item.optString("title", "").trim()
                if (u.isNotEmpty()) add(u to t.ifEmpty { "Chapter ${i + 1}" })
            }
        }

        return ExtractedChapterPayload(
            titleOriginal = title,
            bookTitleOriginal = bookTitle,
            author = author,
            blocks = blocks,
            choices = choices,
            prevUrl = obj.optNullableString("prevUrl"),
            nextUrl = obj.optNullableString("nextUrl"),
            intraNextUrl = obj.optNullableString("intraNextUrl"),
            chapterList = chapterList,
        )
    }

    private fun unquoteJs(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed == "null" || trimmed == "undefined") return ""
        return if (trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            runCatching { JSONObject("{\"v\":$trimmed}").getString("v") }.getOrDefault(trimmed)
        } else {
            trimmed
        }
    }
}
