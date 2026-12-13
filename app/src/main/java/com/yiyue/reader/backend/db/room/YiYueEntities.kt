package com.yiyue.reader.backend.db.room

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.yiyue.reader.backend.db.BatchJobRecord
import com.yiyue.reader.backend.db.SitePatchRecord
import com.yiyue.reader.backend.db.parseIntList
import com.yiyue.reader.backend.db.parseStringList
import com.yiyue.reader.backend.db.toIntJsonArrayString
import com.yiyue.reader.backend.db.toJsonArrayString
import com.yiyue.reader.domain.model.BatchJob
import com.yiyue.reader.domain.model.BatchStatus
import com.yiyue.reader.domain.model.Book
import com.yiyue.reader.domain.model.BookLanguage
import com.yiyue.reader.domain.model.BookStatus
import com.yiyue.reader.domain.model.Bookmark
import com.yiyue.reader.domain.model.ContentBlock
import com.yiyue.reader.domain.model.Gender
import com.yiyue.reader.domain.model.GlossaryCategory
import com.yiyue.reader.domain.model.GlossaryEntry
import com.yiyue.reader.domain.model.TextKind

@Entity(
    tableName = "books",
    indices = [
        Index(value = ["source_url"], name = "idx_books_source_url", unique = true),
        Index(
            value = ["in_shelf", "is_private", "last_read_at"],
            name = "idx_books_shelf_read",
            orders = [Index.Order.ASC, Index.Order.ASC, Index.Order.DESC],
        ),
    ],
)
data class BookEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "title_zh")
    val titleZh: String?,
    @ColumnInfo(name = "title_original")
    val titleOriginal: String,
    @ColumnInfo(name = "author")
    val author: String,
    @ColumnInfo(name = "source_site")
    val sourceSite: String,
    @ColumnInfo(name = "source_url")
    val sourceUrl: String,
    @ColumnInfo(name = "cover_url")
    val coverUrl: String?,
    @ColumnInfo(name = "language")
    val language: String,
    @ColumnInfo(name = "status")
    val status: String,
    @ColumnInfo(name = "tags_json")
    val tagsJson: String,
    @ColumnInfo(name = "is_private")
    val isPrivate: Int,
    @ColumnInfo(name = "total_chapters")
    val totalChapters: Int,
    @ColumnInfo(name = "translated_chapters")
    val translatedChapters: Int,
    @ColumnInfo(name = "reading_chapter_index")
    val readingChapterIndex: Int,
    @ColumnInfo(name = "reading_paragraph_index")
    val readingParagraphIndex: Int,
    @ColumnInfo(name = "reading_scroll_offset")
    val readingScrollOffset: Int,
    @ColumnInfo(name = "in_shelf")
    val inShelf: Int,
    @ColumnInfo(name = "worldview_note")
    val worldviewNote: String?,
    @ColumnInfo(name = "reading_chapter_title")
    val readingChapterTitle: String?,
    @ColumnInfo(name = "has_fresh_update")
    val hasFreshUpdate: Int,
    @ColumnInfo(name = "new_chapter_count")
    val newChapterCount: Int,
    @ColumnInfo(name = "last_read_at")
    val lastReadAt: Long,
) {
    fun toDomain(): Book = Book(
        id = id,
        titleZh = titleZh,
        titleOriginal = titleOriginal,
        author = author,
        sourceSite = sourceSite,
        sourceUrl = sourceUrl,
        coverUrl = coverUrl,
        language = runCatching { BookLanguage.valueOf(language) }.getOrDefault(BookLanguage.ENGLISH),
        status = runCatching { BookStatus.valueOf(status) }.getOrDefault(BookStatus.UNKNOWN),
        tags = tagsJson.parseStringList(),
        isPrivate = isPrivate == 1,
        totalChapters = totalChapters,
        translatedChapters = translatedChapters,
        readingChapterIndex = readingChapterIndex,
        readingParagraphIndex = readingParagraphIndex,
        readingChapterTitle = readingChapterTitle,
        readingScrollOffset = readingScrollOffset,
        inShelf = inShelf == 1,
        worldviewNote = worldviewNote,
        hasFreshTranslatedUpdate = hasFreshUpdate == 1,
        newChapterCount = newChapterCount,
        lastReadAt = lastReadAt,
    )

    companion object {
        fun fromDomain(book: Book, idOverride: String = book.id): BookEntity = BookEntity(
            id = idOverride,
            titleZh = book.titleZh,
            titleOriginal = book.titleOriginal,
            author = book.author,
            sourceSite = book.sourceSite,
            sourceUrl = book.sourceUrl,
            coverUrl = book.coverUrl,
            language = book.language.name,
            status = book.status.name,
            tagsJson = book.tags.toJsonArrayString(),
            isPrivate = if (book.isPrivate) 1 else 0,
            totalChapters = book.totalChapters,
            translatedChapters = book.translatedChapters,
            readingChapterIndex = book.readingChapterIndex,
            readingParagraphIndex = book.readingParagraphIndex,
            readingScrollOffset = book.readingScrollOffset,
            inShelf = if (book.inShelf) 1 else 0,
            worldviewNote = book.worldviewNote?.takeIf { it.isNotBlank() },
            readingChapterTitle = book.readingChapterTitle,
            hasFreshUpdate = if (book.hasFreshTranslatedUpdate) 1 else 0,
            newChapterCount = book.newChapterCount,
            lastReadAt = book.lastReadAt,
        )
    }
}

