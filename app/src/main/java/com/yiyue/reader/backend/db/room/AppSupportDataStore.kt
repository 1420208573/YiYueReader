package com.yiyue.reader.backend.db.room

import com.yiyue.reader.backend.db.SitePatchRecord
import com.yiyue.reader.backend.db.WebInlineCacheItem
import com.yiyue.reader.backend.db.YiYueDatabase
import com.yiyue.reader.domain.model.BookUsage
import com.yiyue.reader.domain.model.CacheStats
import com.yiyue.reader.domain.model.UsageStats
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

/**
 * 基于 Room DAO 的辅助运维持久层：
 * 涵盖站点 AI 修复补丁、原网页直译持久缓存、未入书架缓存统计/清理与字数费用账单。
 */
class AppSupportDataStore(
    private val roomDb: YiYueRoomDatabase,
) {
    private val bookChapterDao: BookChapterDao get() = roomDb.bookChapterDao()
    private val glossaryDao: GlossaryDao get() = roomDb.glossaryDao()
    private val appSupportDao: AppSupportDao get() = roomDb.appSupportDao()

    private val webCacheWriteCounter = AtomicInteger(0)

    companion object {
        const val PRIVATE_BOOK_USAGE_TITLE = "私密书架藏书（已隐身）"
        private const val META_USAGE_SINCE_MS = "usage_since_millis"
    }

    // ==================== 站点 AI 修复补丁 ====================

    fun getSitePatch(hostname: String): SitePatchRecord? =
        appSupportDao.getSitePatch(hostname.lowercase())?.toRecord()

    fun listSitePatches(): List<SitePatchRecord> =
        appSupportDao.listSitePatches().map { it.toRecord() }

    fun upsertSitePatch(patch: SitePatchRecord) {
        val key = patch.hostname.lowercase()
        roomDb.runInTransaction {
            val existing = appSupportDao.getSitePatch(key)
            val resolvedPrev = when {
                patch.prevRuleJson != null -> patch.prevRuleJson
                existing != null && existing.ruleJson.isNotBlank() && existing.ruleJson != patch.ruleJson -> existing.ruleJson
                else -> existing?.prevRuleJson
            }
            appSupportDao.upsertSitePatch(
                SitePatchEntity(
                    hostname = key,
                    ruleJson = patch.ruleJson,
                    reason = patch.reason,
                    updatedAt = patch.updatedAt,
                    prevRuleJson = resolvedPrev,
                ),
            )
        }
    }

    fun rollbackSitePatch(hostname: String): SitePatchRecord? {
        val key = hostname.lowercase()
        var restored: SitePatchRecord? = null
        roomDb.runInTransaction {
            val existing = appSupportDao.getSitePatch(key)
            val targetRule = existing?.prevRuleJson?.takeIf { it.isNotBlank() }
            if (targetRule != null) {
                val now = System.currentTimeMillis()
                val entity = SitePatchEntity(
                    hostname = key,
                    ruleJson = targetRule,
                    reason = "已回滚上一版规则",
                    updatedAt = now,
                    prevRuleJson = null,
                )
                appSupportDao.upsertSitePatch(entity)
                restored = entity.toRecord()
            } else {
                appSupportDao.deleteSitePatch(key)
            }
        }
        return restored
    }

    fun deleteSitePatch(hostname: String) {
        appSupportDao.deleteSitePatch(hostname.lowercase())
    }

    // ==================== 原网页直译持久缓存 & 未入书架缓存清理 ====================

    private fun hashText(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.trim().toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    private fun maybePruneWebCache(addedCount: Int) {
        if (addedCount <= 0) return
        var shouldPrune = false
        while (true) {
            val prev = webCacheWriteCounter.get()
            val next = prev + addedCount
            if (next >= 50) {
                if (webCacheWriteCounter.compareAndSet(prev, next % 50)) {
                    shouldPrune = true
                    break
                }
            } else {
                if (webCacheWriteCounter.compareAndSet(prev, next)) {
                    break
                }
            }
        }
        if (shouldPrune && appSupportDao.countWebInlineCache() > 25_000) {
            appSupportDao.pruneOldestWebInlineCache(2000)
        }
    }

    fun getWebInlineTranslations(urlKey: String): Map<String, Triple<String, String?, Boolean>> {
        val out = mutableMapOf<String, Triple<String, String?, Boolean>>()
        for (row in appSupportDao.listWebInlineByUrlKey(urlKey)) {
            if (row.original.isNotBlank() && row.translation.isNotBlank()) {
                out[row.original] = Triple(row.translation, row.modelName, row.viaBackup == 1)
            }
        }
        return out
    }

    fun saveWebInlineTranslation(
        urlKey: String,
        original: String,
        translation: String,
        modelName: String?,
        viaBackup: Boolean,
    ) {
        val cleanOrig = original.trim()
        val cleanTrans = translation.trim()
        if (cleanOrig.isEmpty() || cleanTrans.isEmpty()) return
        appSupportDao.upsertWebInline(
            WebInlineCacheEntity(
                urlKey = urlKey,
                origHash = hashText(cleanOrig),
                original = cleanOrig,
                translation = cleanTrans,
                modelName = modelName,
                viaBackup = if (viaBackup) 1 else 0,
                updatedAt = System.currentTimeMillis(),
            ),
        )
        maybePruneWebCache(1)
    }

    fun saveWebInlineTranslationsBatch(urlKey: String, items: List<WebInlineCacheItem>) {
        if (items.isEmpty()) return
        val now = System.currentTimeMillis()
        val entities = items.mapNotNull { item ->
            val cleanOrig = item.original.trim()
            val cleanTrans = item.translation.trim()
            if (cleanOrig.isEmpty() || cleanTrans.isEmpty()) {
                null
            } else {
                WebInlineCacheEntity(
                    urlKey = urlKey,
                    origHash = hashText(cleanOrig),
                    original = cleanOrig,
                    translation = cleanTrans,
                    modelName = item.modelName,
                    viaBackup = if (item.viaBackup) 1 else 0,
                    updatedAt = now,
                )
            }
        }
        if (entities.isEmpty()) return
        roomDb.runInTransaction {
            appSupportDao.upsertWebInlineList(entities)
            maybePruneWebCache(entities.size)
        }
    }

    fun readCacheStats(): CacheStats {
        var shelfBooks = 0
        var shelfTranslatedChapters = 0
        var tempWebBooks = 0
        for (row in bookChapterDao.readShelfBookStats()) {
            if (row.inShelf == 1) {
                shelfBooks += row.bookCount
                shelfTranslatedChapters += row.translatedSum
            } else {
                tempWebBooks += row.bookCount
            }
        }
        val uncollectedBlocks = bookChapterDao.readUncollectedBlockStats()
        val inlineStats = appSupportDao.readWebInlineCacheStats()
        return CacheStats(
            shelfBooks = shelfBooks,
            shelfTranslatedChapters = shelfTranslatedChapters,
            tempWebBooks = tempWebBooks,
            tempWebParagraphs = uncollectedBlocks.rowCount,
            inlineCachedParagraphs = inlineStats.rowCount,
            estimatedTempBytes = (uncollectedBlocks.charSum + inlineStats.charSum) * 2L,
        )
    }

    fun clearUncollectedCache(): Pair<Int, Int> {
        var removedBooks = 0
        var removedInline = 0
        roomDb.runInTransaction {
            BlockFtsIndexer.deleteUncollectedBooks(bookChapterDao)
            appSupportDao.deleteBatchJobsForUncollectedBooks()
            removedBooks = bookChapterDao.deleteUncollectedBooks()
            removedInline = appSupportDao.clearWebInlineCache()
        }
        return removedBooks to removedInline
    }

    // ==================== 字数与费用账单 ====================

    private fun getOrInitUsageSinceMillis(now: Long = System.currentTimeMillis()): Long {
        glossaryDao.getMetaValue(META_USAGE_SINCE_MS)?.toLongOrNull()?.takeIf { it > 0L }?.let { return it }
        glossaryDao.upsertMeta(AppMetaEntity(META_USAGE_SINCE_MS, now.toString()))
        return now
    }

    fun recordUsage(
        bookId: String,
        sourceChars: Long,
        translatedChars: Long,
        inputTokens: Long,
        outputTokens: Long,
        costCny: Double,
    ) {
        roomDb.runInTransaction {
            getOrInitUsageSinceMillis()
            val bookTitle = if (bookId == YiYueDatabase.WEB_INLINE_USAGE_ID) {
                "逛书网页直译"
            } else {
                val book = bookChapterDao.getBook(bookId)?.toDomain()
                when {
                    book == null -> "未命名书籍"
                    book.isPrivate -> PRIVATE_BOOK_USAGE_TITLE
                    else -> book.displayTitle
                }
            }
            val old = appSupportDao.getUsageForBook(bookId)
            appSupportDao.upsertUsage(
                UsageStatsEntity(
                    bookId = bookId,
                    bookTitle = bookTitle,
                    sourceChars = (old?.sourceChars ?: 0L) + sourceChars,
                    translatedChars = (old?.translatedChars ?: 0L) + translatedChars,
                    inputTokens = (old?.inputTokens ?: 0L) + inputTokens,
                    outputTokens = (old?.outputTokens ?: 0L) + outputTokens,
                    costCny = (old?.costCny ?: 0.0) + costCny,
                ),
            )
        }
    }

    fun readUsageStats(): UsageStats {
        var src = 0L
        var dst = 0L
        var inTok = 0L
        var outTok = 0L
        var cost = 0.0
        val perBook = mutableListOf<BookUsage>()
        for (row in appSupportDao.listUsageWithPrivacy()) {
            val displayTitle = if (row.isPrivate == 1) PRIVATE_BOOK_USAGE_TITLE else row.bookTitle
            src += row.sourceChars
            dst += row.translatedChars
            inTok += row.inputTokens
            outTok += row.outputTokens
            cost += row.costCny
            perBook.add(BookUsage(row.bookId, displayTitle, row.translatedChars, row.costCny))
        }
        val sinceMillis = glossaryDao.getMetaValue(META_USAGE_SINCE_MS)?.toLongOrNull()?.takeIf { it > 0L }
            ?: run {
                var initTs = 0L
                roomDb.runInTransaction { initTs = getOrInitUsageSinceMillis() }
                initTs
            }
        return UsageStats(
            sourceChars = src,
            translatedChars = dst,
            inputTokens = inTok,
            outputTokens = outTok,
            estimatedCostCny = cost,
            perBook = perBook,
            sinceMillis = sinceMillis,
        )
    }

    fun resetUsageStats() {
        val now = System.currentTimeMillis()
        roomDb.runInTransaction {
            appSupportDao.clearAllUsage()
            glossaryDao.upsertMeta(AppMetaEntity(META_USAGE_SINCE_MS, now.toString()))
        }
    }
}
