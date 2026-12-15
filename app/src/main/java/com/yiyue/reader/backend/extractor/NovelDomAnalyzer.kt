package com.yiyue.reader.backend.extractor

import com.yiyue.reader.backend.db.AppJson
import com.yiyue.reader.backend.db.asJsonObjectOrNull
import com.yiyue.reader.backend.db.optBlankableStr
import com.yiyue.reader.backend.db.optObj
import com.yiyue.reader.backend.db.optStr
import com.yiyue.reader.domain.model.BookLanguage
import com.yiyue.reader.domain.model.ChoiceLink
import com.yiyue.reader.domain.model.ContentBlock
import com.yiyue.reader.domain.model.TextKind
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode

/**
 * 网页 DOM 结构评分、正文容器发现、书名/作者/Pixiv 识别与 AI 诊断结构摘要生成器（零 org.json 依赖）。
 */
internal object NovelDomAnalyzer {

    @Serializable
    private data class CandidateSiteRuleDto(
        val id: String? = null,
        val bookTitleSelector: String? = null,
        val titleSelector: String? = null,
        val authorSelector: String? = null,
        val contentSelector: String? = null,
        val nextChapterSelector: String? = null,
        val prevChapterSelector: String? = null,
        val bodyParagraphs: Boolean? = null,
        val metaFilter: Boolean? = null,
        val unwrapPre: Boolean? = null,
        val guessNextChapter: Boolean? = null,
    )

    @Serializable
    private data class DomContainerHintDto(
        val selector: String,
        val textLen: Int,
        val pCount: Int,
        val brCount: Int,
        val leafDivCount: Int,
        val sample: String,
    )

    @Serializable
    private data class DomHeadingHintDto(
        val selector: String,
        val text: String,
    )

    @Serializable
    private data class DomNavLinkHintDto(
        val selector: String,
        val text: String,
        val rel: String,
        val href: String,
    )

    @Serializable
    private data class DomHintsPayloadDto(
        val hostname: String,
        val url: String,
        val documentTitle: String,
        val currentTitle: String,
        val hints: List<DomContainerHintDto>,
        val headings: List<DomHeadingHintDto>,
        val navLinks: List<DomNavLinkHintDto>,
    )

    private const val LEAF_DIV_DISALLOWED_DESCENDANTS =
        "div, p, section, article, main, header, footer, nav, aside, blockquote, pre, ul, ol, li, dl, table, form, fieldset, details, summary, figure, figcaption, h1, h2, h3, h4, h5, h6, center, iframe, canvas, video, audio, svg"
    private const val PROSE_LEAF_DIV_MIN_EFF_LEN = 24.0
    private const val LEAF_DIV_MAX_LINK_RATIO = 0.85
    private const val LEAF_DIV_LINK_FILTER_MAX_EFF_LEN = 60.0
    private const val LEAF_DIV_SCAN_CAP = 800
    private const val LEAF_DIV_CLUSTER_MIN_VOTES = 3
    private const val LEAF_DIV_CLUSTER_MAX_PARENTS = 20
    private const val SCORE_PARA_SATURATION = 17

