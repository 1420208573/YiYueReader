package com.yiyue.reader.backend.net

import android.content.Context
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient

/**
 * 全局共享的 OkHttp 连接池与调度器，供图片加载、大模型接口、网页抓取等模块派生复用，
 * 避免各模块各自新建线程池与连接池造成资源浪费。
 */
object SharedHttpClient {

    val baseClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
            .build()
    }

    fun derived(configure: OkHttpClient.Builder.() -> Unit): OkHttpClient =
        baseClient.newBuilder().apply(configure).build()

    private val SECOND_LEVEL_PUBLIC_SUFFIXES = setOf(
        "co.jp", "ne.jp", "or.jp", "ac.jp", "go.jp", "ed.jp", "gr.jp", "lg.jp",
        "com.cn", "net.cn", "org.cn", "gov.cn", "edu.cn",
        "co.uk", "org.uk", "ac.uk", "gov.uk", "me.uk", "net.uk",
        "com.tw", "org.tw", "net.tw", "edu.tw", "gov.tw",
        "com.hk", "org.hk", "net.hk", "edu.hk", "gov.hk",
        "com.au", "net.au", "org.au",
        "com.sg", "com.my", "com.br", "co.kr", "co.nz", "co.in",
    )

    private val HTTPS_ONLY_SENSITIVE_DOMAINS = setOf(
        "openai.com",
        "deepseek.com",
        "anthropic.com",
        "generativelanguage.googleapis.com",
        "openrouter.ai",
        "groq.com",
        "x.ai",
        "moonshot.cn",
        "dashscope.aliyuncs.com",
        "volces.com",
        "siliconflow.cn",
        "bigmodel.cn",
        "mistral.ai",
        "together.xyz",
        "fireworks.ai",
        "jianguoyun.com",
        "koofr.net",
        "infinicloud.com",
    )

    /**
     * 判断 URL 主机是否为本机回环或局域网私有地址（Ollama / LM Studio / 家庭 NAS / Tailscale 等）。
     * 纯 JVM 实现，不触发任何 DNS 解析。
     */
    fun isPrivateOrLocalNetworkUrl(rawUrl: String): Boolean {
        val host = extractHost(rawUrl) ?: return false
        if (host == "localhost" || host == "::1" || host == "0:0:0:0:0:0:0:1") return true
        if (host.endsWith(".local") || host.endsWith(".lan") || host.endsWith(".home") || host.endsWith(".internal")) {
            return true
        }
        if (':' in host) {
            val lower = host.lowercase(Locale.ROOT)
            return lower.startsWith("fc") || lower.startsWith("fd") || lower.startsWith("fe80:")
        }
        val parts = host.split('.')
        if (parts.size != 4) return false
        val octets = parts.map { p -> p.toIntOrNull()?.takeIf { it in 0..255 } ?: return false }
        val a = octets[0]
        val b = octets[1]
        return when {
            a == 127 -> true // 127.0.0.0/8 loopback
            a == 10 -> true // 10.0.0.0/8 RFC1918
            a == 192 && b == 168 -> true // 192.168.0.0/16 RFC1918
            a == 172 && b in 16..31 -> true // 172.16.0.0/12 RFC1918
            a == 100 && b in 64..127 -> true // 100.64.0.0/10 CGNAT / Tailscale
            a == 169 && b == 254 -> true // 169.254.0.0/16 link-local
            else -> false
        }
    }

    /**
     * 针对携带 API Key / 账号密码的敏感接口 URL：
     * 若误填了 `http://` 指向已知公网 HTTPS 云端服务商，自动升级为 `https://` 防止明文传输凭证；
     * 局域网/本机私有地址（如 `http://192.168.1.10:11434/v1`）保持原样放行。
     */
    fun normalizeSensitiveEndpointUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true)) return trimmed
        if (isPrivateOrLocalNetworkUrl(trimmed)) return trimmed
        val host = extractHost(trimmed) ?: return trimmed
        val isKnownHttpsProvider = HTTPS_ONLY_SENSITIVE_DOMAINS.any { domain ->
            host == domain || host.endsWith(".$domain")
        }
        return if (isKnownHttpsProvider) {
            "https://" + trimmed.substring(7)
        } else {
            trimmed
        }
    }

    /**
     * 精准判定两个 URL 是否属于同一主域（eTLD+1）。
     * 纯 JVM 实现（不依赖 Android Uri），支持忽略大小写、IPv4/IPv6 精确匹配及常见二级公共后缀。
     */
    fun isSameRootDomain(urlA: String, urlB: String): Boolean {
        val hostA = extractHost(urlA) ?: return false
        val hostB = extractHost(urlB) ?: return false
        return extractRootDomain(hostA) == extractRootDomain(hostB)
    }

    private fun extractHost(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return null

        val uriHost = runCatching { URI(trimmed).host }.getOrNull()
        if (!uriHost.isNullOrBlank()) {
            return normalizeHost(uriHost)
        }

        // 回退纯字符串解析：兼容含未编码字符或下划线等 URI 严格解析失败的场景
        val schemeIdx = trimmed.indexOf("://")
        if (schemeIdx <= 0) return null
        val scheme = trimmed.substring(0, schemeIdx)
        if (!scheme.all { it.isLetterOrDigit() || it == '+' || it == '-' || it == '.' }) return null

        val afterScheme = trimmed.substring(schemeIdx + 3)
        val authorityEnd = afterScheme.indexOfAny(charArrayOf('/', '?', '#')).let {
            if (it == -1) afterScheme.length else it
        }
        var authority = afterScheme.substring(0, authorityEnd)
        val atIdx = authority.lastIndexOf('@')
        if (atIdx >= 0) authority = authority.substring(atIdx + 1)
        if (authority.isEmpty()) return null

        val host = if (authority.startsWith("[")) {
            val closeIdx = authority.indexOf(']')
            if (closeIdx <= 1) return null
            authority.substring(0, closeIdx + 1)
        } else {
            val colonIdx = authority.indexOf(':')
            if (colonIdx >= 0) authority.substring(0, colonIdx) else authority
        }
        return normalizeHost(host)
    }

    private fun normalizeHost(rawHost: String): String? {
        var host = rawHost.trim().lowercase(Locale.ROOT)
        if (host.startsWith("[") && host.endsWith("]") && host.length > 2) {
            host = host.substring(1, host.length - 1)
        }
        host = host.trimEnd('.')
        if (host.isEmpty() || host.any { it.isWhitespace() }) return null
        if (':' !in host && host.split('.').any { it.isEmpty() }) return null
        return host
    }

    /**
     * 提取主机名对应的主域（eTLD+1），纯 JVM 实现。
     * 支持大小写规范化、IPv4/IPv6 原样返回及常见二级公共后缀（如 co.jp / com.cn / co.uk）。
     */
    fun extractRootDomain(host: String): String {
        val clean = normalizeHost(host) ?: host.trim().lowercase(Locale.ROOT).trimEnd('.')
        if (clean.isEmpty() || isIpAddress(clean)) return clean
        val labels = clean.split('.').filter { it.isNotEmpty() }
        if (labels.size <= 2) return labels.joinToString(".")
        val lastTwo = "${labels[labels.size - 2]}.${labels[labels.size - 1]}"
        return if (lastTwo in SECOND_LEVEL_PUBLIC_SUFFIXES) {
            "${labels[labels.size - 3]}.$lastTwo"
        } else {
            lastTwo
        }
    }

    private fun isIpAddress(host: String): Boolean {
        if (':' in host) return true
        val parts = host.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            part.isNotEmpty() && part.length <= 3 && part.all { it in '0'..'9' } && part.toInt() in 0..255
        }
    }
}

