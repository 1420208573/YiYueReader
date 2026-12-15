package com.yiyue.reader.backend.db.room

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update

@Dao
interface BookChapterDao {

    // ==================== 书籍 ====================

    @Query("SELECT * FROM books ORDER BY last_read_at DESC")
    fun listBooks(): List<BookEntity>

    @Query("SELECT * FROM books WHERE id = :bookId LIMIT 1")
    fun getBook(bookId: String): BookEntity?

    @Query("SELECT id FROM books WHERE id = :bookId LIMIT 1")
    fun findBookIdById(bookId: String): String?

    @Query(
        "SELECT * FROM books WHERE source_url = :raw OR source_url = :trimmed OR source_url = :withSlash OR source_url = :encodedAt LIMIT 1",
    )
    fun findBookBySourceUrlVariants(
        raw: String,
        trimmed: String,
        withSlash: String,
        encodedAt: String,
    ): BookEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertBookIgnore(book: BookEntity): Long

    @Update
    fun updateBook(book: BookEntity): Int

    @Query("UPDATE books SET title_zh = :titleZh WHERE id = :bookId")
    fun updateBookTitleZh(bookId: String, titleZh: String?)

    @Query("UPDATE books SET worldview_note = :worldview WHERE id = :bookId")
    fun updateBookWorldview(bookId: String, worldview: String?): Int

    @Query("SELECT worldview_note FROM books WHERE id = :bookId LIMIT 1")
    fun getBookWorldview(bookId: String): String?

    @Query("UPDATE books SET title_original = :titleOriginal WHERE id = :bookId")
    fun updateBookTitleOriginal(bookId: String, titleOriginal: String)

    @Query("UPDATE books SET author = :author WHERE id = :bookId")
    fun updateBookAuthor(bookId: String, author: String)

    @Query("UPDATE books SET source_url = :sourceUrl WHERE id = :bookId")
    fun updateBookSourceUrl(bookId: String, sourceUrl: String): Int

    @Query("UPDATE books SET in_shelf = :inShelf WHERE id = :bookId")
    fun setBookInShelf(bookId: String, inShelf: Int)

    @Query("UPDATE books SET is_private = :isPrivate WHERE id = :bookId")
    fun setBookPrivate(bookId: String, isPrivate: Int)

    @Query("UPDATE books SET tags_json = :tagsJson WHERE id = :bookId")
    fun setBookTags(bookId: String, tagsJson: String)

    @Query("UPDATE books SET has_fresh_update = 0, new_chapter_count = 0 WHERE id = :bookId")
    fun markBookFreshUpdateSeen(bookId: String)

    @Query(
        "UPDATE books SET total_chapters = :totalChapters, new_chapter_count = :newCount, has_fresh_update = :hasFresh WHERE id = :bookId",
    )
    fun updateBookUpdateBadges(bookId: String, totalChapters: Int, newCount: Int, hasFresh: Int)

    @Query(
        "UPDATE books SET reading_chapter_index = :chapterIndex, reading_paragraph_index = :paragraphIndex, reading_scroll_offset = :scrollOffset, reading_chapter_title = COALESCE(:chapterTitle, reading_chapter_title), last_read_at = :lastReadAt WHERE id = :bookId",
    )
    fun updateReadingProgress(
        bookId: String,
        chapterIndex: Int,
        paragraphIndex: Int,
        scrollOffset: Int,
        chapterTitle: String?,
        lastReadAt: Long,
    )

    @Query("UPDATE books SET reading_chapter_index = :chapterIndex WHERE id = :bookId")
    fun updateReadingChapterIndex(bookId: String, chapterIndex: Int)

    @Query("UPDATE books SET total_chapters = :totalChapters WHERE id = :bookId")
    fun updateTotalChapters(bookId: String, totalChapters: Int)

    @Query("UPDATE books SET total_chapters = :totalChapters, translated_chapters = :translatedChapters WHERE id = :bookId")
    fun updateChapterCounts(bookId: String, totalChapters: Int, translatedChapters: Int)

