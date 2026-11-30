package com.yiyue.reader.backend.exporter

import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import com.yiyue.reader.backend.db.YiYueDatabase
import com.yiyue.reader.backend.extractor.NovelExtractorService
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
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * 电子书打包导出器：
 * - TXT：UTF-8 BOM、中文排版、可选扉页主要角色译名表
 * - EPUB 3.0：标准规范 ZIP（mimetype STORED 首项、OPF/NCX/NAV 中文目录、可选扉页译名表、内嵌章节插画）
 */
class RealExportService(
    private val context: Context,
    private val db: YiYueDatabase,
    private val settingsRepo: SettingsRepository,
    private val extractorProvider: () -> NovelExtractorService,
) : ExportService {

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

        val chapters = indices.map { idx ->
            val meta = db.getChapterFetchMeta(bookId, idx)
            if (meta != null && !meta.fetched && meta.url.startsWith("http")) {
                runCatching { extractorProvider().fetchAndSaveChapter(bookId, idx, meta.url) }.getOrNull()
            } else {
                null
            } ?: db.loadChapterContent(bookId, idx)
                ?: ChapterContent(bookId, idx, "Chapter ${idx + 1}", null, "", emptyList(), emptyList(), idx > 0, false)
        }
        val glossary = if (options.includeGlossaryPage) db.listGlossary(bookId) else emptyList()

        return@withContext runCatching {
            when (options.format) {
                ExportFormat.TXT -> exportTxt(book, chapters, glossary, options, target)
                ExportFormat.EPUB -> exportEpub(book, chapters, glossary, options, target)
            }
            ExportResult(true, "已成功导出《${book.displayTitle}》（${chapters.size} 章 · ${options.format.label}）")
        }.getOrElse { err ->
            ExportResult(false, "导出失败：${err.message ?: "写入文件异常"}")
        }
    }

    private fun exportTxt(
        book: Book,
        chapters: List<ChapterContent>,
        glossary: List<GlossaryEntry>,
        options: ExportOptions,
        target: Uri,
    ) {
        val reading = settingsRepo.settings.value.reading
        val sb = StringBuilder()
        sb.append('\uFEFF')
        sb.appendLine(book.displayTitle)
        if (book.displayTitle != book.titleOriginal) sb.appendLine("原名：${book.titleOriginal}")
        sb.appendLine("作者：${book.author}")
        sb.appendLine()

        if (glossary.isNotEmpty()) {
            sb.appendLine("======== 本书主要角色与专有名词译名表 ========")
            glossary.forEach { g ->
                val note = if (g.note.isNotBlank()) "（${g.note}）" else ""
                sb.appendLine("· ${g.original}  →  ${g.translation}$note")
            }
            sb.appendLine()
        }

        for (ch in chapters) {
            sb.appendLine("【${ch.displayTitle}】")
            sb.appendLine()
            for (block in ch.blocks) {
                if (block !is ContentBlock.Text) continue
                if (block.kind == TextKind.DIVIDER) {
                    sb.appendLine("✦  ✦  ✦")
                    sb.appendLine()
                    continue
                }
                val formattedZh = block.translation?.let {
                    ChineseTypesetter.format(it, reading.indentFirstLine, reading.smartPunctuation, block.kind == TextKind.BODY)
                }
                when (options.content) {
                    ExportContent.TRANSLATED -> sb.appendLine(formattedZh ?: block.original)
                    ExportContent.ORIGINAL -> sb.appendLine(block.original)
                    ExportContent.BILINGUAL -> {
                        sb.appendLine(block.original)
                        if (!formattedZh.isNullOrBlank()) sb.appendLine(formattedZh)
                    }
                }
                sb.appendLine()
            }
            sb.appendLine()
        }

        context.contentResolver.openOutputStream(target)?.use { out ->
            out.write(sb.toString().toByteArray(Charsets.UTF_8))
        } ?: error("无法打开目标文件输出流")
    }

    private data class EmbeddedImage(val id: String, val href: String, val mediaType: String, val bytes: ByteArray)

    private fun exportEpub(
        book: Book,
        chapters: List<ChapterContent>,
        glossary: List<GlossaryEntry>,
        options: ExportOptions,
        target: Uri,
    ) {
        val reading = settingsRepo.settings.value.reading
        val uuid = "urn:uuid:${UUID.randomUUID()}"
        val imagesByUrl = linkedMapOf<String, EmbeddedImage>()

        if (options.includeImages) {
            chapters.forEach { ch ->
                ch.blocks.filterIsInstance<ContentBlock.Image>().forEach { img ->
                    if (img.url !in imagesByUrl && img.url.startsWith("http")) {
                        downloadImage(img.url, ch.url, imagesByUrl.size + 1)?.let { imagesByUrl[img.url] = it }
                    }
                }
            }
        }

        context.contentResolver.openOutputStream(target)?.use { rawOut ->
            ZipOutputStream(rawOut).use { zip ->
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
                    <?xml version="1.0" encoding="UTF-8"?>
                    <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                      <rootfiles>
                        <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                      </rootfiles>
                    </container>
                    """.trimIndent(),
                )

                // 3. 样式表
                val indentCss = if (reading.indentFirstLine) "2em" else "0"
                writeZipText(
                    zip,
                    "OEBPS/style.css",
                    """
                    body { font-family: serif; line-height: 1.8; margin: 5%; color: #222; }
                    h1, h2 { text-align: center; margin: 1.2em 0; }
                    p.zh { text-indent: $indentCss; margin: 0.6em 0; }
                    p.orig { color: #666; font-size: 0.9em; margin: 0.5em 0 0.2em; }
                    p.divider { text-align: center; color: #888; margin: 1.4em 0; letter-spacing: 0.3em; }
                    figure.illust { text-align: center; margin: 1.2em 0; }
                    figure.illust img { max-width: 100%; height: auto; border-radius: 4px; }
                    figcaption { font-size: 0.85em; color: #666; margin-top: 0.3em; }
                    table.glossary { width: 100%; border-collapse: collapse; margin-top: 1em; }
                    table.glossary th, table.glossary td { border: 1px solid #ccc; padding: 6px 8px; text-align: left; font-size: 0.92em; }
                    """.trimIndent(),
                )

                // 4. 内嵌图片
                imagesByUrl.values.forEach { img ->
                    zip.putNextEntry(ZipEntry("OEBPS/${img.href}"))
                    zip.write(img.bytes)
                    zip.closeEntry()
                }

                // 5. 可选扉页：本书主要角色与译名表
                val hasGlossaryPage = glossary.isNotEmpty()
                if (hasGlossaryPage) {
                    val rows = glossary.joinToString("\n") { g ->
                        "<tr><td>${xml(g.original)}</td><td>${xml(g.translation)}</td><td>${xml(g.category.label)}</td><td>${xml(g.note)}</td></tr>"
                    }
                    writeZipText(
                        zip,
                        "OEBPS/glossary.xhtml",
                        wrapXhtml(
                            "本书主要角色与译名对照表",
                            """
                            <h2>本书主要角色与译名对照表</h2>
                            <table class="glossary">
                              <thead><tr><th>原名</th><th>中文译名</th><th>分类</th><th>备注</th></tr></thead>
                              <tbody>$rows</tbody>
                            </table>
                            """.trimIndent(),
                        ),
                    )
                }

                // 6. 各章 XHTML
                val chapterEntries = mutableListOf<Triple<String, String, String>>() // id, href, title
                chapters.forEachIndexed { i, ch ->
                    val id = "chap_$i"
                    val href = "chapter_$i.xhtml"
                    val body = buildString {
                        appendLine("<h2>${xml(ch.displayTitle)}</h2>")
                        for (block in ch.blocks) {
                            when (block) {
                                is ContentBlock.Image -> {
                                    val emb = imagesByUrl[block.url]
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

                // 7. EPUB 3 nav.xhtml
                val navItems = buildString {
                    if (hasGlossaryPage) appendLine("""<li><a href="glossary.xhtml">主要角色与译名表</a></li>""")
                    chapterEntries.forEach { (_, href, title) ->
                        appendLine("""<li><a href="$href">${xml(title)}</a></li>""")
                    }
                }
                writeZipText(
                    zip,
                    "OEBPS/nav.xhtml",
                    """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="zh-CN">
                    <head><title>目录</title><link rel="stylesheet" type="text/css" href="style.css"/></head>
                    <body>
                      <nav epub:type="toc" id="toc">
                        <h2>目录</h2>
                        <ol>$navItems</ol>
                      </nav>
                    </body>
                    </html>
                    """.trimIndent(),
                )

                // 8. EPUB 2 toc.ncx 兼容
                val navPoints = buildString {
                    var order = 1
                    if (hasGlossaryPage) {
                        appendLine("""<navPoint id="nav_glossary" playOrder="${order++}"><navLabel><text>主要角色与译名表</text></navLabel><content src="glossary.xhtml"/></navPoint>""")
                    }
                    chapterEntries.forEach { (id, href, title) ->
                        appendLine("""<navPoint id="nav_$id" playOrder="${order++}"><navLabel><text>${xml(title)}</text></navLabel><content src="$href"/></navPoint>""")
                    }
                }
                writeZipText(
                    zip,
                    "OEBPS/toc.ncx",
                    """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
                      <head><meta name="dtb:uid" content="$uuid"/></head>
                      <docTitle><text>${xml(book.displayTitle)}</text></docTitle>
                      <navMap>$navPoints</navMap>
                    </ncx>
                    """.trimIndent(),
                )

                // 9. OEBPS/content.opf
                val manifestImages = imagesByUrl.values.joinToString("\n") { img ->
                    """<item id="${img.id}" href="${img.href}" media-type="${img.mediaType}"/>"""
                }
                val manifestChapters = chapterEntries.joinToString("\n") { (id, href, _) ->
                    """<item id="$id" href="$href" media-type="application/xhtml+xml"/>"""
                }
                val spineItems = buildString {
                    if (hasGlossaryPage) appendLine("""<itemref idref="glossary"/>""")
                    chapterEntries.forEach { (id, _, _) -> appendLine("""<itemref idref="$id"/>""") }
                }
                writeZipText(
                    zip,
                    "OEBPS/content.opf",
                    """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="BookId">
                      <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                        <dc:identifier id="BookId">$uuid</dc:identifier>
                        <dc:title>${xml(book.displayTitle)}</dc:title>
                        <dc:creator>${xml(book.author)}</dc:creator>
                        <dc:language>zh-CN</dc:language>
                      </metadata>
                      <manifest>
                        <item id="style" href="style.css" media-type="text/css"/>
                        <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                        <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                        ${if (hasGlossaryPage) """<item id="glossary" href="glossary.xhtml" media-type="application/xhtml+xml"/>""" else ""}
                        $manifestImages
                        $manifestChapters
                      </manifest>
                      <spine toc="ncx">
                        $spineItems
                      </spine>
                    </package>
                    """.trimIndent(),
                )
            }
        } ?: error("无法打开目标文件输出流")
    }

    private fun downloadImage(url: String, chapterUrl: String, seq: Int): EmbeddedImage? {
        return runCatching {
            val host = runCatching { Uri.parse(url).host.orEmpty().lowercase() }.getOrDefault("")
            val referer = when {
                host.endsWith("pximg.net") || host.endsWith("pixiv.net") -> "https://www.pixiv.net/"
                chapterUrl.startsWith("http") -> chapterUrl
                else -> runCatching {
                    val u = Uri.parse(url)
                    "${u.scheme ?: "https"}://${u.host}/"
                }.getOrDefault(url)
            }
            val cookie = runCatching {
                val cm = CookieManager.getInstance()
                cm.getCookie(url) ?: cm.getCookie(referer)
            }.getOrNull()
            val req = Request.Builder()
                .url(url)
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
                )
                .header("Referer", referer)
                .apply { if (!cookie.isNullOrBlank()) header("Cookie", cookie) }
                .get()
                .build()
            imgClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val ct = resp.header("Content-Type")?.lowercase().orEmpty()
                if (!ct.startsWith("image/") || ct.contains("svg")) return@use null
                val bytes = resp.body?.bytes() ?: return@use null
                if (bytes.isEmpty() || bytes.size > 5 * 1024 * 1024) return@use null
                val (ext, mime) = when {
                    ct.contains("png") -> "png" to "image/png"
                    ct.contains("webp") -> "webp" to "image/webp"
                    ct.contains("gif") -> "gif" to "image/gif"
                    else -> "jpg" to "image/jpeg"
                }
                EmbeddedImage("img_$seq", "images/img_$seq.$ext", mime, bytes)
            }
        }.getOrNull()
    }

    private fun writeZipText(zip: ZipOutputStream, entryName: String, text: String) {
        zip.putNextEntry(ZipEntry(entryName))
        zip.write(text.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }

    private fun wrapXhtml(title: String, bodyHtml: String): String = """
        <?xml version="1.0" encoding="UTF-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml" xml:lang="zh-CN">
        <head>
          <meta charset="UTF-8"/>
          <title>${xml(title)}</title>
          <link rel="stylesheet" type="text/css" href="style.css"/>
        </head>
        <body>
        $bodyHtml
        </body>
        </html>
    """.trimIndent()

    private fun xml(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")
}
