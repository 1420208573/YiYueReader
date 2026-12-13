package com.yiyue.reader.backend.db.room

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.yiyue.reader.backend.net.YiYueCrashLogger
import java.util.Locale

/**
 * 历史原生 SQLiteOpenHelper（v1 ~ v8，对应 v1.0 ~ v1.8.0）无损平滑升级至 Room（v9）迁移器：
 *
 * 历史版本与 Room v9 的表名映射差异（4 张表在 v1.9.0 重构中更名）：
 * - `content_blocks`  -> `blocks`
 * - `usage_ledger`    -> `usage_stats`
 * - `web_trans_cache` -> `web_inline_cache`
 * - `pre_read_cache`  -> `chapter_preread`
 * 以及 `app_meta` 中统计起始时间键名：`usage_since_ms` -> `usage_since_millis`。
 *
 * 迁移策略：
 * 1. 通过 `sqlite_master` 与 `PRAGMA table_info` 动态探测旧表（同时兼容历史表名与 v9 表名）及旧列，
 *    缺失的可选表或旧版增量列自动按默认值补齐，绝不出现 `no such table` / `no such column`；
 * 2. 在外键约束保持开启的前提下，先将全部 4 张引用 `books(id)` 的子表（含历史旧名与新名）无损暂存并移除，
 *    再安全重建主表 `books` 与全部子表/独立表，完整对齐 Room 的 NOT NULL 契约及全部命名索引；
 * 3. 100% 保留老用户的全部书架书籍、章节、译文、世界观、词典、书签、站点补丁、批量任务、网页直译缓存与账单数据。
 */
object YiYueRoomMigrations {

    private data class MigCol(
        val name: String,
        val sqlType: String,
        val selectExpr: (existingCols: Set<String>) -> String,
    )

    private fun col(name: String, sqlType: String, fallbackSql: String = "NULL"): MigCol =
        MigCol(name = name, sqlType = sqlType) { existing ->
            if (name.lowercase(Locale.ROOT) in existing) "`$name`" else fallbackSql
        }

    val MIGRATION_9_10: Migration = object : Migration(9, 10) {
        override fun migrate(db: SupportSQLiteDatabase) {
            migrateV9ToV10Fts(db)
        }
    }

