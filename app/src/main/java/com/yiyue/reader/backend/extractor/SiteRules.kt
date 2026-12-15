package com.yiyue.reader.backend.extractor

import android.content.Context
import com.yiyue.reader.backend.db.AppJson
import com.yiyue.reader.backend.db.YiYueDatabase
import com.yiyue.reader.domain.model.BookLanguage
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable
private data class SiteRuleDto(
    val id: String = "",
    val hostPattern: String = "",
    val bookTitleSelector: String? = null,
    val titleSelector: String? = null,
    val authorSelector: String? = null,
    val contentSelector: String? = null,
    val nextPageSelector: String? = null,
    val nextChapterSelector: String? = null,
    val prevChapterSelector: String? = null,
    val choiceSelector: String? = null,
    val bodyParagraphs: Boolean = false,
    val metaFilter: Boolean = false,
    val strictVisibility: Boolean = false,
    val multiPageChapter: Boolean = false,
    val unwrapPre: Boolean = false,
    val metaContent: Boolean = false,
    val guessNextChapter: Boolean = false,
    val defaultLanguage: String = BookLanguage.ENGLISH.name,
)

@Serializable
private data class SitePatchRuleDto(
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

internal data class ParsedUrl(
    val scheme: String,
    val host: String,
    val port: Int,
    val rawPath: String,
    val rawQuery: String?,
)

internal fun parseHttpUrl(rawUrl: String): ParsedUrl? {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty()) return null
    return runCatching {
        val url = URL(trimmed)
        val scheme = url.protocol.orEmpty().lowercase()
        if (scheme != "http" && scheme != "https") return null
        val host = url.host.orEmpty().lowercase()
        if (host.isEmpty()) return null
        ParsedUrl(
            scheme = scheme,
            host = host,
            port = url.port,
            rawPath = url.path.orEmpty(),
            rawQuery = url.query,
        )
    }.getOrNull()
}

internal fun ParsedUrl.origin(): String {
    val omitPort = port == -1 || (scheme == "http" && port == 80) || (scheme == "https" && port == 443)
    return if (omitPort) "$scheme://$host" else "$scheme://$host:$port"
}

private fun decodeQueryComponent(raw: String): String =
    runCatching { URLDecoder.decode(raw, Charsets.UTF_8.name()) }.getOrDefault(raw)

private fun decodeUrlPath(rawPath: String): String {
    if (!rawPath.contains('%')) return rawPath
    return runCatching {
        URLDecoder.decode(rawPath.replace("+", "%2B"), Charsets.UTF_8.name())
    }.getOrDefault(rawPath.replace("%40", "@"))
}

internal fun ParsedUrl.queryParameters(): List<Pair<String, String>> {
    val query = rawQuery
    if (query.isNullOrEmpty()) return emptyList()
    return buildList {
        for (part in query.split('&')) {
            if (part.isEmpty()) continue
            val eqIdx = part.indexOf('=')
            val rawKey = if (eqIdx >= 0) part.substring(0, eqIdx) else part
            val rawVal = if (eqIdx >= 0) part.substring(eqIdx + 1) else ""
            val key = decodeQueryComponent(rawKey)
            if (key.isEmpty()) continue
            val value = decodeQueryComponent(rawVal)
            add(key to value)
        }
    }
}

internal fun ParsedUrl.queryParameter(name: String): String? =
    queryParameters().firstOrNull { it.first == name }?.second

internal fun ParsedUrl.buildUrl(
    path: String = rawPath,
    queryParams: List<Pair<String, String>>? = null,
): String {
    val normalizedPath = when {
        path.isEmpty() -> ""
        path.startsWith("/") -> path
        else -> "/$path"
    }
    val base = origin() + normalizedPath
    if (queryParams.isNullOrEmpty()) return base
    val encodedQuery = queryParams.joinToString("&") { (key, value) ->
        val encodedKey = URLEncoder.encode(key, "UTF-8").replace("+", "%20")
        val encodedValue = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
        "$encodedKey=$encodedValue"
    }
    return "$base?$encodedQuery"
}

data class SiteRule(
    val id: String,
    val hostRegex: Regex,
    val bookTitleSelector: String? = null,
    val titleSelector: String? = null,
    val authorSelector: String? = null,
    val contentSelector: String? = null,
    val nextPageSelector: String? = null,
    val nextChapterSelector: String? = null,
    val prevChapterSelector: String? = null,
    val choiceSelector: String? = null,
    val bodyParagraphs: Boolean = false,
    val metaFilter: Boolean = false,
    val strictVisibility: Boolean = false,
    val multiPageChapter: Boolean = false,
    val unwrapPre: Boolean = false,
    val metaContent: Boolean = false,
    val guessNextChapter: Boolean = false,
    val defaultLanguage: BookLanguage = BookLanguage.ENGLISH,
)