@Entity(
    tableName = "chapters",
    primaryKeys = ["book_id", "chapter_index"],
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["id"],
            childColumns = ["book_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["url"], name = "idx_chapters_url"),
    ],
)
data class ChapterEntity(
    @ColumnInfo(name = "book_id")
    val bookId: String,
    @ColumnInfo(name = "chapter_index")
    val chapterIndex: Int,
    @ColumnInfo(name = "title_original")
    val titleOriginal: String,
    @ColumnInfo(name = "title_zh")
    val titleZh: String?,
    @ColumnInfo(name = "url")
    val url: String,
    @ColumnInfo(name = "choices_json")
    val choicesJson: String,
    @ColumnInfo(name = "fetched")
    val fetched: Int,
)

@Entity(
    tableName = "blocks",
    primaryKeys = ["book_id", "chapter_index", "block_index"],
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["id"],
            childColumns = ["book_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["book_id", "chapter_index"], name = "idx_blocks_book_ch"),
    ],
)
data class BlockEntity(
    @ColumnInfo(name = "book_id")
    val bookId: String,
    @ColumnInfo(name = "chapter_index")
    val chapterIndex: Int,
    @ColumnInfo(name = "block_index")
    val blockIndex: Int,
    @ColumnInfo(name = "block_type")
    val blockType: String,
    @ColumnInfo(name = "original")
    val original: String,
    @ColumnInfo(name = "translation")
    val translation: String?,
    @ColumnInfo(name = "text_kind")
    val textKind: String,
    @ColumnInfo(name = "translated_by")
    val translatedBy: String?,
    @ColumnInfo(name = "via_backup")
    val viaBackup: Int,
    @ColumnInfo(name = "manually_edited")
    val manuallyEdited: Int,
    @ColumnInfo(name = "image_url")
    val imageUrl: String?,
    @ColumnInfo(name = "image_caption")
    val imageCaption: String?,
) {
    fun toContentBlock(): ContentBlock = if (blockType == "IMAGE") {
        ContentBlock.Image(
            index = blockIndex,
            url = imageUrl.orEmpty(),
            caption = imageCaption,
        )
    } else {
        ContentBlock.Text(
            index = blockIndex,
            original = original,
            translation = translation,
            kind = runCatching { TextKind.valueOf(textKind) }.getOrDefault(TextKind.BODY),
            translatedBy = translatedBy,
            viaBackup = viaBackup == 1,
            manuallyEdited = manuallyEdited == 1,
        )
    }
}

@Entity(tableName = "tags")
data class TagEntity(
    @PrimaryKey
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
)

@Entity(
    tableName = "glossary",
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["id"],
            childColumns = ["book_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["book_id"], name = "idx_glossary_book"),
        Index(value = ["book_id", "original"], name = "idx_glossary_book_orig"),
    ],
)
data class GlossaryEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "book_id")
    val bookId: String,
    @ColumnInfo(name = "original")
    val original: String,
    @ColumnInfo(name = "translation")
    val translation: String,
    @ColumnInfo(name = "category")
    val category: String,
    @ColumnInfo(name = "gender")
    val gender: String?,
    @ColumnInfo(name = "note")
    val note: String,
    @ColumnInfo(name = "auto_added")
    val autoAdded: Int,
) {
    fun toDomain(): GlossaryEntry = GlossaryEntry(
        id = id,
        bookId = bookId,
        original = original,
        translation = translation,
        category = runCatching { GlossaryCategory.valueOf(category) }.getOrDefault(GlossaryCategory.CHARACTER),
        gender = gender?.let { g -> runCatching { Gender.valueOf(g) }.getOrNull() },
        note = note,
        autoAdded = autoAdded == 1,
    )

    companion object {
        fun fromDomain(entry: GlossaryEntry, idOverride: String = entry.id): GlossaryEntity = GlossaryEntity(
            id = idOverride,
            bookId = entry.bookId,
            original = entry.original,
            translation = entry.translation,
            category = entry.category.name,
            gender = entry.gender?.name,
            note = entry.note,
            autoAdded = if (entry.autoAdded) 1 else 0,
        )
    }
}

