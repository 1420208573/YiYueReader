package com.yiyue.reader.backend.db.room

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface GlossaryDao {

    @Query("SELECT * FROM glossary WHERE book_id = :bookId ORDER BY rowid ASC")
    fun listGlossary(bookId: String): List<GlossaryEntity>

    @Query(
        """
        SELECT g.id, g.book_id, g.original, g.translation, g.category, g.gender, g.note, g.auto_added,
               b.source_url, b.title_original
        FROM glossary g
        INNER JOIN books b ON b.id = g.book_id
        WHERE b.in_shelf = 1 AND b.is_private = 0
        ORDER BY g.rowid ASC
        """,
    )
    fun listAllPublicGlossaryWithMeta(): List<PublicGlossaryMetaRow>

    @Query("SELECT * FROM glossary WHERE book_id = :bookId AND LOWER(original) = LOWER(:original) LIMIT 1")
    fun findGlossaryEntry(bookId: String, original: String): GlossaryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertGlossary(entity: GlossaryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertGlossaryList(entities: List<GlossaryEntity>)

    @Query("DELETE FROM glossary WHERE id = :entryId")
    fun deleteGlossary(entryId: String)

    // ==================== 全章预读缓存 ====================

    @Query("SELECT * FROM chapter_preread WHERE book_id = :bookId AND chapter_index = :chapterIndex LIMIT 1")
    fun getPreReadCache(bookId: String, chapterIndex: Int): ChapterPreReadEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertPreReadCacheList(entities: List<ChapterPreReadEntity>)

    @Query("UPDATE chapter_preread SET worldview_delta = '' WHERE book_id = :bookId")
    fun clearPreReadWorldviewDelta(bookId: String)

    // ==================== 应用键值元数据（章节级术语 / 账单起始时间） ====================

    @Query("SELECT meta_val FROM app_meta WHERE meta_key = :key LIMIT 1")
    fun getMetaValue(key: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertMeta(meta: AppMetaEntity)

    @Query("DELETE FROM app_meta WHERE meta_key = :key")
    fun deleteMeta(key: String)

    @Query("DELETE FROM app_meta WHERE meta_key LIKE :prefixPattern")
    fun deleteMetaLike(prefixPattern: String)
}
