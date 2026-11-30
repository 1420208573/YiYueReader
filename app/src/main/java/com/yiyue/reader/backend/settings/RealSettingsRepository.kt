package com.yiyue.reader.backend.settings

import android.content.Context
import android.net.Uri
import com.yiyue.reader.backend.db.KeystoreVault
import com.yiyue.reader.backend.db.SitePatchRecord
import com.yiyue.reader.backend.db.YiYueDatabase
import com.yiyue.reader.backend.db.optNullableString
import com.yiyue.reader.backend.db.parseStringList
import com.yiyue.reader.backend.extractor.SiteRules
import com.yiyue.reader.backend.translator.LlmHttpClient
import com.yiyue.reader.domain.contract.SettingsRepository
import com.yiyue.reader.domain.model.ApiConfig
import com.yiyue.reader.domain.model.AppSettings
import com.yiyue.reader.domain.model.Book
import com.yiyue.reader.domain.model.BookLanguage
import com.yiyue.reader.domain.model.BookStatus
import com.yiyue.reader.domain.model.Bookmark
import com.yiyue.reader.domain.model.CacheStats
import com.yiyue.reader.domain.model.ConnectionTestResult
import com.yiyue.reader.domain.model.Gender
import com.yiyue.reader.domain.model.GlossaryCategory
import com.yiyue.reader.domain.model.GlossaryEntry
import com.yiyue.reader.domain.model.UsageStats
import java.io.BufferedInputStream
import java.util.UUID
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * 真实设置、测速、字数账单、防社死脱敏分享与个人备份仓库。
 */
