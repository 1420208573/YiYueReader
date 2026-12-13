package com.yiyue.reader.backend.worker

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.yiyue.reader.backend.db.BatchJobRecord
import com.yiyue.reader.backend.db.YiYueDatabase
import com.yiyue.reader.backend.db.room.AppSupportDao
import com.yiyue.reader.backend.db.room.BatchJobEntity
import com.yiyue.reader.backend.db.room.BookChapterDao
import com.yiyue.reader.backend.net.YiYueCrashLogger
import com.yiyue.reader.domain.contract.AppContainer
import com.yiyue.reader.domain.contract.BatchTranslationScheduler
import com.yiyue.reader.domain.model.BatchJob
import com.yiyue.reader.domain.model.BatchStatus
import com.yiyue.reader.domain.model.ChapterTranslationState
import com.yiyue.reader.domain.model.GlossaryEntry
import com.yiyue.reader.domain.model.TranslationEvent
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 安卓 15 锁屏/后台批量翻译 Foreground Worker：
 * 1. 通过 FOREGROUND_SERVICE_DATA_SYNC 通知栏保活；
 * 2. 持有 PARTIAL_WAKE_LOCK 防止锁屏后断流；
 * 3. 每完成一章即写入 SQLite，支持随时暂停/继续/断点重连。
 */
class BatchTranslationWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    companion object {
        const val KEY_JOB_ID = "job_id"
        private const val CHANNEL_PROGRESS = "yiyue_batch_progress"
        private const val CHANNEL_DONE = "yiyue_batch_done"
        private const val NOTIF_PROGRESS_ID = 4101
        private const val NOTIF_DONE_ID = 4102
        /** Android 15 (API 35) 对 dataSync 前台服务有 24 小时内最多 6 小时的硬上限，5 小时 45 分钟主动优雅暂停保留进度 */
        private const val MAX_DATA_SYNC_FGS_MS = (5L * 60L + 45L) * 60L * 1000L
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        AppContainer.init(applicationContext)
        val jobId = inputData.getString(KEY_JOB_ID) ?: return@withContext Result.failure()

        ensureChannels()
        val db = AppContainer.internalDatabase() ?: return@withContext Result.failure()
        val record = db.getBatchJobRecord(jobId) ?: return@withContext Result.success()
        if (record.job.status == BatchStatus.PAUSED || record.job.status == BatchStatus.CANCELLED) {
            return@withContext Result.success()
        }

