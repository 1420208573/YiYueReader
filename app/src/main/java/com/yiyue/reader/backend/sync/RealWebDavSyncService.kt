package com.yiyue.reader.backend.sync

import android.content.Context
import android.os.SystemClock
import com.yiyue.reader.backend.net.YiYueCrashLogger
import com.yiyue.reader.backend.settings.RealSettingsRepository
import com.yiyue.reader.domain.contract.WebDavSyncService
import com.yiyue.reader.domain.model.ConnectionTestResult
import com.yiyue.reader.domain.model.WebDavPrefs
import com.yiyue.reader.domain.model.WebDavRemoteSnapshot
import com.yiyue.reader.domain.model.WebDavSyncResult
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 真实 WebDAV 云同步引擎：
 * - 支持测试连接、列举云端快照、上传、拉取与「智能双向同步（先拉取无损合并，再压缩上传）」；
 * - 传输采用流式 GZIP 压缩（yiyue_backup_v2），单次同步兼顾书架、最新阅读进度、章节译文、世界观、词典、书签与站点规则；
 * - 自动维护主同步档 `yiyue-sync-latest.json.gz` 与最近 7 份按日历史快照，兼顾安全回滚与网盘空间节制。
 */
class RealWebDavSyncService(
    private val context: Context,
    private val settingsRepo: RealSettingsRepository,
) : WebDavSyncService {

    private val client = WebDavClient()

    companion object {
        const val LATEST_FILE_NAME = "yiyue-sync-latest.json.gz"
        private const val DAILY_ARCHIVE_PREFIX = "yiyue-backup-"
        private const val MAX_DAILY_ARCHIVES = 7
    }

    private fun validateConfig(config: WebDavPrefs): String? = when {
        config.serverUrl.isBlank() -> "请先填写 WebDAV 服务器地址"
        config.username.isBlank() -> "请先填写 WebDAV 账号 / 用户名"
        config.password.isBlank() -> "请先填写 WebDAV 应用密码"
        else -> null
    }

    override suspend fun testConnection(config: WebDavPrefs): ConnectionTestResult = withContext(Dispatchers.IO) {
        validateConfig(config)?.let { return@withContext ConnectionTestResult(false, 0L, it) }
        val startMs = SystemClock.elapsedRealtime()
        try {
            val serverUrl = WebDavClient.normalizeServerUrl(config.serverUrl)
            val resp = client.propfind(serverUrl, config, depth = "0")
            val elapsed = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
            when (resp.code) {
                200, 207 -> ConnectionTestResult(true, elapsed, "连接成功（${elapsed} ms），可以开始云同步")
                401 -> ConnectionTestResult(false, elapsed, "鉴权失败（401）：请检查用户名及应用专用密码（坚果云不可填登录密码）")
                403 -> ConnectionTestResult(false, elapsed, "访问被拒绝（403）：请确认该账号拥有 WebDAV 读写权限")
                404 -> ConnectionTestResult(false, elapsed, "服务器地址不存在（404）：请核对完整 WebDAV 路径")
                else -> ConnectionTestResult(false, elapsed, "连接异常（HTTP ${resp.code} ${resp.message}）")
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            val elapsed = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
            ConnectionTestResult(false, elapsed, "无法连接服务器：${e.message ?: "请检查网络与网址"}")
        }
    }

    override suspend fun listSnapshots(config: WebDavPrefs): List<WebDavRemoteSnapshot> = withContext(Dispatchers.IO) {
        validateConfig(config)?.let { throw IllegalArgumentException(it) }
        val dirUrl = WebDavClient.buildDirectoryUrl(config.serverUrl, config.remoteDir)
        val resp = client.propfind(dirUrl, config, depth = "1")
        when (resp.code) {
            200, 207 -> WebDavClient.parsePropfindSnapshots(resp.body)
            404 -> emptyList()
            401, 403 -> throw IllegalStateException("WebDAV 鉴权失败（HTTP ${resp.code}），请核对账号与应用密码")
            else -> throw IllegalStateException("读取云端列表失败（HTTP ${resp.code}）")
        }
    }

    override suspend fun pushToCloud(config: WebDavPrefs): WebDavSyncResult = withContext(Dispatchers.IO) {
        validateConfig(config)?.let { return@withContext WebDavSyncResult(false, it) }
        val tmpFile = createTempSyncFile("push")
        try {
            client.ensureDirectory(config)
            val stats = writeGzipBackup(tmpFile)
            val sizeKb = (tmpFile.length() / 1024L).coerceAtLeast(1L)

            val latestUrl = WebDavClient.buildFileUrl(config.serverUrl, config.remoteDir, LATEST_FILE_NAME)
            client.uploadFile(latestUrl, config, tmpFile)

            // 同步保存一份按日滚动历史快照，便于误操作回滚
            val dailyName = buildDailyArchiveName()
            val dailyUrl = WebDavClient.buildFileUrl(config.serverUrl, config.remoteDir, dailyName)
            runCatching {
                client.uploadFile(dailyUrl, config, tmpFile)
                pruneOldDailyArchives(config)
            }.onFailure { err ->
                YiYueCrashLogger.logWarning("WebDavSync", "写入按日历史快照失败（主同步档已上传）", err)
            }

            val summary = "已上传至云端（${stats.bookCount} 本书 · ${stats.chapterCount} 章 · ${formatSizeKb(sizeKb)}）"
            val now = System.currentTimeMillis()
            recordSyncStatus(config, now, summary)
            WebDavSyncResult(true, summary, now)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            YiYueCrashLogger.logWarning("WebDavSync", "上传至 WebDAV 失败", e)
            WebDavSyncResult(false, "上传失败：${e.message ?: "请检查网络与 WebDAV 配置"}")
        } finally {
            runCatching { tmpFile.delete() }
        }
    }

    override suspend fun pullFromCloud(config: WebDavPrefs, fileName: String?): WebDavSyncResult = withContext(Dispatchers.IO) {
        validateConfig(config)?.let { return@withContext WebDavSyncResult(false, it) }
        val tmpFile = createTempSyncFile("pull")
        try {
            val targetName = fileName?.trim()?.takeIf { it.isNotEmpty() } ?: resolveLatestRemoteFileName(config)
                ?: return@withContext WebDavSyncResult(false, "云端目录中暂无可拉取的译阅备份快照")

            val fileUrl = WebDavClient.buildFileUrl(config.serverUrl, config.remoteDir, targetName)
            val downloaded = client.downloadToFile(fileUrl, config, tmpFile)
            if (!downloaded) {
                return@withContext WebDavSyncResult(false, "云端未找到快照「$targetName」")
            }

            val outcome = FileInputStream(tmpFile).use { input ->
                settingsRepo.importBackupFromStream(input)
            }
            if (!outcome.success) {
                return@withContext WebDavSyncResult(false, outcome.message)
            }

            val summary = "已拉取「$targetName」并${outcome.message}"
            val now = System.currentTimeMillis()
            recordSyncStatus(config, now, summary)
            WebDavSyncResult(true, summary, now)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            YiYueCrashLogger.logWarning("WebDavSync", "从 WebDAV 拉取失败", e)
            WebDavSyncResult(false, "拉取失败：${e.message ?: "请检查网络与 WebDAV 配置"}")
        } finally {
            runCatching { tmpFile.delete() }
        }
    }

    override suspend fun smartSync(config: WebDavPrefs): WebDavSyncResult = withContext(Dispatchers.IO) {
        validateConfig(config)?.let { return@withContext WebDavSyncResult(false, it) }
        val pullFile = createTempSyncFile("sync_pull")
        val pushFile = createTempSyncFile("sync_push")
        try {
            client.ensureDirectory(config)

            // 1. 若云端已有同步快照，先拉取并按时间戳无损合并至本地 Room 数据库
            var mergedRemote = false
            val remoteName = resolveLatestRemoteFileName(config)
            if (remoteName != null) {
                val remoteUrl = WebDavClient.buildFileUrl(config.serverUrl, config.remoteDir, remoteName)
                if (client.downloadToFile(remoteUrl, config, pullFile)) {
                    val outcome = FileInputStream(pullFile).use { input ->
                        settingsRepo.importBackupFromStream(input)
                    }
                    if (!outcome.success) {
                        return@withContext WebDavSyncResult(false, "云端快照合并失败（已中止上传以免覆盖）：${outcome.message}")
                    }
                    mergedRemote = true
                }
            }

            // 2. 将双向合并后的最新本地全量数据 GZIP 压缩上传回 WebDAV
            val stats = writeGzipBackup(pushFile)
            val sizeKb = (pushFile.length() / 1024L).coerceAtLeast(1L)
            val latestUrl = WebDavClient.buildFileUrl(config.serverUrl, config.remoteDir, LATEST_FILE_NAME)
            client.uploadFile(latestUrl, config, pushFile)

            val dailyUrl = WebDavClient.buildFileUrl(config.serverUrl, config.remoteDir, buildDailyArchiveName())
            runCatching {
                client.uploadFile(dailyUrl, config, pushFile)
                pruneOldDailyArchives(config)
            }.onFailure { err ->
                YiYueCrashLogger.logWarning("WebDavSync", "写入按日历史快照失败", err)
            }

            val summary = if (mergedRemote) {
                "双向同步完成（已合并云端最新进度并回传 ${stats.bookCount} 本书 · ${stats.chapterCount} 章 · ${formatSizeKb(sizeKb)}）"
            } else {
                "首次云同步完成（已上传 ${stats.bookCount} 本书 · ${stats.chapterCount} 章 · ${formatSizeKb(sizeKb)}）"
            }
            val now = System.currentTimeMillis()
            recordSyncStatus(config, now, summary)
            WebDavSyncResult(true, summary, now)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            YiYueCrashLogger.logWarning("WebDavSync", "WebDAV 双向同步失败", e)
            WebDavSyncResult(false, "同步失败：${e.message ?: "请检查网络与 WebDAV 配置"}")
        } finally {
            runCatching { pullFile.delete() }
            runCatching { pushFile.delete() }
        }
    }

    private fun writeGzipBackup(destFile: File): RealSettingsRepository.FullBackupStats {
        FileOutputStream(destFile).use { rawOut ->
            GZIPOutputStream(rawOut, 32 * 1024).use { gzOut ->
                return settingsRepo.writeFullBackupToStream(gzOut)
            }
        }
    }

    private fun resolveLatestRemoteFileName(config: WebDavPrefs): String? {
        val dirUrl = WebDavClient.buildDirectoryUrl(config.serverUrl, config.remoteDir)
        val resp = client.propfind(dirUrl, config, depth = "1")
        if (resp.code == 404) return null
        if (resp.code != 200 && resp.code != 207) return LATEST_FILE_NAME
        val snapshots = WebDavClient.parsePropfindSnapshots(resp.body)
        if (snapshots.isEmpty()) return null
        return snapshots.firstOrNull { it.fileName.equals(LATEST_FILE_NAME, ignoreCase = true) }?.fileName
            ?: snapshots.first().fileName
    }

    private fun pruneOldDailyArchives(config: WebDavPrefs) {
        val dirUrl = WebDavClient.buildDirectoryUrl(config.serverUrl, config.remoteDir)
        val resp = client.propfind(dirUrl, config, depth = "1")
        if (resp.code != 200 && resp.code != 207) return
        val dailies = WebDavClient.parsePropfindSnapshots(resp.body)
            .filter { it.fileName.startsWith(DAILY_ARCHIVE_PREFIX, ignoreCase = true) }
            .sortedByDescending { it.fileName }
        if (dailies.size > MAX_DAILY_ARCHIVES) {
            for (old in dailies.drop(MAX_DAILY_ARCHIVES)) {
                val url = WebDavClient.buildFileUrl(config.serverUrl, config.remoteDir, old.fileName)
                client.deleteFile(url, config)
            }
        }
    }

    private suspend fun recordSyncStatus(config: WebDavPrefs, timestamp: Long, summary: String) {
        settingsRepo.update { current ->
            current.copy(
                webDav = config.copy(
                    serverUrl = config.serverUrl.trim(),
                    username = config.username.trim(),
                    remoteDir = WebDavClient.sanitizeRemoteDir(config.remoteDir),
                    lastSyncAt = timestamp,
                    lastSyncSummary = summary,
                ),
            )
        }
    }

    private fun createTempSyncFile(prefix: String): File {
        val dir = File(context.cacheDir, "export_tmp").apply { if (!exists()) mkdirs() }
        return File(dir, "webdav_${prefix}_${System.nanoTime()}.json.gz")
    }

    private fun buildDailyArchiveName(): String {
        val day = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        return "${DAILY_ARCHIVE_PREFIX}${day}.json.gz"
    }

    private fun formatSizeKb(kb: Long): String = when {
        kb < 1024L -> "${kb} KB"
        else -> String.format(Locale.US, "%.2f MB", kb / 1024.0)
    }
}
