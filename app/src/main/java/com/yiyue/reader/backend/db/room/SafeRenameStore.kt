package com.yiyue.reader.backend.db.room

import com.yiyue.reader.backend.extractor.SiteRules
import com.yiyue.reader.domain.model.RenameApplyResult
import com.yiyue.reader.domain.model.RenamePreview
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 基于 Room DAO 的安全版全书改译名与快照撤销模块：
 * 仅对原文确实命中该外文词的正文段落、章节标题与网页直译缓存执行精准替换，防止误伤无关汉字，
 * 并保留最近 10 次操作快照以支持一键撤销。
 */
class SafeRenameStore(
    private val roomDb: YiYueRoomDatabase,
) {
    private val bookChapterDao: BookChapterDao get() = roomDb.bookChapterDao()
    private val appSupportDao: AppSupportDao get() = roomDb.appSupportDao()

    private data class BlockUndoEntry(
        val chapterIndex: Int,
        val blockIndex: Int,
        val oldTranslation: String,
    )

    private data class ChapterTitleUndoEntry(
        val chapterIndex: Int,
        val oldTitleZh: String,
    )

    private data class WebCacheUndoEntry(
        val urlKey: String,
        val origHash: String,
        val oldTranslation: String,
    )

    private data class RenameUndoSnapshot(
        val undoId: String,
        val bookId: String,
        val blocks: List<BlockUndoEntry>,
        val chapterTitles: List<ChapterTitleUndoEntry>,
        val oldWorldview: String?,
        val worldviewChanged: Boolean,
        val webCacheEntries: List<WebCacheUndoEntry>,
    )

    private val renameUndoSnapshots = ConcurrentHashMap<String, RenameUndoSnapshot>()
    private val renameUndoOrder = ArrayDeque<String>()
    private val renameUndoLock = Any()

    fun matchesOriginalTerm(text: String, term: String): Boolean =
        buildOriginalTermMatcher(term)(text)

    fun previewSafeRenameInBook(
        bookId: String,
        original: String,
        oldText: String,
        newText: String,
    ): RenamePreview {
        val cleanOrig = original.trim()
        if (cleanOrig.isEmpty() || oldText.isBlank() || newText.isBlank() || oldText == newText) {
            return RenamePreview(
                bookId = bookId,
                original = cleanOrig,
                oldTranslation = oldText,
                newTranslation = newText,
                matchedBlockCount = 0,
                matchedChapterTitleCount = 0,
                worldviewMatched = false,
                skippedNonOriginalCount = 0,
                sampleSnippets = emptyList(),
            )
        }
        val matcher = buildOriginalTermMatcher(cleanOrig)
        var matchedBlockCount = 0
        var skippedNonOriginalCount = 0
        val samples = mutableListOf<String>()

        for (blk in bookChapterDao.listTranslatedBlocksInBook(bookId)) {
            if (!blk.translation.contains(oldText)) continue
            if (matcher(blk.original)) {
                matchedBlockCount++
                if (samples.size < 3) {
                    val snippet = buildRenameSnippet(blk.translation, oldText, newText)
                    if (snippet.isNotEmpty()) samples.add(snippet)
                }
            } else {
                skippedNonOriginalCount++
            }
        }

        var matchedChapterTitleCount = 0
        for (ch in bookChapterDao.listChapterEntities(bookId)) {
            val titleZh = ch.titleZh ?: continue
            if (!titleZh.contains(oldText)) continue
            if (matcher(ch.titleOriginal)) {
                matchedChapterTitleCount++
            }
        }

        val worldviewMatched = bookChapterDao.getBookWorldview(bookId)?.contains(oldText) == true

        return RenamePreview(
            bookId = bookId,
            original = cleanOrig,
            oldTranslation = oldText,
            newTranslation = newText,
            matchedBlockCount = matchedBlockCount,
            matchedChapterTitleCount = matchedChapterTitleCount,
            worldviewMatched = worldviewMatched,
            skippedNonOriginalCount = skippedNonOriginalCount,
            sampleSnippets = samples,
        )
    }

    fun applySafeRenameInBook(
        bookId: String,
        original: String,
        oldText: String,
        newText: String,
    ): RenameApplyResult {
        val cleanOrig = original.trim()
        if (cleanOrig.isEmpty() || oldText.isBlank() || newText.isBlank() || oldText == newText) {
            return RenameApplyResult(
                undoId = null,
                replacedBlocks = 0,
                replacedTitles = 0,
                worldviewUpdated = false,
                skippedNonOriginalCount = 0,
            )
        }
        val matcher = buildOriginalTermMatcher(cleanOrig)
        val blockUndos = mutableListOf<BlockUndoEntry>()
        val titleUndos = mutableListOf<ChapterTitleUndoEntry>()
        val webCacheUndos = mutableListOf<WebCacheUndoEntry>()
        var oldWorldview: String? = null
        var worldviewUpdated = false
        var skippedNonOriginalCount = 0

        roomDb.runInTransaction {
            // 1. 扫描并替换正文安全段落
            for (blk in bookChapterDao.listTranslatedBlocksInBook(bookId)) {
                if (!blk.translation.contains(oldText)) continue
                if (matcher(blk.original)) {
                    blockUndos.add(BlockUndoEntry(blk.chapterIndex, blk.blockIndex, blk.translation))
                    val updated = blk.translation.replace(oldText, newText)
                    bookChapterDao.updateBlockTranslationText(
                        bookId = bookId,
                        chapterIndex = blk.chapterIndex,
                        blockIndex = blk.blockIndex,
                        translation = updated,
                    )
                    BlockFtsIndexer.reindexBlock(
                        bookChapterDao,
                        bookId,
                        blk.chapterIndex,
                        blk.blockIndex,
                        blk.original,
                        updated,
                    )
                } else {
                    skippedNonOriginalCount++
                }
            }

            // 2. 扫描并替换章节中文标题
            val chapterUrls = mutableSetOf<String>()
            for (ch in bookChapterDao.listChapterEntities(bookId)) {
                if (ch.url.isNotBlank()) {
                    chapterUrls.add(ch.url)
                    val cleaned = SiteRules.cleanUrl(ch.url)
                    if (cleaned.isNotBlank()) chapterUrls.add(cleaned)
                }
                val titleZh = ch.titleZh ?: continue
                if (!titleZh.contains(oldText)) continue
                if (matcher(ch.titleOriginal)) {
                    titleUndos.add(ChapterTitleUndoEntry(ch.chapterIndex, titleZh))
                    bookChapterDao.updateChapterTitleZh(bookId, ch.chapterIndex, titleZh.replace(oldText, newText))
                }
            }

            // 3. 扫描并替换本书世界观设定集
            val wv = bookChapterDao.getBookWorldview(bookId)
            if (!wv.isNullOrEmpty() && wv.contains(oldText)) {
                oldWorldview = wv
                worldviewUpdated = true
                bookChapterDao.updateBookWorldview(bookId, wv.replace(oldText, newText))
            }

            // 4. 同步替换该书所属网页直译缓存
            if (chapterUrls.isNotEmpty()) {
                for (chunk in chapterUrls.chunked(400)) {
                    for (entry in appSupportDao.listWebInlineByUrlKeys(chunk)) {
                        if (!entry.translation.contains(oldText)) continue
                        if (matcher(entry.original)) {
                            webCacheUndos.add(WebCacheUndoEntry(entry.urlKey, entry.origHash, entry.translation))
                            appSupportDao.updateWebInlineTranslation(
                                urlKey = entry.urlKey,
                                origHash = entry.origHash,
                                translation = entry.translation.replace(oldText, newText),
                            )
                        }
                    }
                }
            }
        }

        val hasAnyChange = blockUndos.isNotEmpty() || titleUndos.isNotEmpty() || worldviewUpdated || webCacheUndos.isNotEmpty()
        val undoId = if (hasAnyChange) {
            val id = UUID.randomUUID().toString()
            val snapshot = RenameUndoSnapshot(
                undoId = id,
                bookId = bookId,
                blocks = blockUndos,
                chapterTitles = titleUndos,
                oldWorldview = oldWorldview,
                worldviewChanged = worldviewUpdated,
                webCacheEntries = webCacheUndos,
            )
            synchronized(renameUndoLock) {
                renameUndoSnapshots[id] = snapshot
                renameUndoOrder.addLast(id)
                while (renameUndoOrder.size > 10) {
                    val oldest = renameUndoOrder.removeFirst()
                    renameUndoSnapshots.remove(oldest)
                }
            }
            id
        } else {
            null
        }

        return RenameApplyResult(
            undoId = undoId,
            replacedBlocks = blockUndos.size,
            replacedTitles = titleUndos.size,
            worldviewUpdated = worldviewUpdated,
            skippedNonOriginalCount = skippedNonOriginalCount,
        )
    }

    fun undoSafeRename(undoId: String): Int {
        if (undoId.isBlank()) return 0
        val snapshot = synchronized(renameUndoLock) {
            renameUndoOrder.remove(undoId)
            renameUndoSnapshots.remove(undoId)
        } ?: return 0

        var restored = 0
        roomDb.runInTransaction {
            for (b in snapshot.blocks) {
                restored += bookChapterDao.updateBlockTranslationText(
                    snapshot.bookId,
                    b.chapterIndex,
                    b.blockIndex,
                    b.oldTranslation,
                )
                BlockFtsIndexer.reindexBlockFromDb(bookChapterDao, snapshot.bookId, b.chapterIndex, b.blockIndex)
            }
            for (t in snapshot.chapterTitles) {
                restored += bookChapterDao.updateChapterTitleZh(snapshot.bookId, t.chapterIndex, t.oldTitleZh)
            }
            if (snapshot.worldviewChanged) {
                restored += bookChapterDao.updateBookWorldview(snapshot.bookId, snapshot.oldWorldview)
            }
            for (w in snapshot.webCacheEntries) {
                restored += appSupportDao.updateWebInlineTranslation(w.urlKey, w.origHash, w.oldTranslation)
            }
        }
        return restored
    }

    fun replaceTranslationTextInBook(bookId: String, oldText: String, newText: String): Int {
        if (oldText.isBlank() || oldText == newText) return 0
        var updatedBlocks = 0
        roomDb.runInTransaction {
            for (blk in bookChapterDao.listTranslatedBlocksInBook(bookId)) {
                if (blk.translation.contains(oldText)) {
                    val updated = blk.translation.replace(oldText, newText)
                    bookChapterDao.updateBlockTranslationText(
                        bookId,
                        blk.chapterIndex,
                        blk.blockIndex,
                        updated,
                    )
                    BlockFtsIndexer.reindexBlock(
                        bookChapterDao,
                        bookId,
                        blk.chapterIndex,
                        blk.blockIndex,
                        blk.original,
                        updated,
                    )
                    updatedBlocks++
                }
            }

            val chapterUrls = mutableSetOf<String>()
            for (rawUrl in bookChapterDao.listChapterUrls(bookId)) {
                if (rawUrl.isNotBlank()) {
                    chapterUrls.add(rawUrl)
                    val cleaned = SiteRules.cleanUrl(rawUrl)
                    if (cleaned.isNotBlank()) chapterUrls.add(cleaned)
                }
            }
            if (chapterUrls.isNotEmpty()) {
                for (chunk in chapterUrls.chunked(400)) {
                    for (entry in appSupportDao.listWebInlineByUrlKeys(chunk)) {
                        if (entry.translation.contains(oldText)) {
                            appSupportDao.updateWebInlineTranslation(
                                entry.urlKey,
                                entry.origHash,
                                entry.translation.replace(oldText, newText),
                            )
                        }
                    }
                }
            }
        }
        return updatedBlocks
    }

    private fun buildOriginalTermMatcher(term: String): (String) -> Boolean {
        val cleanTerm = term.trim()
        if (cleanTerm.isEmpty()) return { false }
        val isAsciiWord = cleanTerm.all { it.code < 128 } && cleanTerm.any { it.isLetter() }
        if (isAsciiWord) {
            val regex = Regex(
                """(?<![A-Za-z0-9_])${Regex.escape(cleanTerm)}(?:'s|’s|s|es|ed|ing)?(?![A-Za-z0-9_])""",
                RegexOption.IGNORE_CASE,
            )
            return { text -> text.isNotEmpty() && regex.containsMatchIn(text) }
        }
        return { text -> text.isNotEmpty() && text.contains(cleanTerm, ignoreCase = true) }
    }

    private fun buildRenameSnippet(translation: String, oldText: String, newText: String): String {
        val pos = translation.indexOf(oldText)
        if (pos < 0) return ""
        val start = (pos - 14).coerceAtLeast(0)
        val end = (pos + oldText.length + 14).coerceAtMost(translation.length)
        val lead = if (start > 0) "…" else ""
        val tail = if (end < translation.length) "…" else ""
        val beforeSeg = translation.substring(start, end).replace('\n', ' ')
        val afterSeg = beforeSeg.replace(oldText, newText)
        return "$lead$beforeSeg$tail → $lead$afterSeg$tail"
    }
}
