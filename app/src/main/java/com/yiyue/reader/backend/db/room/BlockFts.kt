package com.yiyue.reader.backend.db.room

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.FtsOptions
import com.yiyue.reader.backend.db.YiYueDatabase
import com.yiyue.reader.backend.net.YiYueCrashLogger
import com.yiyue.reader.domain.model.BookSearchHit
import java.security.MessageDigest
import java.util.Locale

/**
 * Room FTS4 全文检索虚拟表（独立索引表）：
 * - 通过 [FtsTokenizer] 对中日韩字符做单字切分、对拉丁字母/数字保持词元完整，
 *   配合 `unicode61` 分词器实现中/日/韩/英全语种超长篇（数千章）毫秒级倒排索引检索；
 * - 索引列 `book_token` 绑定单本书籍哈希标识，确保单书查询直接在倒排索引内完成按书过滤。
 */
@Fts4(
    tokenizer = FtsOptions.TOKENIZER_UNICODE61,
    notIndexed = ["book_id", "chapter_index", "block_index"],
)
@Entity(tableName = "blocks_fts")
data class BlockFtsEntity(
    @ColumnInfo(name = "book_id")
    val bookId: String,
    @ColumnInfo(name = "chapter_index")
    val chapterIndex: Int,
    @ColumnInfo(name = "block_index")
    val blockIndex: Int,
    @ColumnInfo(name = "book_token")
    val bookToken: String,
    @ColumnInfo(name = "search_text")
    val searchText: String,
)

/**
 * FTS4 跨语种分词与安全查询构造器（纯 JVM 实现，零额外包体开销）：
 * - 对 CJK（汉字 / 平假名 / 片假名 / 韩文）按单字空格切分，使任意子串均可通过 FTS4 短语匹配精准命中；
 * - 对拉丁/西里尔/数字词元保留完整词形并统一小写，防止与 FTS4 大写布尔运算符（AND/OR/NOT/NEAR）冲突；
 * - 仅输出严格白名单字符，彻底杜绝用户输入触发 FTS4 语法异常。
 */
object FtsTokenizer {

    fun bookToken(bookId: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(bookId.toByteArray(Charsets.UTF_8))
        val hex = StringBuilder(19).append("bk_")
        for (i in 0 until 8) {
            val v = digest[i].toInt() and 0xFF
            hex.append("0123456789abcdef"[v ushr 4])
            hex.append("0123456789abcdef"[v and 0x0F])
        }
        return hex.toString()
    }

    fun bookTokenMatchExpr(bookId: String): String = "book_token:${bookToken(bookId)}"

    fun isCjkChar(c: Char): Boolean {
        val code = c.code
        return code in 0x4E00..0x9FFF || // CJK Unified Ideographs
            code in 0x3400..0x4DBF || // CJK Extension A
            code in 0xF900..0xFAFF || // CJK Compatibility Ideographs
            code in 0x3040..0x309F || // Hiragana
            code in 0x30A0..0x30FF || // Katakana
            code in 0x31F0..0x31FF || // Katakana Phonetic Extensions
            code in 0xFF66..0xFF9D || // Halfwidth Katakana
            code in 0xAC00..0xD7AF || // Hangul Syllables
            code in 0x1100..0x11FF // Hangul Jamo
    }

    fun tokenizeForIndex(raw: String): String {
        if (raw.isBlank()) return ""
        val sb = StringBuilder(raw.length + raw.length / 2)
        var lastWasSpace = true
        for (ch in raw) {
            when {
                isCjkChar(ch) -> {
                    if (!lastWasSpace) sb.append(' ')
                    sb.append(ch)
                    sb.append(' ')
                    lastWasSpace = true
                }
                ch.isLetterOrDigit() || ch == '_' -> {
                    sb.append(ch.lowercaseChar())
                    lastWasSpace = false
                }
                else -> {
                    if (!lastWasSpace) {
                        sb.append(' ')
                        lastWasSpace = true
                    }
                }
            }
        }
        return sb.toString().trim()
    }

    fun indexText(original: String, translation: String?): String {
        val a = tokenizeForIndex(original)
        val b = translation?.let { tokenizeForIndex(it) }.orEmpty()
        return when {
            a.isEmpty() -> b
            b.isEmpty() -> a
            else -> "$a $b"
        }
    }

    fun toFtsEntity(block: BlockEntity): BlockFtsEntity? {
        if (block.blockType != "TEXT") return null
        val indexed = indexText(block.original, block.translation)
        if (indexed.isEmpty()) return null
        return BlockFtsEntity(
            bookId = block.bookId,
            chapterIndex = block.chapterIndex,
            blockIndex = block.blockIndex,
            bookToken = bookToken(block.bookId),
            searchText = indexed,
        )
    }

