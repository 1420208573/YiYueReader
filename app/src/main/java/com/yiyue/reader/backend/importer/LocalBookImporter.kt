package com.yiyue.reader.backend.importer

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.yiyue.reader.backend.db.YiYueDatabase
import com.yiyue.reader.backend.extractor.SiteRules
import com.yiyue.reader.domain.model.Book
import com.yiyue.reader.domain.model.BookLanguage
import com.yiyue.reader.domain.model.BookStatus
import com.yiyue.reader.domain.model.ChapterContent
import com.yiyue.reader.domain.model.ContentBlock
import com.yiyue.reader.domain.model.TextKind
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipInputStream
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser

internal data class ParsedLocalChapter(
    val title: String,
    val blocks: List<ContentBlock.Text>,
)

internal data class ParsedLocalBook(
    val format: String,
    val title: String,
    val author: String,
    val language: BookLanguage,
    val chapters: List<ParsedLocalChapter>,
)

/**
 * 本地电子书（EPUB / TXT）零依赖轻量导入器：
 * - EPUB：纯标准库 ZipInputStream + Jsoup 解析 container.xml / OPF / Spine / TOC(NAV/NCX) 与 XHTML 正文；
 * - TXT：自动识别 UTF-8 / UTF-16 / GB18030 / Shift_JIS 编码，支持英/日/中文章节标题切分及无目录长文按段落自动分章；
 * - 导入后直接写入 SQLite，完整复用于 AI 世界观扫描、专属词典、逐章/锁屏批量翻译、全书检索与 EPUB 导出。
 */
object LocalBookImporter {

    private const val MAX_IMPORT_BYTES = 80L * 1024L * 1024L
    private const val MAX_SINGLE_ZIP_ENTRY_BYTES = 16 * 1024 * 1024
    private const val MAX_TOTAL_UNZIP_BYTES = 80 * 1024 * 1024
    private const val MAX_ZIP_ENTRIES = 4096
    private const val FALLBACK_TXT_CHAPTER_CHARS = 4500

    private val EN_CHAPTER_HEADING_REGEX = Regex(
        """^(?:(?:Chapter|Ch\.?|Part|Act|Book|Episode|Ep\.?|Section)\s+(?:\d+|[IVXLCDM]+|One|Two|Three|Four|Five|Six|Seven|Eight|Nine|Ten)(?:\s*[:：\-—.\u2013\u2014].*)?|(?:Prologue|Epilogue|Interlude|Afterword|Foreword|Side\s+Story|Bonus\s+Chapter)(?:\s+\d+)?(?:\s*[:：\-—.].*)?)$""",
        RegexOption.IGNORE_CASE,
    )
    private val CJK_CHAPTER_HEADING_REGEX = Regex(
        """^(?:第\s*[0-9０-９一二三四五六七八九十百千万两零〇]+\s*[章节回卷集部篇話幕節](?:\s*[:：\-—.\s].*)?|(?:序章|楔子|引子|尾声|终章|終章|番外編?|幕間|プロローグ|エピローグ)(?:\s*[:：\-—.\s\d].*)?)$""",
    )
    private val MD_HEADING_REGEX = Regex("""^#{1,3}\s+(.+)$""")
    private val MULTI_SPACE_REGEX = Regex("""[ \t\u00A0]+""")
    private val SCENE_DIVIDER_REGEX = Regex("""^[\s*＊★☆•·—\-_=~～─━═]+$""")

