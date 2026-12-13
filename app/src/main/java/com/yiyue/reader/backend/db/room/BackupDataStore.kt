package com.yiyue.reader.backend.db.room

import android.util.JsonWriter
import com.yiyue.reader.backend.db.BackupBlockRecord
import com.yiyue.reader.backend.db.parseStringList
import com.yiyue.reader.backend.db.toJsonArrayString
import com.yiyue.reader.backend.extractor.SiteRules
import com.yiyue.reader.domain.model.Book

/**
 * 基于 Room DAO 的流式备份导出与无损增量合并模块：
 * - 流式按章写出 `yiyue_backup_v2` JSON，避免一次性加载整库正文导致 OOM；
 * - 备份恢复 / WebDAV 同步合并时绝不触发 ON DELETE CASCADE，并实时同步 FTS4 全文索引。
 */
class BackupDataStore(
    private val roomDb: YiYueRoomDatabase,
) {
    private val bookChapterDao: BookChapterDao get() = roomDb.bookChapterDao()

    private fun urlVariants(rawUrl: String): Triple<String, String, String> {
        val clean = SiteRules.cleanUrl(rawUrl)
        val trimmed = clean.trimEnd('/')
        val withSlash = if (trimmed.isEmpty()) "/" else "$trimmed/"
        val encodedAt = trimmed.replace("@", "%40")
        return Triple(trimmed, withSlash, encodedAt)
    }

    /**
     * 备份恢复 / WebDAV 同步专用无损合并书籍：
     * 绝不使用 REPLACE（避免 ON DELETE CASCADE 清空章节与译文）；按 lastReadAt 保留更新的阅读进度。
     */
    fun mergeBookFromBackup(book: Book): String {
        var resolvedId = book.id
        roomDb.runInTransaction {
            val existing = bookChapterDao.getBook(book.id) ?: run {
                val (trimmed, withSlash, encodedAt) = urlVariants(book.sourceUrl)
                bookChapterDao.findBookBySourceUrlVariants(book.sourceUrl, trimmed, withSlash, encodedAt)
            }
            if (existing != null) {
                resolvedId = existing.id
                val found = existing.toDomain()
                val newerRead = book.lastReadAt > found.lastReadAt
                val mergedTitleZh = found.titleZh?.takeIf { it.isNotBlank() } ?: book.titleZh
                val mergedTitleOrig = if (found.titleOriginal.isBlank() && book.titleOriginal.isNotBlank()) {
                    book.titleOriginal
                } else {
                    found.titleOriginal
                }
                val mergedAuthor = if (found.author.isBlank() && book.author.isNotBlank()) book.author else found.author
                val mergedTags = (found.tags + book.tags).distinct()
                val mergedWv = found.worldviewNote?.takeIf { it.isNotBlank() } ?: book.worldviewNote
                val updated = existing.copy(
                    titleZh = mergedTitleZh,
                    titleOriginal = mergedTitleOrig,
                    author = mergedAuthor,
                    tagsJson = mergedTags.toJsonArrayString(),
                    isPrivate = if (found.isPrivate || book.isPrivate) 1 else 0,
                    inShelf = if (found.inShelf || book.inShelf) 1 else 0,
                    worldviewNote = mergedWv?.takeIf { it.isNotBlank() },
                    readingChapterIndex = if (newerRead) book.readingChapterIndex else existing.readingChapterIndex,
                    readingParagraphIndex = if (newerRead) book.readingParagraphIndex else existing.readingParagraphIndex,
                    readingScrollOffset = if (newerRead) book.readingScrollOffset else existing.readingScrollOffset,
                    readingChapterTitle = if (newerRead && book.readingChapterTitle != null) {
                        book.readingChapterTitle
                    } else {
                        existing.readingChapterTitle
                    },
                    lastReadAt = if (newerRead) book.lastReadAt else existing.lastReadAt,
                )
                bookChapterDao.updateBook(updated)
            } else {
                bookChapterDao.insertBookIgnore(
                    BookEntity.fromDomain(
                        book.copy(hasFreshTranslatedUpdate = false, newChapterCount = 0),
                    ),
                )
            }
        }
        return resolvedId
    }

    /**
     * 按章流式导出单本书的全部章节与段落至 JsonWriter（字段与 yiyue_backup_v2 100% 兼容，低峰值内存）。
     */
    fun streamBookChaptersJson(bookId: String, writer: JsonWriter): Int {
        val chapters = bookChapterDao.listChapterEntities(bookId)
        writer.beginArray()
        for (ch in chapters) {
            writer.beginObject()
            writer.name("index").value(ch.chapterIndex.toLong())
            writer.name("titleOriginal").value(ch.titleOriginal)
            if (!ch.titleZh.isNullOrBlank()) {
                writer.name("titleZh").value(ch.titleZh)
            }
            writer.name("url").value(ch.url)
            if (ch.choicesJson.isNotEmpty() && ch.choicesJson != "[]") {
                writer.name("choicesJson").value(ch.choicesJson)
            }
            val fetched = ch.fetched == 1
            writer.name("fetched").value(fetched)
            if (fetched) {
                val blocks = bookChapterDao.listBlocksForChapter(bookId, ch.chapterIndex)
                if (blocks.isNotEmpty()) {
                    writer.name("blocks")
                    writer.beginArray()
                    for (b in blocks) {
                        writer.beginObject()
                        writer.name("i").value(b.blockIndex.toLong())
                        writer.name("t").value(b.blockType)
                        if (b.original.isNotEmpty()) writer.name("o").value(b.original)
                        if (!b.translation.isNullOrEmpty()) writer.name("zh").value(b.translation)
                        if (b.textKind.isNotEmpty() && b.textKind != "BODY") writer.name("k").value(b.textKind)
                        if (!b.translatedBy.isNullOrEmpty()) writer.name("by").value(b.translatedBy)
                        if (b.viaBackup == 1) writer.name("bk").value(true)
                        if (b.manuallyEdited == 1) writer.name("ed").value(true)
                        if (!b.imageUrl.isNullOrEmpty()) writer.name("iu").value(b.imageUrl)
                        if (!b.imageCaption.isNullOrEmpty()) writer.name("ic").value(b.imageCaption)
                        writer.endObject()
                    }
                    writer.endArray()
                }
            }
            writer.endObject()
        }
        writer.endArray()
        return chapters.size
    }

    /**
     * 无损合并单章备份/云同步数据：严格校验原文匹配，保留本地已有译文并补齐缺失译文，同步更新 FTS4 索引。
     */
    fun mergeSingleChapterFromBackup(
        bookId: String,
        chapterIndex: Int,
        titleOrig: String,
        titleZh: String?,
        url: String,
        choicesJson: String,
        backupFetched: Boolean,
        blocks: List<BackupBlockRecord>,
    ) {
        if (chapterIndex < 0) return
        roomDb.runInTransaction {
            val local = bookChapterDao.getChapter(bookId, chapterIndex)
            if (local == null) {
                bookChapterDao.upsertChapter(
                    ChapterEntity(
                        bookId = bookId,
                        chapterIndex = chapterIndex,
                        titleOriginal = titleOrig,
                        titleZh = titleZh?.takeIf { it.isNotBlank() },
                        url = url,
                        choicesJson = choicesJson.ifBlank { "[]" },
                        fetched = if (backupFetched && blocks.isNotEmpty()) 1 else 0,
                    ),
                )
                insertBackupBlockRecords(bookId, chapterIndex, blocks)
            } else {
                val localFetched = local.fetched == 1
                val updatedTitleZh = if (local.titleZh.isNullOrBlank() && !titleZh.isNullOrBlank()) titleZh else local.titleZh
                val updatedChoices = if (choicesJson.isNotBlank() && choicesJson != "[]") choicesJson else local.choicesJson
                val updatedFetched = if (!localFetched && backupFetched && blocks.isNotEmpty()) 1 else local.fetched
                if (updatedTitleZh != local.titleZh || updatedChoices != local.choicesJson || updatedFetched != local.fetched) {
                    bookChapterDao.upsertChapter(
                        local.copy(
                            titleZh = updatedTitleZh,
                            choicesJson = updatedChoices,
                            fetched = updatedFetched,
                        ),
                    )
                }

                if (!localFetched && blocks.isNotEmpty()) {
                    bookChapterDao.deleteBlocksForChapter(bookId, chapterIndex)
                    insertBackupBlockRecords(bookId, chapterIndex, blocks)
                } else if (localFetched && blocks.isNotEmpty()) {
                    val untranslatedByIdx = mutableMapOf<Int, String>()
                    val untranslatedIdxByOrig = mutableMapOf<String, ArrayDeque<Int>>()
                    for (row in bookChapterDao.listUntranslatedBlocksForChapter(bookId, chapterIndex)) {
                        val origTrim = row.original.trim()
                        untranslatedByIdx[row.blockIndex] = origTrim
                        if (origTrim.isNotEmpty()) {
                            untranslatedIdxByOrig.getOrPut(origTrim) { ArrayDeque() }.addLast(row.blockIndex)
                        }
                    }

                    if (untranslatedByIdx.isNotEmpty()) {
                        val fallbackByOrig = mutableListOf<BackupBlockRecord>()
                        for (b in blocks) {
                            if (b.type != "TEXT") continue
                            val zh = b.translation?.takeIf { it.isNotBlank() } ?: continue
                            val backupOrigTrim = (b.original ?: "").trim()
                            val localOrigTrim = untranslatedByIdx[b.index]
                            if (localOrigTrim != null && (localOrigTrim.isEmpty() || localOrigTrim == backupOrigTrim)) {
                                bookChapterDao.saveParagraphTranslation(
                                    bookId = bookId,
                                    chapterIndex = chapterIndex,
                                    blockIndex = b.index,
                                    translation = zh,
                                    modelName = b.translatedBy?.takeIf { it.isNotBlank() },
                                    viaBackup = if (b.viaBackup) 1 else 0,
                                    manuallyEdited = if (b.manuallyEdited) 1 else 0,
                                )
                                BlockFtsIndexer.reindexBlockFromDb(bookChapterDao, bookId, chapterIndex, b.index)
                                untranslatedByIdx.remove(b.index)
                                if (localOrigTrim.isNotEmpty()) {
                                    untranslatedIdxByOrig[localOrigTrim]?.remove(b.index)
                                }
                            } else if (backupOrigTrim.isNotEmpty()) {
                                fallbackByOrig.add(b)
                            }
                        }
                        for (b in fallbackByOrig) {
                            if (untranslatedByIdx.isEmpty()) break
                            val zh = b.translation?.takeIf { it.isNotBlank() } ?: continue
                            val backupOrigTrim = (b.original ?: "").trim()
                            if (backupOrigTrim.isEmpty()) continue
                            val queue = untranslatedIdxByOrig[backupOrigTrim] ?: continue
                            var matchedIdx: Int? = null
                            while (queue.isNotEmpty()) {
                                val candidate = queue.removeFirst()
                                if (candidate in untranslatedByIdx) {
                                    matchedIdx = candidate
                                    break
                                }
                            }
                            if (matchedIdx != null) {
                                bookChapterDao.saveParagraphTranslation(
                                    bookId = bookId,
                                    chapterIndex = chapterIndex,
                                    blockIndex = matchedIdx,
                                    translation = zh,
                                    modelName = b.translatedBy?.takeIf { it.isNotBlank() },
                                    viaBackup = if (b.viaBackup) 1 else 0,
                                    manuallyEdited = if (b.manuallyEdited) 1 else 0,
                                )
                                BlockFtsIndexer.reindexBlockFromDb(bookChapterDao, bookId, chapterIndex, matchedIdx)
                                untranslatedByIdx.remove(matchedIdx)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun insertBackupBlockRecords(
        bookId: String,
        chapterIndex: Int,
        blocks: List<BackupBlockRecord>,
    ) {
        if (blocks.isEmpty()) return
        val entities = blocks.map { b ->
            BlockEntity(
                bookId = bookId,
                chapterIndex = chapterIndex,
                blockIndex = b.index,
                blockType = b.type.ifBlank { "TEXT" },
                original = b.original ?: "",
                translation = b.translation?.takeIf { it.isNotBlank() },
                textKind = b.kind.ifBlank { "BODY" },
                translatedBy = b.translatedBy?.takeIf { it.isNotBlank() },
                viaBackup = if (b.viaBackup) 1 else 0,
                manuallyEdited = if (b.manuallyEdited) 1 else 0,
                imageUrl = b.imageUrl?.takeIf { it.isNotBlank() },
                imageCaption = b.imageCaption?.takeIf { it.isNotBlank() },
            )
        }
        bookChapterDao.upsertBlocks(entities)
        BlockFtsIndexer.reindexChapter(bookChapterDao, bookId, chapterIndex, entities)
    }
}