    /**
     * 为单本书籍构造安全的 FTS4 `MATCH` 表达式：
     * - 连续 CJK 字符转为 FTS4 短语 `"字 词"`（精准匹配任意位置子串）；
     * - 拉丁/数字词元转为前缀匹配 `word*`（统一小写避免触发布尔运算符）；
     * - 若查询仅含标点/空白（无可索引词元）则返回 `null`，由调用方回退至 `LIKE` 查询。
     */
    fun buildMatchQuery(bookId: String, rawQuery: String): String? {
        val terms = mutableListOf<String>()
        val cjkRun = mutableListOf<Char>()
        val wordRun = StringBuilder()

        fun flushCjk() {
            if (cjkRun.isEmpty()) return
            if (cjkRun.size == 1) {
                terms.add(cjkRun[0].toString())
            } else {
                terms.add("\"${cjkRun.joinToString(" ")}\"")
            }
            cjkRun.clear()
        }

        fun flushWord() {
            if (wordRun.isEmpty()) return
            val token = wordRun.toString().lowercase(Locale.ROOT)
            // 仅保留安全词元，对短词及一般词均使用前缀匹配
            if (token.isNotEmpty()) {
                terms.add("$token*")
            }
            wordRun.setLength(0)
        }

        for (ch in rawQuery) {
            when {
                isCjkChar(ch) -> {
                    flushWord()
                    cjkRun.add(ch)
                }
                ch.isLetterOrDigit() || ch == '_' -> {
                    flushCjk()
                    wordRun.append(ch)
                }
                else -> {
                    flushCjk()
                    flushWord()
                }
            }
        }
        flushCjk()
        flushWord()

        if (terms.isEmpty()) return null
        // 限制最大词元数，防止超长粘贴搜索拖慢 MATCH 解析
        val boundedTerms = terms.take(24)
        return "${bookTokenMatchExpr(bookId)} ${boundedTerms.joinToString(" ")}"
    }
}

/**
 * Room FTS4 索引同步与全书检索协调器：
 * 供 DAO、仓储层、备份导入与安全改译名统一调用，确保 `blocks` 与 `blocks_fts` 强一致。
 */
internal object BlockFtsIndexer {

    fun reindexChapter(
        dao: BookChapterDao,
        bookId: String,
        chapterIndex: Int,
        blocks: List<BlockEntity>,
    ) {
        dao.deleteFtsForChapter(FtsTokenizer.bookTokenMatchExpr(bookId), bookId, chapterIndex)
        val entries = blocks.mapNotNull { FtsTokenizer.toFtsEntity(it) }
        if (entries.isNotEmpty()) {
            dao.insertFtsBlocks(entries)
        }
    }

    fun reindexBlock(
        dao: BookChapterDao,
        bookId: String,
        chapterIndex: Int,
        blockIndex: Int,
        original: String,
        translation: String?,
    ) {
        dao.deleteFtsForBlock(FtsTokenizer.bookTokenMatchExpr(bookId), bookId, chapterIndex, blockIndex)
        val searchText = FtsTokenizer.indexText(original, translation)
        if (searchText.isNotEmpty()) {
            dao.insertFtsBlock(
                BlockFtsEntity(
                    bookId = bookId,
                    chapterIndex = chapterIndex,
                    blockIndex = blockIndex,
                    bookToken = FtsTokenizer.bookToken(bookId),
                    searchText = searchText,
                ),
            )
        }
    }

    fun reindexBlockFromDb(
        dao: BookChapterDao,
        bookId: String,
        chapterIndex: Int,
        blockIndex: Int,
    ) {
        val blk = dao.getBlock(bookId, chapterIndex, blockIndex) ?: return
        if (blk.blockType == "TEXT") {
            reindexBlock(dao, bookId, chapterIndex, blockIndex, blk.original, blk.translation)
        }
    }

    fun deleteChapter(dao: BookChapterDao, bookId: String, chapterIndex: Int) {
        dao.deleteFtsForChapter(FtsTokenizer.bookTokenMatchExpr(bookId), bookId, chapterIndex)
    }

    fun deleteBook(dao: BookChapterDao, bookId: String) {
        dao.deleteFtsForBook(FtsTokenizer.bookTokenMatchExpr(bookId), bookId)
    }

    fun deleteUncollectedBooks(dao: BookChapterDao) {
        dao.listUncollectedBookIds().forEach { bookId ->
            deleteBook(dao, bookId)
        }
    }

    fun searchInBook(
        dao: BookChapterDao,
        bookId: String,
        query: String,
        limit: Int = 80,
    ): List<BookSearchHit> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val pattern = "%${YiYueDatabase.escapeSqlLike(trimmed)}%"
        val safeLimit = limit.coerceIn(1, 200)
        val ftsQuery = FtsTokenizer.buildMatchQuery(bookId, trimmed)
        val rows = if (ftsQuery != null) {
            runCatching {
                dao.searchBlocksInBookFts(bookId, ftsQuery, pattern, safeLimit)
            }.onFailure { err ->
                YiYueCrashLogger.logWarning("BlockFtsIndexer", "FTS4 检索失败，回退至 LIKE 扫描", err)
            }.getOrElse {
                dao.searchBlocksInBook(bookId, pattern, safeLimit)
            }
        } else {
            dao.searchBlocksInBook(bookId, pattern, safeLimit)
        }
        return rows.map { row ->
            val chTitle = row.chTitle?.takeIf { it.isNotBlank() } ?: "第 ${row.chapterIndex + 1} 章"
            val trans = row.translation.orEmpty()
            val matchedTrans = trans.isNotBlank() && trans.contains(trimmed, ignoreCase = true)
            val sourceText = if (matchedTrans) trans else row.original
            BookSearchHit(
                bookId = bookId,
                chapterIndex = row.chapterIndex,
                chapterTitle = chTitle,
                paragraphIndex = row.blockIndex,
                snippet = YiYueDatabase.buildSearchSnippet(sourceText, trimmed),
                matchedInTranslation = matchedTrans,
            )
        }
    }
}