/**
 * 13+ 主流外文小说站点适配规则 + 同书归属识别 + 年龄确认穿透 + 元信息防误删过滤。
 * 移植并增强自原脚本。
 */
object SiteRules {

    @Volatile
    var runtimeWebViewUa: String? = null

    private val fallbackRules: List<SiteRule> = listOf(
        SiteRule(
            id = "mcstories",
            hostRegex = Regex("""(^|\.)mcstories\.com$""", RegexOption.IGNORE_CASE),
            bookTitleSelector = "h3.title, h2.title, .mc_title, article > h1, h1",
            titleSelector = "h3.title, h2.title, .mc_title, article > h1, h2, h1, .title",
            contentSelector = "#mcstories, article, div.story",
            bodyParagraphs = true,
            metaFilter = true,
            guessNextChapter = true,
        ),
        SiteRule(
            id = "literotica",
            hostRegex = Regex("""(^|\.)literotica\.com$""", RegexOption.IGNORE_CASE),
            bookTitleSelector = "h1[class*=\"_title\"], h1.headline, .b-story-header h1, .j_bm h1, h1",
            titleSelector = "h1[class*=\"_title\"], h1.headline, .b-story-header h1, .j_bm h1, h1",
            contentSelector = ".aa_ht > div, .aa_ht, .b-story-body-x > div, .b-story-body-x, [class*=\"_article__content\"], .panel.article",
            nextPageSelector = "a[class*=\"_pagination__item\"][title*=\"Next\"], a.l_bJ[title*=\"Next\"], .b-pager-next a[href*=\"?page=\"], a[rel=\"next\"][href*=\"?page=\"]",
            nextChapterSelector = "[class*=\"_series__next\"] a[href*=\"/s/\"], [class*=\"_ReadNext\"] a[href*=\"/s/\"], .b-pager-next a:not([href*=\"?page=\"]), a.b-Controls__next",
            prevChapterSelector = "[class*=\"_series__prev\"] a[href*=\"/s/\"], .b-pager-prev a:not([href*=\"?page=\"]), a.b-Controls__prev",
            multiPageChapter = true,
        ),
        SiteRule(
            id = "readonlymind",
            hostRegex = Regex("""(^|\.)readonlymind\.com$""", RegexOption.IGNORE_CASE),
            bookTitleSelector = ".chapter-overview > header h1, .story-overview h1, meta[property=\"og:title\"]",
            titleSelector = ".chapter-overview > header h2, .chapter-title, .chapter-overview > header h1",
            authorSelector = "meta[name=\"author\"], .chapter-overview > header h3 a, .chapter-overview a.author, .story-overview a.author",
            contentSelector = "section#chapter-content, #chapter-content, .chapter-prose:not(.author-note), .chapter-content",
            nextChapterSelector = ".chapter-navigation-next a, nav.chapter-navigation a[rel=\"next\"]",
            prevChapterSelector = ".chapter-navigation-previous a, nav.chapter-navigation a[rel=\"prev\"]",
            guessNextChapter = true,
        ),
        SiteRule(
            id = "ao3",
            hostRegex = Regex("""(^|\.)archiveofourown\.org$""", RegexOption.IGNORE_CASE),
            bookTitleSelector = "h2.title.heading, .preface h2.title",
            titleSelector = "#chapters > .chapter h3.title, h2.title.heading, h1",
            authorSelector = ".preface a[rel=\"author\"], h3.byline a[rel=\"author\"]",
            contentSelector = "#chapters > .chapter > div.userstuff[role=\"article\"], #chapters div.userstuff[role=\"article\"], #workskin div.userstuff",
            nextChapterSelector = "li.chapter.next a",
            prevChapterSelector = "li.chapter.previous a",
        ),
        SiteRule(
            id = "royalroad",
            hostRegex = Regex("""(^|\.)royalroad\.com$""", RegexOption.IGNORE_CASE),
            bookTitleSelector = ".fic-header h2, .fic-header h1, .fic-title h1",
            titleSelector = ".fic-header h1, h1.font-white, h1",
            authorSelector = ".fic-header h4 a, .fic-header a[href*=\"/profile/\"]",
            contentSelector = ".chapter-inner.chapter-content",
            nextChapterSelector = ".nav-buttons a[rel=\"next\"]",
            prevChapterSelector = ".nav-buttons a[rel=\"prev\"]",
            strictVisibility = true,
        ),
        SiteRule(
            id = "scribblehub",
            hostRegex = Regex("""(^|\.)scribblehub\.com$""", RegexOption.IGNORE_CASE),
            bookTitleSelector = ".chp_byauthor a[href*=\"/series/\"], .fic_title",
            titleSelector = ".chapter-title, h1",
            authorSelector = ".chp_byauthor a[href*=\"/profile/\"], .auth_name_fic",
            contentSelector = "#chp_raw",
            nextChapterSelector = "a.btn-next",
            prevChapterSelector = "a.btn-prev",
        ),
        SiteRule(
            id = "fanfiction",
            hostRegex = Regex("""(^|\.)fanfiction\.net$""", RegexOption.IGNORE_CASE),
            bookTitleSelector = "#profile_top b.xcontrast_txt",
            titleSelector = "#profile_top b.xcontrast_txt, h1",
            authorSelector = "#profile_top a.xcontrast_txt[href*=\"/u/\"]",
            contentSelector = "#storytext",
        ),
        SiteRule(
            id = "chyoa",
            hostRegex = Regex("""(^|\.)chyoa\.com$""", RegexOption.IGNORE_CASE),
            bookTitleSelector = ".story-head h1, header.question-header h1",
            titleSelector = "header.question-header h1, .story-head h1, h1",
            contentSelector = ".chapter-content",
            choiceSelector = ".question-content ul li a[href]",
        ),
        SiteRule(
            id = "syosetu",
            hostRegex = Regex("""(^|\.)syosetu\.com$""", RegexOption.IGNORE_CASE),
            bookTitleSelector = ".p-novel__title, .novel_title, .c-announce a[href*=\"/\"]",
            titleSelector = ".p-novel__subtitle, .novel_subtitle, .p-novel__title, h1",
            authorSelector = ".p-novel__author a, .novel_writername a",
            contentSelector = ".js-novel-text.p-novel__text--honbun, .p-novel__body, #novel_honbun",
            nextChapterSelector = ".c-pager__item--next, a.novelview_pager-next",
            prevChapterSelector = ".c-pager__item--before, a.novelview_pager-before",
            defaultLanguage = BookLanguage.JAPANESE,
        ),
        SiteRule(
            id = "kakuyomu",
            hostRegex = Regex("""(^|\.)kakuyomu\.jp$""", RegexOption.IGNORE_CASE),
            bookTitleSelector = "#contentMain-header-workTitle, .widget-workTitle",
            titleSelector = ".widget-episodeTitle, h1",
            authorSelector = "#contentMain-header-author a",
            contentSelector = ".widget-episodeBody",
            nextChapterSelector = "#contentMain-readNextEpisode, a[href*=\"/episodes/\"][rel=\"next\"]",
            prevChapterSelector = "#contentMain-readPreviousEpisode, a[href*=\"/episodes/\"][rel=\"prev\"]",
            defaultLanguage = BookLanguage.JAPANESE,
        ),
        SiteRule(
            id = "nifty",
            hostRegex = Regex("""(^|\.)nifty\.org$""", RegexOption.IGNORE_CASE),
            titleSelector = "h1, h2, title",
            unwrapPre = true,
            metaFilter = true,
        ),
        SiteRule(
            id = "wattpad",
            hostRegex = Regex("""(^|\.)wattpad\.com$""", RegexOption.IGNORE_CASE),
            titleSelector = "header h1, h2.part-title, h1",
            contentSelector = "pre > p, .panel-reading pre, [data-page-number]",
            nextChapterSelector = "a.next-part-link",
        ),
        SiteRule(
            id = "pixiv",
            hostRegex = Regex("""(^|\.)pixiv\.net$""", RegexOption.IGNORE_CASE),
            titleSelector = "h1, .title, [class*=\"title\"]",
            metaContent = true,
            defaultLanguage = BookLanguage.JAPANESE,
        ),
    )

