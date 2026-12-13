package com.yiyue.reader.backend.extractor

import com.yiyue.reader.domain.model.ContentBlock
import com.yiyue.reader.domain.model.TextKind
import java.util.Collections
import java.util.IdentityHashMap
import org.jsoup.nodes.Comment
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

/**
 * 正文块与插画提取器（纯 Jsoup DOM 解析）：
 * 负责日轻 `<ruby>` 义训保留、`<br>` / `pre-wrap` 换行还原、叶子 `<div>` 与混合节点保序提取、
 * 插画过滤及首尾元信息段落裁剪。
 */
internal object NovelBlockExtractor {

    private const val SEMANTIC_BLOCK_SEL =
        "p, center, blockquote, pre, li, hr, img, h1, h2, h3, h4, h5, h6"
    private const val UNIFIED_BLOCK_SEL =
        "p, center, blockquote, pre, li, hr, img, h1, h2, h3, h4, h5, h6, div"
    private const val NESTED_SEMANTIC_BLOCK_SEL =
        "p, blockquote, pre, h1, h2, h3, h4, h5, h6"
    private const val PROSE_LEAF_DIV_MIN_EFF_LEN = 24.0
    private const val MIXED_LEAF_DIV_MIN_EFF_CHARS = 200.0
    private const val MIXED_LEAF_DIV_MIN_PROSE_COUNT = 2
    private const val MIXED_LEAF_DIV_RATIO_TO_SEMANTIC = 0.60
    private const val MIXED_MINORITY_MIN_PROSE_COUNT = 5
    private const val MIXED_MINORITY_MIN_EFF_CHARS = 600.0

    private val nestedSemanticBlockTagSet: Set<String> =
        NESTED_SEMANTIC_BLOCK_SEL.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
    private val headingTagSet = setOf("H1", "H2", "H3", "H4", "H5", "H6")
    private val headingOrCenterTagSet = setOf("H1", "H2", "H3", "H4", "H5", "H6", "CENTER")
    private val placeholderImageRegex = Regex(
        """(?:1x1|placeholder|spacer|(?:^|[^a-z0-9])blank(?:$|[^a-z]))""",
        RegexOption.IGNORE_CASE,
    )
    private val nonContentImageMetaRegex = Regex(
        """avatar|emoji|icon|badge|logo|pixel|tracker|spacer|placeholder""",
        RegexOption.IGNORE_CASE,
    )
    private val preWhiteSpaceStyleRegex = Regex("""white-space\s*:\s*pre(?:-(?:wrap|line))?\b""", RegexOption.IGNORE_CASE)
    private val normalWhiteSpaceStyleRegex = Regex("""white-space\s*:\s*(?:normal|nowrap)\b""", RegexOption.IGNORE_CASE)
    private val invisibleCharsRegex = Regex("""[\u200b-\u200d\ufeff]""")
    private val multiHorizSpaceRegex = Regex("""[ \t]+""")
    private val multiWhitespaceRegex = Regex("""[\r\n\t ]+""")
    private val excessiveNewlinesRegex = Regex("""\n{3,}""")

    fun applySmartRuby(root: Element) {
        for (ruby in root.select("ruby").reversed()) {
            if (ruby.parent() == null) continue
            val rtText = ruby.select("rt").joinToString("") { it.text().trim() }.trim()
            ruby.select("rt, rp").remove()
            val baseText = ruby.text().trim()
            val replacement = if (baseText.isNotEmpty() && rtText.isNotEmpty() && SiteRules.isRubyGloss(baseText, rtText)) {
                "${baseText}（${rtText}）"
            } else {
                baseText
            }
            ruby.replaceWith(TextNode(replacement))
        }
        root.select("rt, rp").remove()
    }

