package com.yiyue.reader.backend.sync

import com.yiyue.reader.backend.net.SharedHttpClient
import com.yiyue.reader.domain.model.WebDavPrefs
import com.yiyue.reader.domain.model.WebDavRemoteSnapshot
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup
import org.jsoup.parser.Parser

internal data class WebDavHttpResponse(
    val code: Int,
    val body: String,
    val message: String,
)

/**
 * 轻量原生 WebDAV HTTP 客户端（复用 SharedHttpClient 连接池，零额外三方依赖）：
 * 支持标准 PROPFIND / MKCOL / GET / PUT / DELETE 方法及 UTF-8 Basic 鉴权，
 * 兼容坚果云（Nutstore）、InfiniCLOUD、Koofr、Nextcloud、群晖 NAS 与 Alist。
 */
internal class WebDavClient {

    private val client = SharedHttpClient.derived {
        connectTimeout(15, TimeUnit.SECONDS)
        readTimeout(60, TimeUnit.SECONDS)
        writeTimeout(60, TimeUnit.SECONDS)
        followRedirects(true)
        followSslRedirects(true)
    }

    companion object {
        private const val MAX_DOWNLOAD_BYTES = 150L * 1024L * 1024L
        private val XML_MEDIA_TYPE = "application/xml; charset=utf-8".toMediaType()
        private val EMPTY_BODY = ByteArray(0).toRequestBody(null)
        private val PROPFIND_BODY = """
            <?xml version="1.0" encoding="utf-8"?>
            <d:propfind xmlns:d="DAV:">
              <d:prop>
                <d:displayname/>
                <d:getcontentlength/>
                <d:getlastmodified/>
                <d:resourcetype/>
              </d:prop>
            </d:propfind>
        """.trimIndent()

        internal fun normalizeServerUrl(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            val withScheme = if (trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
            ) {
                SharedHttpClient.normalizeSensitiveEndpointUrl(trimmed)
            } else {
                "https://$trimmed"
            }
            return if (withScheme.endsWith("/")) withScheme else "$withScheme/"
        }

        internal fun sanitizeRemoteDir(raw: String): String {
            val parts = raw.trim()
                .replace('\\', '/')
                .split('/')
                .map { it.trim() }
                .filter { it.isNotEmpty() && it != "." && it != ".." }
            return if (parts.isEmpty()) "YiYueReader" else parts.joinToString("/")
        }

        internal fun encodeSegment(segment: String): String =
            URLEncoder.encode(segment, "UTF-8").replace("+", "%20")

        internal fun buildDirectoryUrl(serverUrl: String, remoteDir: String): String {
            val base = normalizeServerUrl(serverUrl)
            if (base.isEmpty()) return ""
            val dir = sanitizeRemoteDir(remoteDir)
            val encodedPath = dir.split('/').joinToString("/") { encodeSegment(it) }
            return "$base$encodedPath/"
        }

        internal fun buildFileUrl(serverUrl: String, remoteDir: String, fileName: String): String {
            val dirUrl = buildDirectoryUrl(serverUrl, remoteDir)
            val cleanName = fileName.trim().substringAfterLast('/')
            return "$dirUrl${encodeSegment(cleanName)}"
        }

        internal fun buildAuthHeader(username: String, password: String): String =
            Credentials.basic(username.trim(), password, Charsets.UTF_8)

        /**
         * 解析标准 WebDAV PROPFIND XML（兼容 d:/D:/默认命名空间），
         * 提取所有 `.json.gz` 与 `.json` 备份快照并按最后修改时间倒序排列。
         */
        internal fun parsePropfindSnapshots(xml: String): List<WebDavRemoteSnapshot> {
            if (xml.isBlank()) return emptyList()
            val doc = Jsoup.parse(xml, "", Parser.xmlParser())
            val responses = doc.allElements.filter { it.tagName().substringAfter(':').equals("response", ignoreCase = true) }
            val result = mutableListOf<WebDavRemoteSnapshot>()
            val seenNames = mutableSetOf<String>()

            for (resp in responses) {
                val href = resp.allElements
                    .firstOrNull { it.tagName().substringAfter(':').equals("href", ignoreCase = true) }
                    ?.text()
                    ?.trim()
                    .orEmpty()
                if (href.isEmpty() || href.endsWith("/")) continue

                val isCollection = resp.allElements.any {
                    it.tagName().substringAfter(':').equals("collection", ignoreCase = true)
                }
                if (isCollection) continue

                val rawSegment = href.trimEnd('/').substringAfterLast('/')
                val fileName = runCatching { URLDecoder.decode(rawSegment, "UTF-8") }.getOrDefault(rawSegment).trim()
                val lower = fileName.lowercase(Locale.ROOT)
                if (!lower.endsWith(".json.gz") && !lower.endsWith(".json")) continue
                if (!seenNames.add(lower)) continue

                val sizeText = resp.allElements
                    .firstOrNull { it.tagName().substringAfter(':').equals("getcontentlength", ignoreCase = true) }
                    ?.text()
                    ?.trim()
                    .orEmpty()
                val modText = resp.allElements
                    .firstOrNull { it.tagName().substringAfter(':').equals("getlastmodified", ignoreCase = true) }
                    ?.text()
                    ?.trim()
                    .orEmpty()

                result.add(
                    WebDavRemoteSnapshot(
                        fileName = fileName,
                        href = href,
                        sizeBytes = sizeText.toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
                        lastModifiedMillis = parseWebDavTimestamp(modText),
                    ),
                )
            }
            return result.sortedWith(
                compareByDescending<WebDavRemoteSnapshot> { it.lastModifiedMillis }
                    .thenBy { it.fileName },
            )
        }

        internal fun parseWebDavTimestamp(raw: String): Long {
            val text = raw.trim()
            if (text.isEmpty()) return 0L
            runCatching {
                return ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
            }
            runCatching {
                return Instant.parse(text).toEpochMilli()
            }
            val patterns = listOf(
                "EEE, dd MMM yyyy HH:mm:ss zzz",
                "yyyy-MM-dd'T'HH:mm:ss'Z'",
                "yyyy-MM-dd'T'HH:mm:ssXXX",
            )
            for (pat in patterns) {
                runCatching {
                    val sdf = SimpleDateFormat(pat, Locale.US).apply {
                        timeZone = TimeZone.getTimeZone("UTC")
                    }
                    sdf.parse(text)?.time?.let { return it }
                }
            }
            return 0L
        }
    }