    @Volatile
    var builtinRules: List<SiteRule> = fallbackRules

    @Volatile
    private var cachedRulesJson: String? = null

    fun init(context: Context) {
        runCatching {
            val rawJson = context.applicationContext.assets
                .open("rules/builtin_sites.json")
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
            val parsed = parseRulesJson(rawJson)
            if (parsed.isNotEmpty()) {
                builtinRules = parsed
                cachedRulesJson = rawJson
            }
        }
    }

    fun builtinRulesJson(): String {
        cachedRulesJson?.let { return it }
        return serializeRulesToJson(builtinRules)
    }

    private fun parseRulesJson(rawJson: String): List<SiteRule> {
        val dtos = AppJson.lenient.decodeFromString<List<SiteRuleDto>>(rawJson)
        return dtos.mapNotNull { dto ->
            val id = dto.id.trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val hostPattern = dto.hostPattern.trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val hostRegex = runCatching { Regex(hostPattern, RegexOption.IGNORE_CASE) }.getOrNull() ?: return@mapNotNull null
            val lang = runCatching { BookLanguage.valueOf(dto.defaultLanguage) }.getOrDefault(BookLanguage.ENGLISH)
            SiteRule(
                id = id,
                hostRegex = hostRegex,
                bookTitleSelector = dto.bookTitleSelector?.takeIf { it.isNotBlank() },
                titleSelector = dto.titleSelector?.takeIf { it.isNotBlank() },
                authorSelector = dto.authorSelector?.takeIf { it.isNotBlank() },
                contentSelector = dto.contentSelector?.takeIf { it.isNotBlank() },
                nextPageSelector = dto.nextPageSelector?.takeIf { it.isNotBlank() },
                nextChapterSelector = dto.nextChapterSelector?.takeIf { it.isNotBlank() },
                prevChapterSelector = dto.prevChapterSelector?.takeIf { it.isNotBlank() },
                choiceSelector = dto.choiceSelector?.takeIf { it.isNotBlank() },
                bodyParagraphs = dto.bodyParagraphs,
                metaFilter = dto.metaFilter,
                strictVisibility = dto.strictVisibility,
                multiPageChapter = dto.multiPageChapter,
                unwrapPre = dto.unwrapPre,
                metaContent = dto.metaContent,
                guessNextChapter = dto.guessNextChapter,
                defaultLanguage = lang,
            )
        }
    }