    fun importFromUri(context: Context, uri: Uri, db: YiYueDatabase): Book {
        val displayName = resolveDisplayName(context, uri)
        val rawTitle = stripFileExtension(displayName).ifBlank { "本地导入书籍" }
        val bytes = readBoundedUriBytes(context, uri)
            ?: throw IllegalArgumentException("无法读取所选文件，请确认文件存在且未损坏")
        if (bytes.isEmpty()) {
            throw IllegalArgumentException("所选文件内容为空")
        }

        val isZipMagic = bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() &&
            bytes[1] == 0x4B.toByte() &&
            (bytes[2] == 0x03.toByte() || bytes[2] == 0x05.toByte()) &&
            (bytes[3] == 0x04.toByte() || bytes[3] == 0x06.toByte())
        val isEpub = isZipMagic || displayName.endsWith(".epub", ignoreCase = true)

        val parsed = if (isEpub) {
            parseEpubBytes(bytes, rawTitle)
        } else {
            parseTxtBytes(bytes, rawTitle)
        }
        if (parsed.chapters.isEmpty()) {
            throw IllegalArgumentException("未能从该文件中提取出有效正文内容")
        }

        val bookId = "local-" + UUID.randomUUID().toString().take(8)
        val now = System.currentTimeMillis()
        val firstTitle = parsed.chapters.first().title
        val book = Book(
            id = bookId,
            titleZh = null,
            titleOriginal = parsed.title,
            author = parsed.author.ifBlank { "本地导入" },
            sourceSite = "本地导入",
            sourceUrl = "local://${parsed.format}/$bookId",
            coverUrl = null,
            language = parsed.language,
            status = BookStatus.COMPLETED,
            tags = listOf("本地导入"),
            isPrivate = false,
            totalChapters = parsed.chapters.size,
            translatedChapters = 0,
            readingChapterIndex = 0,
            readingParagraphIndex = 0,
            readingChapterTitle = firstTitle,
            readingScrollOffset = 0,
            inShelf = true,
            worldviewNote = null,
            hasFreshTranslatedUpdate = false,
            newChapterCount = 0,
            lastReadAt = now,
        )

        db.runInBatchTransaction {
            db.createTag("本地导入")
            db.upsertBook(book)
            val total = parsed.chapters.size
            parsed.chapters.forEachIndexed { idx, ch ->
                val content = ChapterContent(
                    bookId = bookId,
                    chapterIndex = idx,
                    titleOriginal = ch.title,
                    titleZh = null,
                    url = "local://${parsed.format}/$bookId/ch_$idx",
                    blocks = ch.blocks,
                    choices = emptyList(),
                    hasPrev = idx > 0,
                    hasNext = idx < total - 1,
                )
                db.saveChapterContent(content, preserveExistingTranslations = false)
            }
        }
        return db.getBook(bookId) ?: book
    }

