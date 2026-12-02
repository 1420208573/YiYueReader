package com.yiyue.reader.backend.exporter

import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import com.yiyue.reader.backend.db.YiYueDatabase
import com.yiyue.reader.backend.extractor.NovelExtractorService
import com.yiyue.reader.backend.extractor.SiteRules
import com.yiyue.reader.domain.contract.ExportService
import com.yiyue.reader.domain.contract.SettingsRepository
import com.yiyue.reader.domain.model.Book
import com.yiyue.reader.domain.model.ChapterContent
import com.yiyue.reader.domain.model.ContentBlock
import com.yiyue.reader.domain.model.ExportContent
import com.yiyue.reader.domain.model.ExportFormat
import com.yiyue.reader.domain.model.ExportOptions
import com.yiyue.reader.domain.model.ExportResult
import com.yiyue.reader.domain.model.GlossaryEntry
import com.yiyue.reader.domain.model.TextKind
import com.yiyue.reader.ui.theme.ChineseTypesetter
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody

/**
 * 电子书打包导出器：
 * - TXT：UTF-8 BOM、中文排版、可选扉页主要角色译名表、全链路流式写入（恒定低内存）
 * - EPUB 3.0：标准规范 ZIP（mimetype STORED 首项、逐章流式 XHTML、逐图即下即写并释放字节、
 *   dcterms:modified UTC 时间戳、DOCTYPE 声明、XML 非法字符剥离、OPF/NCX/NAV 中文目录）
 */
