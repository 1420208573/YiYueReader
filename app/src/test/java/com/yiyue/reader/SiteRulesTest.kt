package com.yiyue.reader

import com.yiyue.reader.backend.extractor.SiteRules
import com.yiyue.reader.backend.net.SharedHttpClient
import com.yiyue.reader.backend.net.YiYueCrashLogger
import com.yiyue.reader.domain.model.BookLanguage
import java.io.File
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SiteRulesTest {

    @Test
    fun builtinRulesJson_serializesAll13SiteRulesCompletely() {
        val rawJson = SiteRules.builtinRulesJson()
        val arr = JSONArray(rawJson)

        assertEquals(13, SiteRules.builtinRules.size)
        assertEquals(13, arr.length())

        val expectedIds = setOf(
            "mcstories",
            "literotica",
            "readonlymind",
            "ao3",
            "royalroad",
            "scribblehub",
            "fanfiction",
            "chyoa",
            "syosetu",
            "kakuyomu",
            "nifty",
            "wattpad",
            "pixiv",
        )
        val actualIds = mutableSetOf<String>()
        val languageById = mutableMapOf<String, BookLanguage>()
        val hostRegexById = mutableMapOf<String, Regex>()

        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val id = obj.getString("id")
            val hostPattern = obj.getString("hostPattern")
            val defaultLang = BookLanguage.valueOf(obj.getString("defaultLanguage"))

            assertTrue("Site rule id should not be blank", id.isNotBlank())
            assertTrue("Site rule hostPattern should not be blank for $id", hostPattern.isNotBlank())

            actualIds.add(id)
            languageById[id] = defaultLang
            hostRegexById[id] = Regex(hostPattern, RegexOption.IGNORE_CASE)
        }

        assertEquals(expectedIds, actualIds)
        assertEquals(BookLanguage.JAPANESE, languageById["syosetu"])
        assertEquals(BookLanguage.JAPANESE, languageById["kakuyomu"])
        assertEquals(BookLanguage.JAPANESE, languageById["pixiv"])
        assertEquals(BookLanguage.ENGLISH, languageById["royalroad"])
        assertEquals(BookLanguage.ENGLISH, languageById["ao3"])

        assertTrue(hostRegexById.getValue("royalroad").containsMatchIn("www.royalroad.com"))
        assertTrue(hostRegexById.getValue("ao3").containsMatchIn("archiveofourown.org"))
        assertTrue(hostRegexById.getValue("syosetu").containsMatchIn("ncode.syosetu.com"))
        assertTrue(hostRegexById.getValue("kakuyomu").containsMatchIn("kakuyomu.jp"))
        assertTrue(hostRegexById.getValue("pixiv").containsMatchIn("www.pixiv.net"))
    }

    @Test
    fun effectiveTextLength_weightsCjkAt2Point5xComparedToEnglish() {
        val english = "Hello"
        val englishWithSpace = "Hello world"
        val chinese = "异世界冒险"
        val japanese = "異世界ファンタジー"
        val korean = "안녕하세요"

        assertEquals(0.0, SiteRules.effectiveTextLength(""), 0.001)
        assertEquals(5.0, SiteRules.effectiveTextLength(english), 0.001)
        assertEquals(10.5, SiteRules.effectiveTextLength(englishWithSpace), 0.001)
        assertEquals(12.5, SiteRules.effectiveTextLength(chinese), 0.001)
        assertEquals(22.5, SiteRules.effectiveTextLength(japanese), 0.001)
        assertEquals(12.5, SiteRules.effectiveTextLength(korean), 0.001)

        // 同字数下中日韩文本有效长度为英文字符的 2.5 倍
        assertEquals(
            SiteRules.effectiveTextLength(english) * 2.5,
            SiteRules.effectiveTextLength(chinese),
            0.001,
        )
    }

    @Test
    fun isRubyGloss_ignoresPlainHiraganaAndKeepsGikunGlosses() {
        // 普通平假名振假名应返回 false
        assertFalse(SiteRules.isRubyGloss("最強", "さいきょう"))
        assertFalse(SiteRules.isRubyGloss("彼女", "かのじょ"))
        assertFalse(SiteRules.isRubyGloss("魔法", "まほう"))

        // 片假名 / 英文 / 汉字义训应返回 true
        assertTrue(SiteRules.isRubyGloss("異能", "ギフト"))
        assertTrue(SiteRules.isRubyGloss("魔法", "システム"))
        assertTrue(SiteRules.isRubyGloss("禁呪", "Forbidden"))
        assertTrue(SiteRules.isRubyGloss("宿敵", "親友"))

        // 边界情况：空文本或与基文本完全一致返回 false
        assertFalse(SiteRules.isRubyGloss("", "ギフト"))
        assertFalse(SiteRules.isRubyGloss("異能", ""))
        assertFalse(SiteRules.isRubyGloss("ギフト", "ギフト"))
    }

    @Test
    fun isStandardBrowserCssSelector_rejectsNonStandardPseudosAndAllowsStandardCss() {
        // 拦截 jQuery / Jsoup 非标准伪类与非法注入字符
        assertFalse(SiteRules.isStandardBrowserCssSelector("div:contains(Chapter)"))
        assertFalse(SiteRules.isStandardBrowserCssSelector("p:containsOwn(Next)"))
        assertFalse(SiteRules.isStandardBrowserCssSelector("p:matches(^Chapter\\s+\\d+)"))
        assertFalse(SiteRules.isStandardBrowserCssSelector("div.story p:eq(0)"))
        assertFalse(SiteRules.isStandardBrowserCssSelector("div.story p:gt(1)"))
        assertFalse(SiteRules.isStandardBrowserCssSelector("div.story p:lt(3)"))
        assertFalse(SiteRules.isStandardBrowserCssSelector("div.story { display: none; }"))
        assertFalse(SiteRules.isStandardBrowserCssSelector(""))
        assertFalse(SiteRules.isStandardBrowserCssSelector(".chapter-content, "))

        // 放行标准浏览器 querySelectorAll CSS 选择器
        assertTrue(SiteRules.isStandardBrowserCssSelector(".chapter-content"))
        assertTrue(SiteRules.isStandardBrowserCssSelector("#chp_raw"))
        assertTrue(
            SiteRules.isStandardBrowserCssSelector(
                "#chapters > .chapter > div.userstuff[role=\"article\"], #workskin div.userstuff",
            ),
        )
        assertTrue(
            SiteRules.isStandardBrowserCssSelector(
                "a[rel=\"next\"]:not([href*=\"?page=\"])",
            ),
        )
    }

    @Test
    fun isOverbroadContentSelector_blocksGenericContainersAndAllowsSpecificSelectors() {
        assertTrue(SiteRules.isOverbroadContentSelector("body"))
        assertTrue(SiteRules.isOverbroadContentSelector("div"))
        assertTrue(SiteRules.isOverbroadContentSelector("html, body"))
        assertTrue(SiteRules.isOverbroadContentSelector("*"))
        assertTrue(SiteRules.isOverbroadContentSelector("body > div > p"))
        assertTrue(SiteRules.isOverbroadContentSelector("   "))

        assertFalse(SiteRules.isOverbroadContentSelector(".chapter-content"))
        assertFalse(SiteRules.isOverbroadContentSelector("#chp_raw"))
        assertFalse(SiteRules.isOverbroadContentSelector("section#chapter-content, .chapter-prose"))
        assertFalse(SiteRules.isOverbroadContentSelector(".widget-episodeBody"))
    }

    @Test
    fun isAgeGateOrErrorText_and_isBoundaryMetaParagraph_behaveAccurately() {
        // 年龄确认页 / 拦截页 / 错页文案检测
        assertTrue(SiteRules.isAgeGateOrErrorText(null))
        assertTrue(SiteRules.isAgeGateOrErrorText("   "))
        assertTrue(SiteRules.isAgeGateOrErrorText("Age Verification Required"))
        assertTrue(SiteRules.isAgeGateOrErrorText("Are you over 18? Please confirm your age."))
        assertTrue(SiteRules.isAgeGateOrErrorText("Just a moment... Checking your browser"))
        assertTrue(SiteRules.isAgeGateOrErrorText("404 Not Found"))
        assertTrue(SiteRules.isAgeGateOrErrorText("需要年龄验证，请确认年龄后继续"))
        assertTrue(SiteRules.isAgeGateOrErrorText("章节抓取失败"))
        assertTrue(SiteRules.isAgeGateOrErrorText("未命名章节"))

        assertFalse(SiteRules.isAgeGateOrErrorText("Chapter 1: The Awakening"))
        assertFalse(SiteRules.isAgeGateOrErrorText("第一章 黎明之前"))
        assertFalse(SiteRules.isAgeGateOrErrorText("Rain tapped softly against the arched window."))

        // 章节首尾元信息段落过滤（仅限首尾边界，不误伤正文与常规叙事）
        assertTrue(
            SiteRules.isBoundaryMetaParagraph(
                text = "Disclaimer: All characters are fictional.",
                index = 0,
                total = 30,
            ),
        )
        assertTrue(
            SiteRules.isBoundaryMetaParagraph(
                text = "Author's Note: Thank you for reading!",
                index = 2,
                total = 30,
            ),
        )
        assertTrue(
            SiteRules.isBoundaryMetaParagraph(
                text = "By Jane_Writer",
                index = 1,
                total = 30,
            ),
        )
        assertFalse(
            SiteRules.isBoundaryMetaParagraph(
                text = "By the time he opened the door, the street was already empty.",
                index = 1,
                total = 30,
            ),
        )
        assertTrue(
            SiteRules.isBoundaryMetaParagraph(
                text = "End of Chapter 5",
                index = 29,
                total = 30,
            ),
        )
        assertTrue(
            SiteRules.isBoundaryMetaParagraph(
                text = "To be continued...",
                index = 28,
                total = 30,
            ),
        )
        assertFalse(
            SiteRules.isBoundaryMetaParagraph(
                text = "Disclaimer: This line appears in the middle of the story.",
                index = 14,
                total = 30,
            ),
        )
        assertFalse(
            SiteRules.isBoundaryMetaParagraph(
                text = "She folded the letter and stepped into the morning mist.",
                index = 29,
                total = 30,
            ),
        )
    }

    @Test
    fun sharedHttpClient_isSameRootDomain_isolatesCrossSiteCookiesCorrectly() {
        // 同主域子域共享返回 true
        assertTrue(
            SharedHttpClient.isSameRootDomain(
                "https://a.example.com/story/1",
                "https://b.example.com/assets/cover.jpg",
            ),
        )
        assertTrue(
            SharedHttpClient.isSameRootDomain(
                "https://A.EXAMPLE.COM/page",
                "https://example.com/",
            ),
        )
        assertTrue(
            SharedHttpClient.isSameRootDomain(
                "https://img.novel.co.jp/1.png",
                "https://www.novel.co.jp/read",
            ),
        )

        // 跨主域严格隔离返回 false（如 Pixiv 图床 vs 主站）
        assertFalse(
            SharedHttpClient.isSameRootDomain(
                "https://i.pximg.net/img-original/img/12345.png",
                "https://www.pixiv.net/",
            ),
        )

        // 二级公共后缀（如 co.jp / com.cn）下不同站点不可误判为同域
        assertFalse(
            SharedHttpClient.isSameRootDomain(
                "https://a.co.jp/novel",
                "https://b.co.jp/novel",
            ),
        )
        assertFalse(
            SharedHttpClient.isSameRootDomain(
                "https://a.com.cn/index",
                "https://b.com.cn/index",
            ),
        )
        assertFalse(
            SharedHttpClient.isSameRootDomain(
                "invalid-url",
                "https://example.com/",
            ),
        )
    }

    @Test
    fun crashLogger_sanitize_redactsBearerSkApiKeyAndCookieSecrets() {
        val rawLog = """
            java.io.IOException: HTTP 401
            Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.superSecretJwtPayload
            OpenAI Key: sk-proj-AbCdEf1234567890SecretKey
            "api_key": "raw_secret_api_key_value"
            Cookie: PHPSESSID=secret_session_123; cf_clearance=token_xyz_789
            at com.yiyue.reader.backend.translator.LlmHttpClient.execute(LlmHttpClient.kt:246)
        """.trimIndent()

        val sanitized = YiYueCrashLogger.sanitize(rawLog)

        assertFalse(sanitized.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertFalse(sanitized.contains("superSecretJwtPayload"))
        assertFalse(sanitized.contains("sk-proj-AbCdEf1234567890SecretKey"))
        assertFalse(sanitized.contains("raw_secret_api_key_value"))
        assertFalse(sanitized.contains("PHPSESSID=secret_session_123"))
        assertFalse(sanitized.contains("cf_clearance=token_xyz_789"))

        assertTrue(sanitized.contains("[REDACTED]"))
        assertTrue(sanitized.contains("LlmHttpClient.kt:246"))
    }

    @Test
    fun splitGluedParagraphs_splitsBlankLinesAndLongSingleNewlineWallsWhileProtectingShortPoems() {
        // 空输入返回空列表
        assertTrue(SiteRules.splitGluedParagraphs("   \r\n\t  ").isEmpty())

        // 1. 模拟单节点内 5 段 \n\n 空行粘连文本（含 \r\n 和空行空格） -> 精准拆分为 5 段
        val gluedFive = listOf(
            "The morning mist drifted softly over the silent courtyard as Elena unlatched the wooden gate.",
            "\"You shouldn't be out here alone,\" Marcus warned, stepping out from beneath the stone archway.",
            "She glanced back with a faint smile and tightened her cloak against the chilly autumn wind.",
            "Neither of them noticed the dark silhouette watching quietly from the bell tower above.",
            "Far beyond the city walls, the first brass horn echoed across the valley.",
        ).joinToString("\r\n  \r\n")
        val fiveParts = SiteRules.splitGluedParagraphs(gluedFive)
        assertEquals(5, fiveParts.size)
        assertTrue(fiveParts[0].startsWith("The morning mist"))
        assertTrue(fiveParts[1].startsWith("\"You shouldn't"))
        assertTrue(fiveParts[4].endsWith("across the valley."))

        // 2. 模拟单 \n 拼成的 10 段超长正文墙 -> 精准拆分为 10 段
        val longSingleBrWall = (1..10).joinToString("\n") { idx ->
            "Paragraph $idx: The lantern flickered nervously as they hurried down the narrow stone corridor toward the library."
        }
        val tenParts = SiteRules.splitGluedParagraphs(longSingleBrWall)
        assertEquals(10, tenParts.size)
        assertTrue(tenParts.first().startsWith("Paragraph 1:"))
        assertTrue(tenParts.last().startsWith("Paragraph 10:"))

        // 3. 模拟 3 行短诗歌（单 \n） -> 保持为 1 段并保留内部换行，不误拆
        val shortPoem = "Roses are red,\nViolets are blue,\nWinter fades away."
        val poemParts = SiteRules.splitGluedParagraphs(shortPoem)
        assertEquals(1, poemParts.size)
        assertEquals(shortPoem, poemParts[0])

        // 4. 4 行短书信署名（短行、总长 < 420、行数 < 8、均值 < 45） -> 保持为 1 段不误拆
        val shortNote = "Dear Arthur,\nMeet me at dusk.\nBring the silver key.\n— Clara"
        val noteParts = SiteRules.splitGluedParagraphs(shortNote)
        assertEquals(1, noteParts.size)
        assertEquals(shortNote, noteParts[0])
    }

    @Test
    fun builtinRulesAsset_matchesFallbackRulesFieldByField() {
        val assetFile = listOf(
            File("src/main/assets/rules/builtin_sites.json"),
            File("app/src/main/assets/rules/builtin_sites.json"),
        ).firstOrNull { it.isFile }
        assertNotNull("Expected builtin_sites.json asset file to exist", assetFile)

        val assetArr = JSONArray(assetFile!!.readText(Charsets.UTF_8))
        val fallbackArr = JSONArray(SiteRules.builtinRulesJson())

        assertEquals(13, assetArr.length())
        assertEquals(13, fallbackArr.length())

        val stringFields = listOf("id", "hostPattern", "defaultLanguage")
        val nullableStringFields = listOf(
            "bookTitleSelector",
            "titleSelector",
            "authorSelector",
            "contentSelector",
            "nextPageSelector",
            "nextChapterSelector",
            "prevChapterSelector",
            "choiceSelector",
        )
        val booleanFields = listOf(
            "bodyParagraphs",
            "metaFilter",
            "strictVisibility",
            "multiPageChapter",
            "unwrapPre",
            "metaContent",
            "guessNextChapter",
        )
        val expectedKeys = (stringFields + nullableStringFields + booleanFields).toSet()

        for (i in 0 until assetArr.length()) {
            val assetObj = assetArr.getJSONObject(i)
            val fallbackObj = fallbackArr.getJSONObject(i)
            val ruleId = assetObj.getString("id")

            assertEquals(
                "Unexpected keys in asset rule $ruleId",
                expectedKeys,
                assetObj.keys().asSequence().toSet(),
            )
            assertEquals(
                "Unexpected keys in fallback rule $ruleId",
                expectedKeys,
                fallbackObj.keys().asSequence().toSet(),
            )

            for (field in stringFields) {
                assertEquals(
                    "Mismatch for rule=$ruleId field=$field",
                    assetObj.getString(field),
                    fallbackObj.getString(field),
                )
            }
            for (field in nullableStringFields) {
                val assetVal = if (assetObj.isNull(field)) null else assetObj.getString(field)
                val fallbackVal = if (fallbackObj.isNull(field)) null else fallbackObj.getString(field)
                assertEquals(
                    "Mismatch for rule=$ruleId field=$field",
                    assetVal,
                    fallbackVal,
                )
            }
            for (field in booleanFields) {
                assertEquals(
                    "Mismatch for rule=$ruleId field=$field",
                    assetObj.getBoolean(field),
                    fallbackObj.getBoolean(field),
                )
            }
        }
    }

    @Test
    fun readonlymindContentSelector_isValidStandardCssAndNotOverbroad() {
        val rule = SiteRules.builtinRules.firstOrNull { it.id == "readonlymind" }
        assertNotNull("readonlymind builtin rule should exist", rule)
        val selector = rule!!.contentSelector
        assertNotNull("readonlymind contentSelector should not be null", selector)
        assertTrue(
            "readonlymind contentSelector should exclude .author-note",
            selector!!.contains(".chapter-prose:not(.author-note)"),
        )
        assertTrue(SiteRules.isStandardBrowserCssSelector(selector))
        assertFalse(SiteRules.isOverbroadContentSelector(selector))
        assertTrue(SiteRules.isStandardBrowserCssSelector(".chapter-prose:not(.author-note)"))
        assertFalse(SiteRules.isOverbroadContentSelector(".chapter-prose:not(.author-note)"))
    }

    @Test
    fun pureJvmUrlHelpers_handleReadOnlyMindAo3AndTrackingParams() {
        // match
        assertEquals("readonlymind", SiteRules.match("https://readonlymind.com/@traveler/ClockworkCompass/")?.id)
        assertEquals("ao3", SiteRules.match("https://archiveofourown.org/works/12345/chapters/67890")?.id)
        assertEquals("wattpad", SiteRules.match("https://www.wattpad.com/12345-ch1")?.id)
        assertNull(SiteRules.match("https://unknown-fiction.example/story/42"))
        assertNull(SiteRules.match("not-a-valid-url"))

        // cleanUrl: 保留 @、%40 转 @、去尾部 /、去 #fragment、过滤追踪参数并排序剩余参数
        assertEquals(
            "https://readonlymind.com/@traveler/ClockworkCompass",
            SiteRules.cleanUrl("https://readonlymind.com/@traveler/ClockworkCompass/"),
        )
        assertEquals(
            "https://readonlymind.com/@traveler/ClockworkCompass/2?a=1&m=mid&z=9",
            SiteRules.cleanUrl(
                "https://readonlymind.com/%40traveler/ClockworkCompass/2/?z=9&utm_source=share&fbclid=xyz&view_adult=true&a=1&gclid=abc&m=mid&ref=home#chapter-bottom",
            ),
        )
        assertEquals(
            "https://readonlymind.com/",
            SiteRules.cleanUrl("https://readonlymind.com/#top"),
        )

        // toFetchUrl: ReadOnlyMind 自动补尾部 /，AO3 自动补 view_adult=true
        assertEquals(
            "https://readonlymind.com/@author/Story/",
            SiteRules.toFetchUrl("https://readonlymind.com/@author/Story"),
        )
        assertEquals(
            "https://readonlymind.com/@author/Story/3/",
            SiteRules.toFetchUrl("https://readonlymind.com/%40author/Story/3?utm_medium=social#top"),
        )
        assertEquals(
            "https://archiveofourown.org/works/123?view_adult=true",
            SiteRules.toFetchUrl("https://archiveofourown.org/works/123"),
        )
        assertEquals(
            "https://archiveofourown.org/works/123?page=2&view_adult=true",
            SiteRules.toFetchUrl("https://archiveofourown.org/works/123?view_adult=true&page=2&utm_campaign=feed"),
        )

        // chapterStoryKey
        assertEquals(
            "https://readonlymind.com/@traveler/ClockworkCompass",
            SiteRules.chapterStoryKey("https://readonlymind.com/@traveler/ClockworkCompass/4/"),
        )
        assertEquals(
            "https://readonlymind.com/@traveler/ClockworkCompass",
            SiteRules.chapterStoryKey("https://readonlymind.com/%40traveler/ClockworkCompass/4"),
        )
        assertEquals(
            "https://archiveofourown.org/works/123",
            SiteRules.chapterStoryKey("https://archiveofourown.org/works/123/chapters/456"),
        )

        // isSameStoryUrl
        val romCh1 = "https://readonlymind.com/@traveler/ClockworkCompass/1"
        assertTrue(SiteRules.isSameStoryUrl("https://readonlymind.com/@traveler/ClockworkCompass/2", romCh1))
        assertFalse(SiteRules.isSameStoryUrl("https://readonlymind.com/@traveler/AnotherTale/2", romCh1))
        assertFalse(SiteRules.isSameStoryUrl("https://readonlymind.com/@traveler/ClockworkCompass/comments", romCh1))
        assertFalse(SiteRules.isSameStoryUrl("https://other.example/@traveler/ClockworkCompass/2", romCh1))

        val ao3Ch1 = "https://archiveofourown.org/works/123/chapters/100"
        assertTrue(SiteRules.isSameStoryUrl("https://archiveofourown.org/works/123/chapters/200", ao3Ch1))
        assertFalse(SiteRules.isSameStoryUrl("https://archiveofourown.org/works/999/chapters/200", ao3Ch1))

        // mcstories.com 独立作品目录与同前缀数字章节统一归属
        val mcCh1 = "https://mcstories.com/EmbarrassingEmily/EmbarrassingEmily1.html"
        val mcCh2 = "https://mcstories.com/EmbarrassingEmily/EmbarrassingEmily2.html"
        val mcIndex = "https://mcstories.com/EmbarrassingEmily/index.html"
        val mcDir = "https://mcstories.com/EmbarrassingEmily/"
        val mcStoryKey = "https://mcstories.com/EmbarrassingEmily"
        assertEquals(mcStoryKey, SiteRules.chapterStoryKey(mcCh1))
        assertEquals(mcStoryKey, SiteRules.chapterStoryKey(mcCh2))
        assertEquals(mcStoryKey, SiteRules.chapterStoryKey(mcIndex))
        assertEquals(mcStoryKey, SiteRules.chapterStoryKey(mcDir))
        assertTrue(SiteRules.isTocIndexUrl(mcIndex, mcStoryKey))
        assertTrue(SiteRules.isTocIndexUrl(mcDir, mcStoryKey))
        assertFalse(SiteRules.isTocIndexUrl(mcCh1, mcStoryKey))
        assertTrue(SiteRules.isSameStoryUrl(mcCh2, mcCh1))
        assertTrue(SiteRules.isSameStoryUrl(mcCh1, mcIndex))
        assertTrue(SiteRules.isSameStoryUrl(mcCh2, mcDir))
        assertFalse(SiteRules.isSameStoryUrl(mcIndex, mcCh1))
        assertFalse(SiteRules.isSameStoryUrl(mcDir, mcCh1))
        assertFalse(SiteRules.isSameStoryUrl("https://mcstories.com/Authors/Mudak.html", mcCh1))
        assertFalse(SiteRules.isSameStoryUrl("https://mcstories.com/Titles/index.html", mcCh1))
        assertFalse(SiteRules.isSameStoryUrl("https://mcstories.com/OtherStory/OtherStory1.html", mcCh1))

        // 通用独立作品目录（非 mcstories）与扁平目录防冲突
        assertEquals(
            "https://example.org/DragonTale",
            SiteRules.chapterStoryKey("https://example.org/DragonTale/DragonTale2.html"),
        )
        assertTrue(
            SiteRules.isSameStoryUrl(
                "https://example.org/DragonTale/DragonTale2.html",
                "https://example.org/DragonTale/DragonTale1.html",
            ),
        )
        assertFalse(
            SiteRules.isSameStoryUrl(
                "https://example.org/stories/wizard2.html",
                "https://example.org/stories/dragon1.html",
            ),
        )

        // humanizeSlugFromUrl
        assertEquals(
            "Clockwork Compass",
            SiteRules.humanizeSlugFromUrl("https://readonlymind.com/@traveler/ClockworkCompass/3"),
        )
        assertEquals(
            "the silver lantern",
            SiteRules.humanizeSlugFromUrl("https://readonlymind.com/@traveler/the-silver_lantern/"),
        )
        assertEquals(
            "iron harbor",
            SiteRules.humanizeSlugFromUrl("https://example.com/stories/iron-harbor/12"),
        )
        assertNull(SiteRules.humanizeSlugFromUrl("https://example.com/12345"))
    }

    @Test
    fun sharedHttpClient_privateLanAndSensitiveEndpointNormalization() {
        // 本机与局域网私网地址放行 HTTP（兼容 Ollama / LM Studio / NAS WebDAV / Tailscale）
        assertTrue(SharedHttpClient.isPrivateOrLocalNetworkUrl("http://localhost:11434/v1"))
        assertTrue(SharedHttpClient.isPrivateOrLocalNetworkUrl("http://127.0.0.1:11434/v1"))
        assertTrue(SharedHttpClient.isPrivateOrLocalNetworkUrl("http://192.168.1.50:11434/v1"))
        assertTrue(SharedHttpClient.isPrivateOrLocalNetworkUrl("http://10.0.0.8:5244/dav/"))
        assertTrue(SharedHttpClient.isPrivateOrLocalNetworkUrl("http://172.16.0.5:8080/v1"))
        assertTrue(SharedHttpClient.isPrivateOrLocalNetworkUrl("http://172.31.255.10:8080/v1"))
        assertTrue(SharedHttpClient.isPrivateOrLocalNetworkUrl("http://100.64.1.2:11434/v1"))
        assertTrue(SharedHttpClient.isPrivateOrLocalNetworkUrl("http://ollama.local:11434/v1"))
        assertTrue(SharedHttpClient.isPrivateOrLocalNetworkUrl("http://[::1]:11434/v1"))

        assertFalse(SharedHttpClient.isPrivateOrLocalNetworkUrl("http://api.openai.com/v1"))
        assertFalse(SharedHttpClient.isPrivateOrLocalNetworkUrl("http://172.32.0.1/v1"))
        assertFalse(SharedHttpClient.isPrivateOrLocalNetworkUrl("http://8.8.8.8/v1"))

        // 已知公网云端服务商误填 http:// 时自动升级为 https://，局域网地址原样保留
        assertEquals(
            "https://api.openai.com/v1",
            SharedHttpClient.normalizeSensitiveEndpointUrl("http://api.openai.com/v1"),
        )
        assertEquals(
            "https://api.deepseek.com/v1",
            SharedHttpClient.normalizeSensitiveEndpointUrl("http://api.deepseek.com/v1"),
        )
        assertEquals(
            "https://dav.jianguoyun.com/dav/",
            SharedHttpClient.normalizeSensitiveEndpointUrl("http://dav.jianguoyun.com/dav/"),
        )
        assertEquals(
            "http://192.168.1.50:11434/v1",
            SharedHttpClient.normalizeSensitiveEndpointUrl("http://192.168.1.50:11434/v1"),
        )
        assertEquals(
            "http://127.0.0.1:8080/v1",
            SharedHttpClient.normalizeSensitiveEndpointUrl("http://127.0.0.1:8080/v1"),
        )
    }
}