    internal fun parseEpubBytes(bytes: ByteArray, fallbackTitle: String): ParsedLocalBook {
        val entries = unzipSafely(bytes)
        if (entries.isEmpty()) {
            throw IllegalArgumentException("EPUB 压缩包无效或为空")
        }
        val lowerMap = entries.entries.associate { it.key.lowercase(Locale.ROOT) to it.key }

        fun findEntry(path: String): ByteArray? {
            val normalized = normalizeZipPath(path)
            entries[normalized]?.let { return it }
            lowerMap[normalized.lowercase(Locale.ROOT)]?.let { return entries[it] }
            val decoded = runCatching { URLDecoder.decode(normalized, "UTF-8") }.getOrNull()
            if (decoded != null) {
                entries[decoded]?.let { return it }
                lowerMap[decoded.lowercase(Locale.ROOT)]?.let { return entries[it] }
            }
            return null
        }

        // 1. 定位 OPF 清单路径
        var opfPath: String? = null
        findEntry("META-INF/container.xml")?.let { containerBytes ->
            val containerDoc = Jsoup.parse(String(containerBytes, Charsets.UTF_8), "", Parser.xmlParser())
            opfPath = containerDoc.selectFirst("rootfile[full-path]")?.attr("full-path")?.trim()?.takeIf { it.isNotEmpty() }
        }
        if (opfPath == null) {
            opfPath = entries.keys.firstOrNull { it.endsWith(".opf", ignoreCase = true) }
        }
        val opfBytes = opfPath?.let { findEntry(it) }
            ?: throw IllegalArgumentException("无法解析 EPUB 目录结构（缺少 OPF 清单）")

        val opfDir = opfPath!!.substringBeforeLast('/', missingDelimiterValue = "")
        val opfDoc = Jsoup.parse(String(opfBytes, Charsets.UTF_8), "", Parser.xmlParser())

        val rawTitle = opfDoc.selectFirst("dc|title, title")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: fallbackTitle.ifBlank { "未命名 EPUB" }
        val author = opfDoc.selectFirst("dc|creator, creator")?.text()?.trim().orEmpty()
        val langTag = opfDoc.selectFirst("dc|language, language")?.text()?.trim().orEmpty()

        data class ManifestItem(val path: String, val mediaType: String, val properties: String)

        val manifest = LinkedHashMap<String, ManifestItem>()
        for (item in opfDoc.select("manifest > item")) {
            val id = item.attr("id").trim()
            val href = item.attr("href").trim()
            if (id.isEmpty() || href.isEmpty()) continue
            manifest[id] = ManifestItem(
                path = resolveRelativePath(opfDir, href),
                mediaType = item.attr("media-type").trim().lowercase(Locale.ROOT),
                properties = item.attr("properties").trim().lowercase(Locale.ROOT),
            )
        }

        // 2. 提取 TOC 章节名映射（兼容 EPUB3 nav 与 EPUB2 toc.ncx）
        val tocTitleByPath = LinkedHashMap<String, String>()
        val navItem = manifest.values.firstOrNull { "nav" in it.properties.split(' ') }
        if (navItem != null) {
            findEntry(navItem.path)?.let { navBytes ->
                val navDir = navItem.path.substringBeforeLast('/', missingDelimiterValue = "")
                val navDoc = Jsoup.parse(String(navBytes, Charsets.UTF_8))
                val navLinks = navDoc.select("nav a[href]").ifEmpty { navDoc.select("a[href]") }
                for (a in navLinks) {
                    val href = a.attr("href").substringBefore('#').trim()
                    val label = cleanLine(a.text())
                    if (href.isNotEmpty() && label.isNotEmpty()) {
                        val resolved = resolveRelativePath(navDir, href).lowercase(Locale.ROOT)
                        tocTitleByPath.putIfAbsent(resolved, label)
                    }
                }
            }
        }
        val ncxItem = manifest.values.firstOrNull {
            it.mediaType.contains("dtbncx") || it.path.endsWith(".ncx", ignoreCase = true)
        }
        if (ncxItem != null) {
            findEntry(ncxItem.path)?.let { ncxBytes ->
                val ncxDir = ncxItem.path.substringBeforeLast('/', missingDelimiterValue = "")
                val ncxDoc = Jsoup.parse(String(ncxBytes, Charsets.UTF_8), "", Parser.xmlParser())
                for (np in ncxDoc.select("navPoint")) {
                    val label = cleanLine(np.selectFirst("navLabel > text")?.text().orEmpty())
                    val src = np.selectFirst("content[src]")?.attr("src")?.substringBefore('#')?.trim().orEmpty()
                    if (src.isNotEmpty() && label.isNotEmpty()) {
                        val resolved = resolveRelativePath(ncxDir, src).lowercase(Locale.ROOT)
                        tocTitleByPath.putIfAbsent(resolved, label)
                    }
                }
            }
        }

        // 3. 按 spine 顺序抽取正文 XHTML 章节
        val spinePaths = opfDoc.select("spine > itemref").mapNotNull { ref ->
            val idref = ref.attr("idref").trim()
            val item = manifest[idref] ?: return@mapNotNull null
            if (item.mediaType.contains("html") || item.mediaType.contains("xml") ||
                item.path.endsWith(".xhtml", ignoreCase = true) ||
                item.path.endsWith(".html", ignoreCase = true) ||
                item.path.endsWith(".htm", ignoreCase = true)
            ) {
                if ("nav" in item.properties.split(' ')) null else item.path
            } else {
                null
            }
        }.ifEmpty {
            manifest.values.filter {
                (it.mediaType.contains("html") || it.path.endsWith(".xhtml", ignoreCase = true) || it.path.endsWith(".html", ignoreCase = true)) &&
                    "nav" !in it.properties.split(' ')
            }.map { it.path }
        }

        val chapters = mutableListOf<ParsedLocalChapter>()
        val sampleText = StringBuilder()

        for (path in spinePaths) {
            val rawHtmlBytes = findEntry(path) ?: continue
            val html = decodeTextSmart(rawHtmlBytes)
            val doc = Jsoup.parse(html)
            doc.select("script, style, nav, svg, noscript").remove()

            val tocTitle = tocTitleByPath[path.lowercase(Locale.ROOT)]
            val headingTitle = doc.selectFirst("h1, h2, h3")?.text()?.let(::cleanLine)?.takeIf { it.isNotEmpty() && it.length <= 120 }
            val docTitle = doc.title().let(::cleanLine).takeIf { it.isNotEmpty() && it.length <= 120 }
            val chapterTitle = tocTitle ?: headingTitle ?: docTitle ?: "Chapter ${chapters.size + 1}"

            val blocks = extractHtmlBlocks(doc.body() ?: doc, chapterTitle)
            if (blocks.none { it.kind != TextKind.DIVIDER && it.original.length >= 2 }) {
                continue
            }
            if (sampleText.length < 3000) {
                for (blk in blocks) {
                    if (blk.kind == TextKind.BODY) {
                        sampleText.append(blk.original).append('\n')
                        if (sampleText.length >= 3000) break
                    }
                }
            }
            chapters.add(ParsedLocalChapter(title = chapterTitle, blocks = blocks))
        }

        val language = detectLanguage(langTag, sampleText.toString())
        return ParsedLocalBook(
            format = "epub",
            title = rawTitle,
            author = author,
            language = language,
            chapters = chapters,
        )
    }

