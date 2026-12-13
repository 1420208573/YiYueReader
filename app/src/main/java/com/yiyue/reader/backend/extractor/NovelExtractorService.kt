package com.yiyue.reader.backend.extractor

import android.webkit.CookieManager
import com.yiyue.reader.backend.db.SitePatchRecord
import com.yiyue.reader.backend.db.YiYueDatabase
import com.yiyue.reader.backend.translator.LlmHttpClient
import com.yiyue.reader.domain.contract.SettingsRepository
import com.yiyue.reader.domain.model.Book
import com.yiyue.reader.domain.model.BookLanguage
import com.yiyue.reader.domain.model.BookStatus
import com.yiyue.reader.domain.model.ChapterContent
import com.yiyue.reader.domain.model.ChoiceLink
import com.yiyue.reader.domain.model.ContentBlock
import com.yiyue.reader.domain.model.TextKind
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

data class ExtractedChapterPayload(
    val titleOriginal: String,
    val bookTitleOriginal: String,
    val author: String,
    val blocks: List<ContentBlock>,
    val choices: List<ChoiceLink>,
    val prevUrl: String?,
    val nextUrl: String?,
    val intraNextUrl: String?,
    val chapterList: List<Pair<String, String>>,
)

/**
 * 基于 OkHttp + WebView Cookie 同步 + 模块化 Jsoup 解析管线的小说采集编排服务：
 * - DOM 评分与元数据解析委托 [NovelDomAnalyzer]；
 * - 正文块/插画/振假名提取委托 [NovelBlockExtractor]；
 * - 章节链接与分页导航委托 [NovelLinkNavigator]；
 * - AI 站点规则自愈与书名识别委托 [NovelSiteRepairAgent]。
 */