    @Query("UPDATE books SET translated_chapters = :translatedChapters WHERE id = :bookId")
    fun updateTranslatedChapters(bookId: String, translatedChapters: Int)

    @Query("DELETE FROM books WHERE id = :bookId")
    fun deleteBook(bookId: String): Int

    @Query("SELECT id FROM books WHERE in_shelf = 0")
    fun listUncollectedBookIds(): List<String>

    @Query("DELETE FROM books WHERE in_shelf = 0")
    fun deleteUncollectedBooks(): Int

    @Query("SELECT id, tags_json FROM books")
    fun listBookTagRows(): List<BookTagsRow>

    @Query("SELECT in_shelf, COUNT(*) AS book_count, COALESCE(SUM(translated_chapters), 0) AS translated_sum FROM books GROUP BY in_shelf")
    fun readShelfBookStats(): List<ShelfBookStatsRow>

    // ==================== 章节 ====================

    @Query(
        "SELECT book_id, chapter_index FROM chapters WHERE url = :raw OR url = :trimmed OR url = :withSlash OR url = :encodedAt LIMIT 1",
    )
    fun findChapterByUrlVariants(
        raw: String,
        trimmed: String,
        withSlash: String,
        encodedAt: String,
    ): ChapterUrlRefRow?

    @Query("SELECT * FROM chapters WHERE book_id = :bookId ORDER BY chapter_index ASC")
    fun listChapterEntities(bookId: String): List<ChapterEntity>

    @Query("SELECT * FROM chapters WHERE book_id = :bookId AND chapter_index = :chapterIndex LIMIT 1")
    fun getChapter(bookId: String, chapterIndex: Int): ChapterEntity?

    @Query("SELECT chapter_index, url FROM chapters WHERE book_id = :bookId ORDER BY chapter_index ASC")
    fun listChapterIndexUrls(bookId: String): List<ChapterIndexUrlRow>

    @Query("SELECT url FROM chapters WHERE book_id = :bookId")
    fun listChapterUrls(bookId: String): List<String>

    @Query("SELECT COUNT(*) FROM chapters WHERE book_id = :bookId")
    fun countChapters(bookId: String): Int

    @Query("SELECT chapter_index FROM chapters WHERE book_id = :bookId AND fetched = 1 ORDER BY chapter_index ASC")
    fun listFetchedChapterIndices(bookId: String): List<Int>

    @Query(
        """
        SELECT c.chapter_index,
               COALESCE(SUM(CASE WHEN b.block_type = 'TEXT' AND b.text_kind != 'DIVIDER' THEN 1 ELSE 0 END), 0) AS p_total,
               COALESCE(SUM(CASE WHEN b.block_type = 'TEXT' AND b.text_kind != 'DIVIDER' AND b.translation IS NOT NULL AND b.translation != '' THEN 1 ELSE 0 END), 0) AS p_done
        FROM chapters c
        LEFT JOIN blocks b ON b.book_id = c.book_id AND b.chapter_index = c.chapter_index
        WHERE c.book_id = :bookId
        GROUP BY c.chapter_index
        """,
    )
    fun countParagraphsPerChapter(bookId: String): List<ChapterParagraphCountRow>