    internal fun parseTxtBytes(bytes: ByteArray, fallbackTitle: String): ParsedLocalBook {
        val text = decodeTextSmart(bytes)
        val chapters = splitTxtIntoChapters(text, fallbackTitle)
        val sample = chapters.asSequence()
            .flatMap { it.blocks.asSequence() }
            .filter { it.kind == TextKind.BODY }
            .map { it.original }
            .take(40)
            .joinToString("\n")
        return ParsedLocalBook(
            format = "txt",
            title = fallbackTitle.ifBlank { "未命名文本" },
            author = "",
            language = detectLanguage("", sample),
            chapters = chapters,
        )
    }

    internal fun decodeTextSmart(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        // 1. BOM 优先
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }

        // 2. 严格 UTF-8 校验
        val strictUtf8 = tryStrictDecode(bytes, Charsets.UTF_8)
        if (strictUtf8 != null) return strictUtf8

        // 3. 兼容中文 GB18030 / GBK 与日文 Shift_JIS
        val gb18030 = runCatching { Charset.forName("GB18030") }.getOrNull()
        val shiftJis = runCatching { Charset.forName("Shift_JIS") }.getOrNull()
        val gbDecoded = gb18030?.let { tryStrictDecode(bytes, it) }
        val sjisDecoded = shiftJis?.let { tryStrictDecode(bytes, it) }

        if (sjisDecoded != null && gbDecoded != null) {
            // 若 Shift_JIS 解出明显的平/片假名则优先判定为日文 TXT
            val sjisKana = sjisDecoded.take(4000).count { it in '\u3040'..'\u30FF' }
            val gbKana = gbDecoded.take(4000).count { it in '\u3040'..'\u30FF' }
            return if (sjisKana > gbKana + 6) sjisDecoded else gbDecoded
        }
        if (gbDecoded != null) return gbDecoded
        if (sjisDecoded != null) return sjisDecoded

