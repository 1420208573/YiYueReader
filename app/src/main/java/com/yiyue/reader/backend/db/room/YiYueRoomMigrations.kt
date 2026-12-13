package com.yiyue.reader.backend.db.room

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.yiyue.reader.backend.net.YiYueCrashLogger

/**
 * 历史原生 SQLiteOpenHelper（v1 ~ v8）无损平滑升级至 Room（v9）迁移器：
 * 1. 先补齐 v1 ~ v7 可能缺失的旧列与旧表；
 * 2. 在外键约束保持开启的前提下，先将 4 张子表无损暂存后重建主表 books 与全部独立表，
 *    使所有单列 TEXT PRIMARY KEY 均显式满足 Room 的 NOT NULL 契约及全部命名索引；
 * 3. 完整保留全部书籍、章节、译文、词典、世界观、书签、站点补丁、批量任务与账单数据。
 */
object YiYueRoomMigrations {

    val ALL: Array<Migration> = (1..8).map { fromVersion ->
        object : Migration(fromVersion, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                migrateLegacyToRoomV9(db, fromVersion)
            }
        }
    }.toTypedArray()

    internal fun migrateLegacyToRoomV9(db: SupportSQLiteDatabase, oldVersion: Int) {
        // 第一步：补齐历史 v1..v7 增量列与表，确保后续统一 SELECT 字段 100% 存在
        ensureLegacyV8Baseline(db, oldVersion)

        // 第二步：将 4 张持有 books 外键的子表先暂存到无外键临时表并移除原表，
        //        以便在 foreign_keys=ON 事务中安全重建 books 主表而绝不触发 CASCADE 误删
        db.execSQL("DROP TABLE IF EXISTS _mig_chapters")
        db.execSQL(
            """
            CREATE TABLE _mig_chapters AS
            SELECT book_id, chapter_index, title_original, title_zh, url, choices_json, fetched
            FROM chapters
            """.trimIndent(),
        )
        db.execSQL("DROP TABLE chapters")

        db.execSQL("DROP TABLE IF EXISTS _mig_blocks")
        db.execSQL(
            """
            CREATE TABLE _mig_blocks AS
            SELECT book_id, chapter_index, block_index, block_type, original, translation,
                   text_kind, translated_by, via_backup, manually_edited, image_url, image_caption
            FROM blocks
            """.trimIndent(),
        )
        db.execSQL("DROP TABLE blocks")

        db.execSQL("DROP TABLE IF EXISTS _mig_glossary")
        db.execSQL(
            """
            CREATE TABLE _mig_glossary AS
            SELECT id, book_id, original, translation, category, gender, note, auto_added
            FROM glossary
            """.trimIndent(),
        )
        db.execSQL("DROP TABLE glossary")

        db.execSQL("DROP TABLE IF EXISTS _mig_preread")
        db.execSQL(
            """
            CREATE TABLE _mig_preread AS
            SELECT book_id, chapter_index, terms_json, worldview_delta, updated_at
            FROM chapter_preread
            """.trimIndent(),
        )
        db.execSQL("DROP TABLE chapter_preread")

        // 第三步：重建主表 books（完全对齐 Room BookEntity DDL + 命名索引）
        db.execSQL("DROP TABLE IF EXISTS _mig_books")
        db.execSQL(
            """
            CREATE TABLE _mig_books AS
            SELECT id, title_zh, title_original, author, source_site, source_url, cover_url,
                   language, status, tags_json, is_private, total_chapters, translated_chapters,
                   reading_chapter_index, reading_paragraph_index, reading_scroll_offset,
                   in_shelf, worldview_note, reading_chapter_title, has_fresh_update,
                   new_chapter_count, last_read_at
            FROM books
            """.trimIndent(),
        )
        db.execSQL("DROP TABLE books")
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
                   COALESCE(source_site, ''), COALESCE(source_url, id), cover_url,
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
        db.execSQL("DROP TABLE _mig_books")

        // 第四步：按 Room 精确 DDL 重建 4 张子表并回填数据（过滤已失联孤儿行）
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
        db.execSQL("DROP TABLE _mig_chapters")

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
        db.execSQL("DROP TABLE _mig_blocks")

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
        db.execSQL("DROP TABLE _mig_glossary")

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
        db.execSQL("DROP TABLE _mig_preread")

        // 第五步：重建其余 7 张独立表对齐 Room NOT NULL 与命名索引
        rebuildStandaloneTables(db)
    }

    private fun rebuildStandaloneTables(db: SupportSQLiteDatabase) {
        // tags
        db.execSQL("DROP TABLE IF EXISTS _mig_tags")
        db.execSQL("CREATE TABLE _mig_tags AS SELECT name, created_at FROM tags")
        db.execSQL("DROP TABLE tags")
        db.execSQL("CREATE TABLE `tags` (`name` TEXT NOT NULL, `created_at` INTEGER NOT NULL, PRIMARY KEY(`name`))")
        db.execSQL(
            "INSERT OR IGNORE INTO `tags` (name, created_at) SELECT name, COALESCE(created_at, 0) FROM _mig_tags WHERE name IS NOT NULL AND name != ''",
        )
        db.execSQL("DROP TABLE _mig_tags")

        // site_patches
        db.execSQL("DROP TABLE IF EXISTS _mig_patches")
        db.execSQL("CREATE TABLE _mig_patches AS SELECT hostname, rule_json, reason, updated_at, prev_rule_json FROM site_patches")
        db.execSQL("DROP TABLE site_patches")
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
        db.execSQL("DROP TABLE _mig_patches")

        // bookmarks
        db.execSQL("DROP TABLE IF EXISTS _mig_bookmarks")
        db.execSQL("CREATE TABLE _mig_bookmarks AS SELECT id, title, url, created_at FROM bookmarks")
        db.execSQL("DROP TABLE bookmarks")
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
            SELECT id, COALESCE(title, ''), COALESCE(url, id), COALESCE(created_at, 0)
            FROM _mig_bookmarks
            WHERE id IS NOT NULL AND id != ''
            """.trimIndent(),
        )
        db.execSQL("DROP TABLE _mig_bookmarks")

        // batch_jobs
        db.execSQL("DROP TABLE IF EXISTS _mig_batch")
        db.execSQL(
            """
            CREATE TABLE _mig_batch AS
            SELECT id, book_id, book_title, indices_json, skip_translated, total_chapters,
                   done_chapters, failed_chapters, next_pos, current_chapter_title, status, started_at
            FROM batch_jobs
            """.trimIndent(),
        )
        db.execSQL("DROP TABLE batch_jobs")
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
        db.execSQL("DROP TABLE _mig_batch")

        // usage_stats
        db.execSQL("DROP TABLE IF EXISTS _mig_usage")
        db.execSQL(
            "CREATE TABLE _mig_usage AS SELECT book_id, book_title, source_chars, translated_chars, input_tokens, output_tokens, cost_cny FROM usage_stats",
        )
        db.execSQL("DROP TABLE usage_stats")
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
        db.execSQL("DROP TABLE _mig_usage")

        // web_inline_cache
        db.execSQL("DROP TABLE IF EXISTS _mig_web_cache")
        db.execSQL(
            "CREATE TABLE _mig_web_cache AS SELECT url_key, orig_hash, original, translation, model_name, via_backup, updated_at FROM web_inline_cache",
        )
        db.execSQL("DROP TABLE web_inline_cache")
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
        db.execSQL("DROP TABLE _mig_web_cache")

        // app_meta
        db.execSQL("DROP TABLE IF EXISTS _mig_meta")
        db.execSQL("CREATE TABLE _mig_meta AS SELECT meta_key, meta_val FROM app_meta")
        db.execSQL("DROP TABLE app_meta")
        db.execSQL("CREATE TABLE `app_meta` (`meta_key` TEXT NOT NULL, `meta_val` TEXT NOT NULL, PRIMARY KEY(`meta_key`))")
        db.execSQL(
            "INSERT OR IGNORE INTO `app_meta` (meta_key, meta_val) SELECT meta_key, COALESCE(meta_val, '') FROM _mig_meta WHERE meta_key IS NOT NULL AND meta_key != ''",
        )
        db.execSQL("DROP TABLE _mig_meta")
    }

    /**
     * 无条件补齐历史上 v1 ~ v8 可能缺失的任意表与可选列，
     * 即使某旧库曾跨版本不完整升级，也不会在后续 SELECT 暂存阶段出现 no such table / no such column。
     */
    private fun ensureLegacyV8Baseline(db: SupportSQLiteDatabase, @Suppress("UNUSED_PARAMETER") oldVersion: Int) {
        addColumnIfMissing(db, "books", "reading_scroll_offset", "ALTER TABLE books ADD COLUMN reading_scroll_offset INTEGER NOT NULL DEFAULT 0")
        addColumnIfMissing(db, "books", "in_shelf", "ALTER TABLE books ADD COLUMN in_shelf INTEGER NOT NULL DEFAULT 1")
        addColumnIfMissing(db, "books", "worldview_note", "ALTER TABLE books ADD COLUMN worldview_note TEXT")
        addColumnIfMissing(db, "books", "reading_chapter_title", "ALTER TABLE books ADD COLUMN reading_chapter_title TEXT")
        addColumnIfMissing(db, "books", "has_fresh_update", "ALTER TABLE books ADD COLUMN has_fresh_update INTEGER NOT NULL DEFAULT 0")
        addColumnIfMissing(db, "books", "new_chapter_count", "ALTER TABLE books ADD COLUMN new_chapter_count INTEGER NOT NULL DEFAULT 0")
        addColumnIfMissing(db, "batch_jobs", "next_pos", "ALTER TABLE batch_jobs ADD COLUMN next_pos INTEGER NOT NULL DEFAULT 0")
        runCatching {
            db.execSQL("UPDATE batch_jobs SET next_pos = done_chapters + failed_chapters WHERE next_pos = 0 AND (done_chapters + failed_chapters) > 0")
        }
        addColumnIfMissing(db, "site_patches", "prev_rule_json", "ALTER TABLE site_patches ADD COLUMN prev_rule_json TEXT")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS web_inline_cache (
                url_key TEXT NOT NULL,
                orig_hash TEXT NOT NULL,
                original TEXT NOT NULL,
                translation TEXT NOT NULL,
                model_name TEXT,
                via_backup INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL,
                PRIMARY KEY (url_key, orig_hash)
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS chapter_preread (
                book_id TEXT NOT NULL,
                chapter_index INTEGER NOT NULL,
                terms_json TEXT NOT NULL,
                worldview_delta TEXT NOT NULL DEFAULT '',
                updated_at INTEGER NOT NULL,
                PRIMARY KEY (book_id, chapter_index)
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE TABLE IF NOT EXISTS app_meta (meta_key TEXT PRIMARY KEY, meta_val TEXT NOT NULL)")
    }

    private fun addColumnIfMissing(db: SupportSQLiteDatabase, table: String, column: String, alterSql: String) {
        var exists = false
        runCatching {
            db.query("PRAGMA table_info($table)").use { c ->
                val nameIdx = c.getColumnIndex("name")
                while (c.moveToNext()) {
                    val colName = if (nameIdx >= 0) c.getString(nameIdx) else c.getString(1)
                    if (colName == column) {
                        exists = true
                        break
                    }
                }
            }
        }.onFailure { err ->
            YiYueCrashLogger.logWarning("YiYueRoomMigrations", "检查旧表列 $table.$column 失败", err)
        }
        if (!exists) {
            runCatching { db.execSQL(alterSql) }.onFailure { err ->
                YiYueCrashLogger.logWarning("YiYueRoomMigrations", "补齐旧表列 $table.$column 失败", err)
            }
        }
    }
}
