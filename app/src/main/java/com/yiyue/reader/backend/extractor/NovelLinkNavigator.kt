package com.yiyue.reader.backend.extractor

import java.net.URL
import java.net.URLDecoder
import org.jsoup.nodes.Document

/**
 * 章节链接、同章多页分页、下拉目录与章节顺序规整导航器（纯 Jsoup/JVM 实现）。
 */
internal object NovelLinkNavigator {

    private enum class IntraPagePathKind { PAGE_SEGMENT, HTML_UNDERSCORE, SLASH_NUMBER }

    private data class IntraPagePathMatch(
        val kind: IntraPagePathKind,
        val nextPage: Int,
        val fromImplicitFirst: Boolean,
    )

    private val explicitChapterLinkRegex = Regex(
        """(?:next\s+(?:chapter|episode|part)|prev(?:ious)?\s+(?:chapter|episode|part)|下一[章话話回卷篇]|下章|上一[章话話回卷篇]|次の[話章]|次[話章]|前の[話章])""",
        RegexOption.IGNORE_CASE,
    )
    private val strongNextPageRegex = Regex(
        """(?:next\s+page|下一页|下一頁|下页|下頁|后一[页頁]|次のページ|次ページ)""",
        RegexOption.IGNORE_CASE,
    )
    private val genericNextPageTextRegex = Regex(
        """^(?:[«‹<>\s\[\]【】()（）—\-]*)(?:next(?:\s+page)?|continue(?:\s+reading)?|下一页|下一頁|下页|下頁|后一[页頁]|次のページ|次ページ|›|»|→|>>|＞)(?:[»›<>\s→➡➔›»\[\]【】()（）—\-]*)$""",
        RegexOption.IGNORE_CASE,
    )

    fun decodePath(rawPath: String): String {
        if (!rawPath.contains('%')) return rawPath
        return runCatching {
            URLDecoder.decode(rawPath.replace("+", "%2B"), Charsets.UTF_8.name())
        }.getOrDefault(rawPath.replace("%40", "@"))
    }