        return String(bytes, Charsets.UTF_8)
    }

    internal fun splitTxtIntoChapters(rawText: String, fallbackTitle: String): List<ParsedLocalChapter> {
        val normalized = rawText.replace("\r\n", "\n").replace('\r', '\n').trim()
        if (normalized.isEmpty()) return emptyList()

        val lines = normalized.split('\n')
        val headingIndices = mutableListOf<Pair<Int, String>>()
        for (i in lines.indices) {
            val trimmed = cleanLine(lines[i])
            if (trimmed.isEmpty() || trimmed.length > 80) continue
            val mdMatch = MD_HEADING_REGEX.matchEntire(trimmed)
            if (mdMatch != null) {
                headingIndices.add(i to mdMatch.groupValues[1].trim())
            } else if (EN_CHAPTER_HEADING_REGEX.matches(trimmed) || CJK_CHAPTER_HEADING_REGEX.matches(trimmed)) {
                headingIndices.add(i to trimmed)
            }
        }

        // 至少匹配 2 个章节标题（或首部附近 1 个标题）才按标题分章
        val useHeadings = headingIndices.size >= 2 || (headingIndices.size == 1 && headingIndices[0].first <= 5)
        if (useHeadings) {
            val result = mutableListOf<ParsedLocalChapter>()
            val firstIdx = headingIndices.first().first
            if (firstIdx > 0) {
                val introBlocks = linesToBlocks(lines.subList(0, firstIdx))
                if (introBlocks.sumOf { it.original.length } >= 40) {
                    result.add(ParsedLocalChapter(title = "序章", blocks = introBlocks))
                }
            }
            for (hPos in headingIndices.indices) {
                val (lineIdx, title) = headingIndices[hPos]
                val nextLineIdx = if (hPos + 1 < headingIndices.size) headingIndices[hPos + 1].first else lines.size
                val bodyLines = if (lineIdx + 1 < nextLineIdx) lines.subList(lineIdx + 1, nextLineIdx) else emptyList()
                val blocks = linesToBlocks(bodyLines)
                if (blocks.isNotEmpty()) {
                    result.add(ParsedLocalChapter(title = title, blocks = blocks))
                }
            }
            if (result.isNotEmpty()) return result
        }

        // 无明确章节标题时，按段落边界每 ~4500 字切分为一章，便于流式 AI 翻译与阅读定位
        val allBlocks = linesToBlocks(lines)
        if (allBlocks.isEmpty()) return emptyList()
        val totalChars = allBlocks.sumOf { it.original.length }
        if (totalChars <= FALLBACK_TXT_CHAPTER_CHARS + 1200) {
            return listOf(ParsedLocalChapter(title = fallbackTitle.ifBlank { "正文" }, blocks = allBlocks))
        }

        val chunked = mutableListOf<ParsedLocalChapter>()
        val cur = mutableListOf<ContentBlock.Text>()
        var curChars = 0
        for (blk in allBlocks) {
            if (cur.isNotEmpty() && curChars + blk.original.length > FALLBACK_TXT_CHAPTER_CHARS) {
                val idx = chunked.size + 1
                chunked.add(
                    ParsedLocalChapter(
                        title = "第 $idx 节",
                        blocks = cur.mapIndexed { i, b -> b.copy(index = i) },
                    ),
                )
                cur.clear()
                curChars = 0
            }
            cur.add(blk)
            curChars += blk.original.length
        }
        if (cur.isNotEmpty()) {
            val idx = chunked.size + 1
            chunked.add(
                ParsedLocalChapter(
                    title = "第 $idx 节",
                    blocks = cur.mapIndexed { i, b -> b.copy(index = i) },
                ),
            )
        }
        return chunked
    }

    internal fun detectLanguage(langHint: String, sampleText: String): BookLanguage {
        val hint = langHint.trim().lowercase(Locale.ROOT)
        if (hint.startsWith("ja") || hint.startsWith("jp")) return BookLanguage.JAPANESE
        if (hint.startsWith("en")) return BookLanguage.ENGLISH

        var kana = 0
        var latin = 0
        var cjk = 0
        for (ch in sampleText.take(3000)) {
            when {
                ch in '\u3040'..'\u30FF' || ch in '\u31F0'..'\u31FF' -> kana++
                ch in 'A'..'Z' || ch in 'a'..'z' -> latin++
                ch in '\u4E00'..'\u9FFF' -> cjk++
            }
        }
        if (kana >= 12) return BookLanguage.JAPANESE
        if (latin >= 40 && latin > cjk * 2) return BookLanguage.ENGLISH
        return BookLanguage.OTHER
    }

    private fun extractHtmlBlocks(root: Element, chapterTitle: String): List<ContentBlock.Text> {
        val blocks = mutableListOf<ContentBlock.Text>()
        val blockTags = setOf("p", "h1", "h2", "h3", "h4", "blockquote", "li", "pre", "hr")
        val candidates = root.select("h1, h2, h3, h4, p, blockquote, li, pre, hr, div")
        var skippedFirstDuplicateHeading = false

        for (el in candidates) {
            val tag = el.tagName().lowercase(Locale.ROOT)
            if (tag == "div") {
                // 只把不含子块级元素的叶子 div 视为段落，避免整页重复提取
                if (el.select("p, h1, h2, h3, h4, blockquote, li, pre, hr, div").size > 1) continue
            }
            if (tag == "hr") {
                if (blocks.isNotEmpty() && blocks.last().kind != TextKind.DIVIDER) {
                    blocks.add(ContentBlock.Text(index = blocks.size, original = "———", translation = "———", kind = TextKind.DIVIDER))
                }
                continue
            }
            // 若 p 位于 blockquote 或 li 内，避免外层容器再次重复提取
            if (tag == "blockquote" || tag == "li") {
                if (el.select("p, div").isNotEmpty()) continue
            }
            if (tag !in blockTags && tag != "div") continue

            // 将 <br> 转为换行以便后续拆分
            val text = extractElementTextWithBr(el)
            if (text.isBlank()) continue

            val isHeading = tag in setOf("h1", "h2", "h3", "h4")
            if (isHeading && !skippedFirstDuplicateHeading && text.equals(chapterTitle, ignoreCase = true) && blocks.isEmpty()) {
                skippedFirstDuplicateHeading = true
                continue
            }

            for (rawPart in text.split('\n')) {
                val clean = cleanLine(rawPart)
                if (clean.isEmpty()) continue
                val subParts = if (!isHeading && clean.length > 420) {
                    SiteRules.splitGluedParagraphs(clean)
                } else {
                    listOf(clean)
                }
                for (part in subParts) {
                    val kind = when {
                        isHeading -> TextKind.HEADING
                        isSceneDivider(part) -> TextKind.DIVIDER
                        else -> TextKind.BODY
                    }
                    blocks.add(
                        ContentBlock.Text(
                            index = blocks.size,
                            original = part,
                            translation = if (kind == TextKind.DIVIDER) part else null,
                            kind = kind,
                        ),
                    )
                }
            }
        }

        if (blocks.isEmpty()) {
            val fallback = root.text().trim()
            if (fallback.isNotEmpty()) {
                return linesToBlocks(fallback.split('\n'))
            }
        }
        return blocks
    }

    private fun extractElementTextWithBr(el: Element): String {
        if (el.selectFirst("br") == null) return el.text()
        val clone = el.clone()
        for (br in clone.select("br")) {
            br.after("\n")
            br.remove()
        }
        return clone.wholeText()
    }

    private fun linesToBlocks(lines: List<String>): List<ContentBlock.Text> {
        val result = mutableListOf<ContentBlock.Text>()
        for (rawLine in lines) {
            val clean = cleanLine(rawLine)
            if (clean.isEmpty()) continue
            val parts = if (clean.length > 480) SiteRules.splitGluedParagraphs(clean) else listOf(clean)
            for (part in parts) {
                val kind = if (isSceneDivider(part)) TextKind.DIVIDER else TextKind.BODY
                result.add(
                    ContentBlock.Text(
                        index = result.size,
                        original = part,
                        translation = if (kind == TextKind.DIVIDER) part else null,
                        kind = kind,
                    ),
                )
            }
        }
        return result
    }

    private fun isSceneDivider(text: String): Boolean =
        text.length in 3..32 && (SiteRules.sceneBreakRegex.matches(text) || SCENE_DIVIDER_REGEX.matches(text))

    private fun cleanLine(raw: String): String =
        raw.replace('\uFEFF', ' ').replace(MULTI_SPACE_REGEX, " ").trim()

    private fun tryStrictDecode(bytes: ByteArray, charset: Charset): String? = runCatching {
        val decoder = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        decoder.decode(ByteBuffer.wrap(bytes)).toString()
    }.getOrNull()

    private fun unzipSafely(bytes: ByteArray): Map<String, ByteArray> {
        val result = LinkedHashMap<String, ByteArray>()
        var totalBytes = 0
        var entryCount = 0
        val buf = ByteArray(8192)
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                entryCount++
                if (entryCount > MAX_ZIP_ENTRIES) {
                    throw IllegalArgumentException("EPUB 文件包含条目过多，已中止解析")
                }
                if (entry.isDirectory) {
                    zis.closeEntry()
                    continue
                }
                val normalizedName = normalizeZipPath(entry.name)
                if (normalizedName.isEmpty() || normalizedName.startsWith("..") || "/../" in normalizedName) {
                    zis.closeEntry()
                    continue
                }
                val out = ByteArrayOutputStream()
                var entrySize = 0
                while (true) {
                    val read = zis.read(buf)
                    if (read == -1) break
                    entrySize += read
                    totalBytes += read
                    if (entrySize > MAX_SINGLE_ZIP_ENTRY_BYTES || totalBytes > MAX_TOTAL_UNZIP_BYTES) {
                        throw IllegalArgumentException("EPUB 解压体积超出安全限制（80MB）")
                    }
                    out.write(buf, 0, read)
                }
                result[normalizedName] = out.toByteArray()
                zis.closeEntry()
            }
        }
        return result
    }

    private fun normalizeZipPath(raw: String): String {
        val parts = raw.replace('\\', '/').trimStart('/').split('/')
        val stack = ArrayDeque<String>()
        for (p in parts) {
            when {
                p.isEmpty() || p == "." -> Unit
                p == ".." -> if (stack.isNotEmpty()) stack.removeLast() else return ".."
                else -> stack.addLast(p)
            }
        }
        return stack.joinToString("/")
    }

    private fun resolveRelativePath(baseDir: String, href: String): String {
        val cleanHref = href.substringBefore('#').substringBefore('?').trim()
        val combined = if (baseDir.isEmpty() || cleanHref.startsWith("/")) {
            cleanHref
        } else {
            "$baseDir/$cleanHref"
        }
        return normalizeZipPath(combined)
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val name = c.getString(0)
                    if (!name.isNullOrBlank()) return name
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "本地导入书籍"
    }

    private fun stripFileExtension(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        return if (dot > 0) fileName.substring(0, dot).trim() else fileName.trim()
    }

    private fun readBoundedUriBytes(context: Context, uri: Uri): ByteArray? {
        val stream = context.contentResolver.openInputStream(uri) ?: return null
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0L
        stream.use { input ->
            while (true) {
                val read = input.read(buf)
                if (read == -1) break
                total += read
                if (total > MAX_IMPORT_BYTES) {
                    throw IllegalArgumentException("文件超过 80MB 上限，暂不支持导入")
                }
                out.write(buf, 0, read)
            }
        }
        return out.toByteArray()
    }
}