    private fun serializeRulesToJson(rules: List<SiteRule>): String {
        val dtos = rules.map { rule ->
            SiteRuleDto(
                id = rule.id,
                hostPattern = rule.hostRegex.pattern,
                bookTitleSelector = rule.bookTitleSelector,
                titleSelector = rule.titleSelector,
                authorSelector = rule.authorSelector,
                contentSelector = rule.contentSelector,
                nextPageSelector = rule.nextPageSelector,
                nextChapterSelector = rule.nextChapterSelector,
                prevChapterSelector = rule.prevChapterSelector,
                choiceSelector = rule.choiceSelector,
                bodyParagraphs = rule.bodyParagraphs,
                metaFilter = rule.metaFilter,
                strictVisibility = rule.strictVisibility,
                multiPageChapter = rule.multiPageChapter,
                unwrapPre = rule.unwrapPre,
                metaContent = rule.metaContent,
                guessNextChapter = rule.guessNextChapter,
                defaultLanguage = rule.defaultLanguage.name,
            )
        }
        return AppJson.fullWithNulls.encodeToString(dtos)
    }

    val contentSelectorHints = listOf(
        "article", "[role=\"article\"]", "main", "[role=\"main\"]",
        "#chapter-content", ".chapter-prose:not(.author-note)", ".chapter-content", ".chapter-inner", "#chp_raw",
        "#storytext", ".storytext", ".story-text", ".story-body", ".b-story-body-x", ".aa_ht",
        "#novel_honbun", ".p-novel__body", ".widget-episodeBody",
        ".entry-content", ".post-content", ".read-content", "#nr1", "#booktxt", "#txtcontent",
        ".prose", "#story", ".chapter", "#content", ".content",
    )