    fun preservesWhitespace(el: Element): Boolean {
        if (el.tagName().equals("pre", ignoreCase = true)) return true
        var cur: Element? = el
        var depth = 0
        while (cur != null && depth < 5) {
            val style = cur.attr("style")
            if (style.isNotBlank()) {
                if (preWhiteSpaceStyleRegex.containsMatchIn(style)) return true
                if (normalWhiteSpaceStyleRegex.containsMatchIn(style)) return false
            }
            cur = cur.parent()
            depth++
        }
        return false
    }

    fun normalizeTextWithBreaks(raw: String): String =
        raw.replace('\u00a0', ' ')
            .replace(invisibleCharsRegex, "")
            .replace("\r", "")
            .split('\n')
            .map { it.replace(multiHorizSpaceRegex, " ").trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")

    fun extractElementTextWithBreaks(el: Element, forcePreserveWs: Boolean = false): String {
        val clone = el.clone()
        clone.select("script, style, noscript, button, select").remove()
        applySmartRuby(clone)

        if (forcePreserveWs || preservesWhitespace(el)) {
            clone.select("br").forEach { br ->
                if (br.parent() != null) br.replaceWith(TextNode("\n"))
            }
            return clone.wholeText()
                .replace('\u00a0', ' ')
                .replace(invisibleCharsRegex, "")
                .replace("\r\n", "\n")
                .replace('\r', '\n')
                .split('\n')
                .joinToString("\n") { it.replace(multiHorizSpaceRegex, " ").trim() }
                .replace(excessiveNewlinesRegex, "\n\n")
                .trim()
        }

        clone.select("br").forEach { br ->
            if (br.parent() != null) br.replaceWith(TextNode("\uE000"))
        }
        val raw = clone.wholeText()
            .replace('\u00a0', ' ')
            .replace(invisibleCharsRegex, "")
            .replace(multiWhitespaceRegex, " ")
        return raw.split('\uE000')
            .joinToString("\n") { it.trim() }
            .replace(excessiveNewlinesRegex, "\n\n")
            .trim()
    }

    private fun extractImageUrl(el: Element, baseUrl: String): String? {
        val srcsetFirst = el.attr("srcset")
            .split(',')
            .firstOrNull { it.isNotBlank() }
            ?.trim()
            ?.split(Regex("""\s+"""))
            ?.firstOrNull()
            .orEmpty()
        val candidates = listOf(
            el.attr("data-original"),
            el.attr("data-lazy-src"),
            el.attr("data-src"),
            el.attr("data-echo"),
            srcsetFirst,
            el.attr("src"),
        )
        for (raw in candidates) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) continue
            val lower = trimmed.lowercase()
            if (lower.startsWith("data:image/svg") || lower.startsWith("data:image/gif")) continue
            if (placeholderImageRegex.containsMatchIn(lower)) continue
            val resolved = NovelLinkNavigator.resolveUrl(baseUrl, trimmed) ?: continue
            if (placeholderImageRegex.containsMatchIn(resolved.lowercase())) continue
            return resolved
        }
        return null
    }

    private fun extractValidImage(el: Element, baseUrl: String): Pair<String, String?>? {
        val absUrl = extractImageUrl(el, baseUrl) ?: return null
        val attrW = el.attr("width").trim().toIntOrNull() ?: 0
        val attrH = el.attr("height").trim().toIntOrNull() ?: 0
        if ((attrW in 1..59) || (attrH in 1..59)) return null
        val metaHint = "$absUrl ${el.className()} ${el.attr("alt")}"
        if (nonContentImageMetaRegex.containsMatchIn(metaHint)) return null
        val caption = SiteRules.normalizeParagraph(el.attr("alt")).takeIf { it.isNotEmpty() }
        return absUrl to caption
    }

    private fun hasRealNestedHrOrImg(el: Element, container: Element, baseUrl: String, strict: Boolean): Boolean {
        for (n in el.select("hr, img")) {
            if (n === el) continue
            if (NovelDomAnalyzer.isChromeOrHidden(n, strict, container) || NovelDomAnalyzer.isElementOrAncestorHidden(n)) continue
            val nt = n.tagName().uppercase()
            if (nt == "HR") return true
            if (nt == "IMG" && extractValidImage(n, baseUrl) != null) return true
        }
        return false
    }

    private fun emitMixedLeafDivInChildOrder(
        el: Element,
        out: MutableList<ContentBlock>,
        handledNestedNodes: MutableSet<Element>,
        container: Element,
        baseUrl: String,
        strict: Boolean,
    ) {
        val preserveWs = preservesWhitespace(el)

        fun flushNodes(nodes: List<Node>) {
            var start = 0
            var end = nodes.lastIndex
            while (start <= end && nodes[start] is TextNode &&
                SiteRules.normalizeParagraph((nodes[start] as TextNode).wholeText).isEmpty()
            ) {
                start++
            }
            while (end >= start && nodes[end] is TextNode &&
                SiteRules.normalizeParagraph((nodes[end] as TextNode).wholeText).isEmpty()
            ) {
                end--
            }
            if (start > end) return
            val tmp = Element("div")
            for (i in start..end) {
                tmp.appendChild(nodes[i].clone())
            }
            val txt = extractElementTextWithBreaks(tmp, forcePreserveWs = preserveWs)
            if (txt.isEmpty()) return
            val parts = SiteRules.splitGluedParagraphs(txt)
            for (part in parts) {
                val kind = if (SiteRules.sceneBreakRegex.matches(part)) TextKind.DIVIDER else TextKind.BODY
                out.add(ContentBlock.Text(out.size, part, if (kind == TextKind.DIVIDER) part else null, kind))
            }
        }

        fun walkParent(parentNode: Element) {
            val runNodes = mutableListOf<Node>()
            for (node in parentNode.childNodes()) {
                if (node is Comment) continue
                if (node is Element) {
                    val nt = node.tagName().uppercase()
                    if (nt == "HR") {
                        flushNodes(runNodes)
                        runNodes.clear()
                        handledNestedNodes.add(node)
                        if (!NovelDomAnalyzer.isChromeOrHidden(node, strict, container) && !NovelDomAnalyzer.isElementOrAncestorHidden(node)) {
                            out.add(ContentBlock.Text(out.size, "✦  ✦  ✦", "✦  ✦  ✦", TextKind.DIVIDER))
                        }
                        continue
                    }
                    if (nt == "IMG") {
                        handledNestedNodes.add(node)
                        val imgInfo = if (!NovelDomAnalyzer.isChromeOrHidden(node, strict, container) && !NovelDomAnalyzer.isElementOrAncestorHidden(node)) {
                            extractValidImage(node, baseUrl)
                        } else {
                            null
                        }
                        if (imgInfo != null) {
                            flushNodes(runNodes)
                            runNodes.clear()
                            out.add(ContentBlock.Image(out.size, imgInfo.first, imgInfo.second))
                        } else {
                            runNodes.add(node)
                        }
                        continue
                    }
                    if (hasRealNestedHrOrImg(node, container, baseUrl, strict)) {
                        flushNodes(runNodes)
                        runNodes.clear()
                        walkParent(node)
                        continue
                    }
                }
                runNodes.add(node)
            }
            flushNodes(runNodes)
        }

        walkParent(el)
        for (nested in el.select("hr, img")) {
            if (nested !== el) handledNestedNodes.add(nested)
        }
    }

    private fun shouldIncludeLeafDivs(container: Element, rule: SiteRule?): Boolean {
        val strict = rule?.strictVisibility == true
        val pureWrapperCache = IdentityHashMap<Element, Boolean>()

        fun checkPureWrapper(el: Element): Boolean =
            pureWrapperCache.getOrPut(el) { NovelDomAnalyzer.isPureLeafDivWrapper(el, container, strict) }

        var semanticTextCount = 0
        var semanticEffChars = 0.0
        for (el in container.select(SEMANTIC_BLOCK_SEL)) {
            if (el.hasClass("yiyue-inline-trans") || el.parents().any { it.hasClass("yiyue-inline-trans") }) continue
            if (NovelDomAnalyzer.isChromeOrHidden(el, strict, container) || NovelDomAnalyzer.isElementOrAncestorHidden(el)) continue
            val tag = el.tagName().uppercase()
            if (tag == "IMG" || tag == "HR") continue

            if (tag == "PRE" && (rule?.unwrapPre == true || el.text().length > 500)) {
                if (!NovelDomAnalyzer.hasDescendantTag(el, nestedSemanticBlockTagSet)) {
                    for (pp in SiteRules.unwrapHardWrappedText(el.wholeText())) {
                        if (pp.isEmpty() || SiteRules.sceneBreakRegex.matches(pp)) continue
                        semanticTextCount++
                        semanticEffChars += SiteRules.effectiveTextLength(pp)
                    }
                    continue
                }
            }

            if (NovelDomAnalyzer.hasDescendantTag(el, nestedSemanticBlockTagSet)) continue

            if ((tag == "BLOCKQUOTE" || tag == "LI" || tag == "CENTER") && checkPureWrapper(el)) {
                continue
            }

            val text = extractElementTextWithBreaks(el)
            if (text.isEmpty()) continue
            for (pt in SiteRules.splitGluedParagraphs(text)) {
                if (pt.isEmpty() || SiteRules.sceneBreakRegex.matches(pt)) continue
                semanticTextCount++
                semanticEffChars += SiteRules.effectiveTextLength(pt)
            }
        }

        fun isInsideNonPureSemantic(divEl: Element): Boolean {
            var anc = divEl.parent()
            while (anc != null && anc !== container) {
                val atag = anc.tagName().uppercase()
                if (atag == "P" || atag == "PRE" || atag in headingTagSet) return true
                if (atag == "BLOCKQUOTE" || atag == "LI" || atag == "CENTER") {
                    if (!checkPureWrapper(anc)) return true
                }
                anc = anc.parent()
            }
            return false
        }

        var leafDivCount = 0
        var leafDivEffChars = 0.0
        var proseLeafDivCount = 0
        for (divEl in container.select("div")) {
            if (!NovelDomAnalyzer.isEligibleLeafDiv(divEl, container, strict)) continue
            if (isInsideNonPureSemantic(divEl)) continue
            val divText = extractElementTextWithBreaks(divEl)
            if (divText.isEmpty()) continue
            val divEff = SiteRules.effectiveTextLength(divText)
            if (NovelDomAnalyzer.isLinkOnlyLeafDiv(divEl, divEff)) continue
            for (dpt in SiteRules.splitGluedParagraphs(divText)) {
                if (dpt.isEmpty() || SiteRules.sceneBreakRegex.matches(dpt)) continue
                val dptEff = SiteRules.effectiveTextLength(dpt)
                leafDivCount++
                leafDivEffChars += dptEff
                if (dptEff >= PROSE_LEAF_DIV_MIN_EFF_LEN) {
                    proseLeafDivCount++
                }
            }
        }

        if (leafDivCount == 0) return false
        if (semanticTextCount < 2) return true
        if (leafDivEffChars >= MIXED_LEAF_DIV_MIN_EFF_CHARS && proseLeafDivCount >= MIXED_LEAF_DIV_MIN_PROSE_COUNT) {
            if (leafDivEffChars >= semanticEffChars * MIXED_LEAF_DIV_RATIO_TO_SEMANTIC) return true
            if (proseLeafDivCount >= MIXED_MINORITY_MIN_PROSE_COUNT && leafDivEffChars >= MIXED_MINORITY_MIN_EFF_CHARS) return true
        }
        return false
    }

    fun extractBlocks(container: Element, baseUrl: String, rule: SiteRule?): List<ContentBlock> {
        val strict = rule?.strictVisibility == true
        val out = mutableListOf<ContentBlock>()

        val includeLeafDivs = shouldIncludeLeafDivs(container, rule)
        val nodeSel = if (includeLeafDivs) UNIFIED_BLOCK_SEL else SEMANTIC_BLOCK_SEL
        val elements = container.select(nodeSel)
        val emittedAncestors = Collections.newSetFromMap(IdentityHashMap<Element, Boolean>())
        val handledNestedNodes = Collections.newSetFromMap(IdentityHashMap<Element, Boolean>())
        val pureWrapperCache = IdentityHashMap<Element, Boolean>()

        fun checkPureWrapper(el: Element): Boolean =
            pureWrapperCache.getOrPut(el) { NovelDomAnalyzer.isPureLeafDivWrapper(el, container, strict) }

        fun hasEmittedAncestor(el: Element): Boolean {
            var anc = el.parent()
            while (anc != null && anc !== container) {
                if (anc in emittedAncestors) return true
                anc = anc.parent()
            }
            return false
        }

        for (el in elements) {
            if (el.hasClass("yiyue-inline-trans") || el.parents().any { it.hasClass("yiyue-inline-trans") }) continue
            if (NovelDomAnalyzer.isChromeOrHidden(el, strict, container) || NovelDomAnalyzer.isElementOrAncestorHidden(el)) continue
            val tag = el.tagName().uppercase()

            if (tag == "IMG") {
                if (el in handledNestedNodes) continue
                val (absUrl, caption) = extractValidImage(el, baseUrl) ?: continue
                out.add(ContentBlock.Image(index = out.size, url = absUrl, caption = caption))
                continue
            }

            if (tag == "HR") {
                if (el in handledNestedNodes) continue
                out.add(ContentBlock.Text(out.size, "✦  ✦  ✦", "✦  ✦  ✦", TextKind.DIVIDER))
                continue
            }

            if (hasEmittedAncestor(el)) continue

            if (tag == "DIV") {
                if (!NovelDomAnalyzer.isEligibleLeafDiv(el, container, strict)) continue
                val text = extractElementTextWithBreaks(el)
                if (text.isEmpty()) continue
                val effLen = SiteRules.effectiveTextLength(text)
                if (NovelDomAnalyzer.isLinkOnlyLeafDiv(el, effLen)) continue
                if (hasRealNestedHrOrImg(el, container, baseUrl, strict)) {
                    emitMixedLeafDivInChildOrder(el, out, handledNestedNodes, container, baseUrl, strict)
                    emittedAncestors.add(el)
                } else {
                    val parts = SiteRules.splitGluedParagraphs(text)
                    if (parts.isNotEmpty()) {
                        for (part in parts) {
                            val kind = if (SiteRules.sceneBreakRegex.matches(part)) TextKind.DIVIDER else TextKind.BODY
                            out.add(ContentBlock.Text(out.size, part, if (kind == TextKind.DIVIDER) part else null, kind))
                        }
                        emittedAncestors.add(el)
                    }
                }
                continue
            }

            if (tag == "PRE" && (rule?.unwrapPre == true || el.text().length > 500)) {
                if (!NovelDomAnalyzer.hasDescendantTag(el, nestedSemanticBlockTagSet)) {
                    val preParas = SiteRules.unwrapHardWrappedText(el.wholeText())
                    preParas.forEach { p ->
                        val kind = if (SiteRules.sceneBreakRegex.matches(p)) TextKind.DIVIDER else TextKind.BODY
                        out.add(ContentBlock.Text(out.size, p, if (kind == TextKind.DIVIDER) p else null, kind))
                    }
                    if (preParas.isNotEmpty()) emittedAncestors.add(el)
                    continue
                }
            }

            if (NovelDomAnalyzer.hasDescendantTag(el, nestedSemanticBlockTagSet)) continue

            if (includeLeafDivs && (tag == "BLOCKQUOTE" || tag == "LI" || tag == "CENTER") && checkPureWrapper(el)) {
                continue
            }

            val text = extractElementTextWithBreaks(el)
            if (text.isEmpty()) continue
            val parts = SiteRules.splitGluedParagraphs(text)
            if (parts.isEmpty()) continue
            val isHeadingTag = tag in headingOrCenterTagSet
            for (part in parts) {
                val kind = when {
                    SiteRules.sceneBreakRegex.matches(part) -> TextKind.DIVIDER
                    isHeadingTag && parts.size == 1 -> TextKind.HEADING
                    else -> TextKind.BODY
                }
                out.add(ContentBlock.Text(out.size, part, if (kind == TextKind.DIVIDER) part else null, kind))
            }
            emittedAncestors.add(el)
        }

        // 纯 <br> / 空行切分降级
        val nonDividerCount = out.count { it is ContentBlock.Text && it.kind != TextKind.DIVIDER }
        if (nonDividerCount < 2) {
            val clone = container.clone()
            clone.select("script, style, noscript, nav, aside, footer, form, button, select, #age-verification, [hidden], [aria-hidden=true], template, dialog:not([open]), [style*=display:none], [style*=display: none]").remove()
            applySmartRuby(clone)
            clone.select("br").forEach { if (it.parent() != null) it.replaceWith(TextNode("\n")) }
            clone.select("p, div, blockquote, li, h1, h2, h3, h4, h5, h6").forEach {
                if (it !== clone && it.parent() != null) {
                    it.before(TextNode("\n\n"))
                    it.after(TextNode("\n\n"))
                }
            }
            clone.select("hr").forEach { if (it.parent() != null) it.replaceWith(TextNode("\n\n✦  ✦  ✦\n\n")) }
            val paras = if (rule?.unwrapPre == true) {
                SiteRules.unwrapHardWrappedText(clone.wholeText())
            } else {
                val raw = clone.wholeText().replace("\r", "")
                val byDouble = raw.split(Regex("""\n\s*\n""")).map { normalizeTextWithBreaks(it) }.filter { it.isNotEmpty() }
                if (byDouble.size >= 2) byDouble else raw.split('\n').map { normalizeTextWithBreaks(it) }.filter { it.isNotEmpty() }
            }
            val fallbackBlocks = paras.mapIndexed { idx, p ->
                val kind = if (SiteRules.sceneBreakRegex.matches(p)) TextKind.DIVIDER else TextKind.BODY
                ContentBlock.Text(idx, p, if (kind == TextKind.DIVIDER) p else null, kind)
            }
            val fbNonDivCount = fallbackBlocks.count { it.kind != TextKind.DIVIDER }
            if (fbNonDivCount >= 2 && fbNonDivCount > nonDividerCount) {
                out.clear()
                out.addAll(fallbackBlocks)
            }
        }
        return out
    }

    fun measureTextBlocks(blocks: List<ContentBlock>): Pair<Int, Double> {
        var count = 0
        var effChars = 0.0
        for (b in blocks) {
            if (b is ContentBlock.Text && b.kind != TextKind.DIVIDER && b.original.isNotBlank()) {
                count++
                effChars += SiteRules.effectiveTextLength(b.original)
            }
        }
        return count to effChars
    }

    fun isBetterExtraction(cand: Pair<Int, Double>, base: Pair<Int, Double>): Boolean =
        if (cand.first != base.first) cand.first > base.first else cand.second > base.second + 20.0

    fun filterMetaBlocks(blocks: List<ContentBlock>): List<ContentBlock> {
        val total = blocks.size
        val kept = mutableListOf<ContentBlock>()
        for ((idx, b) in blocks.withIndex()) {
            if (b is ContentBlock.Text && b.kind == TextKind.BODY && SiteRules.isBoundaryMetaParagraph(b.original, idx, total)) {
                continue
            }
            kept.add(
                when (b) {
                    is ContentBlock.Text -> b.copy(index = kept.size)
                    is ContentBlock.Image -> b.copy(index = kept.size)
                },
            )
        }
        return kept
    }
}
