package com.yiyue.reader.domain.contract

import android.content.Context
import com.yiyue.reader.backend.db.KeystoreVault
import com.yiyue.reader.backend.db.SettingsDataStore
import com.yiyue.reader.backend.db.SqlBookmarkRepository
import com.yiyue.reader.backend.db.SqlBookshelfRepository
import com.yiyue.reader.backend.db.SqlReaderRepository
import com.yiyue.reader.backend.db.YiYueDatabase
import com.yiyue.reader.backend.exporter.RealExportService
import com.yiyue.reader.backend.extractor.NovelExtractorService
import com.yiyue.reader.backend.extractor.RealWebPageBridge
import com.yiyue.reader.backend.extractor.SiteRules
import com.yiyue.reader.backend.glossary.RealGlossaryRepository
import com.yiyue.reader.backend.net.YiYueCrashLogger
import com.yiyue.reader.backend.settings.RealSettingsRepository
import com.yiyue.reader.backend.sync.RealWebDavSyncService
import com.yiyue.reader.backend.translator.LlmHttpClient
import com.yiyue.reader.backend.translator.RealTranslationEngine
import com.yiyue.reader.backend.worker.RealBatchScheduler
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * 服务定位器：第二阶段已全部接入真实后端实现（SQLite + Keystore + Jsoup + OkHttp SSE + WorkManager）。
 */
object AppContainer {
    lateinit var bookshelf: BookshelfRepository
        private set
    lateinit var reader: ReaderRepository
        private set
    lateinit var translation: TranslationEngine
        private set
    lateinit var glossary: GlossaryRepository
        private set
    lateinit var batch: BatchTranslationScheduler
        private set
    lateinit var exporter: ExportService
        private set
    lateinit var settings: SettingsRepository
        private set
    lateinit var bookmarks: BookmarkRepository
        private set
    lateinit var webBridge: WebPageBridge
        private set
    lateinit var webDav: WebDavSyncService
        private set

    /** 统一托管的应用级后台协程作用域（带异常日志兜底，避免各处散落无监控 Scope） */
    val appScope: CoroutineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, throwable ->
            YiYueCrashLogger.logWarning("AppScope", "后台协程未捕获异常", throwable)
        },
    )

    @Volatile
    private var dbInstance: YiYueDatabase? = null

    @Volatile
    private var initialized = false

    internal fun internalDatabase(): YiYueDatabase? = dbInstance

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val appCtx = context.applicationContext
            SiteRules.init(appCtx)
            val db = YiYueDatabase(appCtx)
            dbInstance = db
            val vault = KeystoreVault(appCtx)
            val dataStore = SettingsDataStore(appCtx)
            val llmClient = LlmHttpClient()

            val settingsRepo = RealSettingsRepository(appCtx, dataStore, vault, db, llmClient)
            lateinit var extractor: NovelExtractorService
            lateinit var glossaryRepo: GlossaryRepository
            val translationEngine = RealTranslationEngine(db, settingsRepo, llmClient, { extractor }, { glossaryRepo }, appScope, appScope)
            extractor = NovelExtractorService(db, settingsRepo, llmClient)
            glossaryRepo = RealGlossaryRepository(db, settingsRepo, llmClient) { extractor }

            settings = settingsRepo
            translation = translationEngine
            glossary = glossaryRepo
            bookshelf = SqlBookshelfRepository(appCtx, db, { settingsRepo }, { extractor }, { translationEngine }, appScope)
            reader = SqlReaderRepository(db) { extractor }
            bookmarks = SqlBookmarkRepository(db)
            batch = RealBatchScheduler(appCtx, db, appScope)
            exporter = RealExportService(appCtx, db, settingsRepo) { extractor }
            webBridge = RealWebPageBridge(appCtx, db, extractor, translationEngine, appScope)
            webDav = RealWebDavSyncService(appCtx, settingsRepo)

            initialized = true
        }
    }
}