class RealExportService(
    private val context: Context,
    private val db: YiYueDatabase,
    private val settingsRepo: SettingsRepository,
    private val extractorProvider: () -> NovelExtractorService,
) : ExportService {

    private companion object {
        private const val DEFAULT_MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        private const val MAX_IMAGE_BYTES = 5 * 1024 * 1024
        private val SECOND_LEVEL_PUBLIC_SUFFIXES = setOf(
            "co.jp", "ne.jp", "or.jp", "ac.jp", "go.jp",
            "co.uk", "org.uk", "ac.uk",
            "com.cn", "net.cn", "org.cn", "gov.cn",
            "com.tw", "org.tw", "com.hk", "com.au", "co.kr", "com.br",
        )
    }

    private val imgClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    override suspend fun export(
        bookId: String,
        options: ExportOptions,
        target: Uri,
    ): ExportResult = withContext(Dispatchers.IO) {
        val book = db.getBook(bookId) ?: return@withContext ExportResult(false, "未找到该书籍")
        val indices = options.chapterIndices ?: (0 until book.totalChapters).toList()
        if (indices.isEmpty()) return@withContext ExportResult(false, "没有可导出的章节")

        val glossary = if (options.includeGlossaryPage) db.listGlossary(bookId) else emptyList()

        return@withContext runCatching {
            when (options.format) {
                ExportFormat.TXT -> exportTxt(book, indices, glossary, options, target)
                ExportFormat.EPUB -> exportEpub(book, indices, glossary, options, target)
            }
            ExportResult(true, "已成功导出《${book.displayTitle}》（${indices.size} 章 · ${options.format.label}）")
        }.getOrElse { err ->
            if (err is CancellationException) throw err
            ExportResult(false, "导出失败：${err.message ?: "写入文件异常"}")
        }
    }

    /**
     * 按需单章加载：每次仅将当前章节载入内存，写入完成后即可被 GC 回收，彻底消除大书导出 OOM。
     */
    private suspend fun loadChapterForExport(bookId: String, idx: Int): ChapterContent {
        val meta = db.getChapterFetchMeta(bookId, idx)
        return if (meta != null && !meta.fetched && isHttpUrl(meta.url)) {
            runCatching { extractorProvider().fetchAndSaveChapter(bookId, idx, meta.url) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull()
        } else {
            null
        } ?: db.loadChapterContent(bookId, idx)
            ?: ChapterContent(bookId, idx, "Chapter ${idx + 1}", null, "", emptyList(), emptyList(), idx > 0, false)
    }

    private suspend fun exportTxt(
        book: Book,
        indices: List<Int>,
        glossary: List<GlossaryEntry>,
        options: ExportOptions,
        target: Uri,
    ) {
        val reading = settingsRepo.settings.value.reading
        context.contentResolver.openOutputStream(target)?.bufferedWriter(Charsets.UTF_8)?.use { writer ->
            writer.write("\uFEFF")
            writer.write(book.displayTitle)
            writer.write("\n")
            if (book.displayTitle != book.titleOriginal) {
                writer.write("原名：")
                writer.write(book.titleOriginal)
                writer.write("\n")
            }
            writer.write("作者：")
            writer.write(book.author)
            writer.write("\n\n")

            if (glossary.isNotEmpty()) {
                writer.write("======== 本书主要角色与专有名词译名表 ========\n")
                glossary.forEach { g ->
                    val note = if (g.note.isNotBlank()) "（${g.note}）" else ""
                    writer.write("· ${g.original}  →  ${g.translation}$note\n")
                }
                writer.write("\n")
            }

            for (idx in indices) {
                val ch = loadChapterForExport(book.id, idx)
                writer.write("【")
                writer.write(ch.displayTitle)
                writer.write("】\n\n")
                for (block in ch.blocks) {
                    if (block !is ContentBlock.Text) continue
                    if (block.kind == TextKind.DIVIDER) {
                        writer.write("✦  ✦  ✦\n\n")
                        continue
                    }
                    val formattedZh = block.translation?.let {
                        ChineseTypesetter.format(it, reading.indentFirstLine, reading.smartPunctuation, block.kind == TextKind.BODY)
                    }
                    when (options.content) {
                        ExportContent.TRANSLATED -> {
                            writer.write(formattedZh ?: block.original)
                            writer.write("\n")
                        }
                        ExportContent.ORIGINAL -> {
                            writer.write(block.original)
                            writer.write("\n")
                        }
                        ExportContent.BILINGUAL -> {
                            writer.write(block.original)
                            writer.write("\n")
                            if (!formattedZh.isNullOrBlank()) {
                                writer.write(formattedZh)
                                writer.write("\n")
                            }
                        }
                    }
                    writer.write("\n")
                }
                writer.write("\n")
            }
            writer.flush()
        } ?: error("无法打开目标文件输出流")
    }

    private data class EmbeddedImageRef(val id: String, val href: String, val mediaType: String)

    private suspend fun exportEpub(
        book: Book,
        indices: List<Int>,
        glossary: List<GlossaryEntry>,
        options: ExportOptions,
        target: Uri,
    ) {
        val reading = settingsRepo.settings.value.reading
        val uuid = "urn:uuid:${UUID.randomUUID()}"

        context.contentResolver.openOutputStream(target)?.use { rawOut ->
            ZipOutputStream(rawOut.buffered()).use { zip ->
                // 1. 必须是第一个且未压缩的 mimetype 项
                val mimeBytes = "application/epub+zip".toByteArray(Charsets.US_ASCII)
                val crc = CRC32().apply { update(mimeBytes) }.value
                zip.putNextEntry(
                    ZipEntry("mimetype").apply {
                        method = ZipEntry.STORED
                        size = mimeBytes.size.toLong()
                        compressedSize = mimeBytes.size.toLong()
                        this.crc = crc
                    },
                )
                zip.write(mimeBytes)
                zip.closeEntry()

                // 2. META-INF/container.xml
                writeZipText(
                    zip,
                    "META-INF/container.xml",
                    """
                    |<?xml version="1.0" encoding="UTF-8"?>
                    |<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                    |  <rootfiles>
                    |    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                    |  </rootfiles>
                    |</container>
                    """.trimMargin(),
                )

                // 3. 样式表
                val indentCss = if (reading.indentFirstLine) "2em" else "0"
                writeZipText(
                    zip,
                    "OEBPS/style.css",
                    """
                    |body { font-family: serif; line-height: 1.8; margin: 5%; color: #222; }
                    |h1, h2 { text-align: center; margin: 1.2em 0; }
                    |p.zh { text-indent: $indentCss; margin: 0.6em 0; }
                    |p.orig { color: #666; font-size: 0.9em; margin: 0.5em 0 0.2em; }
                    |p.divider { text-align: center; color: #888; margin: 1.4em 0; letter-spacing: 0.3em; }
                    |figure.illust { text-align: center; margin: 1.2em 0; }
                    |figure.illust img { max-width: 100%; height: auto; border-radius: 4px; }
                    |figcaption { font-size: 0.85em; color: #666; margin-top: 0.3em; }
                    |table.glossary { width: 100%; border-collapse: collapse; margin-top: 1em; }
                    |table.glossary th, table.glossary td { border: 1px solid #ccc; padding: 6px 8px; text-align: left; font-size: 0.92em; }
                    """.trimMargin(),
                )

                // 4. 可选扉页：本书主要角色与译名表
                val hasGlossaryPage = glossary.isNotEmpty()
                if (hasGlossaryPage) {
                    val glossaryBody = buildString {
                        appendLine("<h2>本书主要角色与译名对照表</h2>")
                        appendLine("""<table class="glossary">""")
                        appendLine("  <thead><tr><th>原名</th><th>中文译名</th><th>分类</th><th>备注</th></tr></thead>")
                        appendLine("  <tbody>")
                        glossary.forEach { g ->
                            appendLine("    <tr><td>${xml(g.original)}</td><td>${xml(g.translation)}</td><td>${xml(g.category.label)}</td><td>${xml(g.note)}</td></tr>")
                        }
                        appendLine("  </tbody>")
                        appendLine("</table>")
                    }
                    writeZipText(
                        zip,
                        "OEBPS/glossary.xhtml",
                        wrapXhtml("本书主要角色与译名对照表", glossaryBody),
                    )
                }

                // 5. 逐章流式处理：单章按需加载 -> 逐图下完即写 ZIP 立刻释放字节 -> 写章节 XHTML 后释放整章
                val imageRefsByUrl = linkedMapOf<String, EmbeddedImageRef>()
                val failedImageUrls = hashSetOf<String>()
                val chapterEntries = mutableListOf<Triple<String, String, String>>() // id, href, title

                indices.forEachIndexed { i, idx ->
                    val ch = loadChapterForExport(book.id, idx)

                    if (options.includeImages) {
                        for (block in ch.blocks) {
                            if (block !is ContentBlock.Image) continue
                            if (block.url in imageRefsByUrl || block.url in failedImageUrls) continue
                            if (!isHttpUrl(block.url)) continue
                            val downloaded = downloadImage(block.url, ch.url, imageRefsByUrl.size + 1)
                            if (downloaded != null) {
                                val (ref, bytes) = downloaded
                                zip.putNextEntry(ZipEntry("OEBPS/${ref.href}"))
                                zip.write(bytes)
                                zip.closeEntry()
                                imageRefsByUrl[block.url] = ref
                            } else {
                                failedImageUrls.add(block.url)
                            }
                        }
                    }

                    val id = "chap_$i"
                    val href = "chapter_$i.xhtml"
                    val body = buildString {
                        appendLine("<h2>${xml(ch.displayTitle)}</h2>")
                        for (block in ch.blocks) {
                            when (block) {
                                is ContentBlock.Image -> {
                                    val emb = if (options.includeImages) imageRefsByUrl[block.url] else null
                                    if (emb != null) {
                                        appendLine("""<figure class="illust"><img src="${emb.href}" alt="${xml(block.caption ?: "插画")}"/>""")
                                        if (!block.caption.isNullOrBlank()) {
                                            appendLine("<figcaption>${xml(block.caption)}</figcaption>")
                                        }
                                        appendLine("</figure>")
                                    }
                                }
                                is ContentBlock.Text -> {
                                    if (block.kind == TextKind.DIVIDER) {
                                        appendLine("""<p class="divider">✦ ✦ ✦</p>""")
                                    } else {
                                        val zh = block.translation?.let {
                                            if (reading.smartPunctuation) ChineseTypesetter.beautifyPunctuation(it) else it
                                        }
                                        when (options.content) {
                                            ExportContent.TRANSLATED -> appendLine("""<p class="zh">${xml(zh ?: block.original)}</p>""")
                                            ExportContent.ORIGINAL -> appendLine("""<p class="orig">${xml(block.original)}</p>""")
                                            ExportContent.BILINGUAL -> {
                                                appendLine("""<p class="orig">${xml(block.original)}</p>""")
                                                if (!zh.isNullOrBlank()) appendLine("""<p class="zh">${xml(zh)}</p>""")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    writeZipText(zip, "OEBPS/$href", wrapXhtml(ch.displayTitle, body))
                    chapterEntries.add(Triple(id, href, ch.displayTitle))
                }

                // 6. EPUB 3 nav.xhtml
                val navXhtml = buildString {
                    appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
                    appendLine("<!DOCTYPE html>")
                    appendLine("""<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="zh-CN">""")
                    appendLine("""<head><meta charset="UTF-8"/><title>目录</title><link rel="stylesheet" type="text/css" href="style.css"/></head>""")
                    appendLine("<body>")
                    appendLine("""  <nav epub:type="toc" id="toc">""")
                    appendLine("    <h2>目录</h2>")
                    appendLine("    <ol>")
                    if (hasGlossaryPage) {
                        appendLine("""      <li><a href="glossary.xhtml">主要角色与译名表</a></li>""")
                    }
                    chapterEntries.forEach { (_, href, title) ->
                        appendLine("""      <li><a href="$href">${xml(title)}</a></li>""")
                    }
                    appendLine("    </ol>")
                    appendLine("  </nav>")
                    appendLine("</body>")
                    appendLine("</html>")
                }
                writeZipText(zip, "OEBPS/nav.xhtml", navXhtml)

                // 7. EPUB 2 toc.ncx 兼容
                val tocNcx = buildString {
                    appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
                    appendLine("""<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">""")
                    appendLine("""  <head><meta name="dtb:uid" content="$uuid"/></head>""")
                    appendLine("""  <docTitle><text>${xml(book.displayTitle)}</text></docTitle>""")
                    appendLine("  <navMap>")
                    var order = 1
                    if (hasGlossaryPage) {
                        appendLine("""    <navPoint id="nav_glossary" playOrder="${order++}"><navLabel><text>主要角色与译名表</text></navLabel><content src="glossary.xhtml"/></navPoint>""")
                    }
                    chapterEntries.forEach { (id, href, title) ->
                        appendLine("""    <navPoint id="nav_$id" playOrder="${order++}"><navLabel><text>${xml(title)}</text></navLabel><content src="$href"/></navPoint>""")
                    }
                    appendLine("  </navMap>")
                    appendLine("</ncx>")
                }
                writeZipText(zip, "OEBPS/toc.ncx", tocNcx)

                // 8. OEBPS/content.opf
                val modifiedUtc = formatUtcTimestamp()
                val contentOpf = buildString {
                    appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
                    appendLine("""<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="BookId">""")
                    appendLine("""  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">""")
                    appendLine("""    <dc:identifier id="BookId">$uuid</dc:identifier>""")
                    appendLine("""    <dc:title>${xml(book.displayTitle)}</dc:title>""")
                    appendLine("""    <dc:creator>${xml(book.author)}</dc:creator>""")
                    appendLine("""    <dc:language>zh-CN</dc:language>""")
                    appendLine("""    <meta property="dcterms:modified">$modifiedUtc</meta>""")
                    appendLine("  </metadata>")
                    appendLine("  <manifest>")
                    appendLine("""    <item id="style" href="style.css" media-type="text/css"/>""")
                    appendLine("""    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>""")
                    appendLine("""    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>""")
                    if (hasGlossaryPage) {
                        appendLine("""    <item id="glossary" href="glossary.xhtml" media-type="application/xhtml+xml"/>""")
                    }
                    imageRefsByUrl.values.forEach { img ->
                        appendLine("""    <item id="${img.id}" href="${img.href}" media-type="${img.mediaType}"/>""")
                    }
                    chapterEntries.forEach { (id, href, _) ->
                        appendLine("""    <item id="$id" href="$href" media-type="application/xhtml+xml"/>""")
                    }
                    appendLine("  </manifest>")
                    appendLine("""  <spine toc="ncx">""")
                    if (hasGlossaryPage) {
                        appendLine("""    <itemref idref="glossary"/>""")
                    }
                    chapterEntries.forEach { (id, _, _) ->
                        appendLine("""    <itemref idref="$id"/>""")
                    }
                    appendLine("  </spine>")
                    appendLine("</package>")
                }
                writeZipText(zip, "OEBPS/content.opf", contentOpf)
            }
        } ?: error("无法打开目标文件输出流")
    }

    private fun downloadImage(
        imgUrl: String,
        chapterUrl: String,
        seq: Int,
    ): Pair<EmbeddedImageRef, ByteArray>? {
        return runCatching {
            val host = runCatching { Uri.parse(imgUrl).host.orEmpty().lowercase(Locale.US) }.getOrDefault("")
            val referer = when {
                host == "pximg.net" || host.endsWith(".pximg.net") ||
                    host == "pixiv.net" || host.endsWith(".pixiv.net") -> "https://www.pixiv.net/"
                isHttpUrl(chapterUrl) -> chapterUrl
                else -> runCatching {
                    val u = Uri.parse(imgUrl)
                    "${u.scheme ?: "https"}://${u.host}/"
                }.getOrDefault(imgUrl)
            }
            val cookie = runCatching {
                val cm = CookieManager.getInstance()
                cm.getCookie(imgUrl)?.takeIf { it.isNotBlank() }
                    ?: if (isSameRootDomain(imgUrl, referer)) {
                        cm.getCookie(referer)?.takeIf { it.isNotBlank() }
                    } else {
                        null
                    }
            }.getOrNull()
            val effectiveUa = SiteRules.runtimeWebViewUa?.takeIf { it.isNotBlank() } ?: DEFAULT_MOBILE_UA
            val req = Request.Builder()
                .url(imgUrl)
                .header("User-Agent", effectiveUa)
                .header("Referer", referer)
                .apply { if (!cookie.isNullOrBlank()) header("Cookie", cookie) }
                .get()
                .build()
            imgClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val ct = resp.header("Content-Type")?.lowercase(Locale.US).orEmpty()
                if (!ct.startsWith("image/") || ct.contains("svg")) return@use null
                val body = resp.body ?: return@use null
                val bytes = readBoundedBytes(body, MAX_IMAGE_BYTES) ?: return@use null
                val (ext, mime) = when {
                    ct.contains("png") -> "png" to "image/png"
                    ct.contains("webp") -> "webp" to "image/webp"
                    ct.contains("gif") -> "gif" to "image/gif"
                    else -> "jpg" to "image/jpeg"
                }
                EmbeddedImageRef("img_$seq", "images/img_$seq.$ext", mime) to bytes
            }
        }.getOrNull()
    }

    private fun readBoundedBytes(body: ResponseBody, maxBytes: Int): ByteArray? {
        val declaredLen = body.contentLength()
        if (declaredLen > maxBytes) return null
        val out = ByteArrayOutputStream(
            if (declaredLen in 1L..maxBytes.toLong()) declaredLen.toInt() else 16 * 1024,
        )
        val buf = ByteArray(8192)
        var total = 0
        body.byteStream().use { input ->
            while (true) {
                val read = input.read(buf)
                if (read == -1) break
                total += read
                if (total > maxBytes) return null
                out.write(buf, 0, read)
            }
        }
        return if (total == 0) null else out.toByteArray()
    }

    private fun isHttpUrl(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

    private fun isSameRootDomain(urlA: String, urlB: String): Boolean {
        val hostA = runCatching { Uri.parse(urlA).host.orEmpty().lowercase(Locale.US).trimEnd('.') }.getOrDefault("")
        val hostB = runCatching { Uri.parse(urlB).host.orEmpty().lowercase(Locale.US).trimEnd('.') }.getOrDefault("")
        if (hostA.isBlank() || hostB.isBlank()) return false
        if (hostA == hostB) return true
        if (isIpAddress(hostA) || isIpAddress(hostB)) return false
        val rootA = extractRootDomain(hostA) ?: return false
        val rootB = extractRootDomain(hostB) ?: return false
        return rootA == rootB
    }

    private fun isIpAddress(host: String): Boolean {
        if (':' in host) return true
        val parts = host.split('.')
        return parts.size == 4 && parts.all { part -> part.isNotEmpty() && part.all { it.isDigit() } }
    }

    private fun extractRootDomain(host: String): String? {
        val parts = host.split('.').filter { it.isNotEmpty() }
        if (parts.size < 2) return null
        val lastTwo = "${parts[parts.size - 2]}.${parts[parts.size - 1]}"
        return if (parts.size >= 3 && lastTwo in SECOND_LEVEL_PUBLIC_SUFFIXES) {
            "${parts[parts.size - 3]}.$lastTwo"
        } else {
            lastTwo
        }
    }

    private fun formatUtcTimestamp(): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.format(Date())
    }

    private fun writeZipText(zip: ZipOutputStream, entryName: String, text: String) {
        zip.putNextEntry(ZipEntry(entryName))
        zip.write(text.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }

    private fun wrapXhtml(title: String, bodyHtml: String): String = buildString(bodyHtml.length + 256) {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        append("<!DOCTYPE html>\n")
        append("<html xmlns=\"http://www.w3.org/1999/xhtml\" xml:lang=\"zh-CN\">\n")
        append("<head>\n")
        append("  <meta charset=\"UTF-8\"/>\n")
        append("  <title>").append(xml(title)).append("</title>\n")
        append("  <link rel=\"stylesheet\" type=\"text/css\" href=\"style.css\"/>\n")
        append("</head>\n")
        append("<body>\n")
        append(bodyHtml)
        if (!bodyHtml.endsWith("\n")) append('\n')
        append("</body>\n")
        append("</html>\n")
    }

    /**
     * 先剥离 XML 1.0 非法控制字符（保留 \t 0x09、\n 0x0A、\r 0x0D，
     * 剔除 0x00..0x08、0x0B..0x0C、0x0E..0x1F、0x7F、0xFFFE、0xFFFF 及孤立代理项），
     * 再转义 & < > " '。
     */
    private fun xml(s: String): String = buildString(s.length) {
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            val code = ch.code
            val isIllegal = code <= 0x08 ||
                code == 0x0B ||
                code == 0x0C ||
                code in 0x0E..0x1F ||
                code == 0x7F ||
                code == 0xFFFE ||
                code == 0xFFFF
            if (isIllegal) {
                i++
                continue
            }
            if (Character.isHighSurrogate(ch)) {
                if (i + 1 < s.length && Character.isLowSurrogate(s[i + 1])) {
                    append(ch)
                    append(s[i + 1])
                    i += 2
                } else {
                    i++
                }
                continue
            }
            if (Character.isLowSurrogate(ch)) {
                i++
                continue
            }
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
            i++
        }
    }
}