    fun propfind(url: String, config: WebDavPrefs, depth: String = "0"): WebDavHttpResponse {
        val req = Request.Builder()
            .url(url)
            .header("Authorization", buildAuthHeader(config.username, config.password))
            .header("Depth", depth)
            .method("PROPFIND", PROPFIND_BODY.toRequestBody(XML_MEDIA_TYPE))
            .build()
        client.newCall(req).execute().use { resp ->
            return WebDavHttpResponse(
                code = resp.code,
                body = resp.body?.string().orEmpty(),
                message = resp.message,
            )
        }
    }

    /** 逐级确保远程同步目录存在（兼容坚果云 / Nextcloud / 群晖 405 已存在返回码） */
    fun ensureDirectory(config: WebDavPrefs) {
        val base = normalizeServerUrl(config.serverUrl)
        val dir = sanitizeRemoteDir(config.remoteDir)
        val segments = dir.split('/').filter { it.isNotEmpty() }
        var cur = base
        for (seg in segments) {
            cur = "$cur${encodeSegment(seg)}/"
            val req = Request.Builder()
                .url(cur)
                .header("Authorization", buildAuthHeader(config.username, config.password))
                .method("MKCOL", EMPTY_BODY)
                .build()
            client.newCall(req).execute().use { resp ->
                when (resp.code) {
                    200, 201, 204, 301, 302, 405 -> Unit // 创建成功或目录已存在
                    401, 403 -> throw IOException("WebDAV 鉴权失败（HTTP ${resp.code}），请检查账号与应用密码")
                    else -> {
                        // 某些 WebDAV 网关（如 Alist/部分 NAS）对已存在目录返回 409/400，再用 PROPFIND 二次确认
                        val check = propfind(cur, config, depth = "0")
                        if (check.code !in setOf(200, 207)) {
                            throw IOException("无法创建云端目录 $dir（HTTP ${resp.code}）")
                        }
                    }
                }
            }
        }
    }

    fun uploadFile(url: String, config: WebDavPrefs, file: File, contentType: String = "application/gzip") {
        val req = Request.Builder()
            .url(url)
            .header("Authorization", buildAuthHeader(config.username, config.password))
            .put(file.asRequestBody(contentType.toMediaType()))
            .build()
        client.newCall(req).execute().use { resp ->
            when (resp.code) {
                in 200..299 -> Unit
                401, 403 -> throw IOException("WebDAV 权限不足或密码错误（HTTP ${resp.code}）")
                507 -> throw IOException("云端网盘存储空间不足（HTTP 507）")
                else -> throw IOException("上传失败（HTTP ${resp.code} ${resp.message}）")
            }
        }
    }

    /** 下载指定文件到本地临时文件；返回 false 表示远端尚不存在该文件（404） */
    fun downloadToFile(url: String, config: WebDavPrefs, destFile: File): Boolean {
        val req = Request.Builder()
            .url(url)
            .header("Authorization", buildAuthHeader(config.username, config.password))
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (resp.code == 404) return false
            if (resp.code == 401 || resp.code == 403) {
                throw IOException("WebDAV 鉴权失败（HTTP ${resp.code}），请核对账号与应用专用密码")
            }
            if (!resp.isSuccessful) {
                throw IOException("拉取云端备份失败（HTTP ${resp.code} ${resp.message}）")
            }
            val body = resp.body ?: throw IOException("云端返回空响应体")
            val declaredLen = body.contentLength()
            if (declaredLen > MAX_DOWNLOAD_BYTES) {
                throw IOException("云端备份文件超出 150MB 安全限制")
            }
            val buf = ByteArray(16 * 1024)
            var total = 0L
            body.byteStream().use { input ->
                FileOutputStream(destFile).use { out ->
                    while (true) {
                        val read = input.read(buf)
                        if (read == -1) break
                        total += read
                        if (total > MAX_DOWNLOAD_BYTES) {
                            throw IOException("云端备份文件超出 150MB 安全限制")
                        }
                        out.write(buf, 0, read)
                    }
                    out.flush()
                }
            }
            return total > 0L
        }
    }

    fun deleteFile(url: String, config: WebDavPrefs): Boolean {
        val req = Request.Builder()
            .url(url)
            .header("Authorization", buildAuthHeader(config.username, config.password))
            .delete()
            .build()
        return runCatching {
            client.newCall(req).execute().use { resp -> resp.code in 200..299 || resp.code == 404 }
        }.getOrDefault(false)
    }
}
