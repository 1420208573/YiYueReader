package com.yiyue.reader.backend.extractor

import android.content.Context
import android.net.Uri
import com.yiyue.reader.backend.db.YiYueDatabase
import com.yiyue.reader.backend.db.optNullableString
import com.yiyue.reader.backend.translator.RealTranslationEngine
import com.yiyue.reader.domain.contract.JsEvaluator
import com.yiyue.reader.domain.contract.WebPageBridge
import com.yiyue.reader.domain.model.Book
import com.yiyue.reader.domain.model.ChoiceLink
import com.yiyue.reader.domain.model.ContentBlock
import com.yiyue.reader.domain.model.PageAnalysis
import com.yiyue.reader.domain.model.ReaderTarget
import com.yiyue.reader.domain.model.TextKind
import com.yiyue.reader.domain.model.TranslationEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * 真实内置浏览器桥接：
 * 1. 屏蔽常见国外小说站横幅广告与跳转弹窗；
 * 2. 注入夜间柔光护眼 CSS；
 * 3. 向 WebView 按需注入 assets/js/yiyue_bridge.js，复用站点规则与启发式提取正文；
 * 4. 【精读】/【收书架】落库；【直译】调用真实 AI 引擎并将中文直接插回原网页。
 */
class RealWebPageBridge(
    private val context: Context,
    private val db: YiYueDatabase,
    private val extractor: NovelExtractorService,
    private val translator: RealTranslationEngine,
) : WebPageBridge {

    private val bridgeScript: String by lazy {
        context.assets.open("js/yiyue_bridge.js").bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    private val adHosts = listOf(
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "adservice.google.",
        "exoclick.com",
        "juicyads.com",
        "popads.net",
        "popcash.net",
        "adnxs.com",
        "taboola.com",
        "outbrain.com",
        "mgid.com",
        "propellerads.com",
        "trafficjunky.com",
        "amazon-adsystem.com",
        "pubmatic.com",
        "rubiconproject.com",
        "criteo.com",
        "openx.net",
    )

    override fun shouldBlockRequest(url: String): Boolean {
        val lower = url.lowercase()
        return adHosts.any { lower.contains(it) }
    }

    override fun nightModeCss(): String = """
        html, body { background: #14161a !important; color: #cfd5df !important; }
        a { color: #7aa7ff !important; }
        div, section, article, main, header, footer, nav, li, p, span, pre {
            background-color: transparent !important;
            color: inherit !important;
            border-color: rgba(255,255,255,0.12) !important;
        }
        img, video { filter: brightness(0.84) !important; }
    """.trimIndent()

    private suspend fun ensureInjected(url: String, js: JsEvaluator) {
        val ready = unquoteJs(js.evaluate("typeof window.__YiYue === 'object' && window.__YiYue.__version === '1.3'"))
        if (ready != "true") {
            js.evaluate(bridgeScript)
        }
        val host = runCatching { Uri.parse(url).host.orEmpty().lowercase() }.getOrDefault("")
        val patch = if (host.isNotEmpty()) db.getSitePatch(host) else null
        if (patch != null) {
            js.evaluate("window.__YiYue && window.__YiYue.setCustomRule(${JSONObject.quote(patch.ruleJson)});")
        } else {
            js.evaluate("window.__YiYue && window.__YiYue.setCustomRule(null);")
        }
    }

    override suspend fun analyzePage(url: String, js: JsEvaluator): PageAnalysis {
        if (!url.startsWith("http")) return PageAnalysis(isNovelChapter = false)
        return runCatching {
            ensureInjected(url, js)
            val host = runCatching { Uri.parse(url).host.orEmpty().lowercase() }.getOrDefault("")
            val hasPatch = host.isNotEmpty() && db.getSitePatch(host) != null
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
        val payload = parseJsExtraction(raw, url)
        return withContext(Dispatchers.IO) {
            val result = extractor.discoverAndSaveBook(url, payload, inShelf = addToShelf)
            val book = result.first
            if (book.totalChapters <= 3) {
                runCatching { extractor.refreshBookChapters(book.id, url) }
            }
            if (book.titleZh.isNullOrBlank()) {
                runCatching { translator.translateBookTitleIfNeeded(book.id) }
            }
            val latestBook = db.getBook(book.id) ?: book
            val cleanUrl = SiteRules.cleanUrl(url)
            val updatedIdx = db.listChapters(book.id).indexOfFirst { SiteRules.cleanUrl(it.url) == cleanUrl }
                .takeIf { it >= 0 } ?: result.second
            latestBook to updatedIdx
        }
    }

    override suspend fun repairSiteWithAi(url: String, js: JsEvaluator): String {
        if (!url.startsWith("http")) throw IllegalArgumentException("请先打开具体的网页再使用 AI 修复")
        ensureInjected(url, js)
        val analysis = analyzePage(url, js)
        val hintsJson = if (analysis.isAgeGate) {
            withContext(Dispatchers.IO) {
                val html = extractor.fetchHtml(url)
                val doc = org.jsoup.Jsoup.parse(html, url)
                val rule = SiteRules.match(url, db)
                extractor.collectDomHintsFromDoc(doc, url, rule)
            }
        } else {
            unquoteJs(js.evaluate("window.__YiYue.collectDomHints()"))
        }
        val patch = extractor.repairSiteWithAi(url, hintsJson)
        js.evaluate("window.__YiYue && window.__YiYue.setCustomRule(${JSONObject.quote(patch.ruleJson)});")
        val updated = analyzePage(url, js)
        return if (updated.paragraphCount > 0) {
            "AI 优化已生效（${patch.reason}）：识别到 ${updated.paragraphCount} 段正文"
        } else {
            "已保存站点规则（${patch.reason}）：可点「精读」或刷新网页查看效果"
        }
    }

    override suspend fun resetSiteRule(url: String, js: JsEvaluator): String {
        val host = runCatching { Uri.parse(url).host.orEmpty().lowercase() }.getOrDefault("")
        if (host.isNotEmpty()) {
            withContext(Dispatchers.IO) { db.deleteSitePatch(host) }
        }
        runCatching { js.evaluate("window.__YiYue && window.__YiYue.setCustomRule(null);") }
        return "已恢复 $host 的默认提取规则"
    }

    override fun startInlineTranslation(url: String, js: JsEvaluator): Flow<TranslationEvent> = channelFlow {
        try {
            ensureInjected(url, js)
            val raw = unquoteJs(js.evaluate("window.__YiYue.prepareInline()"))
            val arr = runCatching { JSONArray(raw) }.getOrNull() ?: JSONArray()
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
            val existingMatch = withContext(Dispatchers.IO) { db.findBookByChapterUrl(cleanUrl) }
            val cachedMap = withContext(Dispatchers.IO) {
                val webMap = db.getWebInlineTranslations(cleanUrl).toMutableMap()
                existingMatch?.let { (book, chIdx) ->
                    db.loadChapterContent(book.id, chIdx)?.blocks
                        ?.filterIsInstance<ContentBlock.Text>()
                        ?.forEach { blk ->
                            if (!blk.translation.isNullOrBlank() && blk.original.isNotBlank()) {
                                webMap.putIfAbsent(blk.original.trim(), Triple(blk.translation, blk.translatedBy, blk.viaBackup))
                            }
                        }
                }
                webMap
            }

            // 先把已缓存的译文秒渲染回原网页，避免重复扣费
            val uncachedItems = mutableListOf<Pair<Int, String>>()
            for ((idx, txt) in allItems) {
                val hit = cachedMap[txt]
                if (hit != null) {
                    js.evaluate(
                        "window.__YiYue && window.__YiYue.setInline($idx, ${JSONObject.quote(hit.first)}, false, ${hit.third});",
                    )
                } else {
                    uncachedItems.add(idx to txt)
                }
            }
            if (uncachedItems.isEmpty()) {
                send(TranslationEvent.Progress(allItems.size, allItems.size))
                send(TranslationEvent.Finished)
                return@channelFlow
            }

            val textByIdx = uncachedItems.toMap()
            val cachedCount = allItems.size - uncachedItems.size
            translator.translateInlineParagraphs(
                items = uncachedItems,
                bookId = existingMatch?.first?.id,
            ).collect { ev ->
                when (ev) {
                    is TranslationEvent.Preview -> {
                        js.evaluate(
                            "window.__YiYue && window.__YiYue.setInline(${ev.paragraphIndex}, ${JSONObject.quote(ev.text)}, true, false);",
                        )
                    }
                    is TranslationEvent.ParagraphDone -> {
                        js.evaluate(
                            "window.__YiYue && window.__YiYue.setInline(${ev.paragraphIndex}, ${JSONObject.quote(ev.text)}, false, ${ev.viaBackup});",
                        )
                        val orig = textByIdx[ev.paragraphIndex]
                        if (!orig.isNullOrBlank()) {
                            withContext(Dispatchers.IO) {
                                db.saveWebInlineTranslation(cleanUrl, orig, ev.text, ev.modelName, ev.viaBackup)
                            }
                        }
                    }
                    is TranslationEvent.Progress -> {
                        trySend(TranslationEvent.Progress(cachedCount + ev.done, allItems.size))
                        return@collect
                    }
                    else -> Unit
                }
                trySend(ev)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            trySend(TranslationEvent.Failed(e.message ?: "原网页直译异常，请刷新页面后重试"))
        }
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
                        add(ContentBlock.Text(size, text, if (kind == TextKind.DIVIDER) text else null, kind))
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
            intraNextUrl = null,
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