    val sceneBreakRegex = Regex("""^(?:[*＊✦✧★☆◆◇•·~～=\-_—─]{2,}|(?:\s*[*＊✦✧◆◇•·~～\-]\s*){3,}|#{3,})$""")
    val noiseRegex = Regex(
        """\b(?:ad|ads|advert|advertisement|sponsor|sponsored|banner|promo|related|recommend|comments?|disqus|respond|reply|share|social|follow|subscribe|newsletter|sidebar|widget|footer|copyright|breadcrumb|pagination|pager|nav-links|post-navigation|cookie|consent|popup|modal|login-prompt|donate|patreon|author-bio|age-verification|age-gate|adult-gate|nsfw-gate|gdpr|paywall)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val nonChapterPathRegex = Regex(
        """/(?:login|logout|signin|signup|register|search|tags?|categor(?:y|ies)|authors?|users?|members?|profile|account|settings|donate|patreon|ko-fi|discord|privacy|terms|contact|report|abuse|comments?|reviews?|bookmarks?|feed|rss)(?:/|$)""",
        RegexOption.IGNORE_CASE,
    )
    private val staticExtRegex = Regex(
        """\.(?:jpg|jpeg|png|gif|webp|svg|ico|css|js|mjs|json|xml|pdf|zip|rar|7z|epub|mobi|mp3|mp4|webm)$""",
        RegexOption.IGNORE_CASE,
    )
    private val trackingQueryParamRegex = Regex(
        """^(?:utm_\w+|aa_ht|fbclid|gclid|igshid|spm|from|ref|source|_t|confirm_adult|view_adult)$""",
        RegexOption.IGNORE_CASE,
    )
    private val readonlyMindPathRegex = Regex("""^/@[^/]+/[^/]+(?:/\d+)?$""")
    private val indexHtmlPathRegex = Regex("""^(.+)/index\.html?$""", RegexOption.IGNORE_CASE)
    private val trailingIndexHtmlRegex = Regex("""/index\.html?$""", RegexOption.IGNORE_CASE)
    private val numberedChapterPathRegex = Regex(
        """^(.+?)/(?:(?:ch(?:ap(?:ter)?)?|part|pt|ep(?:isode)?|vol(?:ume)?|sec(?:tion)?)[-_]?)?\d+(?:[-_]\d+)?(?:\.html?)?$""",
        RegexOption.IGNORE_CASE,
    )
    private val dirSlugChapterHtmlRegex = Regex(
        """^(.+/([^/]+))/([^/]+?)[-_]?\d+(?:[-_]\d+)?\.html?$""",
        RegexOption.IGNORE_CASE,
    )
    private val mcstoriesReservedDirs = setOf(
        "titles",
        "authors",
        "tags",
        "readerspicks",
        "search",
        "images",
        "cdn-cgi",
    )

    fun match(url: String, db: YiYueDatabase? = null): SiteRule? {
        val host = parseHttpUrl(url)?.host.orEmpty()
        if (host.isEmpty()) return null
        val base = builtinRules.firstOrNull { it.hostRegex.containsMatchIn(host) }
        val patch = db?.getSitePatch(host) ?: return base
        val dto = runCatching { AppJson.lenient.decodeFromString<SitePatchRuleDto>(patch.ruleJson) }.getOrNull() ?: return base
        return SiteRule(
            id = dto.id?.takeIf { it.isNotBlank() } ?: base?.id ?: "$host-ai",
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

    fun cleanUrl(rawUrl: String): String {
        val normalizedInput = rawUrl.trim().replace("%40", "@")
        val parsed = parseHttpUrl(normalizedInput) ?: return rawUrl
        val rawEncodedPath = parsed.rawPath.replace("%40", "@")
        val normPath = when {
            rawEncodedPath.isEmpty() -> ""
            rawEncodedPath.length > 1 && rawEncodedPath.endsWith("/") -> rawEncodedPath.trimEnd('/')
            else -> rawEncodedPath
        }
        val keptParams = parsed.queryParameters()
            .filterNot { (name, _) -> trackingQueryParamRegex.matches(name) }
            .sortedBy { it.first }
        return parsed.buildUrl(path = normPath, queryParams = keptParams)
    }

    /** 生成用于后台 HTTP 抓取的 URL：保留 @ 路径并为需要的站点补齐规范后缀/参数 */
    fun toFetchUrl(rawUrl: String): String {
        val cleaned = cleanUrl(rawUrl)
        val parsed = parseHttpUrl(cleaned) ?: return cleaned
        return when {
            parsed.host.endsWith("readonlymind.com") -> {
                val path = parsed.rawPath.replace("%40", "@")
                if (readonlyMindPathRegex.matches(path) && !path.endsWith("/")) {
                    parsed.buildUrl(path = "$path/", queryParams = parsed.queryParameters())
                } else {
                    cleaned
                }
            }
            parsed.host.endsWith("archiveofourown.org") -> {
                if (parsed.queryParameter("view_adult") == null) {
                    parsed.buildUrl(
                        path = parsed.rawPath.replace("%40", "@"),
                        queryParams = parsed.queryParameters() + ("view_adult" to "true"),
                    )
                } else {
                    cleaned
                }
            }
            else -> cleaned
        }
    }

    fun chapterStoryKey(rawUrl: String): String {
        val parsed = parseHttpUrl(rawUrl) ?: return rawUrl
        val origin = parsed.origin()
        val path = decodeUrlPath(parsed.rawPath).trimEnd('/').ifEmpty { "/" }
        val host = parsed.host

        // 通用 /@author/story(/chapter) 结构（兼容 Fediverse / WriteFreely / ReadOnlyMind 等各类创作站）
        Regex("""^(/@[^/]+/[^/]+)(?:/\d+.*)?$""").find(path)?.let {
            return origin + it.groupValues[1]
        }
        Regex("""^(/works/\d+)(?:/chapters/\d+)?$""", RegexOption.IGNORE_CASE).find(path)?.let {
            return origin + it.groupValues[1]
        }
        Regex("""^(/fiction/\d+)(?:/[^/]+)?(?:/chapter/\d+(?:/[^/]+)?)?$""", RegexOption.IGNORE_CASE).find(path)?.let {
            return origin + it.groupValues[1]
        }
        Regex("""^(/s/\d+)(?:/\d+(?:/.*)?)?$""", RegexOption.IGNORE_CASE).find(path)?.let {
            return origin + it.groupValues[1]
        }
        Regex("""^/(?:read|series)/(\d+)""", RegexOption.IGNORE_CASE).find(path)?.let {
            return "$origin/series/${it.groupValues[1]}"
        }
        Regex("""^(/works/\d+)(?:/episodes/\d+)?$""", RegexOption.IGNORE_CASE).find(path)?.let {
            return origin + it.groupValues[1]
        }
        if (host.endsWith("literotica.com")) {
            Regex("""^/s/([a-z0-9-]+?)(?:-(?:ch|chap|chapter|pt|part)-\d+|-\d{1,3})?$""", RegexOption.IGNORE_CASE).find(path)?.let {
                return "$origin/s/${it.groupValues[1]}"
            }
        }
        // mcstories.com 每本小说位于独立的一级目录 /<StorySlug>/ 下（含 index.html 与 <StorySlug>1.html / 2.html）
        if (host.endsWith("mcstories.com")) {
            Regex("""^/([^/]+)(?:/.*)?$""").find(path)?.let { m ->
                val storyDir = m.groupValues[1]
                if (!storyDir.contains('.') && storyDir.lowercase() !in mcstoriesReservedDirs) {
                    return "$origin/$storyDir"
                }
            }
        }
        // 通用目录页 /<story>/index.html -> /<story>
        indexHtmlPathRegex.find(path)?.let {
            return origin + it.groupValues[1]
        }
        // 通用数字/前缀章节路径（/1.html、/chapter-2.html、/part1.html、/ep03.html 等）
        numberedChapterPathRegex.find(path)?.let {
            return origin + it.groupValues[1]
        }
        // 通用独立作品目录下同前缀编号章节（/<StoryDir>/<StorySlug>1.html、/<StoryDir>/<StorySlug>_02.html）
        dirSlugChapterHtmlRegex.find(path)?.let { m ->
            val dirPath = m.groupValues[1]
            val parentDir = m.groupValues[2].lowercase().replace(Regex("""[^a-z0-9]"""), "")
            val fileStem = m.groupValues[3].lowercase().replace(Regex("""[^a-z0-9]"""), "")
            if (parentDir.length >= 3 && fileStem.length >= 3 &&
                (fileStem == parentDir || fileStem.startsWith(parentDir) || parentDir.startsWith(fileStem))
            ) {
                return origin + dirPath
            }
        }
        return origin + path
    }

    /** 判断 URL 是否指向该作品的目录索引页（如 /<StoryDir>、/<StoryDir>/ 或 /<StoryDir>/index.html） */
    fun isTocIndexUrl(candidate: String, storyKey: String): Boolean {
        val cleanCand = cleanUrl(candidate)
        val cleanKey = cleanUrl(storyKey)
        if (cleanCand == cleanKey) return true
        val parsed = parseHttpUrl(cleanCand) ?: return false
        val path = decodeUrlPath(parsed.rawPath).trimEnd('/')
        val m = indexHtmlPathRegex.find(path) ?: return false
        return cleanUrl(parsed.origin() + m.groupValues[1]) == cleanKey
    }

    fun isSameStoryUrl(candidate: String, originUrl: String, storyKey: String = chapterStoryKey(originUrl)): Boolean {
        val candUrl = parseHttpUrl(candidate) ?: return false
        val origUrl = parseHttpUrl(originUrl) ?: return false
        if (candUrl.host != origUrl.host) return false
        val path = decodeUrlPath(candUrl.rawPath).trimEnd('/')
        if (staticExtRegex.containsMatchIn(path) || nonChapterPathRegex.containsMatchIn(path)) return false
        if (trailingIndexHtmlRegex.containsMatchIn(path)) return false
        val host = candUrl.host
        if (host.endsWith("mcstories.com") && cleanUrl(candidate) == cleanUrl(storyKey)) return false
        val origPath = decodeUrlPath(origUrl.rawPath).trimEnd('/')
        if (Regex("""^/@[^/]+/[^/]+(?:/.*)?$""").matches(origPath)) {
            return Regex("""^/@[^/]+/[^/]+/\d+$""").matches(path) && chapterStoryKey(candidate) == storyKey
        }
        if (chapterStoryKey(candidate) == storyKey) return true
        if (host.endsWith("literotica.com") && Regex("""^/s/[a-z0-9-]+$""", RegexOption.IGNORE_CASE).matches(path)) return true
        if (host.endsWith("chyoa.com") && Regex("""^/chapter/""", RegexOption.IGNORE_CASE).containsMatchIn(path)) return true
        return false
    }

    private val ageGateOrErrorRegex = Regex(
        """(?:age\s+verification|verify\s+your\s+age|confirm\s+your\s+age|adult\s+content\s+warning|this\s+story\s+contains\s+adult|are\s+you\s+(?:over|at\s+least)\s+18|just\s+a\s+moment|attention\s+required|checking\s+your\s+browser|access\s+denied|404\s+not\s+found|需要年龄验证|年龄验证|年[龄齡][确確]认|请确认年龄|章节抓取失败|未命名章节)""",
        RegexOption.IGNORE_CASE,
    )

    fun isAgeGateOrErrorText(text: String?): Boolean {
        val s = text?.trim().orEmpty()
        if (s.isEmpty()) return true
        return ageGateOrErrorRegex.containsMatchIn(s)
    }

    fun humanizeSlugFromUrl(rawUrl: String): String? {
        val parsed = parseHttpUrl(rawUrl) ?: return null
        val segments = decodeUrlPath(parsed.rawPath).trim('/').split('/').filter { it.isNotBlank() }
        val candidate = when {
            segments.size >= 2 && segments.last().all { it.isDigit() } -> segments[segments.size - 2]
            segments.size >= 2 && segments.first().startsWith("@") -> segments[1]
            else -> segments.lastOrNull()
        } ?: return null
        if (candidate.all { it.isDigit() } || candidate.length < 2) return null
        val spaced = candidate
            .replace(Regex("""[-_]+"""), " ")
            .replace(Regex("""([a-z])([A-Z])"""), "$1 $2")
            .trim()
        return spaced.takeIf { it.isNotBlank() }
    }

    fun detectLanguage(sample: String, fallback: BookLanguage = BookLanguage.ENGLISH): BookLanguage {
        val hasHiraganaOrKatakana = sample.any { it in '\u3040'..'\u30FF' }
        return if (hasHiraganaOrKatakana) BookLanguage.JAPANESE else fallback
    }

    private val invisibleCharsRegex = Regex("""[\u200b-\u200d\ufeff]""")
    private val blankLineSplitRegex = Regex("""\n\s*\n+""")
    private val trailingLineSpacesRegex = Regex("""[ \t]+\n""")

    fun normalizeParagraph(text: String): String =
        text.replace('\u00a0', ' ')
            .replace(invisibleCharsRegex, "")
            .replace("\r", "")
            .replace(trailingLineSpacesRegex, "\n")
            .trim()

    /**
     * 共享智能拆段：将单节点内用 `<br><br>` / `pre-wrap` 空行 / 超长单 `<br>` 正文墙粘连的多段内容拆分为独立段落，
     * 同时保护短诗歌、短书信等少于 4 行或短行片段不被误拆。
     */
    fun splitGluedParagraphs(text: String): List<String> {
        val normalized = text
            .replace('\u00a0', ' ')
            .replace(invisibleCharsRegex, "")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .trim()
        if (normalized.isEmpty()) return emptyList()

        val segments = normalized
            .split(blankLineSplitRegex)
            .map { seg -> seg.replace(trailingLineSpacesRegex, "\n").trim() }
            .filter { it.isNotEmpty() }

        val out = ArrayList<String>(segments.size)
        for (seg in segments) {
            if (!seg.contains('\n')) {
                out.add(seg)
                continue
            }
            val lines = seg.split('\n')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (lines.isEmpty()) continue
            val avgLen = lines.sumOf { it.length }.toDouble() / lines.size
            val isLongSingleBrWall = lines.size >= 4 && (seg.length >= 420 || lines.size >= 8 || avgLen >= 45.0)
            if (isLongSingleBrWall) {
                out.addAll(lines)
            } else {
                out.add(lines.joinToString("\n"))
            }
        }
        return out
    }

    fun unwrapHardWrappedText(raw: String): List<String> {
        val normalized = raw.replace('\u00a0', ' ').replace("\r", "")
        val blocks = normalized.split(Regex("""\n\s*\n""")).map { it.trim() }.filter { it.isNotEmpty() }
        if (blocks.size < 2) {
            return normalized.split('\n').map { normalizeParagraph(it) }.filter { it.isNotEmpty() }
        }
        return blocks.mapNotNull { block ->
            val lines = block.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
            when {
                lines.isEmpty() -> null
                lines.size == 1 -> lines[0]
                else -> {
                    val avg = lines.sumOf { it.length }.toDouble() / lines.size
                    if (avg in 35.0..90.0) lines.joinToString(" ").replace(Regex("""\s{2,}"""), " ").trim()
                    else lines.joinToString("\n")
                }
            }
        }
    }

    fun isBoundaryMetaParagraph(text: String, index: Int, total: Int): Boolean {
        val nearStart = index < 8
        val nearEnd = index >= (total - 5).coerceAtLeast(0)
        if (!nearStart && !nearEnd) return false
        val clean = text.trim()
        if (clean.length > 220) return false
        if (nearStart) {
            if (Regex("""^(?:disclaimer|copyright|legal\s+notice|archive\s+notes?|author'?s?\s+notes?|intro\s*comments?|synopsis|summary|tags?|codes?|categories|warnings?)\s*[:：\-—]""", RegexOption.IGNORE_CASE).containsMatchIn(clean)) return true
            if (Regex("""^copyright\s+(?:©|\(c\)|\d{4}|by\b)""", RegexOption.IGNORE_CASE).containsMatchIn(clean)) return true
            if (clean.length <= 75 &&
                Regex("""^by\s+[A-Za-z0-9_@.\-' ]+$""", RegexOption.IGNORE_CASE).matches(clean) &&
                !Regex("""^by\s+(?:the|then|now|far|all|some|any|most|no|this|that|these|those|my|his|her|our|their|its|morning|night|noon|evening|midnight|dawn|dusk|time|way)\b""", RegexOption.IGNORE_CASE).containsMatchIn(clean)
            ) {
                return true
            }
        }
        if (nearEnd) {
            if (clean.length <= 120 && Regex("""^(?:end\s+of\s+(?:part|chapter|book)|to\s+be\s+continued\.{0,3}|send\s+feedback\s+to\b|comments?\s+and\s+feedback\b|return\s+to\s+(?:index|top|story))""", RegexOption.IGNORE_CASE).containsMatchIn(clean)) {
                return true
            }
        }
        return false
    }