class NovelExtractorService(
    private val db: YiYueDatabase,
    private val settingsRepo: SettingsRepository,
    private val llmClient: LlmHttpClient,
) {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(18, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val mobileUa =
        "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private val repairAgent = NovelSiteRepairAgent(
        db = db,
        settingsRepo = settingsRepo,
        llmClient = llmClient,
        fetchHtml = ::fetchHtml,
    )

    suspend fun fetchHtml(url: String): String = withContext(Dispatchers.IO) {
        val targetUrl = SiteRules.toFetchUrl(url)
        runCatching { CookieManager.getInstance().flush() }
        val cookie = runCatching {
            val cm = CookieManager.getInstance()
            cm.getCookie(targetUrl) ?: cm.getCookie(url)
        }.getOrNull()
        val effectiveUa = SiteRules.runtimeWebViewUa?.takeIf { it.isNotBlank() } ?: mobileUa
        val req = Request.Builder()
            .url(targetUrl)
            .header("User-Agent", effectiveUa)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8,ja;q=0.7")
            .apply { if (!cookie.isNullOrBlank()) header("Cookie", cookie) }
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("网页请求失败 HTTP ${resp.code}")
            resp.headers("Set-Cookie").forEach { setCookie ->
                runCatching { CookieManager.getInstance().setCookie(targetUrl, setCookie) }
            }
            runCatching { CookieManager.getInstance().flush() }
            resp.body?.string().orEmpty()
        }
    }

    /** 同章多页自动拼接（最多拼 15 页，含防环与块索引重排） */
    suspend fun stitchIntraPages(
        startUrl: String,
        initial: ExtractedChapterPayload,
        rule: SiteRule? = SiteRules.match(startUrl, db),
    ): ExtractedChapterPayload = withContext(Dispatchers.IO) {
        val firstIntraUrl = initial.intraNextUrl ?: return@withContext initial

        val cleanStart = SiteRules.cleanUrl(startUrl)
        val combinedBlocks = initial.blocks.toMutableList()
        var nextPageUrl: String? = firstIntraUrl
        var lastChoices = initial.choices
        val seenPages = mutableSetOf(cleanStart)
        var finalNextUrl = initial.nextUrl?.takeUnless {
            SiteRules.cleanUrl(it) == SiteRules.cleanUrl(firstIntraUrl)
        }

        while (seenPages.size < 15) {
            val currentPageUrl = nextPageUrl ?: break
            val cleanPageUrl = SiteRules.cleanUrl(currentPageUrl)
            if (cleanPageUrl in seenPages) break
            seenPages.add(cleanPageUrl)

            val pageDoc = runCatching { Jsoup.parse(fetchHtml(currentPageUrl), currentPageUrl) }.getOrNull() ?: break
            val pagePayload = extractFromDocument(pageDoc, currentPageUrl, rule)
            val baseIdx = combinedBlocks.size
            pagePayload.blocks.forEachIndexed { offset, block ->
                val reindexed = when (block) {
                    is ContentBlock.Text -> block.copy(index = baseIdx + offset)
                    is ContentBlock.Image -> block.copy(index = baseIdx + offset)
                }
                combinedBlocks.add(reindexed)
            }
            if (pagePayload.choices.isNotEmpty()) lastChoices = pagePayload.choices
            pagePayload.nextUrl?.let { candNext ->
                val cleanCandNext = SiteRules.cleanUrl(candNext)
                val cleanNextIntra = pagePayload.intraNextUrl?.let { SiteRules.cleanUrl(it) }
                if (cleanCandNext !in seenPages && cleanCandNext != cleanNextIntra) {
                    finalNextUrl = candNext
                }
            }
            nextPageUrl = pagePayload.intraNextUrl
        }

        finalNextUrl?.let {
            if (SiteRules.cleanUrl(it) in seenPages) finalNextUrl = null
        }

        initial.copy(
            blocks = combinedBlocks,
            choices = lastChoices,
            nextUrl = finalNextUrl,
            intraNextUrl = null,
        )
    }

    suspend fun fetchAndSaveChapter(bookId: String, chapterIndex: Int, rawUrl: String): ChapterContent =
        withContext(Dispatchers.IO) {
            val url = SiteRules.cleanUrl(rawUrl)
            val rule = SiteRules.match(url, db)
            val doc = Jsoup.parse(fetchHtml(url), url)
            val first = extractFromDocument(doc, url, rule)

            val textCount = first.blocks.count { it is ContentBlock.Text && it.kind != TextKind.DIVIDER }
            if (NovelDomAnalyzer.isPayloadAgeGate(first) && textCount < 3) {
                throw IllegalStateException("该站点需要年龄或安全验证，请先在「逛书」内确认后再试")
            }

            val stitched = stitchIntraPages(url, first, rule)

            val storyKey = SiteRules.chapterStoryKey(url)
            stitched.nextUrl?.let { rawNext ->
                val cleanNext = SiteRules.cleanUrl(rawNext)
                if (cleanNext != url && SiteRules.isSameStoryUrl(cleanNext, url, storyKey)) {
                    val chapters = db.listChapters(bookId)
                    if (chapters.none { SiteRules.cleanUrl(it.url) == cleanNext }) {
                        db.insertChapterPlaceholders(bookId, listOf(cleanNext to "第 ${chapters.size + 1} 章"))
                    }
                }
            }

            db.getBook(bookId)?.let { curBook ->
                val pollutedOrig = SiteRules.isAgeGateOrErrorText(curBook.titleOriginal)
                val pollutedZh = SiteRules.isAgeGateOrErrorText(curBook.titleZh)
                if ((pollutedOrig || pollutedZh) && !SiteRules.isAgeGateOrErrorText(stitched.bookTitleOriginal)) {
                    db.updateBookMetadata(
                        bookId = bookId,
                        titleOriginal = stitched.bookTitleOriginal,
                        author = stitched.author,
                        clearTitleZh = pollutedZh,
                    )
                }
            }

            val total = db.listChapters(bookId).size.coerceAtLeast(chapterIndex + 1)
            val content = ChapterContent(
                bookId = bookId,
                chapterIndex = chapterIndex,
                titleOriginal = stitched.titleOriginal,
                titleZh = null,
                url = url,
                blocks = stitched.blocks,
                choices = stitched.choices,
                hasPrev = chapterIndex > 0,
                hasNext = chapterIndex < total - 1,
            )
            db.saveChapterContent(content, preserveExistingTranslations = true)
            content
        }

    fun extractFromDocument(doc: Document, baseUrl: String, rule: SiteRule?): ExtractedChapterPayload =
        NovelDomAnalyzer.extractFromDocument(doc, baseUrl, rule)

    /** 从任意章节或目录网址发现整本小说并入库，返回 (Book, 当前章节索引)。 */
    suspend fun discoverAndSaveBook(
        rawUrl: String,
        initialPayload: ExtractedChapterPayload? = null,
        inShelf: Boolean = true,
    ): Pair<Book, Int> = withContext(Dispatchers.IO) {
        val cleanUrl = SiteRules.cleanUrl(rawUrl)
        val storyKey = SiteRules.chapterStoryKey(cleanUrl)

        val existingHit = db.findBookByChapterUrl(cleanUrl)
            ?: db.findBookBySourceUrl(storyKey)?.let { existing ->
                val chapters = db.listChapters(existing.id)
                val idx = chapters.indexOfFirst { SiteRules.cleanUrl(it.url) == cleanUrl }.takeIf { it >= 0 } ?: 0
                existing to idx
            }

        if (existingHit != null) {
            val (existing, oldIdx) = existingHit
            if (inShelf && !existing.inShelf) {
                db.setBookInShelf(existing.id, true)
            }
            healBookIfNeeded(existing.id)
            val chaptersAfterHeal = db.listChapters(existing.id)
            val targetIdx = chaptersAfterHeal.indexOfFirst { SiteRules.cleanUrl(it.url) == cleanUrl }
                .takeIf { it >= 0 } ?: oldIdx

            if (initialPayload != null && !NovelDomAnalyzer.isPayloadAgeGate(initialPayload)) {
                val curContent = db.loadChapterContent(existing.id, targetIdx)
                val curTextCount = curContent?.blocks?.count {
                    it is ContentBlock.Text && it.kind != TextKind.DIVIDER && it.original.isNotBlank()
                } ?: 0
                val curHasImages = curContent?.blocks?.any { it is ContentBlock.Image } == true
                val incomingTextCount = initialPayload.blocks.count {
                    it is ContentBlock.Text && it.kind != TextKind.DIVIDER && it.original.isNotBlank()
                }
                val hasValidBlocks = curContent != null &&
                    (curTextCount >= 2 || (curHasImages && incomingTextCount < 2)) &&
                    curContent.blocks.none { it is ContentBlock.Text && SiteRules.isAgeGateOrErrorText(it.original) }
                if (!hasValidBlocks) {
                    val total = chaptersAfterHeal.size.coerceAtLeast(targetIdx + 1)
                    db.saveChapterContent(
                        ChapterContent(
                            bookId = existing.id,
                            chapterIndex = targetIdx,
                            titleOriginal = initialPayload.titleOriginal,
                            titleZh = null,
                            url = cleanUrl,
                            blocks = initialPayload.blocks,
                            choices = initialPayload.choices,
                            hasPrev = targetIdx > 0,
                            hasNext = targetIdx < total - 1,
                        ),
                        preserveExistingTranslations = true,
                    )
                }
                val latestBook = db.getBook(existing.id) ?: existing
                if (SiteRules.isAgeGateOrErrorText(latestBook.titleOriginal) &&
                    !SiteRules.isAgeGateOrErrorText(initialPayload.bookTitleOriginal)
                ) {
                    db.updateBookMetadata(
                        bookId = existing.id,
                        titleOriginal = initialPayload.bookTitleOriginal,
                        author = initialPayload.author,
                        clearTitleZh = SiteRules.isAgeGateOrErrorText(latestBook.titleZh),
                    )
                }
            }
            val finalBook = db.getBook(existing.id) ?: existing
            return@withContext finalBook to targetIdx
        }

        val rule = SiteRules.match(cleanUrl, db)
        val usableInitial = initialPayload?.takeUnless { NovelDomAnalyzer.isPayloadAgeGate(it) }
        val doc = if (usableInitial == null) Jsoup.parse(fetchHtml(cleanUrl), cleanUrl) else null
        val payload = usableInitial ?: extractFromDocument(doc!!, cleanUrl, rule)

        var bestBookTitle = payload.bookTitleOriginal
        var bestAuthor = payload.author

        val discoveredList = mutableListOf<Pair<String, String>>()
        if (payload.chapterList.size >= 2) {
            discoveredList.addAll(payload.chapterList)
        } else if (doc != null) {
            discoveredList.addAll(discoverChaptersFromDoc(doc, cleanUrl, storyKey))
        }

        if (discoveredList.size < 2 && storyKey.startsWith("http")) {
            val tocUrl = if (storyKey != cleanUrl) storyKey else cleanUrl
            val tocDoc = runCatching { Jsoup.parse(fetchHtml(tocUrl), tocUrl) }.getOrNull()
            if (tocDoc != null) {
                val tocChapters = discoverChaptersFromDoc(tocDoc, tocUrl, storyKey)
                if (tocChapters.size >= 2) {
                    discoveredList.clear()
                    discoveredList.addAll(tocChapters)
                }
                val tocTitle = NovelDomAnalyzer.extractBookTitle(tocDoc, tocUrl, rule, "")
                if (!SiteRules.isAgeGateOrErrorText(tocTitle)) {
                    bestBookTitle = tocTitle
                }
                val tocAuthor = NovelDomAnalyzer.extractAuthor(tocDoc, tocUrl, rule)
                val cleanHost = parseHttpUrl(cleanUrl)?.host
                if (tocAuthor.isNotBlank() && cleanHost != null && bestAuthor.equals(cleanHost, ignoreCase = true)) {
                    bestAuthor = tocAuthor
                }
            }
        }

        if (SiteRules.isAgeGateOrErrorText(bestBookTitle)) {
            bestBookTitle = SiteRules.humanizeSlugFromUrl(cleanUrl) ?: payload.titleOriginal
        }

        if (discoveredList.none { SiteRules.cleanUrl(it.first) == cleanUrl }) {
            val merged = mutableListOf<Pair<String, String>>()
            payload.prevUrl?.let { merged.add(SiteRules.cleanUrl(it) to "上一章") }
            merged.add(cleanUrl to payload.titleOriginal)
            payload.nextUrl?.let { merged.add(SiteRules.cleanUrl(it) to "下一章") }
            discoveredList.clear()
            discoveredList.addAll(merged.distinctBy { it.first })
        }

        val currentIdx = discoveredList.indexOfFirst { SiteRules.cleanUrl(it.first) == cleanUrl }.coerceAtLeast(0)
        val host = parseHttpUrl(cleanUrl)?.host.orEmpty()
        val sampleText = payload.blocks.filterIsInstance<ContentBlock.Text>().take(5).joinToString(" ") { it.original }
        val lang = SiteRules.detectLanguage(sampleText + payload.titleOriginal, rule?.defaultLanguage ?: BookLanguage.ENGLISH)
        val defaultTag = if (lang == BookLanguage.JAPANESE) "日轻" else "英文同人"

        val bookId = "book-" + UUID.randomUUID().toString().take(8)
        val book = Book(
            id = bookId,
            titleZh = null,
            titleOriginal = bestBookTitle.ifBlank { payload.titleOriginal },
            author = bestAuthor.ifBlank { host },
            sourceSite = host,
            sourceUrl = storyKey,
            coverUrl = null,
            language = lang,
            status = BookStatus.SERIALIZING,
            tags = listOf("连载中", defaultTag),
            isPrivate = false,
            totalChapters = discoveredList.size,
            translatedChapters = 0,
            readingChapterIndex = currentIdx,
            readingParagraphIndex = 0,
            readingChapterTitle = payload.titleOriginal,
            readingScrollOffset = 0,
            inShelf = inShelf,
            lastReadAt = System.currentTimeMillis(),
        )
        db.upsertBook(book)
        db.insertChapterPlaceholders(bookId, discoveredList)

        val chapterContent = ChapterContent(
            bookId = bookId,
            chapterIndex = currentIdx,
            titleOriginal = payload.titleOriginal,
            titleZh = null,
            url = cleanUrl,
            blocks = payload.blocks,
            choices = payload.choices,
            hasPrev = currentIdx > 0,
            hasNext = currentIdx < discoveredList.size - 1,
        )
        db.saveChapterContent(chapterContent, preserveExistingTranslations = true)
        (db.getBook(bookId) ?: book) to currentIdx
    }

    /** 检查连载更新与目录补全：抓取目录并与本地章节表对比，返回新增的 chapterIndex 列表 */
    suspend fun refreshBookChapters(bookId: String, sourceUrl: String): List<Int> = withContext(Dispatchers.IO) {
        val existingChapters = db.listChapters(bookId)
        val existingUrls = existingChapters.map { SiteRules.cleanUrl(it.url) }.toSet()
        val rule = SiteRules.match(sourceUrl, db)
        val storyKey = SiteRules.chapterStoryKey(sourceUrl)

        val found = mutableListOf<Pair<String, String>>()
        if (storyKey.startsWith("http")) {
            val tocDoc = runCatching { Jsoup.parse(fetchHtml(storyKey), storyKey) }.getOrNull()
            if (tocDoc != null) {
                found.addAll(discoverChaptersFromDoc(tocDoc, storyKey, storyKey))
            }
        }

        if (existingChapters.size == 1 && found.size >= 2) {
            val realignedIdx = db.realignSingleChapterBookToToc(bookId, found)
            if (realignedIdx != null) {
                return@withContext (0 until found.size).filter { it != realignedIdx }
            }
        }

        val lastUrl = existingChapters.lastOrNull()?.url?.takeIf { it.startsWith("http") } ?: sourceUrl
        if (found.isEmpty()) {
            val doc = runCatching { Jsoup.parse(fetchHtml(lastUrl), lastUrl) }.getOrNull()
            if (doc != null) {
                found.addAll(discoverChaptersFromDoc(doc, lastUrl, storyKey))
            }
        }

        var cursor: String? = lastUrl
        var steps = 0
        while (cursor != null && steps < 5) {
            steps++
            val cDoc = runCatching { Jsoup.parse(fetchHtml(cursor), cursor) }.getOrNull() ?: break
            val next = NovelLinkNavigator.findChapterLink(cDoc, "next", cursor, rule, skipIntraPage = true) ?: break
            val cleanNext = SiteRules.cleanUrl(next)
            if (cleanNext in existingUrls || found.any { SiteRules.cleanUrl(it.first) == cleanNext }) break
            found.add(cleanNext to "第 ${existingChapters.size + steps} 章")
            cursor = cleanNext
        }

        val newEntries = found.filter { SiteRules.cleanUrl(it.first) !in existingUrls }
        if (newEntries.isEmpty()) return@withContext emptyList()
        val startIdx = existingChapters.size
        db.insertChapterPlaceholders(bookId, newEntries)
        (startIdx until startIdx + newEntries.size).toList()
    }

    /** 自动自愈：修复曾被「年龄验证」污染的书名或缺失的前置目录 */
    suspend fun healBookIfNeeded(bookId: String): Boolean = withContext(Dispatchers.IO) {
        val book = db.getBook(bookId) ?: return@withContext false
        val chapters = db.listChapters(bookId)
        val needsTitleFix = SiteRules.isAgeGateOrErrorText(book.titleOriginal) || SiteRules.isAgeGateOrErrorText(book.titleZh)
        val needsTocFix = chapters.size <= 1
        if (!needsTitleFix && !needsTocFix) return@withContext false

        var changed = false
        val rule = SiteRules.match(book.sourceUrl, db)
        val probeUrl = book.sourceUrl.takeIf { it.startsWith("http") }
            ?: chapters.firstOrNull()?.url?.takeIf { it.startsWith("http") }

        if (needsTitleFix && probeUrl != null) {
            val doc = runCatching { Jsoup.parse(fetchHtml(probeUrl), probeUrl) }.getOrNull()
            val fixedTitle = doc?.let { NovelDomAnalyzer.extractBookTitle(it, probeUrl, rule, "") }
                ?.takeUnless { SiteRules.isAgeGateOrErrorText(it) }
                ?: SiteRules.humanizeSlugFromUrl(probeUrl)
                ?: chapters.firstOrNull()?.url?.let { SiteRules.humanizeSlugFromUrl(it) }
            val fixedAuthor = doc?.let { NovelDomAnalyzer.extractAuthor(it, probeUrl, rule) }
            if (!fixedTitle.isNullOrBlank()) {
                db.updateBookMetadata(
                    bookId = bookId,
                    titleOriginal = fixedTitle,
                    author = fixedAuthor,
                    clearTitleZh = SiteRules.isAgeGateOrErrorText(book.titleZh),
                )
                changed = true
            }
        }

        if (needsTocFix && probeUrl != null) {
            val added = runCatching { refreshBookChapters(bookId, book.sourceUrl) }.getOrDefault(emptyList())
            if (added.isNotEmpty()) changed = true
        }
        changed
    }

    fun collectDomHintsFromDoc(doc: Document, url: String, rule: SiteRule?): String =
        NovelDomAnalyzer.collectDomHintsFromDoc(doc, url, rule)

    fun scoreRuleOnDocument(doc: Document, url: String, candidateRuleJson: String?): Pair<Int, Double> =
        NovelDomAnalyzer.scoreRuleOnDocument(doc, url, candidateRuleJson)

    suspend fun proposeSitePatchWithAi(url: String, domHintsJson: String): SitePatchRecord =
        repairAgent.proposeSitePatchWithAi(url, domHintsJson)

    suspend fun repairSiteWithAi(url: String, domHintsJson: String): SitePatchRecord =
        repairAgent.repairSiteWithAi(url, domHintsJson)

    suspend fun recognizeBookTitleWithAi(bookId: String): Pair<String, String> =
        repairAgent.recognizeBookTitleWithAi(bookId)

    private suspend fun discoverChaptersFromDoc(
        doc: Document,
        baseUrl: String,
        storyKey: String,
    ): List<Pair<String, String>> {
        val dropdown = NovelLinkNavigator.extractChapterDropdown(doc, baseUrl)
        if (dropdown.size >= 2) return dropdown

        val links = doc.select("a[href]").mapNotNull { a ->
            val url = NovelLinkNavigator.resolveUrl(baseUrl, a.attr("href")) ?: return@mapNotNull null
            val clean = SiteRules.cleanUrl(url)
            if (clean == storyKey || !SiteRules.isSameStoryUrl(clean, baseUrl, storyKey)) return@mapNotNull null
            val title = SiteRules.normalizeParagraph(a.text()).ifEmpty { "章节" }
            if (title.length > 140) return@mapNotNull null
            clean to title
        }.distinctBy { it.first }

        if (links.size >= 2) return NovelLinkNavigator.normalizeOrderedChapterLinks(links)

        val tocAnchor = doc.select("a[href]").firstOrNull { a ->
            val t = a.text().trim()
            val url = NovelLinkNavigator.resolveUrl(baseUrl, a.attr("href"))?.let { SiteRules.cleanUrl(it) }
            (url == storyKey && SiteRules.cleanUrl(baseUrl) != storyKey) ||
                Regex("""(?:story\s+index|table\s+of\s+contents|chapter\s+index|chapter\s+list|章节目录|目录|目次|^index$|^toc$)""", RegexOption.IGNORE_CASE).containsMatchIn(t)
        }
        val tocUrl = tocAnchor?.let { NovelLinkNavigator.resolveUrl(baseUrl, it.attr("href")) }
            ?: storyKey.takeIf { it.startsWith("http") && it != SiteRules.cleanUrl(baseUrl) }
        if (tocUrl != null) {
            val tocDoc = runCatching { Jsoup.parse(fetchHtml(tocUrl), tocUrl) }.getOrNull()
            if (tocDoc != null) {
                val tocLinks = tocDoc.select("a[href]").mapNotNull { a ->
                    val url = NovelLinkNavigator.resolveUrl(tocUrl, a.attr("href")) ?: return@mapNotNull null
                    val clean = SiteRules.cleanUrl(url)
                    if (clean == SiteRules.cleanUrl(tocUrl) || !SiteRules.isSameStoryUrl(clean, baseUrl, storyKey)) return@mapNotNull null
                    val title = SiteRules.normalizeParagraph(a.text()).ifEmpty { "章节" }
                    if (title.length > 140) return@mapNotNull null
                    clean to title
                }.distinctBy { it.first }
                if (tocLinks.size >= 2) return NovelLinkNavigator.normalizeOrderedChapterLinks(tocLinks)
            }
        }
        return emptyList()
    }

    companion object {
        fun extractFromDocument(doc: Document, baseUrl: String, rule: SiteRule?): ExtractedChapterPayload =
            NovelDomAnalyzer.extractFromDocument(doc, baseUrl, rule)

        fun collectDomHintsFromDoc(doc: Document, url: String, rule: SiteRule?): String =
            NovelDomAnalyzer.collectDomHintsFromDoc(doc, url, rule)

        fun scoreRuleOnDocument(doc: Document, url: String, candidateRuleJson: String?): Pair<Int, Double> =
            NovelDomAnalyzer.scoreRuleOnDocument(doc, url, candidateRuleJson)
    }
}
