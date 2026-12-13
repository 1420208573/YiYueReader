package com.yiyue.reader.backend.importer

import com.yiyue.reader.backend.db.YiYueDatabase
import com.yiyue.reader.backend.net.SharedHttpClient
import com.yiyue.reader.domain.model.BookLanguage
import com.yiyue.reader.domain.model.TextKind
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 本地 EPUB / TXT 导入解析、全书搜索摘录工具与公共主域提取工具单测。
 */
class LocalBookImporterTest {

    @Test
    fun parseEpubBytes_extractsMetadataTocSpineAndRejectsPathTraversal() {
        val epubBytes = buildSampleEpub(
            entries = linkedMapOf(
                "mimetype" to "application/epub+zip",
                "META-INF/container.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                      <rootfiles>
                        <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                      </rootfiles>
                    </container>
                """.trimIndent(),
                "OEBPS/content.opf" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                      <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                        <dc:title>Clockwork Archive</dc:title>
                        <dc:creator>Ada Vance</dc:creator>
                        <dc:language>en</dc:language>
                      </metadata>
                      <manifest>
                        <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                        <item id="c1" href="text/ch1.xhtml" media-type="application/xhtml+xml"/>
                        <item id="c2" href="text/ch2.xhtml" media-type="application/xhtml+xml"/>
                      </manifest>
                      <spine>
                        <itemref idref="c1"/>
                        <itemref idref="c2"/>
                      </spine>
                    </package>
                """.trimIndent(),
                "OEBPS/nav.xhtml" to """
                    <html xmlns="http://www.w3.org/1999/xhtml">
                      <body>
                        <nav>
                          <ol>
                            <li><a href="text/ch1.xhtml#top">Chapter 1: Brass Dawn</a></li>
                            <li><a href="text/ch2.xhtml">Chapter 2: Iron Echo</a></li>
                          </ol>
                        </nav>
                      </body>
                    </html>
                """.trimIndent(),
                "OEBPS/text/ch1.xhtml" to """
                    <html xmlns="http://www.w3.org/1999/xhtml">
                      <body>
                        <h1>Chapter 1: Brass Dawn</h1>
                        <p>The lantern flickered above the harbor stones as rain drifted across the dock.</p>
                        <hr/>
                        <p>Mira adjusted her brass compass and stepped into the fog.</p>
                      </body>
                    </html>
                """.trimIndent(),
                "OEBPS/text/ch2.xhtml" to """
                    <html xmlns="http://www.w3.org/1999/xhtml">
                      <body>
                        <h2>Chapter 2: Iron Echo</h2>
                        <p>Beneath the clocktower, gears turned in relentless silence.</p>
                      </body>
                    </html>
                """.trimIndent(),
                "../../evil.txt" to "should be ignored safely",
            ),
        )

        val parsed = LocalBookImporter.parseEpubBytes(epubBytes, fallbackTitle = "fallback")
        assertEquals("epub", parsed.format)
        assertEquals("Clockwork Archive", parsed.title)
        assertEquals("Ada Vance", parsed.author)
        assertEquals(BookLanguage.ENGLISH, parsed.language)
        assertEquals(2, parsed.chapters.size)

        assertEquals("Chapter 1: Brass Dawn", parsed.chapters[0].title)
        assertEquals(3, parsed.chapters[0].blocks.size)
        assertEquals(TextKind.BODY, parsed.chapters[0].blocks[0].kind)
        assertEquals(TextKind.DIVIDER, parsed.chapters[0].blocks[1].kind)
        assertEquals("Mira adjusted her brass compass and stepped into the fog.", parsed.chapters[0].blocks[2].original)

        assertEquals("Chapter 2: Iron Echo", parsed.chapters[1].title)
        assertEquals(1, parsed.chapters[1].blocks.size)
    }

    @Test
    fun parseTxtBytes_splitsEnglishChaptersAndHandlesUtf8Bom() {
        val raw = """
            Prologue
            Long before the city rose, the desert remembered every storm.

            Chapter 1: The First Spark
            Rain hammered against the arched windows of the observatory.
            ***
            Alden opened the rusted ledger and began to read.

            Chapter 2 - Shadows Below
            Footsteps echoed down the spiral staircase into the dark vault.
        """.trimIndent()
        val withBom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + raw.toByteArray(Charsets.UTF_8)

        val parsed = LocalBookImporter.parseTxtBytes(withBom, fallbackTitle = "Desert Ledger")
        assertEquals("txt", parsed.format)
        assertEquals("Desert Ledger", parsed.title)
        assertEquals(BookLanguage.ENGLISH, parsed.language)
        assertEquals(3, parsed.chapters.size)
        assertEquals("Prologue", parsed.chapters[0].title)
        assertEquals("Chapter 1: The First Spark", parsed.chapters[1].title)
        assertEquals(TextKind.DIVIDER, parsed.chapters[1].blocks[1].kind)
        assertEquals("Chapter 2 - Shadows Below", parsed.chapters[2].title)
    }