        val pm = applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "YiYue:BatchTranslate")?.apply {
            setReferenceCounted(false)
        }
        runCatching { wakeLock?.acquire(15 * 60 * 1000L) }

        try {
            val isPrivateBook = db.getBook(record.job.bookId)?.isPrivate == true
            val notifBookTitle = if (isPrivateBook) "私密书架书籍" else record.job.bookTitle
            val total = record.chapterIndices.size.coerceAtLeast(1)
            val startPos = record.nextPos.coerceIn(0, record.chapterIndices.size)
            var done = record.job.doneChapters.coerceIn(0, total)
            var failed = record.job.failedChapters.coerceAtLeast(0)
            val startedElapsedMs = SystemClock.elapsedRealtime()

            val fgDenied = !tryPromoteForeground(
                buildForegroundInfo(
                    bookTitle = notifBookTitle,
                    chapterTitle = if (isPrivateBook) "正在后台翻译…" else "准备开始…",
                    done = done,
                    total = total,
                    isPrivateBook = isPrivateBook,
                ),
            )
            if (fgDenied) {
                db.updateBatchJobProgressIfRunning(
                    jobId = jobId,
                    doneChapters = done,
                    failedChapters = failed,
                    nextPos = startPos,
                    currentTitle = "系统限制后台启动，请打开应用后点击「继续」",
                    status = BatchStatus.PAUSED,
                )
                postPausedNotification(
                    notifBookTitle,
                    done,
                    total,
                    "系统限制后台前台服务启动，已保存当前进度，请打开应用点击「继续」。",
                )
                return@withContext Result.success()
            }

            for (pos in startPos until record.chapterIndices.size) {
                if (isStopped) {
                    val curStatus = db.getBatchJobRecord(jobId)?.job?.status
                    return@withContext if (curStatus == null || curStatus == BatchStatus.PAUSED || curStatus == BatchStatus.CANCELLED) {
                        Result.success()
                    } else {
                        Result.retry()
                    }
                }
                // Android 15 (API 35+) dataSync 前台服务 6 小时硬限优雅挂起，避免被系统强杀或抛异常
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM &&
                    SystemClock.elapsedRealtime() - startedElapsedMs >= MAX_DATA_SYNC_FGS_MS
                ) {
                    db.updateBatchJobProgressIfRunning(
                        jobId = jobId,
                        doneChapters = done,
                        failedChapters = failed,
                        nextPos = pos,
                        currentTitle = "已达系统单次后台时长上限，进度已存，点「继续」续译",
                        status = BatchStatus.PAUSED,
                    )
                    postPausedNotification(
                        notifBookTitle,
                        done,
                        total,
                        "已接近 Android 15 后台运行 6 小时配额上限，已完成 $done/$total 章，打开应用点「继续」即可断点续译。",
                    )
                    return@withContext Result.success()
                }
                // 每翻译一章自动续期 15 分钟防休眠锁，避免锁屏断流
                runCatching { wakeLock?.acquire(15 * 60 * 1000L) }

                val latest = db.getBatchJobRecord(jobId) ?: return@withContext Result.success()
                if (latest.job.status == BatchStatus.PAUSED || latest.job.status == BatchStatus.CANCELLED) {
                    return@withContext Result.success()
                }
                val chIdx = record.chapterIndices[pos]
                val rawChTitle = db.getChapterMetaTitle(record.job.bookId, chIdx) ?: "第 ${chIdx + 1} 章"
                val displayChTitle = if (isPrivateBook) "正在后台翻译…" else rawChTitle

                val stillRunningStart = db.updateBatchJobProgressIfRunning(
                    jobId = jobId,
                    doneChapters = done,
                    failedChapters = failed,
                    nextPos = pos,
                    currentTitle = displayChTitle,
                    status = BatchStatus.RUNNING,
                )
                if (!stillRunningStart) return@withContext Result.success()

                tryPromoteForeground(
                    buildForegroundInfo(
                        bookTitle = notifBookTitle,
                        chapterTitle = displayChTitle,
                        done = done,
                        total = total,
                        isPrivateBook = isPrivateBook,
                    ),
                )

                // 若开启了开翻前预读，后台锁屏队列静默提取本章专业术语/特色用语作为仅本章生效的临时参考（不写入全书词典）；若本书尚无世界观则自动初始化供全书共享
                val autoExtraTerms = if (AppContainer.settings.settings.value.translation.preReadIdiomsBeforeTranslate) {
                    runCatching {
                        val preRes = AppContainer.glossary.preReadChapter(record.job.bookId, chIdx, forceRefresh = false)
                        if (db.getBook(record.job.bookId)?.worldviewNote.isNullOrBlank() && preRes.worldviewDelta.isNotBlank()) {
                            runCatching { AppContainer.glossary.evolveWorldviewWithDelta(record.job.bookId, preRes.worldviewDelta) }
                        }
                        preRes.terms.map { cand ->
                            GlossaryEntry(
                                id = "temp-${UUID.randomUUID()}",
                                bookId = record.job.bookId,
                                original = cand.original,
                                translation = cand.contextualMeaning,
                                category = cand.category,
                                note = cand.buildNote(),
                            )
                        }
                    }.getOrDefault(emptyList())
                } else {
                    emptyList()
                }

                var chapterFailed = false
                AppContainer.translation.translateChapter(
                    bookId = record.job.bookId,
                    chapterIndex = chIdx,
                    startParagraph = 0,
                    onlyMissing = record.skipTranslated,
                    extraTerms = autoExtraTerms,
                ).collect { ev ->
                    if (ev is TranslationEvent.Failed) {
                        chapterFailed = true
                    }
                }

                if (chapterFailed) failed++ else done++
                val nextPos = pos + 1
                val stillRunning = db.updateBatchJobProgressIfRunning(
                    jobId = jobId,
                    doneChapters = done,
                    failedChapters = failed,
                    nextPos = nextPos,
                    currentTitle = displayChTitle,
                    status = BatchStatus.RUNNING,
                )
                if (!stillRunning) return@withContext Result.success()
            }

            val finalStatus = if (failed > 0 && done == 0) BatchStatus.FAILED else BatchStatus.DONE
            val finalized = db.updateBatchJobProgressIfRunning(
                jobId = jobId,
                doneChapters = done,
                failedChapters = failed,
                nextPos = record.chapterIndices.size,
                currentTitle = null,
                status = finalStatus,
            )
            if (finalized) {
                postCompletionNotification(notifBookTitle, done, failed)
            }
            Result.success()
        } finally {
            runCatching {
                if (wakeLock?.isHeld == true) wakeLock.release()
            }
        }
    }

    private fun ensureChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_PROGRESS) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_PROGRESS, "后台批量翻译进度", NotificationManager.IMPORTANCE_LOW),
                )
            }
            if (nm.getNotificationChannel(CHANNEL_DONE) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_DONE, "批量翻译完成提醒", NotificationManager.IMPORTANCE_DEFAULT),
                )
            }
        }
    }

    private fun buildForegroundInfo(
        bookTitle: String,
        chapterTitle: String,
        done: Int,
        total: Int,
        isPrivateBook: Boolean = false,
    ): ForegroundInfo {
        val contentTitle = if (isPrivateBook) "私密书架书籍" else "正在翻译《$bookTitle》"
        val contentText = if (isPrivateBook) "正在后台翻译…（$done/$total 章）" else "$chapterTitle（$done/$total 章）"
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(contentTitle)
            .setContentText(contentText)
            .setProgress(total, done, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIF_PROGRESS_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIF_PROGRESS_ID, notification)
        }
    }

    /**
     * 尝试提升或刷新前台通知。遇到 Android 12+ ForegroundServiceStartNotAllowedException 时返回 false 以便优雅暂停。
     */
    private suspend fun tryPromoteForeground(info: ForegroundInfo): Boolean {
        return try {
            setForeground(info)
            true
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            val isStartDenied = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                e is ForegroundServiceStartNotAllowedException
            YiYueCrashLogger.logWarning(
                "BatchWorker",
                if (isStartDenied) "前台服务启动被系统限制（配额耗尽或后台限制）" else "刷新前台服务通知失败",
                e,
            )
            !isStartDenied
        }
    }

    private fun postPausedNotification(bookTitle: String, done: Int, total: Int, detail: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notif = NotificationCompat.Builder(applicationContext, CHANNEL_DONE)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("译阅 · 《$bookTitle》批量翻译已暂停（$done/$total）")
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setAutoCancel(true)
            .build()
        nm.notify(NOTIF_DONE_ID, notif)
    }

    private fun postCompletionNotification(bookTitle: String, done: Int, failed: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val msg = if (failed == 0) {
            "《$bookTitle》共 $done 章已全部翻译完成，可随时阅读或导出电子书"
        } else {
            "《$bookTitle》已完成 $done 章，另有 $failed 章失败"
        }
        val notif = NotificationCompat.Builder(applicationContext, CHANNEL_DONE)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("译阅 · 批量翻译完成")
            .setContentText(msg)
            .setAutoCancel(true)
            .build()
        nm.notify(NOTIF_DONE_ID, notif)
    }
}