    fun resolveUrl(baseUrl: String, href: String): String? {
        val clean = href.trim()
        if (clean.isEmpty() || Regex("""^(?:javascript:|mailto:|tel:|#)""", RegexOption.IGNORE_CASE).containsMatchIn(clean)) {
            return null
        }
        return runCatching { URL(URL(baseUrl), clean).toString() }
            .getOrNull()
            ?.takeIf { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
    }

    /** 通用章节目录排序规整：若章节 URL 普遍带章号（如 /1..N、chapter-1..N、01.html、Story1.html..Story10.html），按章号升序排列 */
    fun normalizeOrderedChapterLinks(links: List<Pair<String, String>>): List<Pair<String, String>> {
        if (links.size < 2) return links
        val chapNumRegex = Regex("""(?:[/\-_=]|[a-z])(\d+)(?:\.html?)?$""", RegexOption.IGNORE_CASE)
        val extractedNums = links.map { chapNumRegex.find(it.first)?.groupValues?.get(1)?.toIntOrNull() }
        val ratio = extractedNums.count { it != null }.toDouble() / links.size
        if (ratio >= 0.85) {
            val nonNull = extractedNums.filterNotNull()
            val isMonotonic = nonNull.zipWithNext().all { (a, b) -> a <= b }
            if (!isMonotonic) {
                return links.mapIndexed { idx, pair -> Triple(pair, extractedNums[idx] ?: Int.MAX_VALUE, idx) }
                    .sortedWith(compareBy<Triple<Pair<String, String>, Int, Int>> { it.second }.thenBy { it.third })
                    .map { it.first }
            }
        }
        return links
    }

    /** 检测页面是否已明确处于末章（如存在显式上一章/章节导航栏或「2 of 2」终端计数），防止盲猜不存在的 N+1 404 章节 */
    private fun looksLikeTerminalChapterForGuess(doc: Document, rule: SiteRule?): Boolean {
        val ratioText = buildString {
            append(doc.title())
            doc.select("nav.chapter, .chapter-nav, .chapter-navigation").forEach {
                append(' ')
                append(it.text())
            }
        }
        val ratioMatch = Regex("""\b(\d{1,4})\s*(?:of|/)\s*(\d{1,4})\b""", RegexOption.IGNORE_CASE).find(ratioText)
        if (ratioMatch != null) {
            val cur = ratioMatch.groupValues[1].toIntOrNull()
            val total = ratioMatch.groupValues[2].toIntOrNull()
            if (cur != null && total != null && total >= 1 && cur >= total) {
                return true
            }
        }
        if (doc.selectFirst("link[rel~=\"prev\"], a[rel~=\"prev\"]") != null) return true
        val prevSel = rule?.prevChapterSelector
        if (!prevSel.isNullOrBlank() && runCatching { doc.selectFirst(prevSel) }.getOrNull() != null) return true
        if (doc.selectFirst("nav.chapter") != null) return true
        return false
    }

    fun findChapterLink(
        doc: Document,
        direction: String,
        baseUrl: String,
        rule: SiteRule?,
        skipIntraPage: Boolean,
    ): String? {
        val currentClean = SiteRules.cleanUrl(baseUrl)
        val currentHost = parseHttpUrl(baseUrl)?.host.orEmpty()
        val storyKey = SiteRules.chapterStoryKey(currentClean)
        fun validCand(rawHref: String): String? {
            val resolved = resolveUrl(baseUrl, rawHref) ?: return null
            val cleaned = SiteRules.cleanUrl(resolved)
            if (cleaned == currentClean) return null
            if (skipIntraPage && resolved.contains("?page=")) return null
            if (SiteRules.isTocIndexUrl(cleaned, storyKey)) return null
            return cleaned
        }

        val explicitSel = if (direction == "next") rule?.nextChapterSelector else rule?.prevChapterSelector
        if (!explicitSel.isNullOrBlank()) {
            runCatching { doc.select(explicitSel) }.getOrNull()?.forEach { el ->
                val hit = validCand(el.attr("href"))
                if (hit != null && currentHost.isNotEmpty() && parseHttpUrl(hit)?.host.equals(currentHost, ignoreCase = true)) {
                    return hit
                }
            }
        }
        doc.select("a[rel~=\"$direction\"], link[rel~=\"$direction\"]").forEach { el ->
            val hit = validCand(el.attr("href"))
            if (hit != null && currentHost.isNotEmpty() && parseHttpUrl(hit)?.host.equals(currentHost, ignoreCase = true)) {
                return hit
            }
        }
        val textRegex = if (direction == "next") {
            Regex("""^(?:[«‹<>\s\[\]【】()（）—\-]*)(?:next(?:\s+(?:chapter|page|part|episode))?|continue(?:\s+reading)?|下一[章節节頁页话話回篇]|下[章頁页回]|后一[章頁页]|次へ|次の[話ページ章]|次[話章])(?:[»›<>\s→➡➔›»\[\]【】()（）—\-]*)$""", RegexOption.IGNORE_CASE)
        } else {
            Regex("""^(?:[«‹←⬅<>\s\[\]【】()（）—\-]*)(?:prev(?:ious)?(?:\s+(?:chapter|page|part|episode))?|上一[章節节頁页话話回篇]|上[章頁页回]|前一[章頁页]|前へ|前の[話ページ章]|前[話章])(?:[»›<>\s\[\]【】()（）—\-]*)$""", RegexOption.IGNORE_CASE)
        }
        val symRegex = if (direction == "next") Regex("""^(?:›|»|→|>>|＞)$""") else Regex("""^(?:‹|«|←|<<|＜)$""")

        var symFallback: String? = null
        for (a in doc.select("a[href]")) {
            val txt = SiteRules.normalizeParagraph(a.text()).replace(Regex("""\s+"""), " ")
            if (textRegex.matches(txt)) {
                val hit = validCand(a.attr("href")) ?: continue
                if (SiteRules.isSameStoryUrl(hit, baseUrl)) return hit
            }
            if (symFallback == null && symRegex.matches(txt)) {
                val hit = validCand(a.attr("href"))
                if (hit != null && SiteRules.isSameStoryUrl(hit, baseUrl)) symFallback = hit
            }
        }
        if (symFallback != null) return symFallback

        // 通用路径/文件名末尾章节数字匹配页面中的相邻链接
        val currentParsed = parseHttpUrl(currentClean)
        val basePath = currentParsed?.let { decodePath(it.rawPath) }.orEmpty().trimEnd('/')
        val rawBasePath = currentParsed?.rawPath?.replace("%40", "@").orEmpty().trimEnd('/')
        val segNumMatch = Regex("""^(.*?(?:/|[-_]))(\d+)(\.html?)?$""", RegexOption.IGNORE_CASE).find(basePath)
        if (segNumMatch != null) {
            val prefix = segNumMatch.groupValues[1]
            val rawDigits = segNumMatch.groupValues[2]
            val suffix = segNumMatch.groupValues[3]
            val targetNum = rawDigits.toIntOrNull()?.plus(if (direction == "next") 1 else -1)
            if (targetNum != null && targetNum >= 1) {
                val unpaddedPath = "$prefix$targetNum$suffix"
                val paddedPath = "$prefix${targetNum.toString().padStart(rawDigits.length, '0')}$suffix"
                for (a in doc.select("a[href]")) {
                    val hit = validCand(a.attr("href")) ?: continue
                    val u = parseHttpUrl(hit) ?: continue
                    val candPath = decodePath(u.rawPath).trimEnd('/')
                    if (u.host.equals(currentHost, ignoreCase = true) && (candPath == unpaddedPath || candPath == paddedPath)) {
                        return hit
                    }
                }
                if (rule?.guessNextChapter == true && direction == "next" && currentParsed != null &&
                    !looksLikeTerminalChapterForGuess(doc, rule)
                ) {
                    val rawMatch = Regex("""^(.*?(?:/|[-_]))(\d+)(\.html?)?$""", RegexOption.IGNORE_CASE).find(rawBasePath)
                    val guessedPath = if (rawMatch != null) {
                        val rawPadded = targetNum.toString().padStart(rawMatch.groupValues[2].length, '0')
                        "${rawMatch.groupValues[1]}$rawPadded${rawMatch.groupValues[3]}"
                    } else {
                        paddedPath
                    }
                    return SiteRules.cleanUrl(currentParsed.buildUrl(path = guessedPath))
                }
            }
        }

        // 文件名末尾数字匹配页面中的相邻链接（如 mcstories EmbarrassingEmily1.html -> EmbarrassingEmily2.html）
        val htmlMatch = Regex("""^(.*?)(\d+)(\.html?)$""", RegexOption.IGNORE_CASE).find(basePath)
        if (htmlMatch != null) {
            val prefix = htmlMatch.groupValues[1]
            val rawDigits = htmlMatch.groupValues[2]
            val suffix = htmlMatch.groupValues[3]
            val targetNum = rawDigits.toIntOrNull()?.plus(if (direction == "next") 1 else -1)
            if (targetNum != null && targetNum >= 1) {
                val unpaddedPath = "$prefix$targetNum$suffix"
                val paddedPath = "$prefix${targetNum.toString().padStart(rawDigits.length, '0')}$suffix"
                for (el in doc.select("a[href], link[href]")) {
                    val hit = validCand(el.attr("href")) ?: continue
                    val u = parseHttpUrl(hit) ?: continue
                    val candPath = decodePath(u.rawPath).trimEnd('/')
                    if (u.host.equals(currentHost, ignoreCase = true) && (candPath == unpaddedPath || candPath == paddedPath)) {
                        return hit
                    }
                }
                if (rule?.guessNextChapter == true && direction == "next" && currentParsed != null &&
                    !looksLikeTerminalChapterForGuess(doc, rule)
                ) {
                    val rawHtmlMatch = Regex("""^(.*?)(\d+)(\.html?)$""", RegexOption.IGNORE_CASE).find(rawBasePath)
                    val guessedPath = if (rawHtmlMatch != null) {
                        val padded = targetNum.toString().padStart(rawHtmlMatch.groupValues[2].length, '0')
                        "${rawHtmlMatch.groupValues[1]}$padded${rawHtmlMatch.groupValues[3]}"
                    } else {
                        paddedPath
                    }
                    return SiteRules.cleanUrl(currentParsed.buildUrl(path = guessedPath))
                }
            }
        }
        return null
    }

    private fun matchPathNextIntraPage(basePath: String, candPath: String): IntraPagePathMatch? {
        if (basePath.isEmpty() || candPath.isEmpty() || basePath.equals(candPath, ignoreCase = true)) return null

        Regex("""^(.*)/page/(\d+)$""", RegexOption.IGNORE_CASE).find(basePath)?.let { m ->
            val prefix = m.groupValues[1]
            val cur = m.groupValues[2].toIntOrNull() ?: return null
            val next = cur + 1
            if (candPath.equals("$prefix/page/$next", ignoreCase = true)) {
                return IntraPagePathMatch(IntraPagePathKind.PAGE_SEGMENT, next, fromImplicitFirst = false)
            }
            return null
        }
        val baseWithoutHtml = basePath.replace(Regex("""\.html?$""", RegexOption.IGNORE_CASE), "")
        if (candPath.equals("$baseWithoutHtml/page/2", ignoreCase = true)) {
            return IntraPagePathMatch(IntraPagePathKind.PAGE_SEGMENT, 2, fromImplicitFirst = true)
        }

        Regex("""^(.*)_(\d+)(\.html?)$""", RegexOption.IGNORE_CASE).find(basePath)?.let { m ->
            val prefix = m.groupValues[1]
            val cur = m.groupValues[2].toIntOrNull() ?: return null
            val ext = m.groupValues[3]
            val next = cur + 1
            if (candPath.equals("${prefix}_${next}$ext", ignoreCase = true)) {
                return IntraPagePathMatch(IntraPagePathKind.HTML_UNDERSCORE, next, fromImplicitFirst = false)
            }
            return null
        }
        Regex("""^(.*)(\.html?)$""", RegexOption.IGNORE_CASE).find(basePath)?.let { m ->
            val prefix = m.groupValues[1]
            val ext = m.groupValues[2]
            if (candPath.equals("${prefix}_2$ext", ignoreCase = true)) {
                return IntraPagePathMatch(IntraPagePathKind.HTML_UNDERSCORE, 2, fromImplicitFirst = true)
            }
            return null
        }

        Regex("""^(.+)/(\d+)$""").find(basePath)?.let { m ->
            val prefix = m.groupValues[1]
            val cur = m.groupValues[2].toIntOrNull() ?: return null
            val next = cur + 1
            if (candPath == "$prefix/$next") {
                return IntraPagePathMatch(IntraPagePathKind.SLASH_NUMBER, next, fromImplicitFirst = false)
            }
            return null
        }
        if (candPath == "$basePath/2") {
            return IntraPagePathMatch(IntraPagePathKind.SLASH_NUMBER, 2, fromImplicitFirst = true)
        }
        return null
    }

    fun findNextIntraPage(doc: Document, baseUrl: String, rule: SiteRule?): String? {
        val baseParsed = parseHttpUrl(baseUrl) ?: return null
        val baseHost = baseParsed.host
        val basePath = decodePath(baseParsed.rawPath).trimEnd('/')
        val curPage = baseParsed.queryParameter("page")?.toIntOrNull() ?: 1

        val nextPageSel = rule?.nextPageSelector
        if (!nextPageSel.isNullOrBlank()) {
            val el = runCatching { doc.selectFirst(nextPageSel) }.getOrNull()
            val href = el?.let { resolveUrl(baseUrl, it.attr("href")) }
            val nextParsed = href?.let { parseHttpUrl(it) }
            if (href != null && nextParsed != null) {
                val nextPath = decodePath(nextParsed.rawPath).trimEnd('/')
                val np = nextParsed.queryParameter("page")?.toIntOrNull() ?: 0
                if (nextParsed.host.equals(baseHost, ignoreCase = true) && nextPath == basePath && np > curPage) {
                    return SiteRules.cleanUrl(href)
                }
                if (nextParsed.host.equals(baseHost, ignoreCase = true) && matchPathNextIntraPage(basePath, nextPath) != null) {
                    return SiteRules.cleanUrl(href)
                }
            }
        }

        for (a in doc.select("a[href*=\"page=\"]")) {
            val href = resolveUrl(baseUrl, a.attr("href")) ?: continue
            val nextParsed = parseHttpUrl(href) ?: continue
            val nextPath = decodePath(nextParsed.rawPath).trimEnd('/')
            val np = nextParsed.queryParameter("page")?.toIntOrNull() ?: 0
            if (nextParsed.host.equals(baseHost, ignoreCase = true) && nextPath == basePath && np == curPage + 1) {
                return SiteRules.cleanUrl(href)
            }
        }

        if (basePath.isEmpty()) return null
        val nextChapterSel = rule?.nextChapterSelector
        val explicitNextChapterUrls = if (!nextChapterSel.isNullOrBlank()) {
            runCatching { doc.select(nextChapterSel) }.getOrNull()
                ?.mapNotNull { resolveUrl(baseUrl, it.attr("href"))?.let { u -> SiteRules.cleanUrl(u) } }
                ?.toSet()
                .orEmpty()
        } else {
            emptySet()
        }

        val isFediverseChapterPath = Regex("""^/@[^/]+/[^/]+/\d+$""").matches(basePath)
        var fallbackCandidate: String? = null

        for (a in doc.select("a[href]")) {
            if (NovelDomAnalyzer.isElementOrAncestorHidden(a)) continue
            val href = resolveUrl(baseUrl, a.attr("href")) ?: continue
            val cleanHref = SiteRules.cleanUrl(href)
            if (cleanHref in explicitNextChapterUrls) continue
            val nextParsed = parseHttpUrl(href) ?: continue
            if (!nextParsed.host.equals(baseHost, ignoreCase = true)) continue
            val nextPath = decodePath(nextParsed.rawPath).trimEnd('/')
            val pathMatch = matchPathNextIntraPage(basePath, nextPath) ?: continue

            val linkText = SiteRules.normalizeParagraph(a.text())
            val titleAttr = a.attr("title").trim()
            val ariaAttr = a.attr("aria-label").trim()
            val relAttr = a.attr("rel").trim()
            val semanticText = "$linkText $titleAttr $ariaAttr"

            if (explicitChapterLinkRegex.containsMatchIn(semanticText)) continue
            val inChapterNav = a.parents().take(3).any { p ->
                val pIdent = "${p.id()} ${p.className()} ${p.attr("aria-label")}"
                Regex("""\b(?:chapter-nav(?:igation)?|novelview_pager)\b""", RegexOption.IGNORE_CASE).containsMatchIn(pIdent)
            }
            if (inChapterNav) continue

            val hasStrongPageNextSemantic = strongNextPageRegex.containsMatchIn(semanticText)
            val hasNextSemantic = hasStrongPageNextSemantic ||
                relAttr.contains("next", ignoreCase = true) ||
                genericNextPageTextRegex.matches(linkText) ||
                genericNextPageTextRegex.matches(titleAttr) ||
                genericNextPageTextRegex.matches(ariaAttr)
            val inPaginationContainer = a.parents().take(4).any { p ->
                val pIdent = "${p.id()} ${p.className()} ${p.attr("aria-label")} ${p.attr("role")}"
                !pIdent.contains("chapter", ignoreCase = true) &&
                    Regex("""\b(?:pagination|pager|page-links|page-nav|pages|multipage|post-page-numbers)\b""", RegexOption.IGNORE_CASE).containsMatchIn(pIdent)
            }
            val isExactPageNumberLabel = linkText == pathMatch.nextPage.toString()

            if (isFediverseChapterPath && !hasStrongPageNextSemantic && pathMatch.kind != IntraPagePathKind.PAGE_SEGMENT) {
                continue
            }

            when (pathMatch.kind) {
                IntraPagePathKind.PAGE_SEGMENT -> {
                    if (hasNextSemantic || isExactPageNumberLabel) return cleanHref
                    if (fallbackCandidate == null) fallbackCandidate = cleanHref
                }
                IntraPagePathKind.HTML_UNDERSCORE -> {
                    if (hasNextSemantic) return cleanHref
                    if (fallbackCandidate == null && (pathMatch.fromImplicitFirst || isExactPageNumberLabel || inPaginationContainer || rule?.multiPageChapter == true)) {
                        fallbackCandidate = cleanHref
                    }
                }
                IntraPagePathKind.SLASH_NUMBER -> {
                    if (hasStrongPageNextSemantic || (hasNextSemantic && (pathMatch.fromImplicitFirst || inPaginationContainer || rule?.multiPageChapter == true))) {
                        return cleanHref
                    }
                    if (fallbackCandidate == null && ((isExactPageNumberLabel && (pathMatch.fromImplicitFirst || inPaginationContainer)) || (hasNextSemantic && linkText != "次へ"))) {
                        fallbackCandidate = cleanHref
                    }
                }
            }
        }
        return fallbackCandidate
    }

    fun extractChapterDropdown(doc: Document, baseUrl: String): List<Pair<String, String>> {
        val sel = runCatching {
            doc.selectFirst("#selected_id, select#chap_select, select[name=\"chapter\"], select[class*=\"chapter\"]")
        }.getOrNull() ?: return emptyList()
        val parsedBase = parseHttpUrl(baseUrl)
        val host = parsedBase?.host.orEmpty()
        val path = parsedBase?.let { decodePath(it.rawPath) }.orEmpty()
        val out = mutableListOf<Pair<String, String>>()
        for (opt in sel.select("option")) {
            val v = opt.attr("value").trim()
            if (v.isEmpty()) continue
            val url = when {
                v.startsWith("http", ignoreCase = true) || v.startsWith("/") -> resolveUrl(baseUrl, v)
                Regex("""^\d+$""").matches(v) -> when {
                    host.endsWith("archiveofourown.org") -> {
                        Regex("""^(/works/\d+)""").find(path)?.groupValues?.get(1)?.let { "https://$host$it/chapters/$v" }
                    }
                    host.endsWith("fanfiction.net") -> {
                        Regex("""^(/s/\d+/)\d+(/.*)?$""").find(path)?.let {
                            "https://$host${it.groupValues[1]}$v${it.groupValues[2]}"
                        }
                    }
                    else -> null
                }
                else -> null
            } ?: continue
            out.add(SiteRules.cleanUrl(url) to SiteRules.normalizeParagraph(opt.text()).ifEmpty { "Chapter ${out.size + 1}" })
        }
        return out.distinctBy { it.first }
    }
}