    @Test
    fun parseTxtBytes_detectsShiftJisJapaneseAndGb18030ChineseEncodings() {
        val jaText = """
            プロローグ
            静かな夜空の下で、古びた時計塔の鐘がゆっくりと鳴り響いた。

            第1話 異世界の朝
            目を覚ますと、見たことのない石造りの天井が視界いっぱいに広がっていた。

            第2話 迷宮への扉
            剣を握りしめた少年は、霧の立ち込める森の奥へと踏み出した。
        """.trimIndent()
        val sjisBytes = jaText.toByteArray(Charset.forName("Shift_JIS"))
        val parsedJa = LocalBookImporter.parseTxtBytes(sjisBytes, fallbackTitle = "異世界手記")
        assertEquals(BookLanguage.JAPANESE, parsedJa.language)
        assertEquals(3, parsedJa.chapters.size)
        assertEquals("第1話 異世界の朝", parsedJa.chapters[1].title)

        val zhText = """
            第一章 启程
            暮色降临，驿站外的长灯逐一亮起。

            第二章 归途
            穿过古老的石桥，远方的山峦在雾霭中若隐若现。
        """.trimIndent()
        val gbBytes = zhText.toByteArray(Charset.forName("GB18030"))
        val parsedZh = LocalBookImporter.parseTxtBytes(gbBytes, fallbackTitle = "山海行纪")
        assertEquals(2, parsedZh.chapters.size)
        assertEquals("第一章 启程", parsedZh.chapters[0].title)
        assertEquals("第二章 归途", parsedZh.chapters[1].title)
    }

    @Test
    fun splitTxtIntoChapters_chunksLongHeadinglessDocumentCleanly() {
        val paragraph = "The ancient observatory stood silently above the cliffs while stars drifted across the horizon. ".repeat(6)
        val longText = (1..30).joinToString("\n\n") { "Paragraph $it: $paragraph" }
        val chapters = LocalBookImporter.splitTxtIntoChapters(longText, fallbackTitle = "Starlight")
        assertTrue("Expected multi-chunk split for long text, got ${chapters.size}", chapters.size >= 3)
        assertEquals("第 1 节", chapters.first().title)
        assertEquals(30, chapters.sumOf { it.blocks.size })
    }

    @Test
    fun sharedHttpClient_extractRootDomainHandlesPublicSuffixesAndIps() {
        assertEquals("royalroad.com", SharedHttpClient.extractRootDomain("WWW.ROYALROAD.COM."))
        assertEquals("syosetu.co.jp", SharedHttpClient.extractRootDomain("ncode.syosetu.co.jp"))
        assertEquals("bbc.co.uk", SharedHttpClient.extractRootDomain("news.bbc.co.uk"))
        assertEquals("192.168.1.25", SharedHttpClient.extractRootDomain("192.168.1.25"))
        assertTrue(SharedHttpClient.isSameRootDomain("https://a.syosetu.co.jp/x", "https://b.syosetu.co.jp/y"))
        assertFalse(SharedHttpClient.isSameRootDomain("https://a.co.jp/x", "https://b.co.jp/y"))
    }

    @Test
    fun databaseSearchHelpers_escapeLikeWildcardsAndCenterSnippets() {
        assertEquals("100\\%\\_safe\\\\path", YiYueDatabase.escapeSqlLike("100%_safe\\path"))

        val longParagraph = "在很久以前的古老港湾里，年轻的钟表匠爱丽丝在暴风雨之夜点亮了铜制提灯，沿着湿滑的石阶走向海边灯塔。"
        val snippet = YiYueDatabase.buildSearchSnippet(longParagraph, "爱丽丝", radius = 10)
        assertTrue(snippet.contains("爱丽丝"))
        assertTrue(snippet.startsWith("…"))
        assertTrue(snippet.endsWith("…"))
        assertTrue(snippet.length < longParagraph.length)
    }

    private fun buildSampleEpub(entries: Map<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            for ((name, content) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