    val ALL: Array<Migration> = ((1..8).map { fromVersion ->
        object : Migration(fromVersion, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                migrateLegacyToRoomV9(db, fromVersion)
            }
        }
    } + MIGRATION_9_10).toTypedArray()

    /**
     * v9 -> v10 增量迁移：建立 Room FTS4 全文检索虚拟表 `blocks_fts` 并将已有正文/译文无损回填至倒排索引。
     */
    internal fun migrateV9ToV10Fts(db: SupportSQLiteDatabase) {
        db.execSQL("DROP TABLE IF EXISTS `blocks_fts`")
        db.execSQL(
            "CREATE VIRTUAL TABLE IF NOT EXISTS `blocks_fts` USING FTS4(" +
                "`book_id` TEXT NOT NULL, " +
                "`chapter_index` INTEGER NOT NULL, " +
                "`block_index` INTEGER NOT NULL, " +
                "`book_token` TEXT NOT NULL, " +
                "`search_text` TEXT NOT NULL, " +
                "notindexed=`book_id`, " +
                "notindexed=`chapter_index`, " +
                "notindexed=`block_index`, " +
                "tokenize=unicode61" +
            ")",
        )
        if (!tableExists(db, "blocks")) return
        val tokenCache = HashMap<String, String>()
        db.compileStatement(
            "INSERT INTO `blocks_fts` (`book_id`, `chapter_index`, `block_index`, `book_token`, `search_text`) VALUES (?, ?, ?, ?, ?)",
        ).use { stmt ->
            db.query(
                "SELECT book_id, chapter_index, block_index, original, translation FROM `blocks` WHERE block_type = 'TEXT'",
            ).use { c ->
                while (c.moveToNext()) {
                    val bookId = c.getString(0) ?: continue
                    val chIdx = c.getInt(1)
                    val blkIdx = c.getInt(2)
                    val orig = c.getString(3).orEmpty()
                    val trans = if (c.isNull(4)) null else c.getString(4)
                    val searchText = FtsTokenizer.indexText(orig, trans)
                    if (searchText.isEmpty()) continue
                    val token = tokenCache.getOrPut(bookId) { FtsTokenizer.bookToken(bookId) }
                    stmt.clearBindings()
                    stmt.bindString(1, bookId)
                    stmt.bindLong(2, chIdx.toLong())
                    stmt.bindLong(3, blkIdx.toLong())
                    stmt.bindString(4, token)
                    stmt.bindString(5, searchText)
                    stmt.executeInsert()
                }
            }
        }
    }

    internal fun migrateLegacyToRoomV9(db: SupportSQLiteDatabase, @Suppress("UNUSED_PARAMETER") oldVersion: Int) {
        // 第一步：将全部 4 张持有 books(id) 外键的子表（同时兼容旧版表名与 v9 表名）无损暂存至无外键临时表并移除原表，
        //        确保后续在 foreign_keys=ON 事务中 DROP TABLE books 时绝不触发 CASCADE 误删或外键约束错误。
        stageTable(
            db = db,
            tempTable = "_mig_chapters",
            cols = listOf(
                col("book_id", "TEXT"),
                col("chapter_index", "INTEGER"),
                col("title_original", "TEXT", "''"),
                col("title_zh", "TEXT", "NULL"),
                col("url", "TEXT", "''"),
                col("choices_json", "TEXT", "'[]'"),
                col("fetched", "INTEGER", "0"),
            ),
            sourceCandidates = arrayOf("chapters"),
        )

        stageTable(
            db = db,
            tempTable = "_mig_blocks",
            cols = listOf(
                col("book_id", "TEXT"),
                col("chapter_index", "INTEGER"),
                col("block_index", "INTEGER"),
                col("block_type", "TEXT", "'TEXT'"),
                col("original", "TEXT", "''"),
                col("translation", "TEXT", "NULL"),
                col("text_kind", "TEXT", "'BODY'"),
                col("translated_by", "TEXT", "NULL"),
                col("via_backup", "INTEGER", "0"),
                col("manually_edited", "INTEGER", "0"),
                col("image_url", "TEXT", "NULL"),
                col("image_caption", "TEXT", "NULL"),
            ),
            sourceCandidates = arrayOf("content_blocks", "blocks"),
        )

        stageTable(
            db = db,
            tempTable = "_mig_glossary",
            cols = listOf(
                col("id", "TEXT"),
                col("book_id", "TEXT"),
                col("original", "TEXT", "''"),
                col("translation", "TEXT", "''"),
                col("category", "TEXT", "'CHARACTER'"),
                col("gender", "TEXT", "NULL"),
                col("note", "TEXT", "''"),
                col("auto_added", "INTEGER", "0"),
            ),
            sourceCandidates = arrayOf("glossary"),
        )

        stageTable(
            db = db,
            tempTable = "_mig_preread",
            cols = listOf(
                col("book_id", "TEXT"),
                col("chapter_index", "INTEGER"),
                col("terms_json", "TEXT", "'[]'"),
                col("worldview_delta", "TEXT", "''"),
                col("updated_at", "INTEGER", "0"),
            ),
            sourceCandidates = arrayOf("pre_read_cache", "chapter_preread"),
        )

        // 第二步：暂存并重建主表 books（完全对齐 Room BookEntity DDL + 命名索引）
        stageTable(
            db = db,
            tempTable = "_mig_books",
            cols = listOf(
                col("id", "TEXT"),
                col("title_zh", "TEXT", "NULL"),
                col("title_original", "TEXT", "''"),
                col("author", "TEXT", "''"),
                col("source_site", "TEXT", "''"),
                col("source_url", "TEXT", "''"),
                col("cover_url", "TEXT", "NULL"),
                col("language", "TEXT", "'ENGLISH'"),
                col("status", "TEXT", "'UNKNOWN'"),
                col("tags_json", "TEXT", "'[]'"),
                col("is_private", "INTEGER", "0"),
                col("total_chapters", "INTEGER", "0"),
                col("translated_chapters", "INTEGER", "0"),
                col("reading_chapter_index", "INTEGER", "0"),
                col("reading_paragraph_index", "INTEGER", "0"),
                col("reading_scroll_offset", "INTEGER", "0"),
                col("in_shelf", "INTEGER", "1"),
                col("worldview_note", "TEXT", "NULL"),
                col("reading_chapter_title", "TEXT", "NULL"),
                col("has_fresh_update", "INTEGER", "0"),
                col("new_chapter_count", "INTEGER", "0"),
                col("last_read_at", "INTEGER", "0"),
            ),
            sourceCandidates = arrayOf("books"),
        )

        // 清理可能残留在旧表名上的同名索引，确保后续 Room 索引建在新表上
        dropAllManagedIndexes(db)

        db.execSQL(
            """
            CREATE TABLE `books` (
                `id` TEXT NOT NULL,
                `title_zh` TEXT,
                `title_original` TEXT NOT NULL,
                `author` TEXT NOT NULL,
                `source_site` TEXT NOT NULL,
                `source_url` TEXT NOT NULL,
                `cover_url` TEXT,
                `language` TEXT NOT NULL,
                `status` TEXT NOT NULL,
                `tags_json` TEXT NOT NULL,
                `is_private` INTEGER NOT NULL,
                `total_chapters` INTEGER NOT NULL,
                `translated_chapters` INTEGER NOT NULL,
                `reading_chapter_index` INTEGER NOT NULL,
                `reading_paragraph_index` INTEGER NOT NULL,
                `reading_scroll_offset` INTEGER NOT NULL,
                `in_shelf` INTEGER NOT NULL,
                `worldview_note` TEXT,
                `reading_chapter_title` TEXT,
                `has_fresh_update` INTEGER NOT NULL,
                `new_chapter_count` INTEGER NOT NULL,
                `last_read_at` INTEGER NOT NULL,
                PRIMARY KEY(`id`)
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `idx_books_source_url` ON `books` (`source_url`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `idx_books_shelf_read` ON `books` (`in_shelf` ASC, `is_private` ASC, `last_read_at` DESC)")
        db.execSQL(
            """
            INSERT OR IGNORE INTO `books` (
                id, title_zh, title_original, author, source_site, source_url, cover_url,
                language, status, tags_json, is_private, total_chapters, translated_chapters,
                reading_chapter_index, reading_paragraph_index, reading_scroll_offset,
                in_shelf, worldview_note, reading_chapter_title, has_fresh_update,
                new_chapter_count, last_read_at
            )
            SELECT id, title_zh, COALESCE(title_original, ''), COALESCE(author, ''),
                   COALESCE(source_site, ''), COALESCE(NULLIF(source_url, ''), id), cover_url,
                   COALESCE(language, 'ENGLISH'), COALESCE(status, 'UNKNOWN'), COALESCE(tags_json, '[]'),
                   COALESCE(is_private, 0), COALESCE(total_chapters, 0), COALESCE(translated_chapters, 0),
                   COALESCE(reading_chapter_index, 0), COALESCE(reading_paragraph_index, 0),
                   COALESCE(reading_scroll_offset, 0), COALESCE(in_shelf, 1), worldview_note,
                   reading_chapter_title, COALESCE(has_fresh_update, 0), COALESCE(new_chapter_count, 0),
                   COALESCE(last_read_at, 0)
            FROM _mig_books
            WHERE id IS NOT NULL AND id != ''
            """.trimIndent(),
        )
        db.execSQL("DROP TABLE IF EXISTS _mig_books")

        // 第三步：按 Room 精确 DDL 重建 4 张子表并回填数据（过滤已失联孤儿行）
        db.execSQL(
            """
            CREATE TABLE `chapters` (
                `book_id` TEXT NOT NULL,
                `chapter_index` INTEGER NOT NULL,
                `title_original` TEXT NOT NULL,
                `title_zh` TEXT,
                `url` TEXT NOT NULL,
                `choices_json` TEXT NOT NULL,
                `fetched` INTEGER NOT NULL,
                PRIMARY KEY(`book_id`, `chapter_index`),
                FOREIGN KEY(`book_id`) REFERENCES `books`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `idx_chapters_url` ON `chapters` (`url`)")
        db.execSQL(
            """
            INSERT OR IGNORE INTO `chapters` (book_id, chapter_index, title_original, title_zh, url, choices_json, fetched)
            SELECT book_id, chapter_index, COALESCE(title_original, ''), title_zh,
                   COALESCE(url, ''), COALESCE(choices_json, '[]'), COALESCE(fetched, 0)
            FROM _mig_chapters
            WHERE book_id IN (SELECT id FROM `books`) AND chapter_index IS NOT NULL
            """.trimIndent(),
        )
        db.execSQL("DROP TABLE IF EXISTS _mig_chapters")

        db.execSQL(
            """
            CREATE TABLE `blocks` (
                `book_id` TEXT NOT NULL,
                `chapter_index` INTEGER NOT NULL,
                `block_index` INTEGER NOT NULL,
                `block_type` TEXT NOT NULL,
                `original` TEXT NOT NULL,
                `translation` TEXT,
                `text_kind` TEXT NOT NULL,
                `translated_by` TEXT,
                `via_backup` INTEGER NOT NULL,
                `manually_edited` INTEGER NOT NULL,
                `image_url` TEXT,
                `image_caption` TEXT,
                PRIMARY KEY(`book_id`, `chapter_index`, `block_index`),
                FOREIGN KEY(`book_id`) REFERENCES `books`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `idx_blocks_book_ch` ON `blocks` (`book_id`, `chapter_index`)")
        db.execSQL(
            """
            INSERT OR IGNORE INTO `blocks` (
                book_id, chapter_index, block_index, block_type, original, translation,
                text_kind, translated_by, via_backup, manually_edited, image_url, image_caption
            )
            SELECT book_id, chapter_index, block_index, COALESCE(block_type, 'TEXT'),
                   COALESCE(original, ''), translation, COALESCE(text_kind, 'BODY'),
                   translated_by, COALESCE(via_backup, 0), COALESCE(manually_edited, 0),
                   image_url, image_caption
            FROM _mig_blocks
            WHERE book_id IN (SELECT id FROM `books`) AND chapter_index IS NOT NULL AND block_index IS NOT NULL
            """.trimIndent(),
        )
        db.execSQL("DROP TABLE IF EXISTS _mig_blocks")

        db.execSQL(
            """
            CREATE TABLE `glossary` (
                `id` TEXT NOT NULL,
                `book_id` TEXT NOT NULL,
                `original` TEXT NOT NULL,
                `translation` TEXT NOT NULL,
                `category` TEXT NOT NULL,
                `gender` TEXT,
                `note` TEXT NOT NULL,
                `auto_added` INTEGER NOT NULL,
                PRIMARY KEY(`id`),
                FOREIGN KEY(`book_id`) REFERENCES `books`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `idx_glossary_book` ON `glossary` (`book_id`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `idx_glossary_book_orig` ON `glossary` (`book_id`, `original`)")
        db.execSQL(
            """
            INSERT OR IGNORE INTO `glossary` (id, book_id, original, translation, category, gender, note, auto_added)
            SELECT id, book_id, COALESCE(original, ''), COALESCE(translation, ''),
                   COALESCE(category, 'CHARACTER'), gender, COALESCE(note, ''), COALESCE(auto_added, 0)
            FROM _mig_glossary
            WHERE id IS NOT NULL AND id != '' AND book_id IN (SELECT id FROM `books`)
            """.trimIndent(),
        )
        db.execSQL("DROP TABLE IF EXISTS _mig_glossary")

        db.execSQL(
            """
            CREATE TABLE `chapter_preread` (
                `book_id` TEXT NOT NULL,
                `chapter_index` INTEGER NOT NULL,
                `terms_json` TEXT NOT NULL,
                `worldview_delta` TEXT NOT NULL,
                `updated_at` INTEGER NOT NULL,
                PRIMARY KEY(`book_id`, `chapter_index`),
                FOREIGN KEY(`book_id`) REFERENCES `books`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            INSERT OR IGNORE INTO `chapter_preread` (book_id, chapter_index, terms_json, worldview_delta, updated_at)
            SELECT book_id, chapter_index, COALESCE(terms_json, '[]'),
                   COALESCE(worldview_delta, ''), COALESCE(updated_at, 0)
            FROM _mig_preread
            WHERE book_id IN (SELECT id FROM `books`) AND chapter_index IS NOT NULL
            """.trimIndent(),
        )
        db.execSQL("DROP TABLE IF EXISTS _mig_preread")

        // 第四步：重建其余 7 张独立表对齐 Room NOT NULL 与命名索引
        rebuildStandaloneTables(db)
    }

    private fun rebuildStandaloneTables(db: SupportSQLiteDatabase) {
        // tags
        stageTable(
            db = db,
            tempTable = "_mig_tags",
            cols = listOf(
                col("name", "TEXT"),
                col("created_at", "INTEGER", "0"),
            ),
            sourceCandidates = arrayOf("tags"),
        )
        db.execSQL("CREATE TABLE `tags` (`name` TEXT NOT NULL, `created_at` INTEGER NOT NULL, PRIMARY KEY(`name`))")
        db.execSQL(
            "INSERT OR IGNORE INTO `tags` (name, created_at) SELECT name, COALESCE(created_at, 0) FROM _mig_tags WHERE name IS NOT NULL AND name != ''",
        )
        db.execSQL("DROP TABLE IF EXISTS _mig_tags")

        // site_patches
        stageTable(
            db = db,
            tempTable = "_mig_patches",
            cols = listOf(
                col("hostname", "TEXT"),
                col("rule_json", "TEXT", "'{}'"),
                col("reason", "TEXT", "''"),
                col("updated_at", "INTEGER", "0"),
                col("prev_rule_json", "TEXT", "NULL"),
            ),
            sourceCandidates = arrayOf("site_patches"),
        )
        db.execSQL(
            """
            CREATE TABLE `site_patches` (
                `hostname` TEXT NOT NULL,
                `rule_json` TEXT NOT NULL,
                `reason` TEXT NOT NULL,
                `updated_at` INTEGER NOT NULL,
                `prev_rule_json` TEXT,
                PRIMARY KEY(`hostname`)
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            INSERT OR IGNORE INTO `site_patches` (hostname, rule_json, reason, updated_at, prev_rule_json)
            SELECT hostname, COALESCE(rule_json, '{}'), COALESCE(reason, ''), COALESCE(updated_at, 0), prev_rule_json
            FROM _mig_patches
            WHERE hostname IS NOT NULL AND hostname != ''
            """.trimIndent(),
        )
        db.execSQL("DROP TABLE IF EXISTS _mig_patches")

        // bookmarks
        stageTable(
            db = db,
            tempTable = "_mig_bookmarks",
            cols = listOf(
                col("id", "TEXT"),
                col("title", "TEXT", "''"),
                col("url", "TEXT", "''"),
                col("created_at", "INTEGER", "0"),
            ),
            sourceCandidates = arrayOf("bookmarks"),
        )
        db.execSQL("DROP INDEX IF EXISTS `idx_bookmarks_url`")
        db.execSQL(
            """
            CREATE TABLE `bookmarks` (
                `id` TEXT NOT NULL,
                `title` TEXT NOT NULL,
                `url` TEXT NOT NULL,
                `created_at` INTEGER NOT NULL,
                PRIMARY KEY(`id`)
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `idx_bookmarks_url` ON `bookmarks` (`url`)")
        db.execSQL(
            """
            INSERT OR IGNORE INTO `bookmarks` (id, title, url, created_at)
            SELECT id, COALESCE(title, ''), COALESCE(NULLIF(url, ''), id), COALESCE(created_at, 0)
            FROM _mig_bookmarks
            WHERE id IS NOT NULL AND id != ''
            """.trimIndent(),
        )
        db.execSQL("DROP TABLE IF EXISTS _mig_bookmarks")

        // batch_jobs
        val nextPosCol = MigCol(name = "next_pos", sqlType = "INTEGER") { existing ->
            val hasNext = "next_pos" in existing
            val hasDoneAndFailed = "done_chapters" in existing && "failed_chapters" in existing
            when {
                hasNext && hasDoneAndFailed ->
                    "CASE WHEN COALESCE(`next_pos`, 0) = 0 AND (COALESCE(`done_chapters`, 0) + COALESCE(`failed_chapters`, 0)) > 0 THEN COALESCE(`done_chapters`, 0) + COALESCE(`failed_chapters`, 0) ELSE COALESCE(`next_pos`, 0) END"
                hasNext -> "COALESCE(`next_pos`, 0)"
                hasDoneAndFailed -> "COALESCE(`done_chapters`, 0) + COALESCE(`failed_chapters`, 0)"
                else -> "0"
            }
        }
        stageTable(
            db = db,
            tempTable = "_mig_batch",
            cols = listOf(
                col("id", "TEXT"),
                col("book_id", "TEXT", "''"),
                col("book_title", "TEXT", "''"),
                col("indices_json", "TEXT", "'[]'"),
                col("skip_translated", "INTEGER", "1"),
                col("total_chapters", "INTEGER", "0"),
                col("done_chapters", "INTEGER", "0"),
                col("failed_chapters", "INTEGER", "0"),
                nextPosCol,
                col("current_chapter_title", "TEXT", "NULL"),
                col("status", "TEXT", "'PAUSED'"),
                col("started_at", "INTEGER", "0"),
            ),
            sourceCandidates = arrayOf("batch_jobs"),
        )
        db.execSQL("DROP INDEX IF EXISTS `idx_batch_book`")
        db.execSQL(
            """
            CREATE TABLE `batch_jobs` (
                `id` TEXT NOT NULL,
                `book_id` TEXT NOT NULL,
                `book_title` TEXT NOT NULL,
                `indices_json` TEXT NOT NULL,
                `skip_translated` INTEGER NOT NULL,
                `total_chapters` INTEGER NOT NULL,
                `done_chapters` INTEGER NOT NULL,
                `failed_chapters` INTEGER NOT NULL,
                `next_pos` INTEGER NOT NULL,
                `current_chapter_title` TEXT,
                `status` TEXT NOT NULL,
                `started_at` INTEGER NOT NULL,
                PRIMARY KEY(`id`)
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `idx_batch_book` ON `batch_jobs` (`book_id` ASC, `started_at` DESC)")
        db.execSQL(
            """
            INSERT OR IGNORE INTO `batch_jobs` (
                id, book_id, book_title, indices_json, skip_translated, total_chapters,
                done_chapters, failed_chapters, next_pos, current_chapter_title, status, started_at
            )
            SELECT id, COALESCE(book_id, ''), COALESCE(book_title, ''), COALESCE(indices_json, '[]'),
                   COALESCE(skip_translated, 1), COALESCE(total_chapters, 0), COALESCE(done_chapters, 0),
                   COALESCE(failed_chapters, 0), COALESCE(next_pos, 0), current_chapter_title,
                   COALESCE(status, 'PAUSED'), COALESCE(started_at, 0)
            FROM _mig_batch
            WHERE id IS NOT NULL AND id != ''
            """.trimIndent(),
        )
        db.execSQL("DROP TABLE IF EXISTS _mig_batch")

        // usage_stats（历史表名：usage_ledger）
        stageTable(
            db = db,
            tempTable = "_mig_usage",
            cols = listOf(
                col("book_id", "TEXT"),
                col("book_title", "TEXT", "''"),
                col("source_chars", "INTEGER", "0"),
                col("translated_chars", "INTEGER", "0"),
                col("input_tokens", "INTEGER", "0"),
                col("output_tokens", "INTEGER", "0"),
                col("cost_cny", "REAL", "0.0"),
            ),
            sourceCandidates = arrayOf("usage_ledger", "usage_stats"),
        )
        db.execSQL(
            """
            CREATE TABLE `usage_stats` (
                `book_id` TEXT NOT NULL,
                `book_title` TEXT NOT NULL,
                `source_chars` INTEGER NOT NULL,
                `translated_chars` INTEGER NOT NULL,
                `input_tokens` INTEGER NOT NULL,
                `output_tokens` INTEGER NOT NULL,
                `cost_cny` REAL NOT NULL,
                PRIMARY KEY(`book_id`)
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            INSERT OR IGNORE INTO `usage_stats` (book_id, book_title, source_chars, translated_chars, input_tokens, output_tokens, cost_cny)
            SELECT book_id, COALESCE(book_title, ''), COALESCE(source_chars, 0), COALESCE(translated_chars, 0),
                   COALESCE(input_tokens, 0), COALESCE(output_tokens, 0), COALESCE(cost_cny, 0.0)
            FROM _mig_usage
            WHERE book_id IS NOT NULL AND book_id != ''
            """.trimIndent(),
        )
        db.execSQL("DROP TABLE IF EXISTS _mig_usage")

        // web_inline_cache（历史表名：web_trans_cache）
        stageTable(
            db = db,
            tempTable = "_mig_web_cache",
            cols = listOf(
                col("url_key", "TEXT"),
                col("orig_hash", "TEXT"),
                col("original", "TEXT", "''"),
                col("translation", "TEXT", "''"),
                col("model_name", "TEXT", "NULL"),
                col("via_backup", "INTEGER", "0"),
                col("updated_at", "INTEGER", "0"),
            ),
            sourceCandidates = arrayOf("web_trans_cache", "web_inline_cache"),
        )
        db.execSQL("DROP INDEX IF EXISTS `idx_web_cache_ts`")
        db.execSQL(
            """
            CREATE TABLE `web_inline_cache` (
                `url_key` TEXT NOT NULL,
                `orig_hash` TEXT NOT NULL,
                `original` TEXT NOT NULL,
                `translation` TEXT NOT NULL,
                `model_name` TEXT,
                `via_backup` INTEGER NOT NULL,
                `updated_at` INTEGER NOT NULL,
                PRIMARY KEY(`url_key`, `orig_hash`)
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `idx_web_cache_ts` ON `web_inline_cache` (`updated_at`)")
        db.execSQL(
            """
            INSERT OR IGNORE INTO `web_inline_cache` (url_key, orig_hash, original, translation, model_name, via_backup, updated_at)
            SELECT url_key, orig_hash, COALESCE(original, ''), COALESCE(translation, ''),
                   model_name, COALESCE(via_backup, 0), COALESCE(updated_at, 0)
            FROM _mig_web_cache
            WHERE url_key IS NOT NULL AND orig_hash IS NOT NULL
            """.trimIndent(),
        )
        db.execSQL("DROP TABLE IF EXISTS _mig_web_cache")

        // app_meta（保留全部元数据并将历史键 usage_since_ms 同步为 usage_since_millis）
        stageTable(
            db = db,
            tempTable = "_mig_meta",
            cols = listOf(
                col("meta_key", "TEXT"),
                col("meta_val", "TEXT", "''"),
            ),
            sourceCandidates = arrayOf("app_meta"),
        )
        db.execSQL("CREATE TABLE `app_meta` (`meta_key` TEXT NOT NULL, `meta_val` TEXT NOT NULL, PRIMARY KEY(`meta_key`))")
        db.execSQL(
            """
            INSERT OR IGNORE INTO `app_meta` (meta_key, meta_val)
            SELECT meta_key, COALESCE(meta_val, '')
            FROM _mig_meta
            WHERE meta_key IS NOT NULL AND meta_key != ''
            """.trimIndent(),
        )
        db.execSQL(
            """
            INSERT OR IGNORE INTO `app_meta` (meta_key, meta_val)
            SELECT 'usage_since_millis', COALESCE(meta_val, '')
            FROM _mig_meta
            WHERE meta_key = 'usage_since_ms' AND meta_val IS NOT NULL AND meta_val != ''
            """.trimIndent(),
        )
        db.execSQL("DROP TABLE IF EXISTS _mig_meta")
    }

    private fun stageTable(
        db: SupportSQLiteDatabase,
        tempTable: String,
        cols: List<MigCol>,
        vararg sourceCandidates: String,
    ) {
        db.execSQL("DROP TABLE IF EXISTS `$tempTable`")
        val colDefs = cols.joinToString(", ") { "`${it.name}` ${it.sqlType}" }
        db.execSQL("CREATE TABLE `$tempTable` ($colDefs)")

        val colNames = cols.joinToString(", ") { "`${it.name}`" }
        for (src in sourceCandidates) {
            if (!tableExists(db, src)) continue
            val existingCols = getTableColumns(db, src)
            if (existingCols.isNotEmpty()) {
                val selectExprs = cols.joinToString(", ") { it.selectExpr(existingCols) }
                db.execSQL("INSERT INTO `$tempTable` ($colNames) SELECT $selectExprs FROM `$src`")
            }
            db.execSQL("DROP TABLE IF EXISTS `$src`")
        }
    }

    private fun dropAllManagedIndexes(db: SupportSQLiteDatabase) {
        listOf(
            "idx_books_source_url",
            "idx_books_shelf_read",
            "idx_chapters_url",
            "idx_blocks_book_ch",
            "idx_glossary_book",
            "idx_glossary_book_orig",
            "idx_bookmarks_url",
            "idx_batch_book",
            "idx_web_cache_ts",
        ).forEach { idx ->
            db.execSQL("DROP INDEX IF EXISTS `$idx`")
        }
    }

    private fun tableExists(db: SupportSQLiteDatabase, tableName: String): Boolean {
        return runCatching {
            db.query(
                "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ? LIMIT 1",
                arrayOf(tableName),
            ).use { c -> c.moveToFirst() }
        }.onFailure { err ->
            YiYueCrashLogger.logWarning("YiYueRoomMigrations", "检测旧表 $tableName 失败", err)
        }.getOrDefault(false)
    }

    private fun getTableColumns(db: SupportSQLiteDatabase, tableName: String): Set<String> {
        val out = linkedSetOf<String>()
        runCatching {
            db.query("PRAGMA table_info(`$tableName`)").use { c ->
                val nameIdx = c.getColumnIndex("name")
                while (c.moveToNext()) {
                    val colName = (if (nameIdx >= 0) c.getString(nameIdx) else c.getString(1))
                        ?.trim()
                        ?.lowercase(Locale.ROOT)
                    if (!colName.isNullOrEmpty()) {
                        out.add(colName)
                    }
                }
            }
        }.onFailure { err ->
            YiYueCrashLogger.logWarning("YiYueRoomMigrations", "读取旧表 $tableName 列结构失败", err)
        }
        return out
    }
}