class RealBatchScheduler(
    private val context: Context,
    private val db: YiYueDatabase,
    private val appScope: CoroutineScope = AppContainer.appScope,
    private val appSupportDao: AppSupportDao = db.appSupportDao,
    private val bookChapterDao: BookChapterDao = db.bookChapterDao,
) : BatchTranslationScheduler {

    init {
        // 启动时自动检查是否有因系统强杀而孤立卡在「翻译中」的任务，自动置为「已暂停」方便一键继续
        appScope.launch {
            runCatching {
                val wm = WorkManager.getInstance(context)
                for (job in appSupportDao.listBatchJobs().map { it.toRecord().job }) {
                    if (job.status == BatchStatus.RUNNING || job.status == BatchStatus.QUEUED) {
                        val infos = runCatching { wm.getWorkInfosForUniqueWork("yiyue_${job.id}").get() }
                            .getOrDefault(emptyList())
                        val stillAlive = infos.any {
                            it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED
                        }
                        if (!stillAlive) {
                            appSupportDao.updateBatchJobProgress(
                                jobId = job.id,
                                doneChapters = job.doneChapters,
                                failedChapters = job.failedChapters,
                                nextPos = null,
                                currentTitle = job.currentChapterTitle,
                                status = BatchStatus.PAUSED.name,
                            )
                        }
                    }
                }
            }
        }
    }

    override fun observeJobs(): Flow<List<BatchJob>> =
        db.observeTables(YiYueDatabase.T_BATCH) { appSupportDao.listBatchJobs().map { it.toRecord().job } }

    override suspend fun enqueue(
        bookId: String,
        chapterIndices: List<Int>,
        skipTranslated: Boolean,
    ): String = withContext(Dispatchers.IO) {
        val book = bookChapterDao.getBook(bookId)?.toDomain()
        val isPrivateBook = book?.isPrivate == true
        val safeBookTitle = if (isPrivateBook) "私密书架书籍" else (book?.displayTitle ?: "未命名书籍")
        val filtered = if (skipTranslated) {
            val chapterByIndex = db.listChapters(bookId).associateBy { it.index }
            chapterIndices.filter { idx ->
                val info = chapterByIndex[idx]
                info == null || info.state != ChapterTranslationState.DONE
            }
        } else {
            chapterIndices
        }

        val jobId = "batch-" + UUID.randomUUID().toString().take(8)
        if (filtered.isEmpty()) {
            val totalCount = chapterIndices.size
            val doneJob = BatchJob(
                id = jobId,
                bookId = bookId,
                bookTitle = safeBookTitle,
                totalChapters = totalCount,
                doneChapters = totalCount,
                failedChapters = 0,
                currentChapterTitle = "所选章节均已翻译，已跳过",
                status = BatchStatus.DONE,
                startedAt = System.currentTimeMillis(),
            )
            appSupportDao.upsertBatchJob(
                BatchJobEntity.fromRecord(
                    BatchJobRecord(
                        job = doneJob,
                        chapterIndices = emptyList(),
                        skipTranslated = skipTranslated,
                        nextPos = 0,
                    ),
                ),
            )
            return@withContext jobId
        }

        val firstTitle = if (isPrivateBook) {
            "正在后台翻译…"
        } else {
            bookChapterDao.getChapter(bookId, filtered.first())?.let { ch ->
                ch.titleZh?.takeIf { it.isNotBlank() } ?: ch.titleOriginal
            }
        }
        val job = BatchJob(
            id = jobId,
            bookId = bookId,
            bookTitle = safeBookTitle,
            totalChapters = filtered.size,
            doneChapters = 0,
            failedChapters = 0,
            currentChapterTitle = firstTitle,
            status = BatchStatus.RUNNING,
            startedAt = System.currentTimeMillis(),
        )
        appSupportDao.upsertBatchJob(
            BatchJobEntity.fromRecord(
                BatchJobRecord(
                    job = job,
                    chapterIndices = filtered,
                    skipTranslated = skipTranslated,
                    nextPos = 0,
                ),
            ),
        )
        enqueueWorker(jobId)
        jobId
    }

    override suspend fun pause(jobId: String) = withContext(Dispatchers.IO) {
        val rec = appSupportDao.getBatchJob(jobId)?.toRecord() ?: return@withContext
        appSupportDao.updateBatchJobProgress(
            jobId = jobId,
            doneChapters = rec.job.doneChapters,
            failedChapters = rec.job.failedChapters,
            nextPos = null,
            currentTitle = rec.job.currentChapterTitle,
            status = BatchStatus.PAUSED.name,
        )
        WorkManager.getInstance(context).cancelUniqueWork("yiyue_$jobId")
        Unit
    }

    override suspend fun resume(jobId: String) = withContext(Dispatchers.IO) {
        val rec = appSupportDao.getBatchJob(jobId)?.toRecord() ?: return@withContext
        appSupportDao.updateBatchJobProgress(
            jobId = jobId,
            doneChapters = rec.job.doneChapters,
            failedChapters = rec.job.failedChapters,
            nextPos = null,
            currentTitle = rec.job.currentChapterTitle,
            status = BatchStatus.RUNNING.name,
        )
        enqueueWorker(jobId)
    }

    override suspend fun cancel(jobId: String) = withContext(Dispatchers.IO) {
        WorkManager.getInstance(context).cancelUniqueWork("yiyue_$jobId")
        appSupportDao.deleteBatchJob(jobId)
    }

    private fun enqueueWorker(jobId: String) {
        val req = OneTimeWorkRequestBuilder<BatchTranslationWorker>()
            .setInputData(workDataOf(BatchTranslationWorker.KEY_JOB_ID to jobId))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            "yiyue_$jobId",
            ExistingWorkPolicy.REPLACE,
            req,
        )
    }
}
