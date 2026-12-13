package com.yiyue.reader.backend.settings

import android.content.Context
import android.net.Uri
import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import android.util.MalformedJsonException
import com.yiyue.reader.backend.db.BackupBlockRecord
import com.yiyue.reader.backend.db.KeystoreVault
import com.yiyue.reader.backend.db.SettingsDataStore
import com.yiyue.reader.backend.db.SitePatchRecord
import com.yiyue.reader.backend.db.StoredSecrets
import com.yiyue.reader.backend.db.YiYueDatabase
import com.yiyue.reader.backend.db.room.AppSupportDao
import com.yiyue.reader.backend.db.room.AppSupportDataStore
import com.yiyue.reader.backend.db.room.BackupDataStore
import com.yiyue.reader.backend.db.room.BookChapterDao
import com.yiyue.reader.backend.db.room.GlossaryDataStore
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
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.ZipException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
private data class SharePatchDto(
    val hostname: String,
    val ruleJson: String,
    val reason: String,
)

@Serializable
private data class ShareWorldviewDto(
    val bookId: String,
    val sourceUrl: String,
    val titleOriginal: String,
    val worldviewNote: String?,
)

@Serializable
private data class ShareGlossaryDto(
    val bookId: String,
    val sourceUrl: String,
    val titleOriginal: String,
    val original: String,
    val translation: String,
    val category: String,
    val gender: String? = null,
    val note: String,
)

@Serializable
private data class ShareBundleDto(
    val type: String,
    val exportedAt: Long,
    val sitePatches: List<SharePatchDto>,
    val worldviews: List<ShareWorldviewDto>,
    val glossary: List<ShareGlossaryDto>,
)

@OptIn(ExperimentalSerializationApi::class)
private val SHARE_PRETTY_JSON: Json = Json {
    prettyPrint = true
    encodeDefaults = true
    explicitNulls = false
}

/**
 * 真实设置、测速、字数账单、防社死脱敏分享与个人备份仓库。
 */
