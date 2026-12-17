package com.yiyue.reader.backend.translator

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.yiyue.reader.backend.db.AppJson
import com.yiyue.reader.backend.db.YiYueDatabase
import com.yiyue.reader.backend.db.room.YiYueRoomDatabase
import com.yiyue.reader.backend.extractor.NovelExtractorService
import com.yiyue.reader.domain.contract.GlossaryRepository
import com.yiyue.reader.domain.contract.SettingsRepository
import com.yiyue.reader.domain.model.ApiConfig
import com.yiyue.reader.domain.model.AppSettings
import com.yiyue.reader.domain.model.Book
import com.yiyue.reader.domain.model.BookLanguage
import com.yiyue.reader.domain.model.BookStatus
import com.yiyue.reader.domain.model.CacheStats
import com.yiyue.reader.domain.model.ChapterContent
import com.yiyue.reader.domain.model.ChapterPreReadResult
import com.yiyue.reader.domain.model.ConnectionTestResult
import com.yiyue.reader.domain.model.ContentBlock
import com.yiyue.reader.domain.model.GlossaryCandidate
import com.yiyue.reader.domain.model.GlossaryEntry
import com.yiyue.reader.domain.model.GlossaryScanProgress
import com.yiyue.reader.domain.model.PreReadTermCandidate
import com.yiyue.reader.domain.model.RenameApplyResult
import com.yiyue.reader.domain.model.RenamePreview
import com.yiyue.reader.domain.model.TextKind
import com.yiyue.reader.domain.model.TranslationEvent
import com.yiyue.reader.domain.model.TranslationPrefs
import com.yiyue.reader.domain.model.UsageStats
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 翻译引擎端到端回归测试（Robolectric 真实 Room + 本地 ServerSocket SSE 模拟大模型）：
 * 1. 验证高频流式 Preview + 慢消费主线程 + 并发后块先返时，ParagraphDone / Finished 零丢弃且严格按段序上屏；
 * 2. 验证中途加入同一翻译会话时，已完成段落按段号有序回放并无缝续收剩余段落；
 * 3. 验证 HTTP 200 输出截断时自动拆小重试补齐，持续失败时发出 Failed 而绝不静默 Finished。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TranslationEngineEndToEndTest {

    private fun deleteExistingDb(context: Context) {
        val dbFile = context.getDatabasePath(YiYueRoomDatabase.DB_NAME)
        dbFile.delete()
        context.getDatabasePath("${YiYueRoomDatabase.DB_NAME}-wal").delete()
        context.getDatabasePath("${YiYueRoomDatabase.DB_NAME}-shm").delete()
        context.getDatabasePath("${YiYueRoomDatabase.DB_NAME}-journal").delete()
    }

    private fun stubSettings(baseUrl: String, concurrency: Int = 3, stream: Boolean = true): SettingsRepository =
        object : SettingsRepository {
            private val state = MutableStateFlow(
                AppSettings(
                    translation = TranslationPrefs(
                        primary = ApiConfig(
                            providerId = "custom",
                            baseUrl = baseUrl,
                            apiKey = "sk-local-test",
                            model = "mock-gpt",
                        ),
                        backupEnabled = false,
                        stream = stream,
                        concurrency = concurrency,
                        chunkSize = 500,
                        translateTitles = false,
                        preloadNextChapter = false,
                    ),
                ),
            )
            override val settings: StateFlow<AppSettings> = state
            override val isUsingFallbackKeyStorage: StateFlow<Boolean> = MutableStateFlow(false)
            override suspend fun update(transform: (AppSettings) -> AppSettings) {
                state.value = transform(state.value)
            }
            override suspend fun fetchModels(config: ApiConfig): List<String> = emptyList()
            override suspend fun testConnection(config: ApiConfig): ConnectionTestResult =
                ConnectionTestResult(ok = true, latencyMs = 1L, message = "ok")
            override fun observeUsage(): Flow<UsageStats> = emptyFlow()
            override suspend fun resetUsage() = Unit
            override fun observeCacheStats(): Flow<CacheStats> = emptyFlow()
            override suspend fun clearUncollectedCache(): String = ""
            override suspend fun exportShareable(target: Uri): String = ""
            override suspend fun exportFullBackup(target: Uri): String = ""
            override suspend fun importBackup(source: Uri): String = ""
        }

    private fun stubGlossary(): GlossaryRepository = object : GlossaryRepository {
        override fun observeEntries(bookId: String): Flow<List<GlossaryEntry>> = emptyFlow()
        override suspend fun upsert(entry: GlossaryEntry) = Unit
        override suspend fun delete(entryId: String) = Unit
        override suspend fun scanCandidates(
            bookId: String,
            chapterCount: Int,
            onProgress: ((GlossaryScanProgress) -> Unit)?,
        ): List<GlossaryCandidate> = emptyList()
        override suspend fun acceptCandidates(bookId: String, candidates: List<GlossaryCandidate>) = Unit
        override fun observeChapterTerms(bookId: String, chapterIndex: Int): Flow<List<GlossaryEntry>> = emptyFlow()
        override suspend fun getChapterTerms(bookId: String, chapterIndex: Int): List<GlossaryEntry> = emptyList()
        override suspend fun saveChapterTerms(bookId: String, chapterIndex: Int, terms: List<GlossaryEntry>) = Unit
        override suspend fun deleteChapterTerm(bookId: String, chapterIndex: Int, original: String) = Unit
        override suspend fun promoteChapterTermToBookGlossary(bookId: String, chapterIndex: Int, entry: GlossaryEntry) = Unit
        override suspend fun preReadChapter(bookId: String, chapterIndex: Int, forceRefresh: Boolean) = ChapterPreReadResult()
        override suspend fun acceptPreReadTerms(bookId: String, terms: List<PreReadTermCandidate>) = Unit
        override suspend fun markChapterPreReadReviewed(bookId: String, chapterIndex: Int) = Unit
        override suspend fun generateOrRefreshWorldview(bookId: String, chapterCount: Int): String = ""
        override suspend fun evolveWorldviewWithDelta(bookId: String, delta: String): String = ""
        override suspend fun saveWorldview(bookId: String, worldview: String) = Unit
        override suspend fun importFromText(bookId: String, text: String): Int = 0
        override suspend fun exportAsText(bookId: String): String = ""
        override suspend fun renameAcrossBook(bookId: String, original: String, newTranslation: String): Int = 0
        override suspend fun previewRenameAcrossBook(
            bookId: String,
            original: String,
            oldTranslation: String?,
            newTranslation: String,
        ) = RenamePreview(
            bookId = bookId,
            original = original,
            oldTranslation = oldTranslation.orEmpty(),
            newTranslation = newTranslation,
            matchedBlockCount = 0,
            matchedChapterTitleCount = 0,
            worldviewMatched = false,
            skippedNonOriginalCount = 0,
        )
        override suspend fun applySafeRenameAcrossBook(
            bookId: String,
            original: String,
            oldTranslation: String?,
            newTranslation: String,
        ) = RenameApplyResult(
            undoId = null,
            replacedBlocks = 0,
            replacedTitles = 0,
            worldviewUpdated = false,
            skippedNonOriginalCount = 0,
        )
        override suspend fun undoRenameAcrossBook(undoId: String): Int = 0
    }

    private fun seedBookAndChapter(db: YiYueDatabase, bookId: String, paragraphCount: Int) {
        db.upsertBook(
            Book(
                id = bookId,
                titleZh = null,
                titleOriginal = "Engine Order Test",
                author = "Tester",
                sourceSite = "local",
                sourceUrl = "local://$bookId",
                language = BookLanguage.ENGLISH,
                status = BookStatus.SERIALIZING,
                tags = emptyList(),
                isPrivate = false,
                totalChapters = 1,
                translatedChapters = 0,
                readingChapterIndex = 0,
                readingParagraphIndex = 0,
                readingChapterTitle = "Chapter 1",
                inShelf = true,
            ),
        )
        // 每段约 180 字符，配合 chunkSize = 500 可稳定拆出 3+ 并发分块
        val blocks = (0 until paragraphCount).map { idx ->
            ContentBlock.Text(
                index = idx,
                original = "PARATAG_$idx " + "The pale lantern illuminated the quiet courtyard stones beneath the autumn rain. ".repeat(2),
                translation = null,
                kind = TextKind.BODY,
            )
        }
        db.saveChapterContent(
            ChapterContent(
                bookId = bookId,
                chapterIndex = 0,
                titleOriginal = "Chapter 1",
                titleZh = null,
                url = "local://$bookId/0",
                blocks = blocks,
                hasPrev = false,
                hasNext = false,
            ),
            preserveExistingTranslations = false,
        )
    }

    private fun readHttpRequestBody(socket: java.net.Socket): String {
        val input = BufferedInputStream(socket.getInputStream())
        val headerBuf = ByteArrayOutputStream()
        var state = 0
        while (true) {
            val b = input.read()
            if (b < 0) break
            headerBuf.write(b)
            state = when {
                state == 0 && b == '\r'.code -> 1
                state == 1 && b == '\n'.code -> 2
                state == 2 && b == '\r'.code -> 3
                state == 3 && b == '\n'.code -> 4
                b == '\r'.code -> 1
                else -> 0
            }
            if (state == 4) break
        }
        val headersText = headerBuf.toString(Charsets.ISO_8859_1.name())
        val contentLength = headersText.lines()
            .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
            ?.substringAfter(':')
            ?.trim()
            ?.toIntOrNull()
            ?: 0
        if (contentLength <= 0) return ""
        val bodyBytes = ByteArray(contentLength)
        var offset = 0
        while (offset < contentLength) {
            val n = input.read(bodyBytes, offset, contentLength - offset)
            if (n <= 0) break
            offset += n
        }
        return String(bodyBytes, 0, offset, Charsets.UTF_8)
    }

    private fun writeSseResponse(
        socket: java.net.Socket,
        chunks: List<String>,
        finishReason: String = "stop",
        chunkDelayMs: Long = 0L,
    ) {
        val out = socket.getOutputStream()
        val header = "HTTP/1.1 200 OK\r\n" +
            "Content-Type: text/event-stream; charset=utf-8\r\n" +
            "Cache-Control: no-cache\r\n" +
            "Connection: close\r\n\r\n"
        out.write(header.toByteArray(Charsets.US_ASCII))
        out.flush()
        for (piece in chunks) {
            val escaped = AppJson.lenient.encodeToString(piece)
            val data = "data: {\"choices\":[{\"delta\":{\"content\":$escaped}}]}\n\n"
            out.write(data.toByteArray(Charsets.UTF_8))
            out.flush()
            if (chunkDelayMs > 0L) Thread.sleep(chunkDelayMs)
        }
        val fin = "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"$finishReason\"}]}\n\n" +
            "data: [DONE]\n\n"
        out.write(fin.toByteArray(Charsets.UTF_8))
        out.flush()
    }

    @Test
    fun translateChapter_highFrequencyPreviewsAndOutOfOrderChunks_neverDropDoneAndPreserveOrder() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        deleteExistingDb(ctx)
        val roomDb = YiYueRoomDatabase.create(ctx)
        val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val server = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
        val paraRegex = Regex("""PARATAG_(\d+)""")

        val acceptThread = Thread {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    runCatching {
                        sock.use { s ->
                            val body = readHttpRequestBody(s)
                            val tags = paraRegex.findAll(body).map { it.groupValues[1].toInt() }.toList()
                            val isFirstChunk = 0 in tags
                            val responseText = if (tags.size == 1) {
                                "终稿译文-${tags[0]}"
                            } else {
                                tags.mapIndexed { i, id -> "[[P${i + 1}]] 终稿译文-$id" }.joinToString("\n\n")
                            }
                            // 首块故意慢于后块并产生大量高频流式分片；后块几乎瞬时返回以制造并发乱序返回
                            if (isFirstChunk) {
                                val pieces = responseText.chunked(2)
                                writeSseResponse(s, pieces, finishReason = "stop", chunkDelayMs = 20L)
                            } else {
                                writeSseResponse(s, listOf(responseText), finishReason = "stop", chunkDelayMs = 0L)
                            }
                        }
                    }
                }.apply { isDaemon = true; start() }
            }
        }.apply { isDaemon = true; start() }

        try {
            val db = YiYueDatabase(roomDb)
            val paragraphCount = 9
            seedBookAndChapter(db, "bk-order-e2e", paragraphCount)
            val baseUrl = "http://127.0.0.1:${server.localPort}/v1"
            val settingsRepo = stubSettings(baseUrl, concurrency = 3, stream = true)
            val llmClient = LlmHttpClient()
            val extractor = NovelExtractorService(db, settingsRepo, llmClient)
            val engine = RealTranslationEngine(
                db = db,
                settingsRepo = settingsRepo,
                llmClient = llmClient,
                extractorProvider = { extractor },
                glossaryProvider = { stubGlossary() },
                engineScope = engineScope,
                preloadScope = engineScope,
            )

            val receivedDoneOrder = mutableListOf<Int>()
            var sawFinished = false
            var sawFailed = false

            withTimeout(20_000L) {
                engine.translateChapter("bk-order-e2e", 0, startParagraph = 0, onlyMissing = true)
                    .collect { ev ->
                        // 模拟慢速主线程重组，验证高频 Preview 绝不挤丢 ParagraphDone
                        delay(8L)
                        when (ev) {
                            is TranslationEvent.ParagraphDone -> receivedDoneOrder.add(ev.paragraphIndex)
                            is TranslationEvent.Finished -> sawFinished = true
                            is TranslationEvent.Failed -> sawFailed = true
                            else -> Unit
                        }
                    }
            }

            assertFalse("不应失败", sawFailed)
            assertTrue("必须收到 Finished 事件", sawFinished)
            assertEquals((0 until paragraphCount).toList(), receivedDoneOrder)

            // 验证数据库所有段落同样完整持久化
            val persisted = db.loadChapterContent("bk-order-e2e", 0)!!
            val textBlocks = persisted.blocks.filterIsInstance<ContentBlock.Text>()
            assertEquals(paragraphCount, textBlocks.size)
            textBlocks.forEach { blk ->
                assertEquals("终稿译文-${blk.index}", blk.translation)
            }
        } finally {
            runCatching { server.close() }
            runCatching { acceptThread.join(1_000L) }
            engineScope.cancel()
            roomDb.close()
            deleteExistingDb(ctx)
        }
    }

    @Test
    fun translateChapter_midRunJoinReplaysSortedCompletedParagraphsAndReceivesAll() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        deleteExistingDb(ctx)
        val roomDb = YiYueRoomDatabase.create(ctx)
        val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val server = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
        val paraRegex = Regex("""PARATAG_(\d+)""")
        val releaseTailChunks = CompletableDeferred<Unit>()

        val acceptThread = Thread {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    runCatching {
                        sock.use { s ->
                            val body = readHttpRequestBody(s)
                            val tags = paraRegex.findAll(body).map { it.groupValues[1].toInt() }.toList()
                            if (0 !in tags) {
                                // 等待第二个订阅者加入后再放行后续分块
                                runBlocking { runCatching { withTimeout(8_000L) { releaseTailChunks.await() } } }
                            }
                            val responseText = if (tags.size == 1) {
                                "译文-${tags[0]}"
                            } else {
                                tags.mapIndexed { i, id -> "[[P${i + 1}]] 译文-$id" }.joinToString("\n\n")
                            }
                            writeSseResponse(s, listOf(responseText), finishReason = "stop")
                        }
                    }
                }.apply { isDaemon = true; start() }
            }
        }.apply { isDaemon = true; start() }

        try {
            val db = YiYueDatabase(roomDb)
            val paragraphCount = 7
            seedBookAndChapter(db, "bk-join-e2e", paragraphCount)
            val baseUrl = "http://127.0.0.1:${server.localPort}/v1"
            val settingsRepo = stubSettings(baseUrl, concurrency = 2, stream = true)
            val llmClient = LlmHttpClient()
            val extractor = NovelExtractorService(db, settingsRepo, llmClient)
            val engine = RealTranslationEngine(
                db = db,
                settingsRepo = settingsRepo,
                llmClient = llmClient,
                extractorProvider = { extractor },
                glossaryProvider = { stubGlossary() },
                engineScope = engineScope,
                preloadScope = engineScope,
            )

            val firstChunkSeen = CompletableDeferred<Unit>()
            val sub2JoinedAndReplayed = CompletableDeferred<Unit>()
            val sub1Done = mutableListOf<Int>()
            val sub2Done = mutableListOf<Int>()

            withTimeout(20_000L) {
                val job1 = async {
                    engine.translateChapter("bk-join-e2e", 0, startParagraph = 0, onlyMissing = true).collect { ev ->
                        if (ev is TranslationEvent.ParagraphDone) {
                            sub1Done.add(ev.paragraphIndex)
                            if (sub1Done.size >= 2) firstChunkSeen.complete(Unit)
                        }
                    }
                }
                firstChunkSeen.await()

                val job2 = async {
                    var sub2Finished = false
                    engine.translateChapter("bk-join-e2e", 0, startParagraph = 0, onlyMissing = true).collect { ev ->
                        if (ev is TranslationEvent.ParagraphDone) {
                            sub2Done.add(ev.paragraphIndex)
                            if (sub2Done.size >= 2) sub2JoinedAndReplayed.complete(Unit)
                        } else if (ev is TranslationEvent.Finished) {
                            sub2Finished = true
                        }
                    }
                    assertTrue(sub2Finished)
                }

                sub2JoinedAndReplayed.await()
                releaseTailChunks.complete(Unit)
                job1.await()
                job2.await()
            }

            assertEquals((0 until paragraphCount).toList(), sub1Done)
            assertEquals((0 until paragraphCount).toList(), sub2Done)
        } finally {
            releaseTailChunks.complete(Unit)
            runCatching { server.close() }
            runCatching { acceptThread.join(1_000L) }
            engineScope.cancel()
            roomDb.close()
            deleteExistingDb(ctx)
        }
    }

    @Test
    fun translateChapter_cutOffChunkSplitsAndRecovers_andPersistentFailureNeverSilentlyFinishes() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        deleteExistingDb(ctx)
        val roomDb = YiYueRoomDatabase.create(ctx)
        val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val server = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
        val paraRegex = Regex("""PARATAG_(\d+)""")
        val failAllMode = AtomicInteger(0)

        val acceptThread = Thread {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    runCatching {
                        sock.use { s ->
                            val body = readHttpRequestBody(s)
                            val tags = paraRegex.findAll(body).map { it.groupValues[1].toInt() }.toList()
                            if (failAllMode.get() == 1) {
                                // 持续截断返回，模拟 HTTP 200 但永远无法产出完整译文
                                writeSseResponse(s, listOf("[[P1]] 半截..."), finishReason = "length")
                            } else if (tags.size > 1) {
                                // 多段请求故意返回 cutOff 截断且仅有一段不完整输出（0 进展），测试自动拆分单段补译
                                writeSseResponse(s, listOf("[[P1]] 截断一半"), finishReason = "length")
                            } else {
                                // 拆成单段后正常返回完整译文
                                writeSseResponse(s, listOf("单段补译-${tags.first()}"), finishReason = "stop")
                            }
                        }
                    }
                }.apply { isDaemon = true; start() }
            }
        }.apply { isDaemon = true; start() }

        try {
            val db = YiYueDatabase(roomDb)
            val baseUrl = "http://127.0.0.1:${server.localPort}/v1"
            val settingsRepo = stubSettings(baseUrl, concurrency = 1, stream = true)
            val llmClient = LlmHttpClient()
            val extractor = NovelExtractorService(db, settingsRepo, llmClient)
            val engine = RealTranslationEngine(
                db = db,
                settingsRepo = settingsRepo,
                llmClient = llmClient,
                extractorProvider = { extractor },
                glossaryProvider = { stubGlossary() },
                engineScope = engineScope,
                preloadScope = engineScope,
            )

            // 1. 多段截断 -> 自动拆分单段补译全部成功
            seedBookAndChapter(db, "bk-split-recover", 2)
            val recoveredDone = mutableListOf<Int>()
            var recoveredFinished = false
            withTimeout(15_000L) {
                engine.translateChapter("bk-split-recover", 0, startParagraph = 0, onlyMissing = true).collect { ev ->
                    if (ev is TranslationEvent.ParagraphDone) recoveredDone.add(ev.paragraphIndex)
                    if (ev is TranslationEvent.Finished) recoveredFinished = true
                }
            }
            assertTrue("拆分补译后应正常 Finished", recoveredFinished)
            assertEquals(listOf(0, 1), recoveredDone)

            // 2. 持续 HTTP 200 截断导致仍缺段时，必须发出 Failed 而绝不能静默 Finished
            failAllMode.set(1)
            seedBookAndChapter(db, "bk-cutoff-fail", 2)
            var silentFinished = false
            var failureMessage: String? = null
            withTimeout(15_000L) {
                engine.translateChapter("bk-cutoff-fail", 0, startParagraph = 0, onlyMissing = true).collect { ev ->
                    if (ev is TranslationEvent.Finished) silentFinished = true
                    if (ev is TranslationEvent.Failed) failureMessage = ev.message
                }
            }
            assertFalse("持续截断缺段时绝不可静默 Finished", silentFinished)
            assertTrue("应给出明确失败提示", !failureMessage.isNullOrBlank())
        } finally {
            runCatching { server.close() }
            runCatching { acceptThread.join(1_000L) }
            engineScope.cancel()
            roomDb.close()
            deleteExistingDb(ctx)
        }
    }
}