    private val plainHiraganaRubyRegex = Regex("""^[\u3040-\u309Fー・\s]+$""")
    private val nonStandardCssPseudoRegex = Regex(
        """:(?:contains\w*|matches\w*)\b|:(?:gt|lt|eq)\s*\(""",
        RegexOption.IGNORE_CASE,
    )
    private val overbroadContentSelectors = setOf(
        "body", "html", "div", "*", "section", "main", "p",
        "article > div", "body > div", "html > body",
    )
    private val pureGenericTagChainRegex = Regex(
        """^(?:div|span|p|body|html)(?:\s*[>+~]?\s*(?:div|span|p|body|html))*$""",
    )

    fun effectiveTextLength(text: String): Double {
        var score = 0.0
        for (ch in text) {
            val code = ch.code
            score += when {
                code in 0x3040..0x30FF ||
                    code in 0x3400..0x9FFF ||
                    code in 0xAC00..0xD7AF ||
                    code in 0xF900..0xFAFF -> 2.5
                ch.isWhitespace() -> 0.5
                else -> 1.0
            }
        }
        return score
    }

    fun isRubyGloss(base: String, rt: String): Boolean {
        val cleanBase = normalizeParagraph(base)
        val cleanRt = normalizeParagraph(rt)
        if (cleanBase.isEmpty() || cleanRt.isEmpty() || cleanRt == cleanBase) return false
        if (plainHiraganaRubyRegex.matches(cleanRt)) return false
        return cleanRt.any { ch ->
            val code = ch.code
            code in 0x30A1..0x30FA ||
                code in 0xFF66..0xFF9F ||
                ch in 'A'..'Z' ||
                ch in 'a'..'z' ||
                code in 0xFF21..0xFF3A ||
                code in 0xFF41..0xFF5A ||
                code in 0x3400..0x9FFF ||
                code in 0xF900..0xFAFF
        }
    }

    fun isStandardBrowserCssSelector(selector: String): Boolean {
        val clean = selector.trim()
        if (clean.isEmpty() || clean.length > 400) return false
        if (clean.any { it == ';' || it == '{' || it == '}' }) return false
        if (nonStandardCssPseudoRegex.containsMatchIn(clean)) return false
        val parts = clean.split(',').map { it.trim() }
        if (parts.isEmpty() || parts.any { it.isEmpty() }) return false
        return true
    }

    fun isOverbroadContentSelector(selector: String): Boolean {
        val parts = selector.split(',')
            .map { part ->
                part.trim()
                    .lowercase()
                    .replace(Regex("""\s*>\s*"""), " > ")
                    .replace(Regex("""\s+"""), " ")
            }
            .filter { it.isNotEmpty() }
        if (parts.isEmpty()) return true
        return parts.all { part ->
            part in overbroadContentSelectors || pureGenericTagChainRegex.matches(part)
        }
    }
}