@Entity(tableName = "site_patches")
data class SitePatchEntity(
    @PrimaryKey
    @ColumnInfo(name = "hostname")
    val hostname: String,
    @ColumnInfo(name = "rule_json")
    val ruleJson: String,
    @ColumnInfo(name = "reason")
    val reason: String,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
    @ColumnInfo(name = "prev_rule_json")
    val prevRuleJson: String?,
) {
    fun toRecord(): SitePatchRecord = SitePatchRecord(
        hostname = hostname,
        ruleJson = ruleJson,
        reason = reason,
        updatedAt = updatedAt,
        prevRuleJson = prevRuleJson,
    )
}

@Entity(
    tableName = "bookmarks",
    indices = [
        Index(value = ["url"], name = "idx_bookmarks_url", unique = true),
    ],
)
data class BookmarkEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "title")
    val title: String,
    @ColumnInfo(name = "url")
    val url: String,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
) {
    fun toDomain(): Bookmark = Bookmark(id = id, title = title, url = url, createdAt = createdAt)
}

@Entity(
    tableName = "batch_jobs",
    indices = [
        Index(
            value = ["book_id", "started_at"],
            name = "idx_batch_book",
            orders = [Index.Order.ASC, Index.Order.DESC],
        ),
    ],
)
data class BatchJobEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "book_id")
    val bookId: String,
    @ColumnInfo(name = "book_title")
    val bookTitle: String,
    @ColumnInfo(name = "indices_json")
    val indicesJson: String,
    @ColumnInfo(name = "skip_translated")
    val skipTranslated: Int,
    @ColumnInfo(name = "total_chapters")
    val totalChapters: Int,
    @ColumnInfo(name = "done_chapters")
    val doneChapters: Int,
    @ColumnInfo(name = "failed_chapters")
    val failedChapters: Int,
    @ColumnInfo(name = "next_pos")
    val nextPos: Int,
    @ColumnInfo(name = "current_chapter_title")
    val currentChapterTitle: String?,
    @ColumnInfo(name = "status")
    val status: String,
    @ColumnInfo(name = "started_at")
    val startedAt: Long,
) {
    fun toRecord(): BatchJobRecord {
        val job = BatchJob(
            id = id,
            bookId = bookId,
            bookTitle = bookTitle,
            totalChapters = totalChapters,
            doneChapters = doneChapters,
            failedChapters = failedChapters,
            currentChapterTitle = currentChapterTitle,
            status = runCatching { BatchStatus.valueOf(status) }.getOrDefault(BatchStatus.QUEUED),
            startedAt = startedAt,
        )
        return BatchJobRecord(
            job = job,
            chapterIndices = indicesJson.parseIntList(),
            skipTranslated = skipTranslated == 1,
            nextPos = nextPos,
        )
    }

    companion object {
        fun fromRecord(record: BatchJobRecord): BatchJobEntity = BatchJobEntity(
            id = record.job.id,
            bookId = record.job.bookId,
            bookTitle = record.job.bookTitle,
            indicesJson = record.chapterIndices.toIntJsonArrayString(),
            skipTranslated = if (record.skipTranslated) 1 else 0,
            totalChapters = record.job.totalChapters,
            doneChapters = record.job.doneChapters,
            failedChapters = record.job.failedChapters,
            nextPos = record.nextPos,
            currentChapterTitle = record.job.currentChapterTitle,
            status = record.job.status.name,
            startedAt = record.job.startedAt,
        )
    }
}

@Entity(tableName = "usage_stats")
data class UsageStatsEntity(
    @PrimaryKey
    @ColumnInfo(name = "book_id")
    val bookId: String,
    @ColumnInfo(name = "book_title")
    val bookTitle: String,
    @ColumnInfo(name = "source_chars")
    val sourceChars: Long,
    @ColumnInfo(name = "translated_chars")
    val translatedChars: Long,
    @ColumnInfo(name = "input_tokens")
    val inputTokens: Long,
    @ColumnInfo(name = "output_tokens")
    val outputTokens: Long,
    @ColumnInfo(name = "cost_cny")
    val costCny: Double,
)

@Entity(
    tableName = "web_inline_cache",
    primaryKeys = ["url_key", "orig_hash"],
    indices = [
        Index(value = ["updated_at"], name = "idx_web_cache_ts"),
    ],
)
data class WebInlineCacheEntity(
    @ColumnInfo(name = "url_key")
    val urlKey: String,
    @ColumnInfo(name = "orig_hash")
    val origHash: String,
    @ColumnInfo(name = "original")
    val original: String,
    @ColumnInfo(name = "translation")
    val translation: String,
    @ColumnInfo(name = "model_name")
    val modelName: String?,
    @ColumnInfo(name = "via_backup")
    val viaBackup: Int,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
)