    private val leafDivDisallowedTagSet: Set<String> =
        LEAF_DIV_DISALLOWED_DESCENDANTS.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
    private val brTagSet = setOf("br")
    private val chromeTagSet = setOf("nav", "header", "footer", "aside", "form", "script", "style", "noscript", "template")
    private val chromeRoleSet = setOf("navigation", "banner", "contentinfo", "complementary")
    private val punctRegex = Regex("""[，。！？；：“”‘’「」『』―〜・,.!?;:"'—…]""")
    private val contentSemanticRegex = Regex(
        """chapter|story|novel|episode|entry-content|post-content|honbun|userstuff|aa_ht""",
        RegexOption.IGNORE_CASE,
    )
    private val hiddenInlineStyleRegex = Regex(
        """display\s*:\s*none|visibility\s*:\s*hidden|opacity\s*:\s*0\b|font-size\s*:\s*0""",
        RegexOption.IGNORE_CASE,
    )
    private val strictHiddenInlineStyleRegex = Regex(
        """clip-path\s*:\s*inset\(100%\)|max-height\s*:\s*0""",
        RegexOption.IGNORE_CASE,
    )
    private val hiddenOverlayIdentRegex = Regex(
        """\b(?:age-verification|age-gate|age_gate|adult-gate|nsfw-gate|over18|cookie-banner|cookie-consent|gdpr|paywall|login-modal)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val modalIdentRegex = Regex(
        """\b(?:modal|popup|popover|lightbox|dialog)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val ancestorHiddenStyleRegex = Regex(
        """display\s*:\s*none|visibility\s*:\s*hidden|opacity\s*:\s*0\b|font-size\s*:\s*0|max-height\s*:\s*0\b""",
        RegexOption.IGNORE_CASE,
    )

    fun extractFromDocument(doc: Document, baseUrl: String, rule: SiteRule?): ExtractedChapterPayload {
        if (rule?.metaContent == true) {
            extractPixivFromDoc(doc, baseUrl)?.let { return it }
        }

        val title = extractTitle(doc, rule)
        val bookTitle = extractBookTitle(doc, baseUrl, rule, title)
        val author = extractAuthor(doc, baseUrl, rule)
        val primaryContainer = findContentContainer(doc, rule) ?: doc.body()
        var rawBlocks = NovelBlockExtractor.extractBlocks(primaryContainer, baseUrl, rule)
        val primaryStat = NovelBlockExtractor.measureTextBlocks(rawBlocks)
        if (primaryStat.first < 2 && rule?.contentSelector != null) {
            val fallbackContainer = findContentContainer(doc, null)
            if (fallbackContainer != null && fallbackContainer !== primaryContainer) {
                val fallbackBlocks = NovelBlockExtractor.extractBlocks(fallbackContainer, baseUrl, rule)
                val fallbackStat = NovelBlockExtractor.measureTextBlocks(fallbackBlocks)
                if (NovelBlockExtractor.isBetterExtraction(fallbackStat, primaryStat)) {
                    rawBlocks = fallbackBlocks
                }
            }
        }
        val filtered = if (rule?.metaFilter == true) NovelBlockExtractor.filterMetaBlocks(rawBlocks) else rawBlocks

        val choiceSel = rule?.choiceSelector
        val choices = if (!choiceSel.isNullOrBlank()) {
            runCatching {
                doc.select(choiceSel).mapNotNull { a ->
                    val t = SiteRules.normalizeParagraph(a.text())
                    val href = a.absUrl("href")
                    if (t.isNotEmpty() && href.isNotEmpty()) ChoiceLink(t, null, href) else null
                }.take(12)
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }

        val chapterList = NovelLinkNavigator.extractChapterDropdown(doc, baseUrl)
        return ExtractedChapterPayload(
            titleOriginal = title,
            bookTitleOriginal = bookTitle,
            author = author,
            blocks = filtered,
            choices = choices,
            prevUrl = NovelLinkNavigator.findChapterLink(doc, "prev", baseUrl, rule, skipIntraPage = false),
            nextUrl = NovelLinkNavigator.findChapterLink(doc, "next", baseUrl, rule, skipIntraPage = rule?.multiPageChapter == true),
            intraNextUrl = NovelLinkNavigator.findNextIntraPage(doc, baseUrl, rule),
            chapterList = chapterList,
        )
    }

    fun collectDomHintsFromDoc(doc: Document, url: String, rule: SiteRule?): String {
        val els = doc.select("article, main, section, [id*=content], [class*=content], [id*=chapter], [class*=chapter], [id*=story], [class*=story], .prose, #story, pre")
        val hints = mutableListOf<DomContainerHintDto>()
        for (el in els) {
            if (hints.size >= 15) break
            if (isElementOrAncestorHidden(el)) continue
            val txt = SiteRules.normalizeParagraph(el.text())
            if (txt.length < 40) continue
            var leafDivCount = 0
            var scannedDivs = 0
            for (sdiv in el.select("div")) {
                if (sdiv === el) continue
                if (scannedDivs >= LEAF_DIV_SCAN_CAP) break
                scannedDivs++
                if (SiteRules.normalizeParagraph(sdiv.text()).isEmpty()) continue
                if (isEligibleLeafDiv(sdiv, el, false)) {
                    leafDivCount++
                }
            }
            val cls = el.className().trim().split(Regex("""\s+""")).filter { it.isNotBlank() }.take(3).joinToString("") { ".$it" }
            val sel = el.tagName().lowercase() + (if (el.id().isNotBlank()) "#${el.id()}" else "") + cls
            hints.add(
                DomContainerHintDto(
                    selector = sel,
                    textLen = txt.length,
                    pCount = el.select("p").count { it !== el },
                    brCount = el.select("br").count { it !== el },
                    leafDivCount = leafDivCount,
                    sample = txt.take(90),
                ),
            )
        }
        val headings = mutableListOf<DomHeadingHintDto>()
        for (h in doc.select("h1, h2, h3, .title, [class*=title]").take(10)) {
            val t = SiteRules.normalizeParagraph(h.text())
            if (t.isNotBlank() && t.length <= 120) {
                val cls = h.className().trim().split(Regex("""\s+""")).filter { it.isNotBlank() }.take(2).joinToString("") { ".$it" }
                headings.add(DomHeadingHintDto(selector = "${h.tagName().lowercase()}$cls", text = t))
            }
        }
        val navLinks = mutableListOf<DomNavLinkHintDto>()
        for (a in doc.select("a[href]")) {
            if (navLinks.size >= 16) break
            val t = SiteRules.normalizeParagraph(a.text())
            val rel = a.attr("rel")
            val attrs = "$t ${a.className()} $rel"
            if (rel.isNotBlank() || Regex("""next|prev|chapter|story|index|contents|下一|上一|目录|次へ|前へ""", RegexOption.IGNORE_CASE).containsMatchIn(attrs)) {
                val cls = a.className().trim().split(Regex("""\s+""")).filter { it.isNotBlank() }.take(2).joinToString("") { ".$it" }
                navLinks.add(
                    DomNavLinkHintDto(
                        selector = "${a.tagName().lowercase()}$cls",
                        text = t.take(60),
                        rel = rel,
                        href = a.attr("href"),
                    ),
                )
            }
        }
        return AppJson.lenient.encodeToString(
            DomHintsPayloadDto(
                hostname = parseHttpUrl(url)?.host.orEmpty(),
                url = url,
                documentTitle = doc.title(),
                currentTitle = extractTitle(doc, rule),
                hints = hints,
                headings = headings,
                navLinks = navLinks,
            ),
        )
    }

    fun scoreRuleOnDocument(doc: Document, url: String, candidateRuleJson: String?): Pair<Int, Double> {
        val tempRule = buildCandidateSiteRule(url, candidateRuleJson)
        val payload = extractFromDocument(doc, url, tempRule)
        val textBlocks = payload.blocks
            .filterIsInstance<ContentBlock.Text>()
            .filter { it.kind != TextKind.DIVIDER }
        val paraCount = textBlocks.size
        val effChars = textBlocks.sumOf { SiteRules.effectiveTextLength(it.original) }
        return paraCount to effChars
    }

    private fun buildCandidateSiteRule(url: String, candidateRuleJson: String?): SiteRule? {
        val base = SiteRules.match(url, null)
        if (candidateRuleJson.isNullOrBlank()) return base
        val host = parseHttpUrl(url)?.host.orEmpty()
        val dto = runCatching { AppJson.lenient.decodeFromString<CandidateSiteRuleDto>(candidateRuleJson) }
            .getOrNull() ?: return base
        return SiteRule(
            id = dto.id?.takeIf { it.isNotBlank() } ?: base?.id ?: "${host.ifBlank { "site" }}-candidate",
            hostRegex = base?.hostRegex ?: Regex("(^|\\.)${Regex.escape(host)}$", RegexOption.IGNORE_CASE),
            bookTitleSelector = dto.bookTitleSelector?.takeIf { it.isNotBlank() } ?: base?.bookTitleSelector,
            titleSelector = dto.titleSelector?.takeIf { it.isNotBlank() } ?: base?.titleSelector,
            authorSelector = dto.authorSelector?.takeIf { it.isNotBlank() } ?: base?.authorSelector,
            contentSelector = dto.contentSelector?.takeIf { it.isNotBlank() } ?: base?.contentSelector,
            nextPageSelector = base?.nextPageSelector,
            nextChapterSelector = dto.nextChapterSelector?.takeIf { it.isNotBlank() } ?: base?.nextChapterSelector,
            prevChapterSelector = dto.prevChapterSelector?.takeIf { it.isNotBlank() } ?: base?.prevChapterSelector,
            choiceSelector = base?.choiceSelector,
            bodyParagraphs = dto.bodyParagraphs ?: base?.bodyParagraphs ?: false,
            metaFilter = dto.metaFilter ?: base?.metaFilter ?: false,
            strictVisibility = base?.strictVisibility ?: false,
            multiPageChapter = base?.multiPageChapter ?: false,
            unwrapPre = dto.unwrapPre ?: base?.unwrapPre ?: false,
            metaContent = base?.metaContent ?: false,
            guessNextChapter = dto.guessNextChapter ?: base?.guessNextChapter ?: false,
            defaultLanguage = base?.defaultLanguage ?: BookLanguage.ENGLISH,
        )
    }

    fun isPayloadAgeGate(payload: ExtractedChapterPayload): Boolean {
        val textBlocks = payload.blocks.filterIsInstance<ContentBlock.Text>().filter { it.kind != TextKind.DIVIDER }
        val totalEffChars = textBlocks.sumOf { SiteRules.effectiveTextLength(it.original) }
        if (textBlocks.size >= 3 || totalEffChars >= 260.0) return false
        val joined = textBlocks.take(5).joinToString(" ") { it.original }
        return SiteRules.isAgeGateOrErrorText(payload.titleOriginal) ||
            (joined.isNotBlank() && SiteRules.isAgeGateOrErrorText(joined))
    }

    private fun extractPixivFromDoc(doc: Document, baseUrl: String): ExtractedChapterPayload? {
        val meta = doc.selectFirst("#meta-preload-data") ?: return null
        val raw = meta.attr("content").ifBlank { meta.data() }
        if (raw.isBlank()) return null
        return runCatching {
            val data = AppJson.lenient.parseToJsonElement(raw).asJsonObjectOrNull() ?: return null
            val novels = data.optObj("novel") ?: return null
            val idMatch = Regex("""/novel/(\d+)""").find(baseUrl)?.groupValues?.get(1)
                ?: parseHttpUrl(baseUrl)?.queryParameter("id")
                ?: novels.keys.firstOrNull()
                ?: return null
            val info = novels.optObj(idMatch) ?: return null
            val content = info.optStr("content")
            if (content.isBlank()) return null
            val paras = content.replace("\r", "").split(Regex("""\n\s*\n"""))
                .map { SiteRules.normalizeParagraph(it) }.filter { it.isNotEmpty() }
                .ifEmpty { content.replace("\r", "").split('\n').map { SiteRules.normalizeParagraph(it) }.filter { it.isNotEmpty() } }
            val blocks = paras.mapIndexed { idx, p ->
                ContentBlock.Text(
                    index = idx,
                    original = p,
                    kind = if (SiteRules.sceneBreakRegex.matches(p)) TextKind.DIVIDER else TextKind.BODY,
                )
            }
            val title = info.optBlankableStr("title") ?: "Pixiv 小说"
            val seriesTitle = info.optObj("seriesNavData")?.optBlankableStr("title") ?: title
            ExtractedChapterPayload(
                titleOriginal = title,
                bookTitleOriginal = seriesTitle,
                author = info.optBlankableStr("userName") ?: "pixiv",
                blocks = blocks,
                choices = emptyList(),
                prevUrl = null,
                nextUrl = null,
                intraNextUrl = null,
                chapterList = emptyList(),
            )
        }.getOrNull()
    }

    private fun selectFirstVisibleByPriority(doc: Document, selectorGroup: String?): Element? {
        if (selectorGroup.isNullOrBlank()) return null
        val parts = selectorGroup.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        for (part in parts) {
            val matches = runCatching { doc.select(part) }.getOrNull() ?: continue
            for (el in matches) {
                if (el.tagName().equals("meta", ignoreCase = true)) {
                    if (el.attr("content").isNotBlank()) return el
                    continue
                }
                if (isElementOrAncestorHidden(el)) continue
                return el
            }
        }
        return null
    }

    private fun hasSiblingParagraphs(el: Element): Boolean {
        val parent = el.parent() ?: return false
        var pCount = 0
        for (ch in parent.children()) {
            if (ch.tagName().equals("p", ignoreCase = true)) {
                pCount++
                if (pCount >= 2) return true
            }
        }
        return false
    }

    private fun selectFirstContentByPriority(doc: Document, selectorGroup: String?, strict: Boolean): Element? {
        if (selectorGroup.isNullOrBlank()) return null
        val parts = selectorGroup.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        for (i in parts.indices) {
            val matches = runCatching { doc.select(parts[i]) }.getOrNull() ?: continue
            for (j in matches.indices) {
                val el = matches[j]
                if (isChromeOrHidden(el, strict) || isElementOrAncestorHidden(el)) continue
                val tag = el.tagName().lowercase()
                val hasMoreCandidates = (i < parts.lastIndex) || (j < matches.lastIndex)
                if (tag == "p" && hasMoreCandidates && hasSiblingParagraphs(el)) continue
                if (SiteRules.effectiveTextLength(SiteRules.normalizeParagraph(el.text())) >= 120.0) {
                    return el
                }
            }
        }
        return null
    }

    private fun extractElementText(el: Element): String {
        if (el.tagName().equals("meta", ignoreCase = true)) {
            return SiteRules.normalizeParagraph(el.attr("content"))
        }
        val clone = el.clone().apply { select("rt, rp").remove() }
        return SiteRules.normalizeParagraph(clone.text())
    }

    private fun detectSiteBrandName(doc: Document, baseUrl: String? = null): String {
        val ogSite = doc.selectFirst("meta[property=\"og:site_name\"]")?.attr("content")?.trim().orEmpty()
        if (ogSite.isNotEmpty()) return ogSite
        val host = baseUrl?.let { parseHttpUrl(it)?.host }.orEmpty()
        return host.removePrefix("www.").substringBefore('.')
    }

    private fun isSiteNavbarHeading(el: Element, siteBrand: String): Boolean {
        if (el.parents().any { p ->
                val tag = p.tagName().lowercase()
                val clsId = "${p.id()} ${p.className()} ${p.attr("role")}"
                tag == "nav" || Regex("""\b(?:navbar|site-header|masthead|topbar|banner)\b""", RegexOption.IGNORE_CASE).containsMatchIn(clsId)
            }
        ) {
            return true
        }
        val txt = SiteRules.normalizeParagraph(el.text())
        return siteBrand.length >= 3 && txt.equals(siteBrand, ignoreCase = true)
    }

    fun extractTitle(doc: Document, rule: SiteRule?): String {
        val siteBrand = detectSiteBrandName(doc)
        val groups = listOfNotNull(rule?.titleSelector, "h1.chapter-title, h1.story-title, article h1, main h1, h1, h2")
        for (group in groups) {
            for (part in group.split(',').map { it.trim() }.filter { it.isNotEmpty() }) {
                val matches = runCatching { doc.select(part) }.getOrNull() ?: continue
                for (el in matches) {
                    if (isElementOrAncestorHidden(el) || isSiteNavbarHeading(el, siteBrand)) continue
                    val t = extractElementText(el)
                    if (t.isNotEmpty() && t.length <= 180 && !SiteRules.isAgeGateOrErrorText(t)) return t
                }
            }
        }
        return SiteRules.normalizeParagraph(doc.title())
            .replace(Regex("""\s*[|—\-–_·•»]+\s*[^|—\-–_·•»]{1,40}$"""), "")
            .trim()
            .ifEmpty { "未命名章节" }
    }

    fun extractBookTitle(doc: Document, baseUrl: String, rule: SiteRule?, fallbackTitle: String): String {
        val siteBrand = detectSiteBrandName(doc, baseUrl)
        val chapterHeadingLike = Regex("""^(?:ch(?:ap(?:ter)?)?|part|ep(?:isode)?|vol(?:ume)?|section|prolog(?:ue)?|epilog(?:ue)?)\b[\s.:：\-0-9]|^第\s*[0-9零一二三四五六七八九十百千万]+\s*[章话話節节回卷篇]""", RegexOption.IGNORE_CASE)

        selectFirstVisibleByPriority(doc, rule?.bookTitleSelector)?.let { el ->
            if (!isSiteNavbarHeading(el, siteBrand)) {
                val bt = extractElementText(el)
                if (bt.isNotEmpty() && bt.length <= 180 && !SiteRules.isAgeGateOrErrorText(bt)) return bt
            }
        }

        doc.selectFirst("meta[property=\"og:novel:book_name\"], meta[name=\"book_name\"], meta[property=\"book:title\"]")?.let { m ->
            val v = SiteRules.normalizeParagraph(m.attr("content"))
            if (v.isNotEmpty() && v.length <= 160 && !SiteRules.isAgeGateOrErrorText(v)) return v
        }

        val cleanBase = SiteRules.cleanUrl(baseUrl)
        val storyKey = SiteRules.chapterStoryKey(cleanBase)
        val genericLinkWords = Regex("""^(?:story\s+index|table\s+of\s+contents|chapter\s+index|chapter\s+list|index|contents?|toc|story|overview|back|home|top|目录|章节目录|返回书页|返回目录|作品页|目次)$""", RegexOption.IGNORE_CASE)
        if (storyKey != cleanBase) {
            for (a in doc.select("[aria-label*=breadcrumb] a, .breadcrumb a, .breadcrumbs a, nav.story a[href], article header a[href], main header a[href], header a[href], a[href]")) {
                if (isElementOrAncestorHidden(a)) continue
                val abs = NovelLinkNavigator.resolveUrl(baseUrl, a.attr("href")) ?: continue
                if (SiteRules.isTocIndexUrl(abs, storyKey)) {
                    val txt = SiteRules.normalizeParagraph(a.text())
                        .replace(Regex("""^(?:story|book|novel)\s*[:：]\s*""", RegexOption.IGNORE_CASE), "")
                        .trim()
                    if (txt.isNotEmpty() && txt.length in 2..150 &&
                        !genericLinkWords.matches(txt) &&
                        !txt.equals(siteBrand, ignoreCase = true) &&
                        !SiteRules.isAgeGateOrErrorText(txt)
                    ) {
                        return txt
                    }
                }
            }
        }

        val headerRoot = doc.selectFirst("article header, main header, article, main")
        if (headerRoot != null) {
            val h1 = headerRoot.select("h1").firstOrNull { !isElementOrAncestorHidden(it) && !isSiteNavbarHeading(it, siteBrand) }
            val h2 = headerRoot.select("h2").firstOrNull { !isElementOrAncestorHidden(it) }
            if (h1 != null && h2 != null) {
                val h1Txt = extractElementText(h1)
                val h2Txt = extractElementText(h2)
                if (h1Txt.isNotEmpty() && h2Txt.isNotEmpty() && h1Txt != h2Txt &&
                    !chapterHeadingLike.containsMatchIn(h1Txt) &&
                    !SiteRules.isAgeGateOrErrorText(h1Txt)
                ) {
                    return h1Txt
                }
            }
        }

        for (rawTitleCandidate in listOf(
            doc.selectFirst("meta[property=\"og:title\"], meta[name=\"twitter:title\"]")?.attr("content").orEmpty(),
            doc.title(),
        )) {
            val normCand = SiteRules.normalizeParagraph(rawTitleCandidate)
            if (normCand.isEmpty() || SiteRules.isAgeGateOrErrorText(normCand)) continue
            val segments = normCand.split(Regex("""\s+(?:[|—–\-]|::|»|«)\s+"""))
                .map { it.trim() }
                .filter { seg ->
                    seg.isNotEmpty() &&
                        !seg.equals(siteBrand, ignoreCase = true) &&
                        !SiteRules.isAgeGateOrErrorText(seg)
                }
            if (segments.size == 1 && !chapterHeadingLike.containsMatchIn(segments[0])) {
                return segments[0]
            }
            if (segments.size >= 2) {
                val nonChapterSeg = segments.firstOrNull { seg ->
                    !seg.equals(fallbackTitle, ignoreCase = true) && !chapterHeadingLike.containsMatchIn(seg)
                }
                if (!nonChapterSeg.isNullOrBlank() && nonChapterSeg.length <= 150) return nonChapterSeg
            }
        }

        if (fallbackTitle.isNotBlank() && !chapterHeadingLike.containsMatchIn(fallbackTitle) && !SiteRules.isAgeGateOrErrorText(fallbackTitle)) {
            return fallbackTitle
        }
        return SiteRules.humanizeSlugFromUrl(baseUrl) ?: fallbackTitle.ifBlank { "未命名小说" }
    }

    fun extractAuthor(doc: Document, baseUrl: String, rule: SiteRule?): String {
        selectFirstVisibleByPriority(doc, rule?.authorSelector)?.let { el ->
            val txt = extractElementText(el)
            if (txt.isNotBlank() && txt.length <= 100) return txt
        }
        doc.selectFirst("meta[property=\"og:novel:author\"], meta[name=\"author\"], meta[name=\"dcterms.creator\"], meta[property=\"book:author\"]")
            ?.attr("content")?.trim()?.takeIf { it.isNotEmpty() && it.length <= 80 }?.let { return it }
        doc.select("a[rel=\"author\"], [itemprop=\"author\"]")
            .firstOrNull { !isElementOrAncestorHidden(it) }
            ?.let { extractElementText(it) }
            ?.takeIf { it.isNotBlank() && it.length <= 80 }
            ?.let { return it }

        val parsed = parseHttpUrl(baseUrl)
        val decodedPath = parsed?.let { NovelLinkNavigator.decodePath(it.rawPath) }.orEmpty()
        val authorPrefix = Regex("""^(/@[^/]+)""").find(decodedPath)?.groupValues?.get(1)
        if (!authorPrefix.isNullOrBlank()) {
            val a = doc.selectFirst("a[href=\"$authorPrefix\"], a[href=\"$authorPrefix/\"]")
            val name = a?.let { SiteRules.normalizeParagraph(it.text()) }
            if (!name.isNullOrBlank() && name.length <= 80) return name
            return authorPrefix.removePrefix("/@")
        }
        return parsed?.host ?: "unknown"
    }

    private fun findContentContainer(doc: Document, rule: SiteRule?): Element? {
        val strict = rule?.strictVisibility == true
        val explicitSelector = rule?.contentSelector
        if (!explicitSelector.isNullOrBlank()) {
            selectFirstContentByPriority(doc, explicitSelector, strict)?.let { return it }
        }
        val candidates = linkedSetOf<Element>()
        runCatching { doc.select(SiteRules.contentSelectorHints.joinToString(",")) }.getOrNull()?.let {
            candidates.addAll(it.take(40))
        }
        val ps = doc.select("p, blockquote, pre")
        val pStep = maxOf(1, (ps.size + 59) / 60)
        val pLimit = minOf(ps.size, 240)
        var pIdx = 0
        while (pIdx < pLimit) {
            ps[pIdx].parent()?.takeIf { it.tagName().lowercase() !in setOf("body", "html") }?.let { candidates.add(it) }
            pIdx += pStep
        }

        val allDivs = doc.select("div")
        val divStep = if (allDivs.size > LEAF_DIV_SCAN_CAP) {
            (allDivs.size + LEAF_DIV_SCAN_CAP - 1) / LEAF_DIV_SCAN_CAP
        } else {
            1
        }
        val parentVotes = LinkedHashMap<Element, Int>()
        var dIdx = 0
        while (dIdx < allDivs.size) {
            val divEl = allDivs[dIdx]
            if (isQuickProseLeafDiv(divEl, strict)) {
                val divParent = divEl.parent()
                if (divParent != null && divParent.tagName().lowercase() !in setOf("body", "html")) {
                    parentVotes[divParent] = (parentVotes[divParent] ?: 0) + 1
                }
            }
            dIdx += divStep
        }
        parentVotes.entries
            .filter { it.value >= LEAF_DIV_CLUSTER_MIN_VOTES }
            .sortedByDescending { it.value }
            .take(LEAF_DIV_CLUSTER_MAX_PARENTS)
            .forEach { candidates.add(it.key) }

        var best: Element? = null
        var bestScore = 0.0
        for (el in candidates) {
            if (isChromeOrHidden(el, strict) || isElementOrAncestorHidden(el)) continue
            val s = scoreElement(el, strict)
            if (s > bestScore) {
                bestScore = s
                best = el
            }
        }
        var current = best ?: return null

        repeat(3) {
            val curText = SiteRules.normalizeParagraph(current.text())
            val curEffLen = SiteRules.effectiveTextLength(curText)
            if (curEffLen <= 0.0) return current
            val curLinkRatio = computeLinkRatio(current, curEffLen)
            val curRank = contentSemanticRank(current)
            val isSingleWrapper = current.children().size == 1 && current.ownText().isBlank()

            val next = current.children()
                .filter { child ->
                    val childTag = child.tagName().lowercase()
                    if (childTag !in setOf("div", "article", "section", "main")) return@filter false
                    if (childTag == "div") {
                        val isSingleLeafDiv = !hasDescendantTag(child, leafDivDisallowedTagSet) &&
                            !hasDescendantTag(child, brTagSet) &&
                            !NovelBlockExtractor.preservesWhitespace(child)
                        if (isSingleLeafDiv) return@filter false
                    }
                    !isChromeOrHidden(child, strict, current) && !isElementOrAncestorHidden(child)
                }
                .mapNotNull { child ->
                    val childText = SiteRules.normalizeParagraph(child.text())
                    val childEffLen = SiteRules.effectiveTextLength(childText)
                    if (childEffLen < curEffLen * 0.72) return@mapNotNull null
                    val childLinkRatio = computeLinkRatio(child, childEffLen)
                    if (childLinkRatio > curLinkRatio + 0.05) return@mapNotNull null
                    val childRank = contentSemanticRank(child)
                    val isTighter = childEffLen < curEffLen * 0.995
                    val isMoreSemantic = childRank > curRank
                    val isTransparentStep = isSingleWrapper && childRank >= curRank
                    if (!isTighter && !isMoreSemantic && !isTransparentStep) return@mapNotNull null
                    Triple(child, childRank, childEffLen)
                }
                .maxWithOrNull(compareBy<Triple<Element, Int, Double>> { it.second }.thenBy { it.third })
                ?.first

            if (next != null) {
                current = next
            } else {
                return current
            }
        }
        return current
    }

    fun hasDescendantTag(root: Element, tags: Set<String>): Boolean {
        val stack = ArrayDeque<Element>()
        for (child in root.children()) stack.addLast(child)
        while (stack.isNotEmpty()) {
            val cur = stack.removeLast()
            if (cur.tagName().lowercase() in tags) return true
            for (child in cur.children()) stack.addLast(child)
        }
        return false
    }

    fun computeLinkRatio(el: Element, textEff: Double): Double {
        if (textEff <= 0.0) return 1.0
        var linkEff = 0.0
        for (a in el.select("a")) {
            if (a === el) continue
            linkEff += SiteRules.effectiveTextLength(a.text().trim())
        }
        return (linkEff / textEff).coerceIn(0.0, 1.0)
    }

    fun isEligibleLeafDiv(el: Element, container: Element, strict: Boolean): Boolean {
        if (el === container) return false
        if (!el.tagName().equals("div", ignoreCase = true)) return false
        if (el.hasClass("yiyue-inline-trans") || el.parents().any { it.hasClass("yiyue-inline-trans") }) return false
        if (isChromeOrHidden(el, strict, container) || isElementOrAncestorHidden(el)) return false
        if (hasDescendantTag(el, leafDivDisallowedTagSet)) return false
        return true
    }

    fun isLinkOnlyLeafDiv(el: Element, textEff: Double): Boolean {
        if (textEff <= 0.0 || textEff >= LEAF_DIV_LINK_FILTER_MAX_EFF_LEN) return false
        if (el.select("a").none { it !== el }) return false
        return computeLinkRatio(el, textEff) >= LEAF_DIV_MAX_LINK_RATIO
    }

    private fun isQuickProseLeafDiv(el: Element, strict: Boolean): Boolean {
        if (!el.tagName().equals("div", ignoreCase = true)) return false
        val rawText = el.text()
        if (rawText.length < 10) return false
        if (el.hasClass("yiyue-inline-trans") || el.parents().any { it.hasClass("yiyue-inline-trans") }) return false
        if (hasDescendantTag(el, leafDivDisallowedTagSet)) return false
        if (isChromeOrHidden(el, strict) || isElementOrAncestorHidden(el)) return false
        val txt = SiteRules.normalizeParagraph(rawText)
        if (txt.isEmpty()) return false
        val effLen = SiteRules.effectiveTextLength(txt)
        if (effLen < PROSE_LEAF_DIV_MIN_EFF_LEN) return false
        if (isLinkOnlyLeafDiv(el, effLen)) return false
        return true
    }

    fun isPureLeafDivWrapper(el: Element, container: Element, strict: Boolean): Boolean {
        val tag = el.tagName().uppercase()
        if (tag != "BLOCKQUOTE" && tag != "LI" && tag != "CENTER") return false
        val directOtherText = StringBuilder()
        for (node in el.childNodes()) {
            when (node) {
                is TextNode -> directOtherText.append(node.wholeText).append(' ')
                is Element -> {
                    val nt = node.tagName().uppercase()
                    if (nt == "BR" || nt == "HR") continue
                    if (node.hasClass("yiyue-inline-trans")) continue
                    if (nt == "DIV") {
                        if (isEligibleLeafDiv(node, container, strict) ||
                            isChromeOrHidden(node, strict, container) ||
                            isElementOrAncestorHidden(node)
                        ) {
                            continue
                        }
                        val hasNestedEligible = node.select("div").any { it !== node && isEligibleLeafDiv(it, container, strict) }
                        if (!hasNestedEligible) {
                            directOtherText.append(node.text()).append(' ')
                        }
                    } else {
                        if (!isChromeOrHidden(node, strict, container) && !isElementOrAncestorHidden(node)) {
                            directOtherText.append(node.text()).append(' ')
                        }
                    }
                }
            }
        }
        if (SiteRules.effectiveTextLength(SiteRules.normalizeParagraph(directOtherText.toString())) >= 12.0) {
            return false
        }
        var leafDivCount = 0
        for (d in el.select("div")) {
            if (d === el) continue
            if (!isEligibleLeafDiv(d, container, strict)) continue
            if (NovelBlockExtractor.extractElementTextWithBreaks(d).isNotEmpty()) {
                leafDivCount++
                if (leafDivCount >= 2) return true
            }
        }
        return false
    }

    private fun contentSemanticRank(el: Element): Int {
        val tag = el.tagName().uppercase()
        val ident = "$tag ${el.className()} ${el.id()}"
        val hasContentClass = contentSemanticRegex.containsMatchIn(ident)
        return when {
            tag == "ARTICLE" && hasContentClass -> 3
            tag == "ARTICLE" || hasContentClass -> 2
            tag == "MAIN" -> 1
            else -> 0
        }
    }

    private fun scoreElement(el: Element, strict: Boolean): Double {
        val raw = el.text()
        if (raw.length < 70) return 0.0
        val text = SiteRules.normalizeParagraph(raw)
        val effLen = SiteRules.effectiveTextLength(text)
        if (effLen < 200.0) return 0.0
        val linkRatio = computeLinkRatio(el, effLen)
        if (linkRatio > 0.55) return 0.0
        val pCount = el.select("p").count { it !== el }
        val brCount = el.select("br").count { it !== el }
        val baseParaUnits = pCount + brCount / 2
        var leafDivUnits = 0
        if (baseParaUnits < SCORE_PARA_SATURATION) {
            var directLeafDivs = 0
            val directChildren = el.children()
            for (child in directChildren) {
                if (directLeafDivs >= 20) break
                if (isQuickProseLeafDiv(child, strict)) {
                    directLeafDivs++
                }
            }
            if (directLeafDivs >= 2) {
                leafDivUnits = directLeafDivs
            } else {
                var depth2LeafDivs = 0
                for (child in directChildren) {
                    if (depth2LeafDivs >= 20) break
                    if (isChromeOrHidden(child, strict, el) || isElementOrAncestorHidden(child)) continue
                    for (grandChild in child.children()) {
                        if (depth2LeafDivs >= 20) break
                        if (isQuickProseLeafDiv(grandChild, strict)) {
                            depth2LeafDivs++
                        }
                    }
                }
                leafDivUnits = (depth2LeafDivs * 0.75).toInt()
            }
        }
        val paraUnits = baseParaUnits + leafDivUnits
        val punct = punctRegex.findAll(text).count()
        val punctBonus = minOf(1.25, 0.65 + (punct.toDouble() / text.length.coerceAtLeast(1)) * 12.0)
        val paraBonus = minOf(1.3, 0.55 + minOf(20, paraUnits) * 0.045)
        val tag = el.tagName().uppercase()
        val ident = "$tag ${el.className()} ${el.id()}"
        val boost = when {
            tag == "ARTICLE" || contentSemanticRegex.containsMatchIn(ident) -> 1.28
            tag == "MAIN" -> 1.1
            else -> 1.0
        }
        return effLen * (1.0 - linkRatio) * punctBonus * paraBonus * boost
    }

    private fun isChromeTagOrRole(el: Element): Boolean {
        val tag = el.tagName().lowercase()
        if (tag in chromeTagSet) return true
        val role = el.attr("role").trim().lowercase()
        if (role.isNotEmpty() && role in chromeRoleSet) return true
        return false
    }

    fun isChromeOrHidden(el: Element, strict: Boolean, boundary: Element? = null): Boolean {
        if (isChromeTagOrRole(el)) return true
        val attrs = "${el.className()} ${el.id()} ${el.attr("aria-label")} ${el.attr("role")}"
        if (SiteRules.noiseRegex.containsMatchIn(attrs)) return true
        if (el.hasAttr("hidden") || el.attr("aria-hidden") == "true") return true
        val style = el.attr("style")
        if (hiddenInlineStyleRegex.containsMatchIn(style)) return true
        if (strict && strictHiddenInlineStyleRegex.containsMatchIn(style)) return true
        if (boundary == null || el !== boundary) {
            var cur = el.parent()
            while (cur != null) {
                if (isChromeTagOrRole(cur)) return true
                if (boundary != null && cur === boundary) break
                cur = cur.parent()
            }
        }
        return false
    }

    fun isElementOrAncestorHidden(el: Element): Boolean {
        var cur: Element? = el
        while (cur != null) {
            if (cur.hasAttr("hidden") || cur.attr("aria-hidden") == "true") return true
            if (cur.tagName().equals("dialog", ignoreCase = true) && !cur.hasAttr("open")) return true
            val idAndCls = "${cur.id()} ${cur.className()} ${cur.attr("role")}"
            if (hiddenOverlayIdentRegex.containsMatchIn(idAndCls)) return true
            if (modalIdentRegex.containsMatchIn(idAndCls) && cur.text().length < 1200) return true
            val style = cur.attr("style")
            if (ancestorHiddenStyleRegex.containsMatchIn(style)) return true
            cur = cur.parent()
        }
        return false
    }
}