    @Query(
        """
        SELECT c.chapter_index, c.title_original, c.title_zh, c.url, c.fetched,
               COALESCE(SUM(CASE WHEN b.block_type = 'TEXT' AND b.text_kind != 'DIVIDER' THEN 1 ELSE 0 END), 0) AS p_total,
               COALESCE(SUM(CASE WHEN b.block_type = 'TEXT' AND b.text_kind != 'DIVIDER' AND b.translation IS NOT NULL AND b.translation != '' THEN 1 ELSE 0 END), 0) AS p_done
        FROM chapters c
        LEFT JOIN blocks b ON b.book_id = c.book_id AND b.chapter_index = c.chapter_index
        WHERE c.book_id = :bookId
        GROUP BY c.chapter_index
        ORDER BY c.chapter_index ASC
        """,
    )
    fun listChaptersWithCounts(bookId: String): List<ChapterWithCountsRow>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertChapterIgnore(chapter: ChapterEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertChapter(chapter: ChapterEntity)

    @Query("UPDATE chapters SET title_zh = :titleZh WHERE book_id = :bookId AND chapter_index = :chapterIndex")
    fun updateChapterTitleZh(bookId: String, chapterIndex: Int, titleZh: String?): Int

    @Query("UPDATE chapters SET choices_json = :choicesJson WHERE book_id = :bookId AND chapter_index = :chapterIndex")
    fun updateChapterChoices(bookId: String, chapterIndex: Int, choicesJson: String)

    @Query("UPDATE chapters SET fetched = :fetched WHERE book_id = :bookId AND chapter_index = :chapterIndex")
    fun updateChapterFetched(bookId: String, chapterIndex: Int, fetched: Int)

    @Query(
        "UPDATE chapters SET chapter_index = :newIdx, url = :newUrl WHERE book_id = :bookId AND chapter_index = :oldIdx",
    )
    fun moveChapterIndexAndUrl(bookId: String, oldIdx: Int, newIdx: Int, newUrl: String)

    @Query("UPDATE chapters SET chapter_index = :newIdx WHERE book_id = :bookId AND chapter_index = :oldIdx")
    fun moveChapterIndex(bookId: String, oldIdx: Int, newIdx: Int)

    // ==================== 段落块 ====================

    @Query("SELECT * FROM blocks WHERE book_id = :bookId AND chapter_index = :chapterIndex ORDER BY block_index ASC")
    fun listBlocksForChapter(bookId: String, chapterIndex: Int): List<BlockEntity>

    @Query("SELECT * FROM blocks WHERE book_id = :bookId AND chapter_index = :chapterIndex AND block_index = :blockIndex LIMIT 1")
    fun getBlock(bookId: String, chapterIndex: Int, blockIndex: Int): BlockEntity?

    @Query("SELECT * FROM blocks WHERE book_id = :bookId AND chapter_index = :chapterIndex AND block_type = 'TEXT' AND translation IS NOT NULL ORDER BY block_index ASC")
    fun listTranslatedBlocksForChapter(bookId: String, chapterIndex: Int): List<BlockEntity>

    @Query(
        "SELECT block_index, original FROM blocks WHERE book_id = :bookId AND chapter_index = :chapterIndex AND block_type = 'TEXT' AND (translation IS NULL OR translation = '') ORDER BY block_index ASC",
    )
    fun listUntranslatedBlocksForChapter(bookId: String, chapterIndex: Int): List<UntranslatedBlockRow>

    @Query(
        "SELECT chapter_index, block_index, original, translation FROM blocks WHERE book_id = :bookId AND block_type = 'TEXT' AND translation IS NOT NULL",
    )
    fun listTranslatedBlocksInBook(bookId: String): List<TranslatedBlockRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertBlocks(blocks: List<BlockEntity>)

    @Query("DELETE FROM blocks WHERE book_id = :bookId AND chapter_index = :chapterIndex")
    fun deleteBlocksForChapter(bookId: String, chapterIndex: Int)

    @Query("UPDATE blocks SET chapter_index = :newIdx WHERE book_id = :bookId AND chapter_index = :oldIdx")
    fun moveBlocksChapterIndex(bookId: String, oldIdx: Int, newIdx: Int)

    @Query(
        "UPDATE blocks SET translation = :translation, translated_by = COALESCE(:modelName, translated_by), via_backup = :viaBackup, manually_edited = :manuallyEdited WHERE book_id = :bookId AND chapter_index = :chapterIndex AND block_index = :blockIndex",
    )
    fun saveParagraphTranslation(
        bookId: String,
        chapterIndex: Int,
        blockIndex: Int,
        translation: String,
        modelName: String?,
        viaBackup: Int,
        manuallyEdited: Int,
    )

    @Query(
        "UPDATE blocks SET translation = :translation WHERE book_id = :bookId AND chapter_index = :chapterIndex AND block_index = :blockIndex",
    )
    fun updateBlockTranslationText(bookId: String, chapterIndex: Int, blockIndex: Int, translation: String): Int

    @Query(
        """
        SELECT COUNT(*) AS row_count,
               COALESCE(SUM(LENGTH(b.original) + LENGTH(COALESCE(b.translation, ''))), 0) AS char_sum
        FROM blocks b
        INNER JOIN books bk ON bk.id = b.book_id
        WHERE bk.in_shelf = 0
        """,
    )
    fun readUncollectedBlockStats(): TextCountAndCharsRow

    // ==================== 全书全文检索（Room FTS4 倒排索引 + LIKE 兜底） ====================

    @Insert
    fun insertFtsBlocks(entries: List<BlockFtsEntity>)

    @Insert
    fun insertFtsBlock(entry: BlockFtsEntity)

    @Query("DELETE FROM blocks_fts WHERE blocks_fts MATCH :bookTokenMatch AND book_id = :bookId AND chapter_index = :chapterIndex AND block_index = :blockIndex")
    fun deleteFtsForBlock(bookTokenMatch: String, bookId: String, chapterIndex: Int, blockIndex: Int)

    @Query("DELETE FROM blocks_fts WHERE blocks_fts MATCH :bookTokenMatch AND book_id = :bookId AND chapter_index = :chapterIndex")
    fun deleteFtsForChapter(bookTokenMatch: String, bookId: String, chapterIndex: Int)

    @Query("DELETE FROM blocks_fts WHERE blocks_fts MATCH :bookTokenMatch AND book_id = :bookId")
    fun deleteFtsForBook(bookTokenMatch: String, bookId: String)

    @Query(
        """
        SELECT b.chapter_index, b.block_index, b.original, b.translation,
               COALESCE(NULLIF(c.title_zh, ''), c.title_original) AS ch_title
        FROM blocks_fts
        INNER JOIN blocks b
            ON b.book_id = blocks_fts.book_id
           AND b.chapter_index = blocks_fts.chapter_index
           AND b.block_index = blocks_fts.block_index
        INNER JOIN chapters c
            ON b.book_id = c.book_id AND b.chapter_index = c.chapter_index
        WHERE blocks_fts MATCH :ftsQuery
          AND b.book_id = :bookId
          AND b.block_type = 'TEXT'
          AND (b.translation LIKE :pattern ESCAPE '\' OR b.original LIKE :pattern ESCAPE '\')
        ORDER BY b.chapter_index ASC, b.block_index ASC
        LIMIT :limit
        """,
    )
    fun searchBlocksInBookFts(bookId: String, ftsQuery: String, pattern: String, limit: Int): List<BlockSearchRow>

    @Query(
        """
        SELECT b.chapter_index, b.block_index, b.original, b.translation,
               COALESCE(NULLIF(c.title_zh, ''), c.title_original) AS ch_title
        FROM blocks b
        INNER JOIN chapters c ON b.book_id = c.book_id AND b.chapter_index = c.chapter_index
        WHERE b.book_id = :bookId AND b.block_type = 'TEXT'
          AND (b.translation LIKE :pattern ESCAPE '\' OR b.original LIKE :pattern ESCAPE '\')
        ORDER BY b.chapter_index ASC, b.block_index ASC
        LIMIT :limit
        """,
    )
    fun searchBlocksInBook(bookId: String, pattern: String, limit: Int): List<BlockSearchRow>

    // ==================== 标签 ====================

    @Query("SELECT name FROM tags ORDER BY created_at ASC")
    fun listTagNames(): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertTagIgnore(tag: TagEntity): Long

    @Query("DELETE FROM tags WHERE name = :name")
    fun deleteTag(name: String)
}
