package com.yiyue.reader.backend.extractor

import com.yiyue.reader.backend.db.isChapterCacheInvalid
import com.yiyue.reader.domain.model.ChapterContent
import com.yiyue.reader.domain.model.ContentBlock
import com.yiyue.reader.domain.model.TextKind
import org.json.JSONObject
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NovelExtractorTest {

    // -------------------------------------------------------------------------
    // T1: ReadOnlyMind 真实 DOM 模式复现
    // -------------------------------------------------------------------------
    @Test
    fun t1_readonlyMindRealDomPattern_extractsMetadataProseAndOrderedDividers() {
        val url = "https://readonlymind.com/@traveler/TheClockworkCompass/"
        val rule = SiteRules.match(url)
        assertEquals("readonlymind", rule?.id)

        val p1 = "Rain tapped softly against the stained glass of the observatory while Clara wound her grandfather's brass compass."
        val p2 = "Across the cobbled courtyard, the signal tower blinked twice, announcing the arrival of the midnight mail airship."
        val s1Heading = "A few months ago"
        val p3 = "The workshop smelled of cedar shavings and lamp oil as Elias laid three silver gears across the parchment blueprint."
        val p4 = "He pointed to the tiny engraving along the rim, explaining that the needle pointed toward unfinished promises."
        val s2Heading = "Back to the present"
        val p5 = "Clara slipped the compass into her coat pocket and stepped onto the rain-slick boarding ramp without hesitation."
        val p6 = "High above the clouds, the harbor lanterns shrank into golden embers as the skyship turned north."

        val html = """
            <!doctype html>
            <html>
            <head>
              <title>The Clockwork Compass | ReadOnlyMind</title>
            </head>
            <body>
              <div id="age-verification" style="display: none;">
                <h2>Age Verification Required</h2>
                <p>Are you over 18? Please confirm your age before continuing.</p>
              </div>
              <article class="chapter-overview">
                <header>
                  <h1>The Clockwork Compass</h1>
                  <h3>by <a href="/@traveler/">The Traveler</a></h3>
                </header>
                <section class="chapter-prose author-note">
                  <p>Author summary note: Thank you for reading this serialized steampunk adventure across the northern islands.</p>
                </section>
                <section id="chapter-content" class="chapter-prose">
                  <div><span>$p1</span></div>
                  <div>&nbsp;</div>
                  <div><span>$p2</span></div>
                  <div><span>&nbsp;</span></div>
                  <div><hr></div>
                  <div><strong>$s1Heading</strong></div>
                  <div><span>$p3</span></div>
                  <div><span>&nbsp;</span></div>
                  <div><span>$p4</span></div>
                  <div><hr><span>&nbsp;</span></div>
                  <div><strong>$s2Heading</strong></div>
                  <div><span>$p5</span></div>
                  <div>&nbsp;</div>
                  <div><hr></div>
                  <div><span>$p6</span></div>
                </section>
              </article>
            </body>
            </html>
        """.trimIndent()

        val doc = Jsoup.parse(html, url)
        val payload = NovelExtractorService.extractFromDocument(doc, url, rule)

        assertEquals("The Clockwork Compass", payload.bookTitleOriginal)
        assertEquals("The Clockwork Compass", payload.titleOriginal)
        assertEquals("The Traveler", payload.author)

        val textBlocks = payload.blocks.filterIsInstance<ContentBlock.Text>()
        assertEquals(payload.blocks.size, textBlocks.size)
        assertTrue("Should contain no blank blocks", textBlocks.all { it.original.isNotBlank() })
        assertTrue("Should not leak author-note", textBlocks.none { it.original.contains("Author summary note") })
        assertTrue("Should not leak age-verification", textBlocks.none { it.original.contains("Age Verification") || it.original.contains("over 18") })

        val expectedSequence = listOf(
            TextKind.BODY to p1,
            TextKind.BODY to p2,
            TextKind.DIVIDER to "✦  ✦  ✦",
            TextKind.BODY to s1Heading,
            TextKind.BODY to p3,
            TextKind.BODY to p4,
            TextKind.DIVIDER to "✦  ✦  ✦",
            TextKind.BODY to s2Heading,
            TextKind.BODY to p5,
            TextKind.DIVIDER to "✦  ✦  ✦",
            TextKind.BODY to p6,
        )
        assertEquals(expectedSequence.size, textBlocks.size)
        assertEquals(3, textBlocks.count { it.kind == TextKind.DIVIDER })
        expectedSequence.forEachIndexed { idx, (expectedKind, expectedText) ->
            assertEquals("Block index mismatch at $idx", idx, textBlocks[idx].index)
            assertEquals("Block kind mismatch at $idx", expectedKind, textBlocks[idx].kind)
            assertEquals("Block text mismatch at $idx", expectedText, textBlocks[idx].original)
        }

        // Verify collectDomHintsFromDoc reports leafDivCount > 0 for #chapter-content
        val hintsJson = JSONObject(NovelExtractorService.collectDomHintsFromDoc(doc, url, rule))
        val hints = hintsJson.getJSONArray("hints")
        var chapterContentHint: JSONObject? = null
        for (i in 0 until hints.length()) {
            val item = hints.getJSONObject(i)
            if (item.getString("selector").contains("#chapter-content")) {
                chapterContentHint = item
                break
            }
        }
        assertNotNull("Expected #chapter-content entry in DOM hints", chapterContentHint)
        assertEquals(8, chapterContentHint!!.getInt("leafDivCount"))
    }

    // -------------------------------------------------------------------------
    // T2: .chapter-prose:not(.author-note) 兜底避让
    // -------------------------------------------------------------------------
    @Test
    fun t2_readonlyMindFallbackSelector_skipsLongAuthorNoteAndSelectsProseSection() {
        val url = "https://readonlymind.com/@traveler/LanternHarbor/2/"
        val rule = SiteRules.match(url)
        assertEquals("readonlymind", rule?.id)

        val note1 = "Author note: Welcome back to Lantern Harbor! This chapter introduces the clockmaker guild and summarizes the timeline from the previous episode in considerable detail."
        val body1 = "The harbor fog lifted shortly after sunrise, revealing three wooden schooners anchored beside the weathered granite breakwater."
        val body2 = "Nora adjusted her wool scarf and carried the crate of brass lenses down the narrow staircase toward the lighthouse pier."
        val body3 = "At the end of the dock, the old keeper raised his hand in greeting and unlocked the iron door to the lantern room."

        val html = """
            <!doctype html>
            <html>
            <head><title>Lantern Harbor - Chapter 2</title></head>
            <body>
              <article class="chapter-overview">
                <header>
                  <h1>Lantern Harbor</h1>
                  <h2>Chapter 2: The Granite Pier</h2>
                  <h3>by <a href="/@traveler/">The Traveler</a></h3>
                </header>
                <section class="chapter-prose author-note">
                  <p>$note1</p>
                </section>
                <section class="chapter-prose">
                  <div><span>$body1</span></div>
                  <div><span>$body2</span></div>
                  <div><span>$body3</span></div>
                </section>
              </article>
            </body>
            </html>
        """.trimIndent()

        val doc = Jsoup.parse(html, url)
        val payload = NovelExtractorService.extractFromDocument(doc, url, rule)
        val texts = payload.blocks.filterIsInstance<ContentBlock.Text>().map { it.original }

        assertEquals(listOf(body1, body2, body3), texts)
        assertTrue(texts.none { it.contains("Author note:") })
    }

    // -------------------------------------------------------------------------
    // T3: 混合排版 DOM 保序 + <blockquote><div> 防重
    // -------------------------------------------------------------------------
    @Test
    fun t3_mixedLayout_preservesStrictDomOrderAndAvoidsBlockquoteDivDuplication() {
        val url = "https://mixed-novel.example/books/tower/1"
        val rule = SiteRule(
            id = "mixed-example",
            hostRegex = Regex("""(^|\.)mixed-novel\.example$""", RegexOption.IGNORE_CASE),
            contentSelector = "#chapter-body",
        )

        val opening = "Opening paragraph setting the quiet autumn atmosphere along the cobblestone lane beside the archive."
        val div1 = "First prose div describing the brass bell swinging slowly in the chilly northern wind."
        val div2 = "Second prose div following the messenger as he knocked softly on the heavy oak doorway."
        val div3 = "Third prose div showing the folded parchment slipped beneath the iron lantern bracket."
        val letter1 = "Letter line one: Meet me at the upper gallery before the second chime rings tonight."
        val letter2 = "Letter line two: Bring the catalog ledger and do not tell the night watchman."
        val afterDiv1 = "Fourth prose div following the staircase upward past rows of silent astronomical globes."
        val afterDiv2 = "Fifth prose div reaching the balcony where the silver river curved beneath the moon."

        val html = """
            <!doctype html>
            <html>
            <head><title>The Tower Chronicle</title></head>
            <body>
              <main>
                <div id="chapter-body">
                  <h3>Scene One</h3>
                  <p>$opening</p>
                  <div>$div1</div>
                  <div>$div2</div>
                  <div>$div3</div>
                  <blockquote><div>$letter1</div><div>$letter2</div></blockquote>
                  <hr>
                  <h3>Scene Two</h3>
                  <img src="https://example.com/scene.jpg" alt="Tower" width="600" height="400">
                  <div>$afterDiv1</div>
                  <div>$afterDiv2</div>
                </div>
              </main>
            </body>
            </html>
        """.trimIndent()

        val doc = Jsoup.parse(html, url)
        val payload = NovelExtractorService.extractFromDocument(doc, url, rule)
        val blocks = payload.blocks

        assertEquals(12, blocks.size)
        blocks.forEachIndexed { idx, block -> assertEquals(idx, block.index) }

        assertEquals(ContentBlock.Text(0, "Scene One", null, TextKind.HEADING), blocks[0])
        assertEquals(ContentBlock.Text(1, opening, null, TextKind.BODY), blocks[1])
        assertEquals(ContentBlock.Text(2, div1, null, TextKind.BODY), blocks[2])
        assertEquals(ContentBlock.Text(3, div2, null, TextKind.BODY), blocks[3])
        assertEquals(ContentBlock.Text(4, div3, null, TextKind.BODY), blocks[4])
        assertEquals(ContentBlock.Text(5, letter1, null, TextKind.BODY), blocks[5])
        assertEquals(ContentBlock.Text(6, letter2, null, TextKind.BODY), blocks[6])
        assertEquals(ContentBlock.Text(7, "✦  ✦  ✦", "✦  ✦  ✦", TextKind.DIVIDER), blocks[7])
        assertEquals(ContentBlock.Text(8, "Scene Two", null, TextKind.HEADING), blocks[8])
        assertEquals(ContentBlock.Image(9, "https://example.com/scene.jpg", "Tower"), blocks[9])
        assertEquals(ContentBlock.Text(10, afterDiv1, null, TextKind.BODY), blocks[10])
        assertEquals(ContentBlock.Text(11, afterDiv2, null, TextKind.BODY), blocks[11])
    }

    // -------------------------------------------------------------------------
    // T4: 无规则未知混淆类名纯 <div> 站启发式聚类
    // -------------------------------------------------------------------------
    @Test
    fun t4_unknownObfuscatedPureDivSite_heuristicClusteringFindsProseWithoutNavPollution() {
        val url = "https://mystery-reads.example/story/42"
        val paras = (1..8).map { i ->
            "Paragraph $i: Beneath the copper arches of the old railway hall, Owen studied the timetable carefully and listened for the distant whistle."
        }

        val html = """
            <!doctype html>
            <html>
            <head><title>Station Forty-Two</title></head>
            <body>
              <div class="p0w1x">
                <div class="k8j4v">
                  <div><a href="/story/1">Popular Mystery One</a></div>
                  <div><a href="/story/2">Popular Mystery Two</a></div>
                  <div><a href="/story/3">Popular Mystery Three</a></div>
                  <div><a href="/story/4">Popular Mystery Four</a></div>
                  <div><a href="/story/5">Popular Mystery Five</a></div>
                  <div><a href="/tags/train">Browse Railway Tags</a></div>
                </div>
                <div class="x9f2k">
                  <div>${paras[0]}</div>
                  <div>${paras[1]}</div>
                  <div>${paras[2]}</div>
                  <div><hr></div>
                  <div>${paras[3]}</div>
                  <div>${paras[4]}</div>
                  <div>${paras[5]}</div>
                  <div><hr></div>
                  <div>${paras[6]}</div>
                  <div>${paras[7]}</div>
                </div>
                <footer class="z4q9b">
                  <div><a href="/about">About Mystery Reads</a> · <a href="/privacy">Privacy Policy</a></div>
                  <div>Copyright 2026 Mystery Reads Archive. All rights reserved.</div>
                </footer>
              </div>
            </body>
            </html>
        """.trimIndent()

        val doc = Jsoup.parse(html, url)
        val payload = NovelExtractorService.extractFromDocument(doc, url, rule = null)
        val blocks = payload.blocks.filterIsInstance<ContentBlock.Text>()

        val expected = listOf(
            TextKind.BODY to paras[0],
            TextKind.BODY to paras[1],
            TextKind.BODY to paras[2],
            TextKind.DIVIDER to "✦  ✦  ✦",
            TextKind.BODY to paras[3],
            TextKind.BODY to paras[4],
            TextKind.BODY to paras[5],
            TextKind.DIVIDER to "✦  ✦  ✦",
            TextKind.BODY to paras[6],
            TextKind.BODY to paras[7],
        )

        assertEquals(expected.size, blocks.size)
        expected.forEachIndexed { idx, (kind, text) ->
            assertEquals("Kind mismatch at $idx", kind, blocks[idx].kind)
            assertEquals("Text mismatch at $idx", text, blocks[idx].original)
        }
        assertTrue(blocks.none { it.original.contains("Popular Mystery") || it.original.contains("Copyright") })
    }

    // -------------------------------------------------------------------------
    // T5: 现有内置站点防误伤回归套件
    // -------------------------------------------------------------------------
    @Test
    fun t5_regularParagraphSite_doesNotLeakMiscSmallDivsInsideContentContainer() {
        val url = "https://archiveofourown.org/works/555123/chapters/8881"
        val rule = SiteRules.match(url)
        assertEquals("ao3", rule?.id)

        val prose = listOf(
            "Snowflakes drifted lazily past the library windows while Hannah sorted the ancient star maps by constellation.",
            "Every margin held tiny notes written in indigo ink, tracing sea routes that vanished from modern atlases.",
            "She paused beside the brass astrolabe and noticed a narrow compartment hidden underneath its wooden base.",
            "Inside rested a folded nautical chart marked with three small islands north of the frozen archipelago.",
            "Closing the shutters against the wind, she lit a second candle and copied the coordinates into her notebook.",
        )

        val html = """
            <!doctype html>
            <html>
            <head><title>Northern Charts - Chapter 1</title></head>
            <body>
              <div id="workskin">
                <div class="preface">
                  <h2 class="title heading">Northern Charts</h2>
                  <h3 class="byline"><a rel="author" href="/users/cartographer">Cartographer</a></h3>
                </div>
                <div id="chapters">
                  <div class="chapter">
                    <h3 class="title">Chapter 1: Indigo Ink</h3>
                    <div class="userstuff" role="article">
                      <div class="views-pill">Views: 1,420</div>
                      <p>${prose[0]}</p>
                      <p>${prose[1]}</p>
                      <div class="kudos-action">Like · 88 Kudos</div>
                      <p>${prose[2]}</p>
                      <p>${prose[3]}</p>
                      <div class="tag"><a href="/t">Magic</a></div>
                      <p>${prose[4]}</p>
                    </div>
                  </div>
                </div>
              </div>
            </body>
            </html>
        """.trimIndent()

        val doc = Jsoup.parse(html, url)
        val payload = NovelExtractorService.extractFromDocument(doc, url, rule)
        val texts = payload.blocks.filterIsInstance<ContentBlock.Text>().map { it.original }

        assertEquals(prose, texts)
        assertTrue(texts.none { it.contains("Views:") || it.contains("Kudos") || it == "Magic" })
    }

    @Test
    fun t5_royalRoadStrictVisibility_filtersHiddenWatermarks() {
        val url = "https://www.royalroad.com/fiction/1001/starlight-voyage/chapter/2002/chapter-1"
        val rule = SiteRules.match(url)
        assertEquals("royalroad", rule?.id)
        assertTrue(rule?.strictVisibility == true)

        val v1 = "The wind across the dry canyon smelled of pine resin as Rowan adjusted the leather straps of his pack."
        val v2 = "Ahead on the limestone ridge, three stone cairns marked the entrance to the old merchants' pass."
        val v3 = "He checked his compass once more and set off down the sunlit trail before the afternoon clouds gathered."

        val html = """
            <!doctype html>
            <html>
            <head><title>Chapter 1 - Starlight Voyage</title></head>
            <body>
              <div class="fic-header">
                <h2>Starlight Voyage</h2>
                <h1>Chapter 1: The Limestone Ridge</h1>
                <h4><a href="/profile/99">Trailblazer</a></h4>
              </div>
              <div class="chapter-inner chapter-content">
                <p>$v1</p>
                <p style="display:none">Hidden watermark one: unauthorized mirror notice.</p>
                <p>$v2</p>
                <p style="opacity:0">Hidden watermark two: invisible anti-scrape string.</p>
                <p style="clip-path:inset(100%)">Hidden watermark three: clipped scraper trap paragraph.</p>
                <p>$v3</p>
              </div>
            </body>
            </html>
        """.trimIndent()

        val doc = Jsoup.parse(html, url)
        val payload = NovelExtractorService.extractFromDocument(doc, url, rule)
        val texts = payload.blocks.filterIsInstance<ContentBlock.Text>().map { it.original }

        assertEquals(listOf(v1, v2, v3), texts)
    }

    @Test
    fun t5_syosetuRuby_stripsPlainHiraganaAndPreservesKatakanaAndEnglishGikun() {
        val url = "https://ncode.syosetu.com/n1234ab/1/"
        val rule = SiteRules.match(url)
        assertEquals("syosetu", rule?.id)

        val html = """
            <!doctype html>
            <html>
            <head><title>星海の旅人 - 第一話</title></head>
            <body>
              <div class="p-novel__title">星海の旅人</div>
              <div class="p-novel__subtitle">第一話 始まりの灯台</div>
              <div class="p-novel__author"><a href="/user/1">星野アオイ</a></div>
              <div class="js-novel-text p-novel__text--honbun">
                <p>少年は古い書物を開き、<ruby>魔法<rp>(</rp><rt>まほう</rt><rp>)</rp></ruby>の基本式を静かに読み上げた。</p>
                <p>彼が目覚めさせた<ruby>異能<rp>(</rp><rt>ギフト</rt><rp>)</rp></ruby>は、夜の海を照らす銀色の光を放った。</p>
                <p>図書館の奥には、かつて封印された<ruby>禁呪<rp>(</rp><rt>Forbidden</rt><rp>)</rp></ruby>の記録が残されていた。</p>
              </div>
            </body>
            </html>
        """.trimIndent()

        val doc = Jsoup.parse(html, url)
        val payload = NovelExtractorService.extractFromDocument(doc, url, rule)
        val texts = payload.blocks.filterIsInstance<ContentBlock.Text>().map { it.original }

        assertEquals(
            listOf(
                "少年は古い書物を開き、魔法の基本式を静かに読み上げた。",
                "彼が目覚めさせた異能（ギフト）は、夜の海を照らす銀色の光を放った。",
                "図書館の奥には、かつて封印された禁呪（Forbidden）の記録が残されていた。",
            ),
            texts,
        )
        assertTrue(texts.none { it.contains("まほう") })
    }

    @Test
    fun t5_wattpadPreContainingParagraphs_extractsAllThreeParagraphsCleanly() {
        val url = "https://www.wattpad.com/12345-ch1"
        val rule = SiteRules.match(url)
        assertEquals("wattpad", rule?.id)

        val p1 = "Paragraph one: Morning sunlight streamed across the wooden floor of the bakery while Evelyn stacked warm loaves onto the cedar counter and checked the brass clock above the doorway."
        val p2 = "Paragraph two: Outside on the cobblestone street, bicycle bells chimed cheerfully as merchants unrolled canvas awnings and arranged baskets of apples, pears, and roasted chestnuts."
        val p3 = "Paragraph three: Just as the church bell struck eight, a familiar courier pushed open the painted door carrying a twine-wrapped parcel sealed with crimson wax from the capital."

        val html = """
            <!doctype html>
            <html>
            <head><title>Chapter 1 - The Baker's Parcel</title></head>
            <body>
              <header><h1>Chapter 1: Morning Delivery</h1></header>
              <div class="panel-reading">
                <pre><p>$p1</p><p>$p2</p><p>$p3</p></pre>
              </div>
            </body>
            </html>
        """.trimIndent()

        val doc = Jsoup.parse(html, url)
        val payload = NovelExtractorService.extractFromDocument(doc, url, rule)
        val texts = payload.blocks.filterIsInstance<ContentBlock.Text>().map { it.original }

        assertEquals(listOf(p1, p2, p3), texts)
    }

    @Test
    fun t5_niftyUnwrapPre_restoresHardWrappedParagraphsAndFiltersBoundaryMeta() {
        val url = "https://www.nifty.org/stories/starlight-voyage.html"
        val rule = SiteRules.match(url)
        assertEquals("nifty", rule?.id)
        assertTrue(rule?.unwrapPre == true)

        val html = """
            <!doctype html>
            <html>
            <head><title>Starlight Voyage</title></head>
            <body>
              <pre>
Disclaimer: All characters and vessels in this fictional log are invented.

The brass observatory dome creaked open against the frosty midnight sky
while Mara calibrated the copper lenses and checked the star charts
spread across the oak table beside her glowing oil lamp.

Across the quiet harbor, the lighthouse beam swept slowly over the dark
waves, casting brief ribbons of silver light across the stone pier where
Julian waited with a sealed leather satchel under his coat.

Neither of them spoke as the ferry bell rang three times through the
gathering mist, signaling the final crossing toward the northern island
before winter locked the channel in ice.
              </pre>
            </body>
            </html>
        """.trimIndent()

        val doc = Jsoup.parse(html, url)
        val payload = NovelExtractorService.extractFromDocument(doc, url, rule)
        val texts = payload.blocks.filterIsInstance<ContentBlock.Text>().map { it.original }

        assertEquals(3, texts.size)
        assertTrue("Unwrapped paragraphs should not keep hard line breaks", texts.none { it.contains('\n') })
        assertTrue(texts[0].startsWith("The brass observatory dome creaked open") && texts[0].endsWith("glowing oil lamp."))
        assertTrue(texts[1].startsWith("Across the quiet harbor,") && texts[1].endsWith("under his coat."))
        assertTrue(texts[2].startsWith("Neither of them spoke") && texts[2].endsWith("channel in ice."))
    }

    @Test
    fun t5_pixivMetaPreloadData_extractsJsonNovelPayload() {
        val url = "https://www.pixiv.net/novel/show.php?id=9876543"
        val rule = SiteRules.match(url)
        assertEquals("pixiv", rule?.id)
        assertTrue(rule?.metaContent == true)

        val preloadJson = JSONObject()
            .put(
                "novel",
                JSONObject().put(
                    "9876543",
                    JSONObject()
                        .put("title", "星屑の観測所 第一話")
                        .put("userName", "空野ミナト")
                        .put("seriesNavData", JSONObject().put("title", "星屑の観測所"))
                        .put(
                            "content",
                            "夜明け前の展望台に冷たい風が吹き抜けた。\n\n望遠鏡のレンズを覗き込むと、銀色の彗星が静かに尾を引いていた。\n\n***\n\n彼女は手帳を開き、新しい記録を書き留めた。",
                        ),
                ),
            )
            .toString()
            .replace("&", "&amp;")
            .replace("\"", "&quot;")

        val html = """
            <!doctype html>
            <html>
            <head>
              <meta name="preload-data" id="meta-preload-data" content="$preloadJson">
              <title>Pixiv Novel</title>
            </head>
            <body><div id="root"></div></body>
            </html>
        """.trimIndent()

        val doc = Jsoup.parse(html, url)
        val payload = NovelExtractorService.extractFromDocument(doc, url, rule)
        val blocks = payload.blocks.filterIsInstance<ContentBlock.Text>()

        assertEquals("星屑の観測所 第一話", payload.titleOriginal)
        assertEquals("星屑の観測所", payload.bookTitleOriginal)
        assertEquals("空野ミナト", payload.author)
        assertEquals(4, blocks.size)
        assertEquals(TextKind.BODY, blocks[0].kind)
        assertEquals("夜明け前の展望台に冷たい風が吹き抜けた。", blocks[0].original)
        assertEquals(TextKind.BODY, blocks[1].kind)
        assertEquals("望遠鏡のレンズを覗き込むと、銀色の彗星が静かに尾を引いていた。", blocks[1].original)
        assertEquals(TextKind.DIVIDER, blocks[2].kind)
        assertEquals("***", blocks[2].original)
        assertEquals(TextKind.BODY, blocks[3].kind)
        assertEquals("彼女は手帳を開き、新しい記録を書き留めた。", blocks[3].original)
    }

    @Test
    fun t5_chyoaChoiceSelector_extractsChapterBodyAndInteractiveChoices() {
        val url = "https://chyoa.com/chapter/The-Glass-Labyrinth.12345"
        val rule = SiteRules.match(url)
        assertEquals("chyoa", rule?.id)

        val p1 = "Lantern light shimmered across the mirrored hall, splitting your reflection into a dozen silver silhouettes."
        val p2 = "From the left corridor drifted the faint ticking of brass pendulums, while cool night air blew down the spiral stairs to the right."

        val html = """
            <!doctype html>
            <html>
            <head><title>The Glass Labyrinth</title></head>
            <body>
              <div class="story-head"><h1>The Glass Labyrinth</h1></div>
              <header class="question-header"><h1>Enter the Courtyard</h1></header>
              <div class="chapter-content">
                <p>$p1</p>
                <p>$p2</p>
              </div>
              <div class="question-content">
                <ul>
                  <li><a href="/chapter/Left-Corridor.12346">Take the lantern down the left corridor</a></li>
                  <li><a href="/chapter/Right-Staircase.12347">Climb the spiral staircase to the bell tower</a></li>
                </ul>
              </div>
            </body>
            </html>
        """.trimIndent()

        val doc = Jsoup.parse(html, url)
        val payload = NovelExtractorService.extractFromDocument(doc, url, rule)
        val texts = payload.blocks.filterIsInstance<ContentBlock.Text>().map { it.original }

        assertEquals(listOf(p1, p2), texts)
        assertEquals(2, payload.choices.size)
        assertEquals("Take the lantern down the left corridor", payload.choices[0].text)
        assertEquals("https://chyoa.com/chapter/Left-Corridor.12346", payload.choices[0].url)
        assertEquals("Climb the spiral staircase to the bell tower", payload.choices[1].text)
        assertEquals("https://chyoa.com/chapter/Right-Staircase.12347", payload.choices[1].url)
    }

    // -------------------------------------------------------------------------
    // T6: 边界与回退回归
    // -------------------------------------------------------------------------
    @Test
    fun t6_nestedWrapperDivs_extractEachParagraphOnce() {
        val url = "https://nested-div.example/chapter/1"
        val rule = SiteRule(
            id = "nested-div",
            hostRegex = Regex("""(^|\.)nested-div\.example$""", RegexOption.IGNORE_CASE),
            contentSelector = "#chapter-content",
        )

        val n1 = "Nested paragraph one wrapped inside two layers of layout divs for clean spacing."
        val n2 = "Nested paragraph two wrapped inside three layers of divs and an inline span."
        val n3 = "Nested paragraph three completing the quiet scene beside the fountain."

        val html = """
            <!doctype html>
            <html>
            <body>
              <section id="chapter-content">
                <div><div><span>$n1</span></div></div>
                <div><div><div><span>$n2</span></div></div></div>
                <div><div><span>$n3</span></div></div>
              </section>
            </body>
            </html>
        """.trimIndent()

        val doc = Jsoup.parse(html, url)
        val payload = NovelExtractorService.extractFromDocument(doc, url, rule)
        val texts = payload.blocks.filterIsInstance<ContentBlock.Text>().map { it.original }

        assertEquals(listOf(n1, n2, n3), texts)
    }

    @Test
    fun t6_mixedLeafDivsWithHrAndImg_emitInChildOrderWithoutDuplication() {
        val url = "https://mixed-leaf.example/chapter/7"
        val rule = SiteRule(
            id = "mixed-leaf",
            hostRegex = Regex("""(^|\.)mixed-leaf\.example$""", RegexOption.IGNORE_CASE),
            contentSelector = "#chapter-content",
        )

        val intro = "Opening prose paragraph ensuring the explicit container comfortably passes the minimum length threshold for extraction."
        val html = """
            <!doctype html>
            <html>
            <body>
              <section id="chapter-content">
                <div>$intro</div>
                <div>Before break<hr>After break</div>
                <div><img src="https://example.com/art.jpg" alt="Art" width="400" height="300">Caption text here</div>
              </section>
            </body>
            </html>
        """.trimIndent()

        val doc = Jsoup.parse(html, url)
        val payload = NovelExtractorService.extractFromDocument(doc, url, rule)
        val blocks = payload.blocks

        assertEquals(6, blocks.size)
        assertEquals(ContentBlock.Text(0, intro, null, TextKind.BODY), blocks[0])
        assertEquals(ContentBlock.Text(1, "Before break", null, TextKind.BODY), blocks[1])
        assertEquals(ContentBlock.Text(2, "✦  ✦  ✦", "✦  ✦  ✦", TextKind.DIVIDER), blocks[2])
        assertEquals(ContentBlock.Text(3, "After break", null, TextKind.BODY), blocks[3])
        assertEquals(ContentBlock.Image(4, "https://example.com/art.jpg", "Art"), blocks[4])
        assertEquals(ContentBlock.Text(5, "Caption text here", null, TextKind.BODY), blocks[5])
    }

    @Test
    fun t6_pureBrProseWithMultipleHr_triggersPhase3FallbackAndKeepsProseAndDividers() {
        val url = "https://br-novel.example/chapter/3"
        val rule = SiteRule(
            id = "br-novel",
            hostRegex = Regex("""(^|\.)br-novel\.example$""", RegexOption.IGNORE_CASE),
            contentSelector = "#chapter-content",
        )

        val b1 = "First line of direct text written inside the chapter container without any paragraph tags."
        val b2 = "Second line continuing the dialogue along the river embankment under silver lanterns."
        val b3 = "Third line after the first scene break as the ferry glided away from the dock."
        val b4 = "Fourth line after the second scene break when the island beacon flashed twice."
        val b5 = "Fifth line after the third scene break concluding the journey before dawn."

        val html = """
            <!doctype html>
            <html>
            <body>
              <div id="chapter-content">
                $b1<br><br>
                $b2<br><br>
                <hr>
                $b3<br><br>
                <hr>
                $b4<br><br>
                <hr>
                $b5
              </div>
            </body>
            </html>
        """.trimIndent()

        val doc = Jsoup.parse(html, url)
        val payload = NovelExtractorService.extractFromDocument(doc, url, rule)
        val blocks = payload.blocks.filterIsInstance<ContentBlock.Text>()

        val expected = listOf(
            TextKind.BODY to b1,
            TextKind.BODY to b2,
            TextKind.DIVIDER to "✦ ✦ ✦",
            TextKind.BODY to b3,
            TextKind.DIVIDER to "✦ ✦ ✦",
            TextKind.BODY to b4,
            TextKind.DIVIDER to "✦ ✦ ✦",
            TextKind.BODY to b5,
        )
        assertEquals(expected.size, blocks.size)
        expected.forEachIndexed { idx, (kind, text) ->
            assertEquals("Kind mismatch at $idx", kind, blocks[idx].kind)
            assertEquals("Text mismatch at $idx", text, blocks[idx].original)
        }
    }

    @Test
    fun t6_singleLargeLeafDivInsideWrapper_isNotCollapsedByShrinkContainer() {
        val url = "https://single-leaf.example/chapter/1"
        val monologue = "Throughout the long winter evening, Arthur sat beside the hearth repairing the brass escapement of the observatory clock, carefully balancing each wheel until the rhythmic ticking filled the silent room with steady warmth and reminded him of summer voyages along the southern coast."

        val html = """
            <!doctype html>
            <html>
            <head><title>The Hearth Clock</title></head>
            <body>
              <article class="story-frame">
                <div>$monologue</div>
              </article>
            </body>
            </html>
        """.trimIndent()

        val doc = Jsoup.parse(html, url)
        val payload = NovelExtractorService.extractFromDocument(doc, url, rule = null)
        val blocks = payload.blocks.filterIsInstance<ContentBlock.Text>()

        assertEquals(1, blocks.size)
        assertEquals(TextKind.BODY, blocks[0].kind)
        assertEquals(monologue, blocks[0].original)
    }

    @Test
    fun t6_explicitSelectorYieldingOnlyFiveDividers_fallsBackToHeuristicFourProseParagraphs() {
        val url = "https://fallback-check.example/chapter/9"
        val rule = SiteRule(
            id = "fallback-check",
            hostRegex = Regex("""(^|\.)fallback-check\.example$""", RegexOption.IGNORE_CASE),
            contentSelector = "#broken-explicit",
        )

        val realParas = listOf(
            "Real paragraph one: Sunlight pierced the mist over the terraced hills as the caravan resumed its climb.",
            "Real paragraph two: Every wagon carried crates of dried herbs, painted pottery, and bolts of indigo linen.",
            "Real paragraph three: At the high pass, the guide raised his wooden flute and signaled the scouts ahead.",
            "Real paragraph four: Beyond the ridge lay the valley of stone bridges gleaming softly in the afternoon haze.",
        )

        val html = """
            <!doctype html>
            <html>
            <head><title>Valley of Bridges</title></head>
            <body>
              <section id="broken-explicit">
                <aside>Promotional sidebar notice with enough hidden chrome characters to exceed the one hundred and twenty character threshold during primary container selection.</aside>
                <hr>
                <hr>
                <hr>
                <hr>
                <hr>
              </section>
              <article class="story-main">
                <p>${realParas[0]}</p>
                <p>${realParas[1]}</p>
                <p>${realParas[2]}</p>
                <p>${realParas[3]}</p>
              </article>
            </body>
            </html>
        """.trimIndent()

        val doc = Jsoup.parse(html, url)
        // Confirm primary target passes raw length gate (>= 120) so fallback is genuinely exercised
        assertTrue(
            SiteRules.effectiveTextLength(
                SiteRules.normalizeParagraph(doc.selectFirst("#broken-explicit")!!.text()),
            ) >= 120.0,
        )

        val payload = NovelExtractorService.extractFromDocument(doc, url, rule)
        val blocks = payload.blocks.filterIsInstance<ContentBlock.Text>()

        assertEquals(4, blocks.size)
        assertTrue(blocks.all { it.kind == TextKind.BODY })
        assertEquals(realParas, blocks.map { it.original })
    }

    // -------------------------------------------------------------------------
    // T7: isChapterCacheInvalid 坏缓存自愈边界
    // -------------------------------------------------------------------------
    @Test
    fun t7_isChapterCacheInvalid_detectsInvalidAndPreservesValidCaches() {
        fun chapterWith(blocks: List<ContentBlock>): ChapterContent = ChapterContent(
            bookId = "book-1",
            chapterIndex = 0,
            titleOriginal = "Chapter 1",
            titleZh = null,
            url = "https://example.com/story/1",
            blocks = blocks,
            hasPrev = false,
            hasNext = true,
        )

        // 1. null -> true
        assertTrue(isChapterCacheInvalid(null))

        // 2. empty blocks -> true
        assertTrue(isChapterCacheInvalid(chapterWith(emptyList())))

        // 3. 14 DIVIDER blocks only -> true
        val dividerOnly = (0 until 14).map { idx ->
            ContentBlock.Text(idx, "✦  ✦  ✦", "✦  ✦  ✦", TextKind.DIVIDER)
        }
        assertTrue(isChapterCacheInvalid(chapterWith(dividerOnly)))

        // 4. age verification / fetch failure text -> true
        val ageGateChapter = chapterWith(
            listOf(
                ContentBlock.Text(0, "Age Verification Required: Are you over 18?", null, TextKind.BODY),
            ),
        )
        assertTrue(isChapterCacheInvalid(ageGateChapter))

        val fetchErrorChapter = chapterWith(
            listOf(
                ContentBlock.Text(0, "章节抓取失败：HTTP 403 Forbidden", "章节抓取失败：HTTP 403 Forbidden", TextKind.BODY),
            ),
        )
        assertTrue(isChapterCacheInvalid(fetchErrorChapter))

        // 5. pure illustration chapter (only ContentBlock.Image) -> false
        val imageOnlyChapter = chapterWith(
            listOf(
                ContentBlock.Image(0, "https://example.com/illustrations/cover.jpg", "Cover Art"),
                ContentBlock.Image(1, "https://example.com/illustrations/map.jpg", "World Map"),
            ),
        )
        assertFalse(isChapterCacheInvalid(imageOnlyChapter))

        // 6. normal chapter with TextKind.BODY -> false
        val normalChapter = chapterWith(
            listOf(
                ContentBlock.Text(0, "Dawn broke gently over the quiet harbor.", null, TextKind.BODY),
                ContentBlock.Text(1, "✦  ✦  ✦", "✦  ✦  ✦", TextKind.DIVIDER),
                ContentBlock.Text(2, "The brass compass spun once and settled north.", null, TextKind.BODY),
            ),
        )
        assertFalse(isChapterCacheInvalid(normalChapter))
    }

    // -------------------------------------------------------------------------
    // T8: 正文中正常对白（如 "Just a moment."、"Access denied"）绝不可误判为坏缓存
    // -------------------------------------------------------------------------
    @Test
    fun t8_isChapterCacheInvalid_allowsDialoguePhrasesInSubstantiveChapter() {
        val proseWithJustAMoment = ChapterContent(
            bookId = "book-emily",
            chapterIndex = 1,
            titleOriginal = "Day 3",
            titleZh = "第三天",
            url = "https://mcstories.com/EmbarrassingEmily/EmbarrassingEmily2.html",
            blocks = listOf(
                ContentBlock.Text(0, "The receptionist nodded pleasantly and said, “Yes. And you are?”", "接待员温和地点点头说：“是的，请问您是？”", TextKind.BODY),
                ContentBlock.Text(1, "“Emily. … Emily Fountainbleu.”", "“艾米丽……艾米丽·方丹布鲁。”", TextKind.BODY),
                ContentBlock.Text(2, "“Just a moment.”", "“请稍等一下。”", TextKind.BODY),
                ContentBlock.Text(3, "Emily paced around the waiting area until the campus officer strode in.", "艾米丽在候客区踱来踱去，直到校园警官大步走了进来。", TextKind.BODY),
            ),
            hasPrev = true,
            hasNext = false,
        )
        assertFalse(isChapterCacheInvalid(proseWithJustAMoment))

        val shortCloudflareGate = ChapterContent(
            bookId = "book-cf",
            chapterIndex = 0,
            titleOriginal = "Just a moment...",
            titleZh = null,
            url = "https://example.com/story/1",
            blocks = listOf(
                ContentBlock.Text(0, "Checking your browser before accessing the site.", null, TextKind.BODY),
            ),
            hasPrev = false,
            hasNext = false,
        )
        assertTrue(isChapterCacheInvalid(shortCloudflareGate))
    }

    // -------------------------------------------------------------------------
    // T9: mcstories.com 多章小说提取第二章、目录与作者（基于 EmbarrassingEmily 真实页面结构）
    // -------------------------------------------------------------------------
    @Test
    fun t9_mcstoriesEmbarrassingEmily_extractsChapter2AndFullTocWithoutHallucinatedCh3() {
        val ch1Url = "https://mcstories.com/EmbarrassingEmily/EmbarrassingEmily1.html"
        val ch2Url = "https://mcstories.com/EmbarrassingEmily/EmbarrassingEmily2.html"
        val indexUrl = "https://mcstories.com/EmbarrassingEmily/index.html"
        val storyKey = SiteRules.chapterStoryKey(ch1Url)
        assertEquals("https://mcstories.com/EmbarrassingEmily", storyKey)

        val ch1Html = """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <title>Embarrassing Emily (1 of 2)</title>
              <link rel="author" href="../Authors/Mudak.html"/>
              <link rel="contents" href="index.html"/>
              <link rel="next" href="EmbarrassingEmily2.html"/>
              <meta name="dcterms.creator" content="Mudak"/>
            </head>
            <body>
              <h1 id="masthead"><a href="../index.html">The Erotic Mind-Control Story Archive</a></h1>
              <nav class="site"><a href="../Titles/index.html">Titles</a> · <a href="../Authors/index.html">Authors</a></nav>
              <nav class="story"><a href="index.html">Story: Embarrassing Emily</a></nav>
              <nav class="arrows"><a href="../Authors/Mudak.html">Author: Mudak</a></nav>
              <nav class="chapter">    1 of 2<a href="EmbarrassingEmily2.html"> →</a></nav>
              <article id="mcstories">
                <header><h3 class="title">Embarrassing Emily</h3></header>
                <p>Emily hurried across the quad toward the research laboratory before the morning rain began to fall.</p>
                <p>The professor greeted her at the entrance and handed over a clipboard with the morning schedule.</p>
                <p>She took a deep breath, opened the heavy door, and stepped inside the brightly lit testing room.</p>
              </article>
            </body>
            </html>
        """.trimIndent()

        val ch2Html = """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <title>Embarrassing Emily (2 of 2)</title>
              <link rel="author" href="../Authors/Mudak.html"/>
              <link rel="contents" href="index.html"/>
              <link rel="prev" href="EmbarrassingEmily1.html"/>
              <meta name="dcterms.creator" content="Mudak"/>
            </head>
            <body>
              <h1 id="masthead"><a href="../index.html">The Erotic Mind-Control Story Archive</a></h1>
              <nav class="story"><a href="index.html">Story: Embarrassing Emily</a></nav>
              <nav class="chapter"><a href="EmbarrassingEmily1.html">← </a>2 of 2</nav>
              <article id="mcstories">
                <header><h3 class="title">Embarrassing Emily</h3></header>
                <p>The receptionist nodded pleasantly and said, “Yes. And you are?”</p>
                <p>“Emily. … Emily Fountainbleu.”</p>
                <p>“Just a moment.”</p>
                <p>Emily paced around the waiting area until the campus officer strode in.</p>
              </article>
            </body>
            </html>
        """.trimIndent()

        val indexHtml = """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <title>Embarrassing Emily</title>
              <link rel="next" href="EmbarrassingEmily1.html" />
              <meta name="dcterms.creator" content="Mudak"/>
            </head>
            <body>
              <h1 id="masthead"><a href="../index.html">The Erotic Mind-Control Story Archive</a></h1>
              <nav class="arrows"><a href="EmbarrassingEmily1.html"> →</a></nav>
              <article id="mcstories">
                <h3 class="title">Embarrassing Emily</h3>
                <h3 class="byline">by <a href="../Authors/Mudak.html">Mudak</a></h3>
                <table class="index" id="index">
                  <tr><th>Chapter</th><th>Length</th><th>Added</th></tr>
                  <tr><td><a href="EmbarrassingEmily1.html">Days 1-2</a></td><td>10689 words</td><td>28 Jan 2007</td></tr>
                  <tr><td><a href="EmbarrassingEmily2.html">Day 3</a></td><td>9252 words</td><td>15 Dec 2012</td></tr>
                </table>
              </article>
              <nav class="arrows"><a href="EmbarrassingEmily1.html"> →</a></nav>
            </body>
            </html>
        """.trimIndent()

        val rule = SiteRules.match(ch1Url, null)
        val ch1Doc = Jsoup.parse(ch1Html, ch1Url)
        val ch2Doc = Jsoup.parse(ch2Html, ch2Url)
        val indexDoc = Jsoup.parse(indexHtml, indexUrl)

        val ch1Payload = NovelExtractorService.extractFromDocument(ch1Doc, ch1Url, rule)
        assertEquals("Embarrassing Emily", ch1Payload.bookTitleOriginal)
        assertEquals("Mudak", ch1Payload.author)
        assertEquals(ch2Url, ch1Payload.nextUrl)
        assertEquals(null, ch1Payload.prevUrl)

        val ch2Payload = NovelExtractorService.extractFromDocument(ch2Doc, ch2Url, rule)
        assertEquals(ch1Url, ch2Payload.prevUrl)
        // 末章（2 of 2）绝不盲猜不存在的 EmbarrassingEmily3.html
        assertEquals(null, ch2Payload.nextUrl)

        // 章节页不应把 index.html 或 `→` 误当目录，应准确定位到 index.html 目录页
        assertTrue(NovelExtractorService.extractTocEntriesFromDoc(ch1Doc, ch1Url, ch1Url, storyKey).isEmpty())
        assertEquals(indexUrl, NovelExtractorService.findTocUrl(ch1Doc, ch1Url, storyKey))

        // 目录页完整提取两章且保留真实章名（不被顶部 `<nav class="arrows">→</nav>` 覆写）
        val tocEntries = NovelExtractorService.extractTocEntriesFromDoc(indexDoc, indexUrl, ch1Url, storyKey)
        assertEquals(
            listOf(
                ch1Url to "Days 1-2",
                ch2Url to "Day 3",
            ),
            tocEntries,
        )
        assertEquals(
            "Days 1-2",
            NovelExtractorService.resolveChapterTitleOriginal("Embarrassing Emily", "Days 1-2", "Embarrassing Emily"),
        )

        // 同前缀数字文件名倒序目录排序规整
        val unsorted = listOf(
            "https://mcstories.com/AIsForApp/AIsForApp10.html" to "Chapter 10",
            "https://mcstories.com/AIsForApp/AIsForApp2.html" to "Chapter 2",
            "https://mcstories.com/AIsForApp/AIsForApp1.html" to "Chapter 1",
        )
        assertEquals(
            listOf(
                "https://mcstories.com/AIsForApp/AIsForApp1.html" to "Chapter 1",
                "https://mcstories.com/AIsForApp/AIsForApp2.html" to "Chapter 2",
                "https://mcstories.com/AIsForApp/AIsForApp10.html" to "Chapter 10",
            ),
            NovelLinkNavigator.normalizeOrderedChapterLinks(unsorted),
        )
    }

    // -------------------------------------------------------------------------
    // T10: mcstories 单章作品目录页（无 table.index，仅箭头链接）指向真实正文页
    // -------------------------------------------------------------------------
    @Test
    fun t10_singleChapterMcstoriesIndex_extractsActualStoryUrl() {
        val indexUrl = "https://mcstories.com/BarefootWedding/index.html"
        val storyKey = SiteRules.chapterStoryKey(indexUrl)
        val html = """
            <!DOCTYPE html>
            <html>
            <head>
              <title>Barefoot Wedding</title>
              <link rel="next" href="BarefootWedding.html" />
            </head>
            <body>
              <nav class="arrows"><a href="BarefootWedding.html"> →</a></nav>
              <article id="mcstories">
                <h3 class="title">Barefoot Wedding</h3>
                <section class="synopsis"><p>A short one-shot story.</p></section>
              </article>
            </body>
            </html>
        """.trimIndent()
        val doc = Jsoup.parse(html, indexUrl)
        val entries = NovelExtractorService.extractTocEntriesFromDoc(doc, indexUrl, indexUrl, storyKey)
        assertEquals(
            listOf("https://mcstories.com/BarefootWedding/BarefootWedding.html" to "Barefoot Wedding"),
            entries,
        )
    }
}
