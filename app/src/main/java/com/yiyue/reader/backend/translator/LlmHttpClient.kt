package com.yiyue.reader.backend.translator

import com.yiyue.reader.backend.db.AppJson
import com.yiyue.reader.backend.db.asJsonArrayOrNull
import com.yiyue.reader.backend.db.asJsonObjectOrNull
import com.yiyue.reader.backend.db.asStringOrNull
import com.yiyue.reader.backend.db.optIntVal
import com.yiyue.reader.backend.db.optStr
import com.yiyue.reader.backend.net.SharedHttpClient
import com.yiyue.reader.domain.model.ApiConfig
import com.yiyue.reader.domain.model.ConnectionTestResult
import com.yiyue.reader.domain.model.TranslationPrefs
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

@Serializable
private data class ChatMessagePayload(
    val role: String,
    val content: String,
)

@Serializable
private data class ChatCompletionRequest(
    val model: String,
    val temperature: Double,
    val stream: Boolean,
    @SerialName("max_tokens")
    val maxTokens: Int? = null,
    val messages: List<ChatMessagePayload>,
)

@Serializable
private data class ChatUsageDto(
    @SerialName("prompt_tokens")
    val promptTokens: Long = 0L,
    @SerialName("completion_tokens")
    val completionTokens: Long = 0L,
)

@Serializable
private data class ChatMessageContentDto(
    val content: JsonElement? = null,
    @SerialName("reasoning_content")
    val reasoningContent: JsonElement? = null,
)

@Serializable
private data class ChatChoiceDto(
    val message: ChatMessageContentDto? = null,
    val delta: ChatMessageContentDto? = null,
    val text: String? = null,
    @SerialName("finish_reason")
    val finishReason: String? = null,
)

@Serializable
private data class ChatCompletionEnvelope(
    val choices: List<ChatChoiceDto>? = null,
    val usage: ChatUsageDto? = null,
    val error: JsonElement? = null,
)

@Serializable
private data class ModelsListEnvelope(
    val data: List<JsonElement>? = null,
    val models: List<JsonElement>? = null,
)

class LlmRefusalException(message: String) : Exception(message)
class LlmFatalException(message: String) : Exception(message)
class LlmTransientException(message: String, cause: Throwable? = null) : Exception(message, cause)

data class LlmCompletionResult(
    val text: String,
    val cutOff: Boolean,
    val inputTokens: Long,
    val outputTokens: Long,
    val costCny: Double,
)

/**
 * 兼容 OpenAI 格式的 HTTP + SSE 流式大模型客户端。
 * 支持：模型列表拉取、连通性测速、流式实时接收、不兼容代理自动降级非流式、敏感词拒翻识别、Token 与预估花费核算。
 */
class LlmHttpClient {

    private val client = SharedHttpClient.derived {
        connectTimeout(20, TimeUnit.SECONDS)
        writeTimeout(30, TimeUnit.SECONDS)
        readTimeout(95, TimeUnit.SECONDS)
    }

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val refusalMsgRegex = Regex(
        """content[_\s-]?filter|content[_\s-]?policy|safety|moderation|sensitive|prohibit|inappropriate|blocked|violat|nsfw|sexual|harm|违规|敏感|安全策略|无法翻译|不能提供""",
        RegexOption.IGNORE_CASE,
    )

    private val refusalReplyRegex = Regex(
        """^(?:I(?:'m| am)?\s+(?:sorry|unable)|As an AI|I cannot|I can't|抱歉[，,]?\s*我(?:无法|不能)|对不起[，,]?\s*我(?:无法|不能)|该内容(?:涉及|包含|违反))""",
        RegexOption.IGNORE_CASE,
    )

    private val leadingMarkerRegex = Regex("""^\s*(?:\[\[P\d+\]\]\s*)+""", RegexOption.IGNORE_CASE)
    private val closedThinkRegex = Regex("""<think>[\s\S]*?</think>""", RegexOption.IGNORE_CASE)
    private val openThinkRegex = Regex("""<think>[\s\S]*$""", RegexOption.IGNORE_CASE)

    internal fun isRefusalReply(userPrompt: String, text: String): Boolean {
        if (userPrompt.length <= 80 || text.length >= 260) return false
        val stripped = text.replace(leadingMarkerRegex, "").trim()
        return stripped.isNotEmpty() && refusalReplyRegex.containsMatchIn(stripped)
    }

