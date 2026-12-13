package com.yiyue.reader.backend.db.room

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.yiyue.reader.backend.net.YiYueCrashLogger

/**
 * 《译阅》AndroidX Room 数据库定义（v9）：
 * - 完整替代历史手写 SQLiteOpenHelper，涵盖全部 12 张核心数据表；
 * - 内置 v1..v8 -> v9 无损迁移器，老用户覆盖升级保留全部书架、译文、世界观与词典；
 * - 启用 WAL 模式、外键级联约束与 5 秒 busy_timeout，保障高并发翻译与批量入库零锁冲突。
 */
@Database(
    entities = [
        BookEntity::class,
        ChapterEntity::class,
        BlockEntity::class,
        TagEntity::class,
        GlossaryEntity::class,
        SitePatchEntity::class,
        BookmarkEntity::class,
        BatchJobEntity::class,
        UsageStatsEntity::class,
        WebInlineCacheEntity::class,
        ChapterPreReadEntity::class,
        AppMetaEntity::class,
    ],
    version = 9,
    exportSchema = false,
)
abstract class YiYueRoomDatabase : RoomDatabase() {

    abstract fun bookChapterDao(): BookChapterDao
    abstract fun glossaryDao(): GlossaryDao
    abstract fun appSupportDao(): AppSupportDao

    companion object {
        const val DB_NAME = "yiyue_reader.db"

        fun create(context: Context): YiYueRoomDatabase {
            return Room.databaseBuilder(
                context.applicationContext,
                YiYueRoomDatabase::class.java,
                DB_NAME,
            )
                .addMigrations(*YiYueRoomMigrations.ALL)
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .addCallback(
                    object : Callback() {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            super.onCreate(db)
                            // 预设常用分类标签（不预置任何书籍或第三方站点书签）
                            val now = System.currentTimeMillis()
                            listOf("连载中", "已完结", "英文同人", "日轻").forEachIndexed { idx, tag ->
                                db.execSQL(
                                    "INSERT OR IGNORE INTO tags (name, created_at) VALUES (?, ?)",
                                    arrayOf<Any>(tag, now + idx),
                                )
                            }
                        }

                        override fun onOpen(db: SupportSQLiteDatabase) {
                            super.onOpen(db)
                            runCatching {
                                db.execSQL("PRAGMA foreign_keys = ON")
                                db.query("PRAGMA busy_timeout = 5000").use { it.moveToFirst() }
                            }.onFailure { err ->
                                YiYueCrashLogger.logWarning("YiYueRoomDatabase", "配置 SQLite PRAGMA 失败", err)
                            }
                        }
                    },
                )
                .build()
        }
    }
}