/**
 * 脱敏本地崩溃日志记录器：
 * 链式捕获未处理异常并落盘到应用私有目录，保留最近 1 份当前日志 + 最多 2 份历史快照，单文件上限 64KB。
 */
object YiYueCrashLogger {

    private const val CRASH_DIR_NAME = "crash_logs"
    private const val LAST_CRASH_FILE_NAME = "last_crash.txt"
    private const val HISTORY_1_FILE_NAME = "crash_history_1.txt"
    private const val HISTORY_2_FILE_NAME = "crash_history_2.txt"
    private const val MAX_LOG_BYTES = 64 * 1024
    private const val REDACTED = "[REDACTED]"

    private val installed = AtomicBoolean(false)

    private val BEARER_REGEX = Regex("""\bBearer\s+[^\s"',;}\]]+""", RegexOption.IGNORE_CASE)
    private val SK_TOKEN_REGEX = Regex("""sk-[A-Za-z0-9_-]{8,}""")
    private val API_KEY_REGEX = Regex("""api[_-]?key["']?\s*[:=]\s*["']?[^\s"',}]+""", RegexOption.IGNORE_CASE)
    private val COOKIE_REGEX = Regex("""Cookie:\s*[^\r\n]+""", RegexOption.IGNORE_CASE)

    fun install(context: Context) {
        if (!installed.compareAndSet(false, true)) return
        val appCtx = context.applicationContext ?: context
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                runCatching { writeCrashLog(appCtx, thread, throwable) }
            } finally {
                previousHandler?.uncaughtException(thread, throwable)
            }
        }
    }

    fun sanitize(raw: String): String {
        return raw
            .replace(BEARER_REGEX, REDACTED)
            .replace(SK_TOKEN_REGEX, REDACTED)
            .replace(API_KEY_REGEX, REDACTED)
            .replace(COOKIE_REGEX, REDACTED)
    }

    /** 记录脱敏告警日志，避免关键路径静默吞掉异常 */
    fun logWarning(tag: String, message: String, throwable: Throwable? = null) {
        val safeMsg = sanitize(message)
        runCatching {
            if (throwable != null) {
                val safeErr = sanitize("${throwable::class.java.simpleName}: ${throwable.message.orEmpty()}")
                Log.w("YiYue:$tag", "$safeMsg ($safeErr)")
            } else {
                Log.w("YiYue:$tag", safeMsg)
            }
        }
    }

    fun readLastCrashLog(context: Context): String? {
        val appCtx = context.applicationContext ?: context
        val internalFile = File(File(appCtx.filesDir, CRASH_DIR_NAME), LAST_CRASH_FILE_NAME)
        readLogFileOrNull(internalFile)?.let { return it }
        val externalDir = runCatching { appCtx.getExternalFilesDir(null) }.getOrNull() ?: return null
        return readLogFileOrNull(File(File(externalDir, CRASH_DIR_NAME), LAST_CRASH_FILE_NAME))
    }

    fun clearCrashLogs(context: Context) {
        val appCtx = context.applicationContext ?: context
        clearCrashDir(File(appCtx.filesDir, CRASH_DIR_NAME))
        runCatching { appCtx.getExternalFilesDir(null) }.getOrNull()?.let { ext ->
            clearCrashDir(File(ext, CRASH_DIR_NAME))
        }
    }

    private fun readLogFileOrNull(file: File): String? {
        if (!file.exists() || !file.isFile) return null
        return runCatching {
            file.readText(Charsets.UTF_8).takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    private fun clearCrashDir(dir: File) {
        if (!dir.exists() || !dir.isDirectory) return
        runCatching {
            dir.listFiles()?.forEach { it.delete() }
        }
    }

    private fun writeCrashLog(context: Context, thread: Thread, throwable: Throwable) {
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US).format(Date())
        val stackTrace = StringWriter().use { sw ->
            PrintWriter(sw).use { pw ->
                throwable.printStackTrace(pw)
                pw.flush()
            }
            sw.toString()
        }
        val content = buildString {
            appendLine("Time: $timestamp")
            appendLine("Thread: ${thread.name} (id=${thread.id})")
            appendLine("Exception: ${throwable::class.java.name}")
            appendLine()
            append(stackTrace)
        }
        val payload = truncateUtf8(sanitize(content), MAX_LOG_BYTES)

        // 主存储：应用内部私有目录 filesDir/crash_logs/
        writePayloadToDir(File(context.filesDir, CRASH_DIR_NAME), payload)
        // 外部镜像：Android/data/<pkg>/files/crash_logs/，方便崩溃无法进应用时直接排查
        runCatching {
            context.getExternalFilesDir(null)?.let { ext ->
                writePayloadToDir(File(ext, CRASH_DIR_NAME), payload)
            }
        }
    }

    private fun writePayloadToDir(dir: File, payload: ByteArray) {
        if (!dir.exists()) {
            dir.mkdirs()
        }
        val lastFile = File(dir, LAST_CRASH_FILE_NAME)
        val history1 = File(dir, HISTORY_1_FILE_NAME)
        val history2 = File(dir, HISTORY_2_FILE_NAME)
        rotateSnapshots(lastFile, history1, history2)
        lastFile.writeBytes(payload)
    }

    private fun rotateSnapshots(lastFile: File, history1: File, history2: File) {
        if (!lastFile.exists() || !lastFile.isFile) return
        if (history2.exists()) {
            history2.delete()
        }
        if (history1.exists()) {
            moveFile(history1, history2)
        }
        moveFile(lastFile, history1)
    }

    private fun moveFile(src: File, dst: File) {
        if (dst.exists()) dst.delete()
        if (!src.renameTo(dst)) {
            runCatching {
                src.copyTo(dst, overwrite = true)
                src.delete()
            }
        }
    }

    private fun truncateUtf8(text: String, maxBytes: Int): ByteArray {
        val rawBytes = text.toByteArray(Charsets.UTF_8)
        if (rawBytes.size <= maxBytes) return rawBytes
        val suffix = "\n...[TRUNCATED]".toByteArray(Charsets.UTF_8)
        val limit = (maxBytes - suffix.size).coerceAtLeast(0)
        var end = limit
        while (end > 0 && (rawBytes[end].toInt() and 0xC0) == 0x80) {
            end--
        }
        return rawBytes.copyOf(end) + suffix
    }
}