    fun chatEndpoint(baseUrl: String): String {
        val clean = SharedHttpClient.normalizeSensitiveEndpointUrl(baseUrl).trimEnd('/')
        require(clean.startsWith("http://") || clean.startsWith("https://")) { "请填写有效的 HTTP(S) API Base URL" }
        return if (clean.endsWith("/chat/completions", ignoreCase = true)) clean else "$clean/chat/completions"
    }

    fun modelsEndpoint(baseUrl: String): String {
        val clean = SharedHttpClient.normalizeSensitiveEndpointUrl(baseUrl)
            .trimEnd('/')
            .replace(Regex("""/chat/completions$""", RegexOption.IGNORE_CASE), "")
        require(clean.startsWith("http://") || clean.startsWith("https://")) { "请填写有效的 HTTP(S) API Base URL" }
        return "$clean/models"
    }

    suspend fun fetchModels(config: ApiConfig): List<String> = withContext(Dispatchers.IO) {
        if (config.apiKey.isBlank()) throw IllegalStateException("请先填写 API Key")
        val req = Request.Builder()
            .url(modelsEndpoint(config.baseUrl))
            .header("Authorization", "Bearer ${config.apiKey.trim()}")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException(parseErrorMessage(body, resp.code))
            }
            val envelope = AppJson.lenient.decodeFromString<ModelsListEnvelope>(body)
            val items = envelope.data ?: envelope.models ?: emptyList()
            val out = linkedSetOf<String>()
            for (item in items) {
                val id = when (item) {
                    is JsonPrimitive -> item.asStringOrNull().orEmpty()
                    is JsonObject -> item.optStr("id").ifBlank { item.optStr("name") }
                    else -> ""
                }.trim().removePrefix("models/")
                if (id.isNotEmpty()) out.add(id)
            }
            out.sorted()
        }
    }

    suspend fun testConnection(config: ApiConfig): ConnectionTestResult = withContext(Dispatchers.IO) {
        if (config.apiKey.isBlank()) return@withContext ConnectionTestResult(false, 0L, "请先填写 API Key")
        if (config.model.isBlank()) return@withContext ConnectionTestResult(false, 0L, "请填写模型名称")
        val started = System.currentTimeMillis()
        runCatching {
            val res = executeNonStreaming(
                config = config,
                systemPrompt = "只回复 OK。",
                userPrompt = "OK",
                temperature = 0.0,
                maxTokens = 16,
            )
            val elapsed = System.currentTimeMillis() - started
            ConnectionTestResult(true, elapsed, "连通正常 · ${elapsed}ms · 回复「${res.text.take(24)}」")
        }.getOrElse { err ->
            val elapsed = System.currentTimeMillis() - started
            ConnectionTestResult(false, elapsed, "测试失败：${err.message ?: "连接异常"}")
        }
    }

    suspend fun completeJson(
        config: ApiConfig,
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int? = null,
    ): String {
        return executeNonStreaming(
            config = config,
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            temperature = 0.15,
            maxTokens = maxTokens,
        ).text
    }

    private fun clientForReadTimeout(readTimeoutSec: Int?): OkHttpClient {
        if (readTimeoutSec == null) return client
        return SharedHttpClient.derived {
            connectTimeout(15, TimeUnit.SECONDS)
            writeTimeout(25, TimeUnit.SECONDS)
            readTimeout(readTimeoutSec.coerceIn(10, 120).toLong(), TimeUnit.SECONDS)
        }
    }

    internal fun isTimeoutError(err: Throwable?): Boolean {
        var cur: Throwable? = err
        var depth = 0
        while (cur != null && depth < 6) {
            if (cur is SocketTimeoutException || cur is InterruptedIOException) return true
            val msg = cur.message.orEmpty().lowercase()
            if ("timeout" in msg || "timed out" in msg || "超时" in msg) return true
            cur = cur.cause
            depth++
        }
        return false
    }

    /**
     * 带「主力快速重试 + 超时直切备用兜底 + 可选流式进度回调」的 JSON/结构化调用：
     * 1. 支持按任务自定义读超时（如扫描/预读使用更紧凑的超时避免长时间干等）；
     * 2. 超时不再在同接口上盲目重复等待第二个完整超时周期，若已配置备用接口直接切换；
     * 3. 启用流式时实时上报思考与已接收字数，遇到不支持 SSE 的代理自动降级非流式。
     */
    suspend fun completeJsonWithFailover(
        prefs: TranslationPrefs,
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int? = null,
        readTimeoutSec: Int? = null,
        preferStreaming: Boolean = false,
        onStatus: ((String) -> Unit)? = null,
    ): String {
        val candidates = buildList {
            if (prefs.primary.hasKey && prefs.primary.model.isNotBlank()) add(prefs.primary)
            if (prefs.backupEnabled && prefs.backup.hasKey && prefs.backup.model.isNotBlank()) add(prefs.backup)
        }
        if (candidates.isEmpty()) {
            throw LlmFatalException("请先在「任务与设置」中填写并保存主力接口 API Key")
        }

        val effectiveClient = clientForReadTimeout(readTimeoutSec)
        val useStream = preferStreaming && prefs.stream
        var lastErr: Exception? = null
        for ((cfgIdx, cfg) in candidates.withIndex()) {
            val hasNextCandidate = cfgIdx + 1 < candidates.size
            val maxTries = if (cfgIdx == 0) 2 else 1
            for (attempt in 0 until maxTries) {
                try {
                    if (attempt == 0) {
                        val slotLabel = if (cfgIdx == 0) "主力接口" else "备用接口"
                        onStatus?.invoke("正在连接$slotLabel（${cfg.model.trim()}）…")
                    }
                    return if (useStream) {
                        var lastStatusAt = 0L
                        try {
                            executeStreaming(
                                config = cfg,
                                systemPrompt = systemPrompt,
                                userPrompt = userPrompt,
                                temperature = 0.15,
                                httpClient = effectiveClient,
                                onThinking = {
                                    val now = System.currentTimeMillis()
                                    if (now - lastStatusAt >= 500L) {
                                        lastStatusAt = now
                                        onStatus?.invoke("AI 正在思考分析…")
                                    }
                                },
                                onPreview = { preview ->
                                    val now = System.currentTimeMillis()
                                    if (now - lastStatusAt >= 300L) {
                                        lastStatusAt = now
                                        onStatus?.invoke("AI 正在生成结果（已接收 ${preview.length} 字）…")
                                    }
                                },
                            ).text
                        } catch (_: FallbackToNonStreamException) {
                            executeNonStreaming(
                                config = cfg,
                                systemPrompt = systemPrompt,
                                userPrompt = userPrompt,
                                temperature = 0.15,
                                maxTokens = maxTokens,
                                httpClient = effectiveClient,
                            ).text
                        }
                    } else {
                        executeNonStreaming(
                            config = cfg,
                            systemPrompt = systemPrompt,
                            userPrompt = userPrompt,
                            temperature = 0.15,
                            maxTokens = maxTokens,
                            httpClient = effectiveClient,
                        ).text
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (fatal: LlmFatalException) {
                    lastErr = fatal
                    if (hasNextCandidate) onStatus?.invoke("主力接口不可用，正在切换备用接口…")
                    break
                } catch (refusal: LlmRefusalException) {
                    lastErr = refusal
                    if (hasNextCandidate) onStatus?.invoke("触发内容过滤，正在切换备用接口…")
                    break
                } catch (transient: Exception) {
                    lastErr = transient
                    if (isTimeoutError(transient)) {
                        if (hasNextCandidate) {
                            onStatus?.invoke("主力接口响应超时，正在切换备用接口…")
                        }
                        break
                    }
                    if (attempt + 1 < maxTries) {
                        onStatus?.invoke("接口短暂波动，正在快速重试…")
                        delay(500L)
                    } else if (hasNextCandidate) {
                        onStatus?.invoke("主力接口重试未成功，正在切换备用接口…")
                    }
                }
            }
        }
        throw lastErr ?: LlmTransientException("AI 接口未返回有效内容，请稍后重试")
    }

    suspend fun translateText(
        config: ApiConfig,
        systemPrompt: String,
        userPrompt: String,
        stream: Boolean,
        onPreview: suspend (String) -> Unit,
    ): LlmCompletionResult {
        if (config.apiKey.isBlank()) throw LlmFatalException("请先在设置中填写 API Key")
        if (config.model.isBlank()) throw LlmFatalException("请先填写模型名称")

        return if (stream) {
            try {
                executeStreaming(config, systemPrompt, userPrompt, onPreview)
            } catch (fallback: FallbackToNonStreamException) {
                executeNonStreaming(config, systemPrompt, userPrompt, temperature = 0.3, maxTokens = null)
            }
        } else {
            executeNonStreaming(config, systemPrompt, userPrompt, temperature = 0.3, maxTokens = null)
        }
    }

    private class FallbackToNonStreamException : Exception()

    private suspend fun executeNonStreaming(
        config: ApiConfig,
        systemPrompt: String,
        userPrompt: String,
        temperature: Double,
        maxTokens: Int?,
        httpClient: OkHttpClient = client,
    ): LlmCompletionResult = withContext(Dispatchers.IO) {
        val payload = AppJson.lenient.encodeToString(
            ChatCompletionRequest(
                model = config.model.trim(),
                temperature = temperature,
                stream = false,
                maxTokens = maxTokens,
                messages = listOf(
                    ChatMessagePayload(role = "system", content = systemPrompt),
                    ChatMessagePayload(role = "user", content = userPrompt),
                ),
            ),
        )
        val req = Request.Builder()
            .url(chatEndpoint(config.baseUrl))
            .header("Authorization", "Bearer ${config.apiKey.trim()}")
            .header("Content-Type", "application/json")
            .post(payload.toRequestBody(jsonMediaType))
            .build()

        httpClient.newCall(req).awaitExecute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw classifyHttpError(resp.code, parseErrorMessage(raw, resp.code))
            }
            val data = runCatching { AppJson.lenient.decodeFromString<ChatCompletionEnvelope>(raw) }.getOrElse {
                throw LlmTransientException("解析接口返回 JSON 失败")
            }
            extractEnvelopeError(data.error)?.let { (errMsg, _) ->
                throw classifyHttpError(resp.code, errMsg)
            }
            val choice = data.choices?.firstOrNull()
                ?: throw LlmTransientException("接口未返回 choices")
            val finishReason = choice.finishReason.orEmpty()
            val contentText = extractMessageText(choice.message?.content).trim()
            // 兼容部分网关把结果放在 text 字段，并自动剥离推理模型的 <think>...</think> 思考过程
            val rawText = contentText.ifBlank { choice.text.orEmpty().trim() }
            val text = stripThinkingTags(rawText)

            if (finishReason in setOf("content_filter", "safety", "PROHIBITED_CONTENT")) {
                throw LlmRefusalException("接口触发内容审查过滤 ($finishReason)")
            }
            if (text.isBlank()) {
                if (finishReason == "length") {
                    throw LlmTransientException("模型思考长度超限导致输出为空，正在自动重试")
                }
                throw LlmRefusalException("接口返回空内容，可能是该模型触发内容过滤或临时繁忙")
            }
            if (isRefusalReply(userPrompt, text)) {
                throw LlmRefusalException("模型拒绝翻译：$text")
            }

            val usage = data.usage
            val inTok = usage?.promptTokens?.takeIf { it > 0 }
                ?: ((systemPrompt.length + userPrompt.length) / 3L + 12L)
            val outTok = usage?.completionTokens?.takeIf { it > 0 }
                ?: (text.length / 2L + 10L)

            LlmCompletionResult(
                text = text,
                cutOff = finishReason.isNotEmpty() && finishReason != "stop",
                inputTokens = inTok,
                outputTokens = outTok,
                costCny = estimateCostCny(config.model, inTok, outTok),
            )
        }
    }

    private suspend fun executeStreaming(
        config: ApiConfig,
        systemPrompt: String,
        userPrompt: String,
        onPreview: suspend (String) -> Unit,
        temperature: Double = 0.3,
        httpClient: OkHttpClient = client,
        onThinking: (suspend () -> Unit)? = null,
    ): LlmCompletionResult {
        val payload = AppJson.lenient.encodeToString(
            ChatCompletionRequest(
                model = config.model.trim(),
                temperature = temperature,
                stream = true,
                messages = listOf(
                    ChatMessagePayload(role = "system", content = systemPrompt),
                    ChatMessagePayload(role = "user", content = userPrompt),
                ),
            ),
        )
        val req = Request.Builder()
            .url(chatEndpoint(config.baseUrl))
            .header("Authorization", "Bearer ${config.apiKey.trim()}")
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .post(payload.toRequestBody(jsonMediaType))
            .build()

        val call = httpClient.newCall(req)
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        return try {
            call.awaitExecute().use { resp ->
                if (!resp.isSuccessful) {
                    val errBody = runCatching { resp.body?.string().orEmpty() }.getOrDefault("")
                    if (resp.code in setOf(400, 405, 406, 415, 422, 501) && errBody.isBlank()) {
                        throw FallbackToNonStreamException()
                    }
                    throw classifyHttpError(resp.code, parseErrorMessage(errBody, resp.code))
                }

                val contentType = resp.header("Content-Type").orEmpty()
                val body = resp.body ?: throw FallbackToNonStreamException()

                if (contentType.contains("application/json", ignoreCase = true)) {
                    // 个别中转站即便 stream=true 也直接返回 JSON
                    val raw = withContext(Dispatchers.IO) { body.string() }
                    val data = runCatching { AppJson.lenient.decodeFromString<ChatCompletionEnvelope>(raw) }
                        .getOrNull() ?: throw FallbackToNonStreamException()
                    extractEnvelopeError(data.error)?.let { (errMsg, errObjCode) ->
                        val errCode = errObjCode?.takeIf { it >= 400 }
                            ?: if (resp.code in 200..299) 400 else resp.code
                        throw classifyHttpError(errCode, errMsg)
                    }
                    val choice = data.choices?.firstOrNull() ?: throw FallbackToNonStreamException()
                    val contentText = extractMessageText(choice.message?.content).trim()
                    val rawText = contentText.ifBlank { choice.text.orEmpty().trim() }
                    val text = stripThinkingTags(rawText)
                    val reason = choice.finishReason.orEmpty()
                    if (reason in setOf("content_filter", "safety", "PROHIBITED_CONTENT")) {
                        throw LlmRefusalException("触发内容审查过滤 ($reason)")
                    }
                    if (text.isBlank()) throw LlmRefusalException("空回复")
                    if (isRefusalReply(userPrompt, text)) {
                        throw LlmRefusalException("模型拒绝翻译：$text")
                    }
                    onPreview(text)
                    val usage = data.usage
                    val inTok = usage?.promptTokens?.takeIf { it > 0 }
                        ?: ((systemPrompt.length + userPrompt.length) / 3L + 12L)
                    val outTok = usage?.completionTokens?.takeIf { it > 0 }
                        ?: (text.length / 2L + 10L)
                    return@use LlmCompletionResult(
                        text = text,
                        cutOff = reason.isNotEmpty() && reason != "stop",
                        inputTokens = inTok,
                        outputTokens = outTok,
                        costCny = estimateCostCny(config.model, inTok, outTok),
                    )
                }

                val sb = StringBuilder()
                var finishReason = ""
                var sawDone = false
                var sawEvent = false
                var lastEmitAt = 0L
                var streamPromptTokens = 0L
                var streamCompletionTokens = 0L

                withContext(Dispatchers.IO) {
                    val source = body.source()
                    while (!source.exhausted()) {
                        currentCoroutineContext().ensureActive()
                        val line = source.readUtf8Line() ?: break
                        val trimmed = line.trim()
                        if (trimmed.isEmpty() || trimmed.startsWith(":")) continue
                        if (trimmed.startsWith("{") && !sawEvent) {
                            // 某些接口不带 data: 直接返回 JSON 错误或结果
                            throw FallbackToNonStreamException()
                        }
                        if (!trimmed.startsWith("data:")) continue
                        val dataStr = trimmed.removePrefix("data:").trim()
                        if (dataStr == "[DONE]") {
                            sawDone = true
                            break
                        }
                        val ev = runCatching { AppJson.lenient.decodeFromString<ChatCompletionEnvelope>(dataStr) }
                            .getOrNull() ?: continue
                        sawEvent = true
                        extractEnvelopeError(ev.error)?.let { (msg, _) ->
                            throw classifyHttpError(400, msg)
                        }
                        ev.usage?.let { u ->
                            if (u.promptTokens > 0L) streamPromptTokens = u.promptTokens
                            if (u.completionTokens > 0L) streamCompletionTokens = u.completionTokens
                        }
                        val choice = ev.choices?.firstOrNull() ?: continue
                        val delta = choice.delta
                        val piece = extractMessageText(delta?.content)
                        if (piece.isNotEmpty()) {
                            sb.append(piece)
                            val now = System.currentTimeMillis()
                            if (now - lastEmitAt >= 90L) {
                                val cleanedPreview = stripThinkingTags(sb.toString())
                                if (cleanedPreview.isNotEmpty()) {
                                    lastEmitAt = now
                                    onPreview(cleanedPreview)
                                } else if (onThinking != null) {
                                    onThinking()
                                }
                            }
                        } else if (onThinking != null) {
                            val reasoning = extractMessageText(delta?.reasoningContent)
                            if (reasoning.isNotEmpty()) onThinking()
                        }
                        val reason = choice.finishReason.orEmpty()
                        if (reason.isNotEmpty() && reason != "null") finishReason = reason
                    }
                }

                if (!sawEvent && sb.isEmpty()) throw FallbackToNonStreamException()

                val resultText = stripThinkingTags(sb.toString())
                if (finishReason in setOf("content_filter", "safety", "PROHIBITED_CONTENT")) {
                    throw LlmRefusalException("触发内容审查过滤 ($finishReason)")
                }
                if (resultText.isEmpty()) {
                    if (finishReason == "length") {
                        throw LlmTransientException("模型思考长度超限导致输出为空，正在自动重试")
                    }
                    throw LlmRefusalException("流式返回空译文")
                }
                if (isRefusalReply(userPrompt, resultText)) {
                    throw LlmRefusalException("模型拒绝翻译：$resultText")
                }

                onPreview(resultText)
                val cutOff = if (finishReason.isNotEmpty()) finishReason != "stop" else !sawDone
                val inTok = streamPromptTokens.takeIf { it > 0L } ?: ((systemPrompt.length + userPrompt.length) / 3L + 12L)
                val outTok = streamCompletionTokens.takeIf { it > 0L } ?: (resultText.length / 2L + 10L)
                LlmCompletionResult(
                    text = resultText,
                    cutOff = cutOff,
                    inputTokens = inTok,
                    outputTokens = outTok,
                    costCny = estimateCostCny(config.model, inTok, outTok),
                )
            }
        } catch (ce: CancellationException) {
            call.cancel()
            throw ce
        } finally {
            cancelHandle?.dispose()
        }
    }

    private suspend fun Call.awaitExecute(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(LlmTransientException("网络错误：${e.message}", e))
                }

                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) cont.resume(response) else response.close()
                }
            },
        )
    }

    /** 自动剥离 DeepSeek-R1 / Qwen3 / 推理模型可能内嵌在 content 中的 <think>...</think> 思考独白 */
    internal fun stripThinkingTags(raw: String): String {
        var s = raw.replace(closedThinkRegex, "")
        if (s.contains("<think>", ignoreCase = true)) {
            s = s.replace(openThinkRegex, "")
        }
        return s.trim()
    }

    private fun extractEnvelopeError(errorEl: JsonElement?): Pair<String, Int?>? {
        if (errorEl == null || errorEl is JsonNull) return null
        val obj = errorEl.asJsonObjectOrNull()
        if (obj != null) {
            val msg = obj.optStr("message").takeIf { it.isNotBlank() } ?: "接口返回错误"
            val code = obj.optIntVal("code", 0).takeIf { it > 0 }
            return msg to code
        }
        val str = errorEl.asStringOrNull()?.takeIf { it.isNotBlank() } ?: "接口返回错误"
        return str to null
    }

    private fun extractMessageText(raw: JsonElement?): String = when (raw) {
        is JsonPrimitive -> raw.asStringOrNull().orEmpty()
        is JsonArray -> buildString {
            for (part in raw) {
                val obj = part.asJsonObjectOrNull() ?: continue
                if (obj.optStr("type") == "text") append(obj.optStr("text"))
            }
        }
        else -> ""
    }

    private fun parseErrorMessage(raw: String, code: Int): String {
        val parsed = runCatching {
            val env = AppJson.lenient.decodeFromString<ChatCompletionEnvelope>(raw)
            extractEnvelopeError(env.error)?.first
        }.getOrNull()
        return parsed?.takeIf { it.isNotBlank() } ?: "HTTP $code"
    }

    internal fun classifyHttpError(code: Int, message: String): Exception {
        if (code in setOf(400, 422, 451) && refusalMsgRegex.containsMatchIn(message)) {
            return LlmRefusalException("接口内容拦截：$message")
        }
        if (code in setOf(401, 402, 403, 404)) {
            return LlmFatalException("鉴权或模型配置错误：$message")
        }
        if (code in setOf(408, 429) || code >= 500) {
            return LlmTransientException("接口暂时不可用 ($code)：$message")
        }
        return LlmTransientException(message)
    }

    /** 估算每次调用的人民币成本（按主流模型公开单价粗略估算） */
    private fun estimateCostCny(model: String, inputTokens: Long, outputTokens: Long): Double {
        val m = model.lowercase()
        val (inPerMillion, outPerMillion) = when {
            "deepseek" in m -> 2.0 to 8.0
            "flash" in m || "mini" in m || "glm-4-flash" in m -> 1.0 to 4.0
            "gpt-4o" in m -> 18.0 to 72.0
            "claude" in m || "pro" in m -> 21.0 to 105.0
            else -> 3.0 to 9.0
        }
        return (inputTokens * inPerMillion + outputTokens * outPerMillion) / 1_000_000.0
    }
}