class RealSettingsRepository(
    private val context: Context,
    private val dataStore: SettingsDataStore,
    private val vault: KeystoreVault,
    private val db: YiYueDatabase,
    private val llmClient: LlmHttpClient,
    private val bookChapterDao: BookChapterDao = db.bookChapterDao,
    private val appSupportDao: AppSupportDao = db.appSupportDao,
    private val backupStore: BackupDataStore = db.backupStore,
    private val glossaryStore: GlossaryDataStore = db.glossaryStore,
    private val supportStore: AppSupportDataStore = db.supportStore,
) : SettingsRepository {

    internal data class FullBackupStats(
        val bookCount: Int,
        val chapterCount: Int,
        val bookmarkCount: Int,
        val patchCount: Int,
    )

    internal data class BackupImportOutcome(
        val success: Boolean,
        val message: String,
    )

    companion object {
        private val BUILTIN_PUBLIC_DOMAINS = setOf(
            "archiveofourown.org",
            "royalroad.com",
            "scribblehub.com",
            "fanfiction.net",
            "syosetu.com",
            "kakuyomu.jp",
            "wattpad.com",
            "pixiv.net",
        )
    }

    private val persistMutex = Mutex()
    private val _settings = MutableStateFlow(
        runBlocking(Dispatchers.IO) {
            val secrets = vault.loadSecrets()
            dataStore.readSettings(secrets)
        },
    )
    override val settings: StateFlow<AppSettings> = _settings.asStateFlow()
    override val isUsingFallbackKeyStorage: StateFlow<Boolean> = vault.isUsingFallbackStorage

    override suspend fun update(transform: (AppSettings) -> AppSettings) {
        withContext(Dispatchers.IO) {
            persistMutex.withLock {
                val next = transform(_settings.value)
                vault.saveSecrets(
                    StoredSecrets(
                        primaryApiKey = next.translation.primary.apiKey,
                        backupApiKey = next.translation.backup.apiKey,
                        webDavPassword = next.webDav.password,
                    ),
                )
                dataStore.saveSettings(next)
                _settings.value = next
            }
        }
    }

    private fun normalizeHost(rawHost: String?): String =
        rawHost.orEmpty().trim().lowercase().removePrefix("www.")

    private fun extractNormalizedHost(url: String): String? =
        runCatching { Uri.parse(url).host }
            .getOrNull()
            ?.let { normalizeHost(it) }
            ?.takeIf { it.isNotEmpty() }

    override suspend fun fetchModels(config: ApiConfig): List<String> =
        llmClient.fetchModels(config)

    override suspend fun testConnection(config: ApiConfig): ConnectionTestResult =
        llmClient.testConnection(config)

    override fun observeUsage(): Flow<UsageStats> =
        db.observeTables(YiYueDatabase.T_USAGE) { supportStore.readUsageStats() }

    override suspend fun resetUsage() = withContext(Dispatchers.IO) {
        supportStore.resetUsageStats()
    }

    override fun observeCacheStats(): Flow<CacheStats> =
        db.observeTables(
            YiYueDatabase.T_BOOKS,
            YiYueDatabase.T_CHAPTERS,
            YiYueDatabase.T_BLOCKS,
            YiYueDatabase.T_WEB_CACHE,
            debounceMs = 1000L,
        ) {
            supportStore.readCacheStats()
        }

    private fun clearSafeCacheSubdirs() {
        val root = context.cacheDir ?: return
        val safeSubdirNames = listOf("image_cache", "export_tmp", "exports")
        for (name in safeSubdirNames) {
            val dir = File(root, name)
            if (dir.exists() && dir.isDirectory) {
                dir.listFiles()?.forEach { child ->
                    runCatching { child.deleteRecursively() }
                }
            }
        }
    }

    override suspend fun clearUncollectedCache(): String = withContext(Dispatchers.IO) {
        val (removedBooks, removedInline) = supportStore.clearUncollectedCache()
        // 仅清理可控的图片缓存与临时导出子目录内容，严禁删除 cacheDir 根目录以免破坏运行中的 WebView / OkHttp 状态
        clearSafeCacheSubdirs()
        if (removedBooks == 0 && removedInline == 0) {
            "当前没有需要清理的未入书架缓存（书架书籍已安全保留）"
        } else {
            "已清理 $removedBooks 本未入书架临时书籍与 $removedInline 条网页直译缓存，书架内容完好保留"
        }
    }

    /**
     * 脱敏分享包：
     * 强制只导出「公开书对应域名的网站适配补丁」与「已入公开书架书籍的词典与世界观」，
     * 绝不包含 API Key、私密书架藏书、未入书架临时记录、私密站点补丁、个人书签与阅读记录。
     */
    override suspend fun exportShareable(target: Uri): String = withContext(Dispatchers.IO) {
        val publicBooks = bookChapterDao.listBooks().map { it.toDomain() }.filter { it.inShelf && !it.isPrivate }
        val publicBookDomains = publicBooks.mapNotNull { extractNormalizedHost(it.sourceUrl) }.toSet()
        val allowedPatchDomains = publicBookDomains + BUILTIN_PUBLIC_DOMAINS
        val patches = supportStore.listSitePatches().filter { patch ->
            val host = normalizeHost(patch.hostname)
            host.isNotEmpty() && allowedPatchDomains.any { allowed ->
                host == allowed || host.endsWith(".$allowed")
            }
        }
        val publicGlossary = glossaryStore.listAllPublicGlossaryWithMeta()
        val publicWorldviews = publicBooks.filter { !it.worldviewNote.isNullOrBlank() }
        val shareBundle = ShareBundleDto(
            type = "yiyue_share_v1",
            exportedAt = System.currentTimeMillis(),
            sitePatches = patches.map { p ->
                SharePatchDto(hostname = p.hostname, ruleJson = p.ruleJson, reason = p.reason)
            },
            worldviews = publicWorldviews.map { b ->
                ShareWorldviewDto(
                    bookId = b.id,
                    sourceUrl = SiteRules.cleanUrl(b.sourceUrl),
                    titleOriginal = b.titleOriginal,
                    worldviewNote = b.worldviewNote,
                )
            },
            glossary = publicGlossary.map { (g, srcUrl, origTitle) ->
                ShareGlossaryDto(
                    bookId = g.bookId,
                    sourceUrl = SiteRules.cleanUrl(srcUrl),
                    titleOriginal = origTitle,
                    original = g.original,
                    translation = g.translation,
                    category = g.category.name,
                    gender = g.gender?.name,
                    note = g.note,
                )
            },
        )
        context.contentResolver.openOutputStream(target)?.use { out ->
            out.write(SHARE_PRETTY_JSON.encodeToString(shareBundle).toByteArray(Charsets.UTF_8))
        } ?: error("无法写入分享文件")

        "已生成脱敏分享包（含 ${patches.size} 条站点规则、${publicWorldviews.size} 本世界观设定、${publicGlossary.size} 条公开词典，已自动剔除密钥与私密记录）"
    }

    override suspend fun exportFullBackup(target: Uri): String = withContext(Dispatchers.IO) {
        val stats = context.contentResolver.openOutputStream(target)?.use { rawOut ->
            writeFullBackupToStream(rawOut)
        } ?: error("无法写入备份文件")

        "已保存完整个人备份（${stats.bookCount} 本书、${stats.chapterCount} 章正文与译文、${stats.bookmarkCount} 个书签、${stats.patchCount} 条站点规则）"
    }

    /** 将全部书架书籍、译文、世界观、词典、书签与站点规则流式写入目标输出流（供本地备份与 WebDAV 云同步共用） */
    internal fun writeFullBackupToStream(rawOut: OutputStream): FullBackupStats {
        val books = bookChapterDao.listBooks().map { it.toDomain() }.filter { it.inShelf }
        val tags = bookChapterDao.listTagNames()
        val bookmarks = appSupportDao.listBookmarks().map { it.toDomain() }
        val patches = supportStore.listSitePatches()
        var totalExportedChapters = 0

        val writer = JsonWriter(BufferedWriter(OutputStreamWriter(rawOut, Charsets.UTF_8), 32 * 1024))
        writer.beginObject()
        writer.name("type").value("yiyue_backup_v2")
        writer.name("exportedAt").value(System.currentTimeMillis())

        writer.name("tags")
        writer.beginArray()
        for (tag in tags) {
            writer.value(tag)
        }
        writer.endArray()

        writer.name("bookmarks")
        writer.beginArray()
        for (bm in bookmarks) {
            writer.beginObject()
            writer.name("id").value(bm.id)
            writer.name("title").value(bm.title)
            writer.name("url").value(bm.url)
            writer.name("createdAt").value(bm.createdAt)
            writer.endObject()
        }
        writer.endArray()

                writer.name("sitePatches")
                writer.beginArray()
                for (p in patches) {
                    writer.beginObject()
                    writer.name("hostname").value(p.hostname)
                    writer.name("ruleJson").value(p.ruleJson)
                    writer.name("reason").value(p.reason)
                    writer.endObject()
                }
                writer.endArray()

                writer.name("books")
                writer.beginArray()
                for (b in books) {
                    val gloss = glossaryStore.listGlossary(b.id)
                    writer.beginObject()
                    writer.name("id").value(b.id)
                    if (b.titleZh != null) writer.name("titleZh").value(b.titleZh)
                    writer.name("titleOriginal").value(b.titleOriginal)
                    writer.name("author").value(b.author)
                    writer.name("sourceSite").value(b.sourceSite)
                    writer.name("sourceUrl").value(b.sourceUrl)
                    if (!b.coverUrl.isNullOrBlank()) writer.name("coverUrl").value(b.coverUrl)
                    writer.name("language").value(b.language.name)
                    writer.name("status").value(b.status.name)
                    writer.name("tags")
                    writer.beginArray()
                    for (t in b.tags) writer.value(t)
                    writer.endArray()
                    writer.name("isPrivate").value(b.isPrivate)
                    writer.name("inShelf").value(true)
                    writer.name("totalChapters").value(b.totalChapters.toLong())
                    writer.name("translatedChapters").value(b.translatedChapters.toLong())
                    writer.name("readingChapterIndex").value(b.readingChapterIndex.toLong())
                    writer.name("readingParagraphIndex").value(b.readingParagraphIndex.toLong())
                    writer.name("readingScrollOffset").value(b.readingScrollOffset.toLong())
                    if (!b.worldviewNote.isNullOrBlank()) writer.name("worldviewNote").value(b.worldviewNote)
                    if (b.readingChapterTitle != null) writer.name("readingChapterTitle").value(b.readingChapterTitle)
                    writer.name("lastReadAt").value(b.lastReadAt)

                    writer.name("glossary")
                    writer.beginArray()
                    for (g in gloss) {
                        writer.beginObject()
                        writer.name("id").value(g.id)
                        writer.name("original").value(g.original)
                        writer.name("translation").value(g.translation)
                        writer.name("category").value(g.category.name)
                        writer.name("note").value(g.note)
                        if (g.gender != null) writer.name("gender").value(g.gender.name)
                        writer.endObject()
                    }
                    writer.endArray()

                    writer.name("chapters")
                    totalExportedChapters += backupStore.streamBookChaptersJson(b.id, writer)
                    writer.endObject()
                }
                writer.endArray()

        writer.endObject()
        writer.flush()
        return FullBackupStats(
            bookCount = books.size,
            chapterCount = totalExportedChapters,
            bookmarkCount = bookmarks.size,
            patchCount = patches.size,
        )
    }

    private data class PendingGlossaryItem(
        val id: String,
        val original: String,
        val translation: String,
        val category: GlossaryCategory,
        val gender: Gender?,
        val note: String,
    )

    private data class PendingChapterItem(
        val chapterIndex: Int,
        val titleOrig: String,
        val titleZh: String?,
        val url: String,
        val choicesJson: String,
        val backupFetched: Boolean,
        val blocks: List<BackupBlockRecord>,
    )

    override suspend fun importBackup(source: Uri): String = withContext(Dispatchers.IO) {
        val rawStream = context.contentResolver.openInputStream(source)
            ?: return@withContext "无法读取所选文件"
        importBackupFromStream(rawStream).message
    }

    /** 流式读取 JSON 或 GZIP 压缩备份并原子事务无损合并入 Room 数据库（供本地恢复与 WebDAV 云拉取共用） */
    internal fun importBackupFromStream(rawStream: InputStream): BackupImportOutcome {
        var backupType = ""
        var hasKnownSection = false
        var importedPatches = 0
        var wvCount = 0
        var shareGlossaryCount = 0
        var bmCount = 0
        var bookCount = 0
        var chapterCount = 0

        try {
            rawStream.use { stream ->
                val pb = BufferedInputStream(stream, 32 * 1024)
                pb.mark(4)
                val b0 = pb.read()
                val b1 = pb.read()
                pb.reset()
                val decodedStream = if (b0 == 0x1f && b1 == 0x8b) GZIPInputStream(pb, 32 * 1024) else pb
                JsonReader(BufferedReader(InputStreamReader(decodedStream, Charsets.UTF_8), 32 * 1024)).use { reader ->
                    var cachedLocalBooks: List<Book>? = null
                    val updatedWorldviewBookIds = mutableSetOf<String>()

                    fun findMatchedLocalBook(rawBookId: String, srcUrl: String, origTitle: String): Book? {
                        if (rawBookId.isNotEmpty()) {
                            db.getBook(rawBookId)?.let { return it }
                        }
                        if (srcUrl.isNotEmpty()) {
                            db.findBookBySourceUrl(srcUrl)?.let { return it }
                        }
                        if (origTitle.isNotEmpty()) {
                            val all = cachedLocalBooks ?: db.listBooks().also { cachedLocalBooks = it }
                            return all.firstOrNull { it.titleOriginal.equals(origTitle, ignoreCase = true) }
                        }
                        return null
                    }

                    db.runInBatchTransaction {
                        reader.beginObject()
                        while (reader.hasNext()) {
                            when (reader.nextName()) {
                                "type" -> {
                                    backupType = reader.nextStringOrNull()?.trim().orEmpty()
                                }
                                "exportedAt" -> {
                                    reader.skipValue()
                                }
                                "sitePatches" -> {
                                    hasKnownSection = true
                                    importedPatches += readSitePatchesArray(reader)
                                }
                                "worldviews" -> {
                                    hasKnownSection = true
                                    wvCount += readShareWorldviewsArray(
                                        reader,
                                        { rId, rUrl, rTitle -> findMatchedLocalBook(rId, rUrl, rTitle) },
                                        updatedWorldviewBookIds,
                                    )
                                }
                                "glossary" -> {
                                    hasKnownSection = true
                                    shareGlossaryCount += readShareGlossaryArray(
                                        reader,
                                        { rId, rUrl, rTitle -> findMatchedLocalBook(rId, rUrl, rTitle) },
                                    )
                                }
                                "tags" -> {
                                    hasKnownSection = true
                                    readTagsArray(reader)
                                }
                                "bookmarks" -> {
                                    hasKnownSection = true
                                    bmCount += readBookmarksArray(reader)
                                }
                                "books" -> {
                                    hasKnownSection = true
                                    val (bCnt, cCnt) = readBooksArray(reader)
                                    bookCount += bCnt
                                    chapterCount += cCnt
                                }
                                else -> reader.skipValue()
                            }
                        }
                        reader.endObject()
                        if (reader.peek() != JsonToken.END_DOCUMENT) {
                            throw MalformedJsonException("备份文件尾部包含未预期的数据")
                        }
                        if (!hasKnownSection && !backupType.startsWith("yiyue_")) {
                            throw IllegalArgumentException("不是有效的译阅备份文件")
                        }
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: EOFException) {
            return BackupImportOutcome(false, "备份文件不完整或已被截断，已自动回滚未修改本地数据")
        } catch (_: MalformedJsonException) {
            return BackupImportOutcome(false, "备份文件 JSON 格式损坏，已自动回滚未修改本地数据")
        } catch (_: ZipException) {
            return BackupImportOutcome(false, "压缩备份文件已损坏，无法解压，已自动回滚")
        } catch (_: IllegalStateException) {
            return BackupImportOutcome(false, "文件格式无效，不是有效的译阅 JSON 备份")
        } catch (e: IllegalArgumentException) {
            return BackupImportOutcome(false, e.message ?: "文件格式无效，不是有效的译阅 JSON 备份")
        } catch (e: IOException) {
            return BackupImportOutcome(false, "读取备份文件失败（已自动回滚）：${e.message ?: "请确认文件完整可读"}")
        } catch (e: Exception) {
            return BackupImportOutcome(false, "备份导入失败（已自动回滚）：${e.message ?: "文件格式异常"}")
        }

        val summary = if (backupType == "yiyue_share_v1") {
            "已导入脱敏分享包：$importedPatches 条站点规则，$wvCount 本世界观设定，$shareGlossaryCount 条匹配到本地书籍的词典"
        } else {
            "无损合并成功：$bookCount 本书、$chapterCount 章目录与译文、$bmCount 个书签、$importedPatches 条站点规则"
        }
        return BackupImportOutcome(true, summary)
    }

    private fun readSitePatchesArray(reader: JsonReader): Int {
        if (reader.peek() == JsonToken.NULL) {
            reader.nextNull()
            return 0
        }
        var count = 0
        reader.beginArray()
        while (reader.hasNext()) {
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                reader.skipValue()
                continue
            }
            var host = ""
            var ruleJson = ""
            var reason = ""
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "hostname" -> host = reader.nextStringOrNull()?.trim().orEmpty()
                    "ruleJson" -> ruleJson = reader.nextStringOrNull()?.trim().orEmpty()
                    "reason" -> reason = reader.nextStringOrNull().orEmpty()
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            if (host.isNotEmpty() && ruleJson.isNotEmpty()) {
                db.upsertSitePatch(SitePatchRecord(host, ruleJson, reason, System.currentTimeMillis()))
                count++
            }
        }
        reader.endArray()
        return count
    }

    private fun readShareWorldviewsArray(
        reader: JsonReader,
        findMatchedLocalBook: (String, String, String) -> Book?,
        updatedWorldviewBookIds: MutableSet<String>,
    ): Int {
        if (reader.peek() == JsonToken.NULL) {
            reader.nextNull()
            return 0
        }
        var count = 0
        reader.beginArray()
        while (reader.hasNext()) {
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                reader.skipValue()
                continue
            }
            var rawBookId = ""
            var srcUrl = ""
            var origTitle = ""
            var wvNote = ""
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "bookId" -> rawBookId = reader.nextStringOrNull().orEmpty()
                    "sourceUrl" -> srcUrl = reader.nextStringOrNull().orEmpty()
                    "titleOriginal" -> origTitle = reader.nextStringOrNull().orEmpty()
                    "worldviewNote" -> wvNote = reader.nextStringOrNull()?.trim().orEmpty()
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            if (wvNote.isEmpty()) continue
            val matchedBook = findMatchedLocalBook(rawBookId, srcUrl, origTitle)
            if (matchedBook != null && matchedBook.worldviewNote.isNullOrBlank() && updatedWorldviewBookIds.add(matchedBook.id)) {
                db.updateBookWorldview(matchedBook.id, wvNote)
                count++
            }
        }
        reader.endArray()
        return count
    }

    private fun readShareGlossaryArray(
        reader: JsonReader,
        findMatchedLocalBook: (String, String, String) -> Book?,
    ): Int {
        if (reader.peek() == JsonToken.NULL) {
            reader.nextNull()
            return 0
        }
        var count = 0
        reader.beginArray()
        while (reader.hasNext()) {
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                reader.skipValue()
                continue
            }
            var rawBookId = ""
            var srcUrl = ""
            var origTitle = ""
            var orig = ""
            var trans = ""
            var categoryRaw = ""
            var genderRaw: String? = null
            var note = ""
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "bookId" -> rawBookId = reader.nextStringOrNull().orEmpty()
                    "sourceUrl" -> srcUrl = reader.nextStringOrNull().orEmpty()
                    "titleOriginal" -> origTitle = reader.nextStringOrNull().orEmpty()
                    "original" -> orig = reader.nextStringOrNull()?.trim().orEmpty()
                    "translation" -> trans = reader.nextStringOrNull()?.trim().orEmpty()
                    "category" -> categoryRaw = reader.nextStringOrNull().orEmpty()
                    "gender" -> genderRaw = reader.nextNonBlankStringOrNull()
                    "note" -> note = reader.nextStringOrNull().orEmpty()
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            if (orig.isEmpty() || trans.isEmpty()) continue
            val matchedBook = findMatchedLocalBook(rawBookId, srcUrl, origTitle)
            if (matchedBook != null) {
                val prev = db.findGlossaryEntry(matchedBook.id, orig)
                db.upsertGlossary(
                    GlossaryEntry(
                        id = prev?.id ?: UUID.randomUUID().toString(),
                        bookId = matchedBook.id,
                        original = orig,
                        translation = trans,
                        category = runCatching { GlossaryCategory.valueOf(categoryRaw) }.getOrDefault(GlossaryCategory.CHARACTER),
                        gender = genderRaw?.let { runCatching { Gender.valueOf(it) }.getOrNull() } ?: prev?.gender,
                        note = note.ifBlank { prev?.note.orEmpty() },
                    ),
                )
                count++
            }
        }
        reader.endArray()
        return count
    }

    private fun readTagsArray(reader: JsonReader) {
        if (reader.peek() == JsonToken.NULL) {
            reader.nextNull()
            return
        }
        reader.beginArray()
        while (reader.hasNext()) {
            val tag = reader.nextStringOrNull().orEmpty()
            if (tag.isNotBlank()) db.createTag(tag)
        }
        reader.endArray()
    }

    private fun readBookmarksArray(reader: JsonReader): Int {
        if (reader.peek() == JsonToken.NULL) {
            reader.nextNull()
            return 0
        }
        var count = 0
        reader.beginArray()
        while (reader.hasNext()) {
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                reader.skipValue()
                continue
            }
            var id = ""
            var title = ""
            var url = ""
            var createdAt = System.currentTimeMillis()
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "id" -> id = reader.nextStringOrNull().orEmpty()
                    "title" -> title = reader.nextStringOrNull().orEmpty()
                    "url" -> url = reader.nextStringOrNull().orEmpty()
                    "createdAt" -> createdAt = reader.nextLongSafe(System.currentTimeMillis())
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            if (url.isNotBlank()) {
                db.addBookmark(
                    Bookmark(
                        id = id.ifBlank { UUID.randomUUID().toString() },
                        title = title.ifBlank { url },
                        url = url,
                        createdAt = createdAt,
                    ),
                )
                count++
            }
        }
        reader.endArray()
        return count
    }

    private fun readBooksArray(reader: JsonReader): Pair<Int, Int> {
        if (reader.peek() == JsonToken.NULL) {
            reader.nextNull()
            return 0 to 0
        }
        var booksImported = 0
        var chaptersImported = 0
        reader.beginArray()
        while (reader.hasNext()) {
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                reader.skipValue()
                continue
            }
            val chCnt = readAndImportSingleBook(reader)
            if (chCnt >= 0) {
                booksImported++
                chaptersImported += chCnt
            }
        }
        reader.endArray()
        return booksImported to chaptersImported
    }

    /**
     * 流式读取单本书籍对象并即时写入数据库：
     * 正常格式中 `id`/`sourceUrl` 位于 `chapters` 之前，可直接先无损合并书籍再逐章流式入库（恒定 O(1) 内存）；
     * 若遇外部工具重排键序导致 `chapters` 在前，自动暂存并在整书对象结束时原子入库。
     * 返回该书导入章节数，若书籍缺少有效 `id` 返回 -1。
     */
    private fun readAndImportSingleBook(reader: JsonReader): Int {
        var id = ""
        var titleZh: String? = null
        var titleOriginal = "未命名"
        var author = ""
        var sourceSite = ""
        var sourceUrl = ""
        var coverUrl: String? = null
        var language = BookLanguage.ENGLISH
        var status = BookStatus.UNKNOWN
        val tags = mutableListOf<String>()
        var isPrivate = false
        var totalChapters = 0
        var translatedChapters = 0
        var readingChapterIndex = 0
        var readingParagraphIndex = 0
        var readingScrollOffset = 0
        var inShelf = true
        var worldviewNote: String? = null
        var readingChapterTitle: String? = null
        var lastReadAt = System.currentTimeMillis()

        var resolvedBookId: String? = null
        var metadataUpdatedAfterMerge = false
        var bookChapterCount = 0
        val pendingGlossary = mutableListOf<PendingGlossaryItem>()
        val pendingChapters = mutableListOf<PendingChapterItem>()

        fun buildBookSnapshot(): Book = Book(
            id = id,
            titleZh = titleZh,
            titleOriginal = titleOriginal,
            author = author,
            sourceSite = sourceSite,
            sourceUrl = sourceUrl.ifBlank { "https://example.com/$id" },
            coverUrl = coverUrl,
            language = language,
            status = status,
            tags = tags.toList(),
            isPrivate = isPrivate,
            totalChapters = totalChapters,
            translatedChapters = translatedChapters,
            readingChapterIndex = readingChapterIndex,
            readingParagraphIndex = readingParagraphIndex,
            readingScrollOffset = readingScrollOffset,
            inShelf = inShelf,
            worldviewNote = worldviewNote,
            readingChapterTitle = readingChapterTitle,
            lastReadAt = lastReadAt,
        )

        fun flushPendingChildren(targetBookId: String) {
            if (pendingGlossary.isNotEmpty()) {
                for (g in pendingGlossary) {
                    db.upsertGlossary(
                        GlossaryEntry(
                            id = g.id,
                            bookId = targetBookId,
                            original = g.original,
                            translation = g.translation,
                            category = g.category,
                            gender = g.gender,
                            note = g.note,
                        ),
                    )
                }
                pendingGlossary.clear()
            }
            if (pendingChapters.isNotEmpty()) {
                for (ch in pendingChapters) {
                    db.mergeSingleChapterFromBackup(
                        bookId = targetBookId,
                        chapterIndex = ch.chapterIndex,
                        titleOrig = ch.titleOrig,
                        titleZh = ch.titleZh,
                        url = ch.url,
                        choicesJson = ch.choicesJson,
                        backupFetched = ch.backupFetched,
                        blocks = ch.blocks,
                    )
                    bookChapterCount++
                }
                pendingChapters.clear()
            }
        }

        fun ensureBookMergedIfReady(): String? {
            resolvedBookId?.let { return it }
            if (id.isBlank() || sourceUrl.isBlank()) return null
            val mergedId = db.mergeBookFromBackup(buildBookSnapshot())
            resolvedBookId = mergedId
            flushPendingChildren(mergedId)
            return mergedId
        }

        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "id" -> {
                    id = reader.nextStringOrNull()?.trim().orEmpty()
                    if (resolvedBookId != null) metadataUpdatedAfterMerge = true
                }
                "titleZh" -> {
                    titleZh = reader.nextNonBlankStringOrNull()
                    if (resolvedBookId != null) metadataUpdatedAfterMerge = true
                }
                "titleOriginal" -> {
                    titleOriginal = reader.nextStringOrNull()?.ifBlank { "未命名" } ?: "未命名"
                    if (resolvedBookId != null) metadataUpdatedAfterMerge = true
                }
                "author" -> {
                    author = reader.nextStringOrNull().orEmpty()
                    if (resolvedBookId != null) metadataUpdatedAfterMerge = true
                }
                "sourceSite" -> {
                    sourceSite = reader.nextStringOrNull().orEmpty()
                    if (resolvedBookId != null) metadataUpdatedAfterMerge = true
                }
                "sourceUrl" -> {
                    sourceUrl = reader.nextStringOrNull().orEmpty()
                    if (resolvedBookId != null) metadataUpdatedAfterMerge = true
                }
                "coverUrl" -> {
                    coverUrl = reader.nextNonBlankStringOrNull()
                    if (resolvedBookId != null) metadataUpdatedAfterMerge = true
                }
                "language" -> {
                    val raw = reader.nextStringOrNull().orEmpty()
                    language = runCatching { BookLanguage.valueOf(raw) }.getOrDefault(BookLanguage.ENGLISH)
                    if (resolvedBookId != null) metadataUpdatedAfterMerge = true
                }
                "status" -> {
                    val raw = reader.nextStringOrNull().orEmpty()
                    status = runCatching { BookStatus.valueOf(raw) }.getOrDefault(BookStatus.UNKNOWN)
                    if (resolvedBookId != null) metadataUpdatedAfterMerge = true
                }
                "tags" -> {
                    if (reader.peek() == JsonToken.NULL) {
                        reader.nextNull()
                    } else {
                        reader.beginArray()
                        while (reader.hasNext()) {
                            val t = reader.nextStringOrNull()?.trim().orEmpty()
                            if (t.isNotEmpty()) tags.add(t)
                        }
                        reader.endArray()
                    }
                    if (resolvedBookId != null) metadataUpdatedAfterMerge = true
                }
                "isPrivate" -> {
                    isPrivate = reader.nextBooleanSafe(false)
                    if (resolvedBookId != null) metadataUpdatedAfterMerge = true
                }
                "inShelf" -> {
                    inShelf = reader.nextBooleanSafe(true)
                    if (resolvedBookId != null) metadataUpdatedAfterMerge = true
                }
                "totalChapters" -> {
                    totalChapters = reader.nextIntSafe(0)
                    if (resolvedBookId != null) metadataUpdatedAfterMerge = true
                }
                "translatedChapters" -> {
                    translatedChapters = reader.nextIntSafe(0)
                    if (resolvedBookId != null) metadataUpdatedAfterMerge = true
                }
                "readingChapterIndex" -> {
                    readingChapterIndex = reader.nextIntSafe(0)
                    if (resolvedBookId != null) metadataUpdatedAfterMerge = true
                }
                "readingParagraphIndex" -> {
                    readingParagraphIndex = reader.nextIntSafe(0)
                    if (resolvedBookId != null) metadataUpdatedAfterMerge = true
                }
                "readingScrollOffset" -> {
                    readingScrollOffset = reader.nextIntSafe(0)
                    if (resolvedBookId != null) metadataUpdatedAfterMerge = true
                }
                "worldviewNote" -> {
                    worldviewNote = reader.nextNonBlankStringOrNull()
                    if (resolvedBookId != null) metadataUpdatedAfterMerge = true
                }
                "readingChapterTitle" -> {
                    readingChapterTitle = reader.nextNonBlankStringOrNull()
                    if (resolvedBookId != null) metadataUpdatedAfterMerge = true
                }
                "lastReadAt" -> {
                    lastReadAt = reader.nextLongSafe(System.currentTimeMillis())
                    if (resolvedBookId != null) metadataUpdatedAfterMerge = true
                }
                "glossary" -> {
                    if (reader.peek() == JsonToken.NULL) {
                        reader.nextNull()
                    } else {
                        val targetId = ensureBookMergedIfReady()
                        reader.beginArray()
                        while (reader.hasNext()) {
                            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                                reader.skipValue()
                                continue
                            }
                            val item = readBookGlossaryItem(reader) ?: continue
                            if (targetId != null) {
                                db.upsertGlossary(
                                    GlossaryEntry(
                                        id = item.id,
                                        bookId = targetId,
                                        original = item.original,
                                        translation = item.translation,
                                        category = item.category,
                                        gender = item.gender,
                                        note = item.note,
                                    ),
                                )
                            } else {
                                pendingGlossary.add(item)
                            }
                        }
                        reader.endArray()
                    }
                }
                "chapters" -> {
                    if (reader.peek() == JsonToken.NULL) {
                        reader.nextNull()
                    } else {
                        val targetId = ensureBookMergedIfReady()
                        reader.beginArray()
                        while (reader.hasNext()) {
                            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                                reader.skipValue()
                                continue
                            }
                            val ch = readSingleChapterItem(reader) ?: continue
                            if (targetId != null) {
                                db.mergeSingleChapterFromBackup(
                                    bookId = targetId,
                                    chapterIndex = ch.chapterIndex,
                                    titleOrig = ch.titleOrig,
                                    titleZh = ch.titleZh,
                                    url = ch.url,
                                    choicesJson = ch.choicesJson,
                                    backupFetched = ch.backupFetched,
                                    blocks = ch.blocks,
                                )
                                bookChapterCount++
                            } else {
                                pendingChapters.add(ch)
                            }
                        }
                        reader.endArray()
                    }
                }
                else -> reader.skipValue()
            }
        }
        reader.endObject()

        if (id.isBlank()) return -1

        val finalBookId = resolvedBookId ?: db.mergeBookFromBackup(buildBookSnapshot())
        if (resolvedBookId != null && metadataUpdatedAfterMerge) {
            db.mergeBookFromBackup(buildBookSnapshot())
        }
        flushPendingChildren(finalBookId)
        if (bookChapterCount > 0) {
            db.recountTranslatedChapters(finalBookId)
        }
        return bookChapterCount
    }

    private fun readBookGlossaryItem(reader: JsonReader): PendingGlossaryItem? {
        var gId = ""
        var orig = ""
        var trans = ""
        var catRaw = ""
        var genderRaw: String? = null
        var note = ""
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "id" -> gId = reader.nextStringOrNull().orEmpty()
                "original" -> orig = reader.nextStringOrNull().orEmpty()
                "translation" -> trans = reader.nextStringOrNull().orEmpty()
                "category" -> catRaw = reader.nextStringOrNull().orEmpty()
                "gender" -> genderRaw = reader.nextNonBlankStringOrNull()
                "note" -> note = reader.nextStringOrNull().orEmpty()
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        if (orig.isBlank() || trans.isBlank()) return null
        return PendingGlossaryItem(
            id = gId.ifBlank { UUID.randomUUID().toString() },
            original = orig,
            translation = trans,
            category = runCatching { GlossaryCategory.valueOf(catRaw) }.getOrDefault(GlossaryCategory.CHARACTER),
            gender = genderRaw?.let { runCatching { Gender.valueOf(it) }.getOrNull() },
            note = note,
        )
    }

    private fun readSingleChapterItem(reader: JsonReader): PendingChapterItem? {
        var chapterIndex = -1
        var titleOrig: String? = null
        var titleZh: String? = null
        var url = ""
        var choicesJson = "[]"
        var backupFetched = false
        val blocks = mutableListOf<BackupBlockRecord>()

        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "index" -> chapterIndex = reader.nextIntSafe(-1)
                "titleOriginal" -> titleOrig = reader.nextStringOrNull()
                "titleZh" -> titleZh = reader.nextNonBlankStringOrNull()
                "url" -> url = reader.nextStringOrNull().orEmpty()
                "choicesJson" -> choicesJson = reader.nextStringOrNull()?.ifBlank { "[]" } ?: "[]"
                "fetched" -> backupFetched = reader.nextBooleanSafe(false)
                "blocks" -> {
                    if (reader.peek() == JsonToken.NULL) {
                        reader.nextNull()
                    } else {
                        reader.beginArray()
                        var seq = 0
                        while (reader.hasNext()) {
                            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                                reader.skipValue()
                                continue
                            }
                            blocks.add(readBackupBlockRecord(reader, seq++))
                        }
                        reader.endArray()
                    }
                }
                else -> reader.skipValue()
            }
        }
        reader.endObject()

        if (chapterIndex < 0) return null
        return PendingChapterItem(
            chapterIndex = chapterIndex,
            titleOrig = titleOrig ?: "Chapter ${chapterIndex + 1}",
            titleZh = titleZh,
            url = url,
            choicesJson = choicesJson,
            backupFetched = backupFetched,
            blocks = blocks,
        )
    }

    private fun readBackupBlockRecord(reader: JsonReader, fallbackIndex: Int): BackupBlockRecord {
        var idx = fallbackIndex
        var type = "TEXT"
        var orig: String? = ""
        var zh: String? = null
        var kind = "BODY"
        var by: String? = null
        var viaBackup = false
        var manuallyEdited = false
        var iu: String? = null
        var ic: String? = null

        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "i" -> idx = reader.nextIntSafe(fallbackIndex)
                "t" -> type = reader.nextStringOrNull()?.ifBlank { "TEXT" } ?: "TEXT"
                "o" -> orig = reader.nextStringOrNull() ?: ""
                "zh" -> zh = reader.nextNonBlankStringOrNull()
                "k" -> kind = reader.nextStringOrNull()?.ifBlank { "BODY" } ?: "BODY"
                "by" -> by = reader.nextNonBlankStringOrNull()
                "bk" -> viaBackup = reader.nextBooleanSafe(false)
                "ed" -> manuallyEdited = reader.nextBooleanSafe(false)
                "iu" -> iu = reader.nextNonBlankStringOrNull()
                "ic" -> ic = reader.nextNonBlankStringOrNull()
                else -> reader.skipValue()
            }
        }
        reader.endObject()

        return BackupBlockRecord(
            index = idx,
            type = type,
            original = orig,
            translation = zh,
            kind = kind,
            translatedBy = by,
            viaBackup = viaBackup,
            manuallyEdited = manuallyEdited,
            imageUrl = iu,
            imageCaption = ic,
        )
    }

    private fun JsonReader.nextStringOrNull(): String? = when (peek()) {
        JsonToken.NULL -> {
            nextNull()
            null
        }
        JsonToken.STRING, JsonToken.NUMBER -> nextString()
        JsonToken.BOOLEAN -> nextBoolean().toString()
        else -> {
            skipValue()
            null
        }
    }

    private fun JsonReader.nextNonBlankStringOrNull(): String? =
        nextStringOrNull()?.takeIf { it.isNotBlank() }

    private fun JsonReader.nextIntSafe(default: Int): Int = when (peek()) {
        JsonToken.NULL -> {
            nextNull()
            default
        }
        JsonToken.NUMBER, JsonToken.STRING -> {
            val raw = nextString().trim()
            raw.toIntOrNull() ?: raw.toDoubleOrNull()?.toInt() ?: default
        }
        else -> {
            skipValue()
            default
        }
    }

    private fun JsonReader.nextLongSafe(default: Long): Long = when (peek()) {
        JsonToken.NULL -> {
            nextNull()
            default
        }
        JsonToken.NUMBER, JsonToken.STRING -> {
            val raw = nextString().trim()
            raw.toLongOrNull() ?: raw.toDoubleOrNull()?.toLong() ?: default
        }
        else -> {
            skipValue()
            default
        }
    }

    private fun JsonReader.nextBooleanSafe(default: Boolean): Boolean = when (peek()) {
        JsonToken.NULL -> {
            nextNull()
            default
        }
        JsonToken.BOOLEAN -> nextBoolean()
        JsonToken.STRING -> when (nextString().trim().lowercase()) {
            "true", "1" -> true
            "false", "0" -> false
            else -> default
        }
        JsonToken.NUMBER -> nextIntSafe(if (default) 1 else 0) != 0
        else -> {
            skipValue()
            default
        }
    }
}