class RealSettingsRepository(
    private val context: Context,
    private val vault: KeystoreVault,
    private val db: YiYueDatabase,
    private val llmClient: LlmHttpClient,
) : SettingsRepository {

    private val _settings = MutableStateFlow(vault.loadSettings())
    override val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    override suspend fun update(transform: (AppSettings) -> AppSettings) {
        withContext(Dispatchers.IO) {
            _settings.update { cur ->
                val next = transform(cur)
                vault.saveSettings(next)
                next
            }
        }
    }

    override suspend fun fetchModels(config: ApiConfig): List<String> =
        llmClient.fetchModels(config)

    override suspend fun testConnection(config: ApiConfig): ConnectionTestResult =
        llmClient.testConnection(config)

    override fun observeUsage(): Flow<UsageStats> =
        db.observe(YiYueDatabase.T_USAGE) { it.readUsageStats() }

    override suspend fun resetUsage() = withContext(Dispatchers.IO) {
        db.resetUsageStats()
    }

    override fun observeCacheStats(): Flow<CacheStats> =
        db.observe(YiYueDatabase.T_BOOKS, YiYueDatabase.T_CHAPTERS, YiYueDatabase.T_BLOCKS, YiYueDatabase.T_WEB_CACHE) {
            it.readCacheStats()
        }

    override suspend fun clearUncollectedCache(): String = withContext(Dispatchers.IO) {
        val (removedBooks, removedInline) = db.clearUncollectedCache()
        // 清理临时 HTTP 图片与缓存文件，绝不触碰 Cookie 与登录态
        runCatching { context.cacheDir?.deleteRecursively() }
        if (removedBooks == 0 && removedInline == 0) {
            "当前没有需要清理的未入书架缓存（书架书籍已安全保留）"
        } else {
            "已清理 $removedBooks 本未入书架临时书籍与 $removedInline 条网页直译缓存，书架内容完好保留"
        }
    }

    /**
     * 脱敏分享包：
     * 强制只导出「网站适配补丁」与「非私密书架书籍的词典」，
     * 绝不包含 API Key、私密书架藏书、个人书签与阅读记录。
     */
    override suspend fun exportShareable(target: Uri): String = withContext(Dispatchers.IO) {
        val patches = db.listSitePatches()
        val publicGlossary = db.listAllPublicGlossaryWithMeta()
        val publicWorldviews = db.listBooks().filter { !it.isPrivate && !it.worldviewNote.isNullOrBlank() }
        val root = JSONObject().apply {
            put("type", "yiyue_share_v1")
            put("exportedAt", System.currentTimeMillis())
            put(
                "sitePatches",
                JSONArray().apply {
                    patches.forEach { p ->
                        put(
                            JSONObject().apply {
                                put("hostname", p.hostname)
                                put("ruleJson", p.ruleJson)
                                put("reason", p.reason)
                            },
                        )
                    }
                },
            )
            put(
                "worldviews",
                JSONArray().apply {
                    publicWorldviews.forEach { b ->
                        put(
                            JSONObject().apply {
                                put("bookId", b.id)
                                put("sourceUrl", SiteRules.cleanUrl(b.sourceUrl))
                                put("titleOriginal", b.titleOriginal)
                                put("worldviewNote", b.worldviewNote)
                            },
                        )
                    }
                },
            )
            put(
                "glossary",
                JSONArray().apply {
                    publicGlossary.forEach { (g, srcUrl, origTitle) ->
                        put(
                            JSONObject().apply {
                                put("bookId", g.bookId)
                                put("sourceUrl", SiteRules.cleanUrl(srcUrl))
                                put("titleOriginal", origTitle)
                                put("original", g.original)
                                put("translation", g.translation)
                                put("category", g.category.name)
                                if (g.gender != null) put("gender", g.gender.name)
                                put("note", g.note)
                            },
                        )
                    }
                },
            )
        }
        context.contentResolver.openOutputStream(target)?.use { out ->
            out.write(root.toString(2).toByteArray(Charsets.UTF_8))
        } ?: error("无法写入分享文件")

        "已生成脱敏分享包（含 ${patches.size} 条站点规则、${publicWorldviews.size} 本世界观设定、${publicGlossary.size} 条公开词典，已自动剔除密钥与私密记录）"
    }

    override suspend fun exportFullBackup(target: Uri): String = withContext(Dispatchers.IO) {
        val books = db.listBooks().filter { it.inShelf }
        val tags = db.listTags()
        val bookmarks = db.listBookmarks()
        val patches = db.listSitePatches()
        var totalExportedChapters = 0

        context.contentResolver.openOutputStream(target)?.bufferedWriter(Charsets.UTF_8)?.use { writer ->
            writer.write("{\"type\":\"yiyue_backup_v2\",\"exportedAt\":${System.currentTimeMillis()},")
            writer.write("\"tags\":${JSONArray(tags)},")
            writer.write(
                "\"bookmarks\":${
                    JSONArray().apply {
                        bookmarks.forEach { bm ->
                            put(
                                JSONObject()
                                    .put("id", bm.id)
                                    .put("title", bm.title)
                                    .put("url", bm.url)
                                    .put("createdAt", bm.createdAt),
                            )
                        }
                    }
                },",
            )
            writer.write(
                "\"sitePatches\":${
                    JSONArray().apply {
                        patches.forEach { p ->
                            put(
                                JSONObject()
                                    .put("hostname", p.hostname)
                                    .put("ruleJson", p.ruleJson)
                                    .put("reason", p.reason),
                            )
                        }
                    }
                },",
            )
            writer.write("\"books\":[")
            books.forEachIndexed { idx, b ->
                if (idx > 0) writer.write(",")
                val gloss = db.listGlossary(b.id)
                val chaptersArr = db.exportBookChaptersJson(b.id)
                totalExportedChapters += chaptersArr.length()
                val bookObj = JSONObject().apply {
                    put("id", b.id)
                    if (b.titleZh != null) put("titleZh", b.titleZh)
                    put("titleOriginal", b.titleOriginal)
                    put("author", b.author)
                    put("sourceSite", b.sourceSite)
                    put("sourceUrl", b.sourceUrl)
                    put("language", b.language.name)
                    put("status", b.status.name)
                    put("tags", JSONArray(b.tags))
                    put("isPrivate", b.isPrivate)
                    put("inShelf", true)
                    put("totalChapters", b.totalChapters)
                    put("translatedChapters", b.translatedChapters)
                    put("readingChapterIndex", b.readingChapterIndex)
                    put("readingParagraphIndex", b.readingParagraphIndex)
                    put("readingScrollOffset", b.readingScrollOffset)
                    if (!b.worldviewNote.isNullOrBlank()) put("worldviewNote", b.worldviewNote)
                    if (b.readingChapterTitle != null) put("readingChapterTitle", b.readingChapterTitle)
                    put("lastReadAt", b.lastReadAt)
                    put(
                        "glossary",
                        JSONArray().apply {
                            gloss.forEach { g ->
                                put(
                                    JSONObject()
                                        .put("id", g.id)
                                        .put("original", g.original)
                                        .put("translation", g.translation)
                                        .put("category", g.category.name)
                                        .put("note", g.note)
                                        .apply { if (g.gender != null) put("gender", g.gender.name) },
                                )
                            }
                        },
                    )
                    put("chapters", chaptersArr)
                }
                writer.write(bookObj.toString())
            }
            writer.write("]}")
            writer.flush()
        } ?: error("无法写入备份文件")

        "已保存完整个人备份（${books.size} 本书、$totalExportedChapters 章正文与译文、${bookmarks.size} 个书签、${patches.size} 条站点规则）"
    }

    override suspend fun importBackup(source: Uri): String = withContext(Dispatchers.IO) {
        val raw = context.contentResolver.openInputStream(source)?.use { rawStream ->
            val pb = BufferedInputStream(rawStream)
            pb.mark(4)
            val b0 = pb.read()
            val b1 = pb.read()
            pb.reset()
            val decodedStream = if (b0 == 0x1f && b1 == 0x8b) GZIPInputStream(pb) else pb
            decodedStream.bufferedReader(Charsets.UTF_8).readText()
        } ?: return@withContext "无法读取所选文件"

        val root = runCatching { JSONObject(raw) }.getOrElse {
            return@withContext "文件格式无效，不是有效的 JSON 备份"
        }

        val patchArr = root.optJSONArray("sitePatches") ?: JSONArray()
        var importedPatches = 0
        for (i in 0 until patchArr.length()) {
            val p = patchArr.optJSONObject(i) ?: continue
            val host = p.optString("hostname", "").trim()
            val ruleJson = p.optString("ruleJson", "").trim()
            if (host.isNotEmpty() && ruleJson.isNotEmpty()) {
                db.upsertSitePatch(SitePatchRecord(host, ruleJson, p.optString("reason", ""), System.currentTimeMillis()))
                importedPatches++
            }
        }

        if (root.optString("type") == "yiyue_share_v1") {
            val allLocalBooks = db.listBooks()
            val wvArr = root.optJSONArray("worldviews") ?: JSONArray()
            var wvCount = 0
            for (i in 0 until wvArr.length()) {
                val w = wvArr.optJSONObject(i) ?: continue
                val rawBookId = w.optString("bookId", "")
                val srcUrl = w.optString("sourceUrl", "")
                val origTitle = w.optString("titleOriginal", "")
                val wvNote = w.optString("worldviewNote", "").trim()
                if (wvNote.isEmpty()) continue
                val matchedBook = (if (rawBookId.isNotEmpty()) db.getBook(rawBookId) else null)
                    ?: (if (srcUrl.isNotEmpty()) db.findBookBySourceUrl(srcUrl) else null)
                    ?: (if (origTitle.isNotEmpty()) allLocalBooks.firstOrNull { it.titleOriginal.equals(origTitle, ignoreCase = true) } else null)
                if (matchedBook != null && matchedBook.worldviewNote.isNullOrBlank()) {
                    db.updateBookWorldview(matchedBook.id, wvNote)
                    wvCount++
                }
            }

            val gArr = root.optJSONArray("glossary") ?: JSONArray()
            var gCount = 0
            for (i in 0 until gArr.length()) {
                val g = gArr.optJSONObject(i) ?: continue
                val rawBookId = g.optString("bookId", "")
                val srcUrl = g.optString("sourceUrl", "")
                val origTitle = g.optString("titleOriginal", "")
                val orig = g.optString("original", "").trim()
                val trans = g.optString("translation", "").trim()
                if (orig.isEmpty() || trans.isEmpty()) continue

                val matchedBook = (if (rawBookId.isNotEmpty()) db.getBook(rawBookId) else null)
                    ?: (if (srcUrl.isNotEmpty()) db.findBookBySourceUrl(srcUrl) else null)
                    ?: (if (origTitle.isNotEmpty()) allLocalBooks.firstOrNull { it.titleOriginal.equals(origTitle, ignoreCase = true) } else null)

                if (matchedBook != null) {
                    val prev = db.findGlossaryEntry(matchedBook.id, orig)
                    db.upsertGlossary(
                        GlossaryEntry(
                            id = prev?.id ?: UUID.randomUUID().toString(),
                            bookId = matchedBook.id,
                            original = orig,
                            translation = trans,
                            category = runCatching { GlossaryCategory.valueOf(g.optString("category")) }.getOrDefault(GlossaryCategory.CHARACTER),
                            gender = g.optNullableString("gender")?.let { runCatching { Gender.valueOf(it) }.getOrNull() } ?: prev?.gender,
                            note = g.optString("note", "").ifBlank { prev?.note.orEmpty() },
                        ),
                    )
                    gCount++
                }
            }
            return@withContext "已导入脱敏分享包：$importedPatches 条站点规则，$wvCount 本世界观设定，$gCount 条匹配到本地书籍的词典"
        }

        val tagsArr = root.optJSONArray("tags") ?: JSONArray()
        for (i in 0 until tagsArr.length()) {
            db.createTag(tagsArr.optString(i, ""))
        }

        val bmArr = root.optJSONArray("bookmarks") ?: JSONArray()
        var bmCount = 0
        for (i in 0 until bmArr.length()) {
            val b = bmArr.optJSONObject(i) ?: continue
            val u = b.optString("url", "")
            if (u.isNotBlank()) {
                db.addBookmark(Bookmark(b.optString("id", UUID.randomUUID().toString()), b.optString("title", u), u, b.optLong("createdAt", System.currentTimeMillis())))
                bmCount++
            }
        }

        val booksArr = root.optJSONArray("books") ?: JSONArray()
        var bookCount = 0
        var chapterCount = 0
        for (i in 0 until booksArr.length()) {
            val obj = booksArr.optJSONObject(i) ?: continue
            val id = obj.optString("id", "").ifBlank { continue }
            val book = Book(
                id = id,
                titleZh = obj.optNullableString("titleZh"),
                titleOriginal = obj.optString("titleOriginal", "未命名"),
                author = obj.optString("author", ""),
                sourceSite = obj.optString("sourceSite", ""),
                sourceUrl = obj.optString("sourceUrl", "https://example.com/$id"),
                language = runCatching { BookLanguage.valueOf(obj.optString("language")) }.getOrDefault(BookLanguage.ENGLISH),
                status = runCatching { BookStatus.valueOf(obj.optString("status")) }.getOrDefault(BookStatus.UNKNOWN),
                tags = obj.optJSONArray("tags")?.toString().parseStringList(),
                isPrivate = obj.optBoolean("isPrivate", false),
                totalChapters = obj.optInt("totalChapters", 0),
                translatedChapters = obj.optInt("translatedChapters", 0),
                readingChapterIndex = obj.optInt("readingChapterIndex", 0),
                readingParagraphIndex = obj.optInt("readingParagraphIndex", 0),
                readingScrollOffset = obj.optInt("readingScrollOffset", 0),
                inShelf = obj.optBoolean("inShelf", true),
                worldviewNote = obj.optNullableString("worldviewNote"),
                readingChapterTitle = obj.optNullableString("readingChapterTitle"),
                lastReadAt = obj.optLong("lastReadAt", System.currentTimeMillis()),
            )
            // 无损合并书籍，绝不触发 ON DELETE CASCADE
            val resolvedBookId = db.mergeBookFromBackup(book)
            bookCount++

            val gArr = obj.optJSONArray("glossary") ?: JSONArray()
            for (j in 0 until gArr.length()) {
                val g = gArr.optJSONObject(j) ?: continue
                val orig = g.optString("original", "")
                val trans = g.optString("translation", "")
                if (orig.isNotBlank() && trans.isNotBlank()) {
                    db.upsertGlossary(
                        GlossaryEntry(
                            id = g.optString("id", UUID.randomUUID().toString()),
                            bookId = resolvedBookId,
                            original = orig,
                            translation = trans,
                            category = runCatching { GlossaryCategory.valueOf(g.optString("category")) }.getOrDefault(GlossaryCategory.CHARACTER),
                            gender = g.optNullableString("gender")?.let { runCatching { Gender.valueOf(it) }.getOrNull() },
                            note = g.optString("note", ""),
                        ),
                    )
                }
            }

            val chArr = obj.optJSONArray("chapters") ?: JSONArray()
            if (chArr.length() > 0) {
                db.mergeBookChaptersFromBackup(resolvedBookId, chArr)
                chapterCount += chArr.length()
            }
        }

        "备份无损恢复成功：$bookCount 本书、$chapterCount 章目录与译文、$bmCount 个书签、$importedPatches 条站点规则"
    }
}
