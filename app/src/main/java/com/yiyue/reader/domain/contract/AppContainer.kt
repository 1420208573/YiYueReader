package com.yiyue.reader.domain.contract

import android.content.Context
import com.yiyue.reader.backend.db.KeystoreVault
import com.yiyue.reader.backend.db.SqlBookmarkRepository
import com.yiyue.reader.backend.db.SqlBookshelfRepository
import com.yiyue.reader.backend.db.SqlReaderRepository
import com.yiyue.reader.backend.db.YiYueDatabase
import com.yiyue.reader.backend.exporter.RealExportService
import com.yiyue.reader.backend.extractor.NovelExtractorService
import com.yiyue.reader.backend.extractor.RealWebPageBridge
import com.yiyue.reader.backend.extractor.SiteRules
import com.yiyue.reader.backend.glossary.RealGlossaryRepository
import com.yiyue.reader.backend.settings.RealSettingsRepository
import com.yiyue.reader.backend.translator.LlmHttpClient
import com.yiyue.reader.backend.translator.RealTranslationEngine
import com.yiyue.reader.backend.worker.RealBatchScheduler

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

    var isPreviewData: Boolean = false
        private set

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
            val llmClient = LlmHttpClient()

            val settingsRepo = RealSettingsRepository(appCtx, vault, db, llmClient)
            lateinit var extractor: NovelExtractorService
            lateinit var glossaryRepo: GlossaryRepository
            val translationEngine = RealTranslationEngine(db, settingsRepo, llmClient, { extractor }, { glossaryRepo })
            extractor = NovelExtractorService(db, settingsRepo, llmClient)
            glossaryRepo = RealGlossaryRepository(db, settingsRepo, llmClient) { extractor }

            settings = settingsRepo
            translation = translationEngine
            glossary = glossaryRepo
            bookshelf = SqlBookshelfRepository(db, { settingsRepo }, { extractor }, { translationEngine })
            reader = SqlReaderRepository(db) { extractor }
            bookmarks = SqlBookmarkRepository(db)
            batch = RealBatchScheduler(appCtx, db)
            exporter = RealExportService(appCtx, db, settingsRepo) { extractor }
            webBridge = RealWebPageBridge(appCtx, db, extractor, translationEngine)

            isPreviewData = false
            initialized = true
        }
    }
}