@Entity(
    tableName = "chapter_preread",
    primaryKeys = ["book_id", "chapter_index"],
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["id"],
            childColumns = ["book_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class ChapterPreReadEntity(
    @ColumnInfo(name = "book_id")
    val bookId: String,
    @ColumnInfo(name = "chapter_index")
    val chapterIndex: Int,
    @ColumnInfo(name = "terms_json")
    val termsJson: String,
    @ColumnInfo(name = "worldview_delta")
    val worldviewDelta: String,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
)

@Entity(tableName = "app_meta")
data class AppMetaEntity(
    @PrimaryKey
    @ColumnInfo(name = "meta_key")
    val metaKey: String,
    @ColumnInfo(name = "meta_val")
    val metaVal: String,
)

// ==================== Room 查询投影模型 ====================

data class ChapterWithCountsRow(
    @ColumnInfo(name = "chapter_index") val chapterIndex: Int,
    @ColumnInfo(name = "title_original") val titleOriginal: String,
    @ColumnInfo(name = "title_zh") val titleZh: String?,
    @ColumnInfo(name = "url") val url: String,
    @ColumnInfo(name = "fetched") val fetched: Int,
    @ColumnInfo(name = "p_total") val pTotal: Int,
    @ColumnInfo(name = "p_done") val pDone: Int,
)

data class ChapterParagraphCountRow(
    @ColumnInfo(name = "chapter_index") val chapterIndex: Int,
    @ColumnInfo(name = "p_total") val pTotal: Int,
    @ColumnInfo(name = "p_done") val pDone: Int,
)

data class ChapterUrlRefRow(
    @ColumnInfo(name = "book_id") val bookId: String,
    @ColumnInfo(name = "chapter_index") val chapterIndex: Int,
)

data class ChapterIndexUrlRow(
    @ColumnInfo(name = "chapter_index") val chapterIndex: Int,
    @ColumnInfo(name = "url") val url: String,
)

data class BookTagsRow(
    @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "tags_json") val tagsJson: String,
)

data class BlockSearchRow(
    @ColumnInfo(name = "chapter_index") val chapterIndex: Int,
    @ColumnInfo(name = "block_index") val blockIndex: Int,
    @ColumnInfo(name = "original") val original: String,
    @ColumnInfo(name = "translation") val translation: String?,
    @ColumnInfo(name = "ch_title") val chTitle: String?,
)

data class UntranslatedBlockRow(
    @ColumnInfo(name = "block_index") val blockIndex: Int,
    @ColumnInfo(name = "original") val original: String,
)

data class TranslatedBlockRow(
    @ColumnInfo(name = "chapter_index") val chapterIndex: Int,
    @ColumnInfo(name = "block_index") val blockIndex: Int,
    @ColumnInfo(name = "original") val original: String,
    @ColumnInfo(name = "translation") val translation: String,
)

data class PublicGlossaryMetaRow(
    @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "book_id") val bookId: String,
    @ColumnInfo(name = "original") val original: String,
    @ColumnInfo(name = "translation") val translation: String,
    @ColumnInfo(name = "category") val category: String,
    @ColumnInfo(name = "gender") val gender: String?,
    @ColumnInfo(name = "note") val note: String,
    @ColumnInfo(name = "auto_added") val autoAdded: Int,
    @ColumnInfo(name = "source_url") val sourceUrl: String,
    @ColumnInfo(name = "title_original") val titleOriginal: String,
)

data class ShelfBookStatsRow(
    @ColumnInfo(name = "in_shelf") val inShelf: Int,
    @ColumnInfo(name = "book_count") val bookCount: Int,
    @ColumnInfo(name = "translated_sum") val translatedSum: Int,
)

data class TextCountAndCharsRow(
    @ColumnInfo(name = "row_count") val rowCount: Int,
    @ColumnInfo(name = "char_sum") val charSum: Long,
)

data class UsageWithPrivacyRow(
    @ColumnInfo(name = "book_id") val bookId: String,
    @ColumnInfo(name = "book_title") val bookTitle: String,
    @ColumnInfo(name = "source_chars") val sourceChars: Long,
    @ColumnInfo(name = "translated_chars") val translatedChars: Long,
    @ColumnInfo(name = "input_tokens") val inputTokens: Long,
    @ColumnInfo(name = "output_tokens") val outputTokens: Long,
    @ColumnInfo(name = "cost_cny") val costCny: Double,
    @ColumnInfo(name = "is_private") val isPrivate: Int,
)
