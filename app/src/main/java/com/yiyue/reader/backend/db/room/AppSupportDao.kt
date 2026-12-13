package com.yiyue.reader.backend.db.room

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface AppSupportDao {

    // ==================== 站点 AI 修复补丁 ====================

    @Query("SELECT * FROM site_patches WHERE hostname = :hostname LIMIT 1")
    fun getSitePatch(hostname: String): SitePatchEntity?

    @Query("SELECT * FROM site_patches")
    fun listSitePatches(): List<SitePatchEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertSitePatch(patch: SitePatchEntity)

    @Query("DELETE FROM site_patches WHERE hostname = :hostname")
    fun deleteSitePatch(hostname: String)

    // ==================== 原网页直译持久缓存 ====================

    @Query("SELECT * FROM web_inline_cache WHERE url_key = :urlKey")
    fun listWebInlineByUrlKey(urlKey: String): List<WebInlineCacheEntity>

    @Query("SELECT * FROM web_inline_cache WHERE url_key IN (:urlKeys)")
    fun listWebInlineByUrlKeys(urlKeys: List<String>): List<WebInlineCacheEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertWebInline(entity: WebInlineCacheEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertWebInlineList(entities: List<WebInlineCacheEntity>)

    @Query("UPDATE web_inline_cache SET translation = :translation WHERE url_key = :urlKey AND orig_hash = :origHash")
    fun updateWebInlineTranslation(urlKey: String, origHash: String, translation: String): Int

    @Query("SELECT COUNT(*) FROM web_inline_cache")
    fun countWebInlineCache(): Int

    @Query(
        "DELETE FROM web_inline_cache WHERE rowid IN (SELECT rowid FROM web_inline_cache ORDER BY updated_at ASC LIMIT :limit)",
    )
    fun pruneOldestWebInlineCache(limit: Int)

    @Query("SELECT COUNT(*) AS row_count, COALESCE(SUM(LENGTH(original) + LENGTH(translation)), 0) AS char_sum FROM web_inline_cache")
    fun readWebInlineCacheStats(): TextCountAndCharsRow

    @Query("DELETE FROM web_inline_cache")
    fun clearWebInlineCache(): Int

    // ==================== 书签 ====================

    @Query("SELECT * FROM bookmarks ORDER BY created_at DESC")
    fun listBookmarks(): List<BookmarkEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertBookmarkIgnore(bookmark: BookmarkEntity): Long

    @Query("DELETE FROM bookmarks WHERE url = :url")
    fun deleteBookmarkByUrl(url: String)

    // ==================== 批量任务 ====================

    @Query("SELECT * FROM batch_jobs ORDER BY started_at DESC")
    fun listBatchJobs(): List<BatchJobEntity>

    @Query("SELECT * FROM batch_jobs WHERE id = :jobId LIMIT 1")
    fun getBatchJob(jobId: String): BatchJobEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertBatchJob(job: BatchJobEntity)

    @Query(
        "UPDATE batch_jobs SET done_chapters = :doneChapters, failed_chapters = :failedChapters, next_pos = COALESCE(:nextPos, next_pos), current_chapter_title = :currentTitle, status = :status WHERE id = :jobId",
    )
    fun updateBatchJobProgress(
        jobId: String,
        doneChapters: Int,
        failedChapters: Int,
        nextPos: Int?,
        currentTitle: String?,
        status: String,
    )

    @Query(
        "UPDATE batch_jobs SET done_chapters = :doneChapters, failed_chapters = :failedChapters, next_pos = :nextPos, current_chapter_title = :currentTitle, status = :status WHERE id = :jobId AND status = :expectedStatus",
    )
    fun updateBatchJobProgressIfStatus(
        jobId: String,
        doneChapters: Int,
        failedChapters: Int,
        nextPos: Int,
        currentTitle: String?,
        status: String,
        expectedStatus: String,
    ): Int

    @Query("DELETE FROM batch_jobs WHERE id = :jobId")
    fun deleteBatchJob(jobId: String)

    @Query("DELETE FROM batch_jobs WHERE book_id = :bookId")
    fun deleteBatchJobsByBook(bookId: String)

    @Query("DELETE FROM batch_jobs WHERE book_id IN (SELECT id FROM books WHERE in_shelf = 0)")
    fun deleteBatchJobsForUncollectedBooks()

    // ==================== 用量统计 ====================

    @Query("SELECT * FROM usage_stats WHERE book_id = :bookId LIMIT 1")
    fun getUsageForBook(bookId: String): UsageStatsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertUsage(entity: UsageStatsEntity)

    @Query("UPDATE usage_stats SET book_title = :bookTitle WHERE book_id = :bookId")
    fun updateUsageBookTitle(bookId: String, bookTitle: String)

    @Query(
        """
        SELECT u.book_id, u.book_title, u.source_chars, u.translated_chars,
               u.input_tokens, u.output_tokens, u.cost_cny, COALESCE(b.is_private, 0) AS is_private
        FROM usage_stats u
        LEFT JOIN books b ON b.id = u.book_id
        ORDER BY u.translated_chars DESC
        """,
    )
    fun listUsageWithPrivacy(): List<UsageWithPrivacyRow>

    @Query("DELETE FROM usage_stats WHERE book_id = :bookId")
    fun deleteUsageByBook(bookId: String)

    @Query("DELETE FROM usage_stats")
    fun clearAllUsage()
}
