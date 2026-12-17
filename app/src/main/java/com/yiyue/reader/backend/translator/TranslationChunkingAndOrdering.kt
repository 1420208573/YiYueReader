package com.yiyue.reader.backend.translator

import com.yiyue.reader.domain.model.TranslationEvent
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class ParagraphUnit(
    val index: Int,
    val text: String,
)

/**
 * 翻译分块调度、标记解析与并发有序上屏协调器（纯 JVM 实现，便于高覆盖单元测试）。
 */
internal object TranslationChunkingAndParsing {

    private val markerRegex = Regex("""\[\[\s*p(\d+)\s*\]\]""", RegexOption.IGNORE_CASE)
    private val trailingPartialMarkerRegex = Regex("""\[{1,2}(?:p\d*\]?)?$""", RegexOption.IGNORE_CASE)

    /**
     * 视口优先分块：
     * - 始终先从 `startParagraph` 及之后的段落开始切分，并将首块收紧到 850 字 / 最多 4 段以保证首屏快出；
     * - 视口之前的未译段落作为尾随批次按正序补齐，避免打乱视口内的阅读呈现顺序。
     */
    fun buildViewportOrderedChunks(
        targets: List<ParagraphUnit>,
        chunkSize: Int,
        startParagraph: Int,
    ): List<List<ParagraphUnit>> {
        if (targets.isEmpty()) return emptyList()
        val sorted = targets.sortedBy { it.index }
        val effectiveStart = startParagraph.coerceAtLeast(0)
        val viewportTargets = sorted.filter { it.index >= effectiveStart }
        val priorTargets = sorted.filter { it.index < effectiveStart }
        return if (viewportTargets.isNotEmpty()) {
            buildChunks(viewportTargets, chunkSize, useFirstFastLane = true) +
                buildChunks(priorTargets, chunkSize, useFirstFastLane = false)
        } else {
            buildChunks(priorTargets, chunkSize, useFirstFastLane = true)
        }
    }

    fun buildChunks(
        targets: List<ParagraphUnit>,
        chunkSize: Int,
        useFirstFastLane: Boolean = true,
    ): List<List<ParagraphUnit>> {
        if (targets.isEmpty()) return emptyList()
        val normalMax = chunkSize.coerceIn(500, 6000)
        val firstMax = minOf(normalMax, 850)
        val chunks = mutableListOf<List<ParagraphUnit>>()
        var current = mutableListOf<ParagraphUnit>()
        var currentLen = 0

        for (u in targets) {
            val isFirstFastLane = useFirstFastLane && chunks.isEmpty()
            val targetMax = if (isFirstFastLane) firstMax else normalMax
            val hitFirstCap = isFirstFastLane && current.size >= 4
            if (current.isNotEmpty() && (currentLen + u.text.length > targetMax || hitFirstCap)) {
                chunks.add(current)
                current = mutableListOf()
                currentLen = 0
            }
            current.add(u)
            currentLen += u.text.length
        }
        if (current.isNotEmpty()) chunks.add(current)
        return chunks
    }

    /**
     * 解析 `[[P1]]`、`[[P2]]` 编号分块译文：
     * - 若模型漏打首个 `[[P1]]` 而直接输出第 1 段再接 `[[P2]]`，自动挽回前置第 1 段；
     * - 若模型重复输出同一编号（如空回显 `[[P2]]\n[[P2]] 译文`），保留非空/更完整的译文而非清空丢段；
     * - 若输出被截断（`cutOff = true` 且非流式预览），丢弃末段不完整译文以触发重试/补译。
     */
    fun parseTranslatedParts(
        text: String,
        count: Int,
        cutOff: Boolean,
        preview: Boolean,
    ): List<String> {
        if (count <= 0) return emptyList()
        val parts = MutableList(count) { "" }
        val markers = markerRegex.findAll(text).toList()

        if (markers.isEmpty()) {
            if (count == 1 && (!cutOff || preview)) {
                parts[0] = text.trim()
            }
            return parts
        }

        // 若模型遗漏 [[P1]] 标记、直接输出第一段随后出现 [[P2]]，自动恢复第一段避免漏段
        val firstMarkerIdx = markers.first().groupValues[1].toIntOrNull()?.minus(1)
        if (firstMarkerIdx == 1 && count >= 2) {
            val leading = text.substring(0, markers.first().range.first).trim()
            if (leading.isNotEmpty()) {
                parts[0] = leading
            }
        }

        markers.forEachIndexed { i, match ->
            val idx = match.groupValues[1].toIntOrNull()?.minus(1) ?: return@forEachIndexed
            if (idx !in 0 until count) return@forEachIndexed
            val next = markers.getOrNull(i + 1)
            if (cutOff && !preview && next == null) return@forEachIndexed
            val endPos = next?.range?.first ?: text.length
            var seg = text.substring(match.range.last + 1, endPos)
            if (preview && next == null) {
                seg = seg.replace(trailingPartialMarkerRegex, "")
            }
            val cleaned = seg.trim()
            if (cleaned.isNotEmpty()) {
                val existing = parts[idx]
                if (existing.isEmpty() || cleaned.length > existing.length) {
                    parts[idx] = cleaned
                }
            }
        }
        return parts
    }
}

/**
 * 并发分块有序发布协调器：
 * - 允许多个分块通过 Semaphore 并发请求模型并在返回后立即写入本地数据库，不牺牲吞吐与断点续翻；
 * - 对界面层按分块槽位顺序（slot 0 -> 1 -> 2 ...）释放实时预览与段落完成事件，杜绝后块先出、跳段闪烁；
 * - 任一槽位无论成功还是失败都会调用 [markSlotFinished]，自动推进队头指针并顺次冲刷已就绪的后续分块，永不死锁。
 */
internal class OrderedChunkDispatcher(
    private val totalSlots: Int,
    private val onPreview: suspend (paragraphIndex: Int, text: String) -> Unit,
    private val onParagraphDone: suspend (TranslationEvent.ParagraphDone) -> Unit,
) {
    private val emitMutex = Mutex()
    private val stateLock = Any()
    private var nextReleaseSlot = 0
    private val finishedSlots = HashSet<Int>()
    private val bufferedDone = HashMap<Int, LinkedHashMap<Int, TranslationEvent.ParagraphDone>>()
    private val bufferedPreview = HashMap<Int, LinkedHashMap<Int, String>>()
    private val emittedDoneIndices = HashSet<Int>()
    private val emittedSlotDoneIndices = HashMap<Int, MutableSet<Int>>()

    suspend fun publishPreview(slot: Int, paragraphIndex: Int, text: String) {
        if (text.isEmpty()) return
        emitMutex.withLock {
            val shouldEmitNow = synchronized(stateLock) {
                if (paragraphIndex in emittedDoneIndices || slot < nextReleaseSlot) {
                    false
                } else if (slot == nextReleaseSlot) {
                    true
                } else {
                    bufferedPreview.getOrPut(slot) { LinkedHashMap() }[paragraphIndex] = text
                    false
                }
            }
            if (shouldEmitNow) {
                onPreview(paragraphIndex, text)
            }
        }
    }

    suspend fun publishParagraphDone(slot: Int, event: TranslationEvent.ParagraphDone) {
        emitMutex.withLock {
            val shouldEmitNow = synchronized(stateLock) {
                bufferedPreview[slot]?.remove(event.paragraphIndex)
                if (slot <= nextReleaseSlot) {
                    val slotEmitted = emittedSlotDoneIndices.getOrPut(slot) { HashSet() }
                    emittedDoneIndices.add(event.paragraphIndex)
                    slotEmitted.add(event.paragraphIndex)
                    true
                } else {
                    bufferedDone.getOrPut(slot) { LinkedHashMap() }[event.paragraphIndex] = event
                    false
                }
            }
            if (shouldEmitNow) {
                onParagraphDone(event)
            }
        }
    }

    suspend fun markSlotFinished(slot: Int) {
        emitMutex.withLock {
            val doneToEmit = ArrayList<TranslationEvent.ParagraphDone>()
            val previewsToEmit = ArrayList<Pair<Int, String>>()

            synchronized(stateLock) {
                finishedSlots.add(slot)
                while (nextReleaseSlot < totalSlots && nextReleaseSlot in finishedSlots) {
                    val readyDone = bufferedDone.remove(nextReleaseSlot)
                    val alreadyEmitted = emittedSlotDoneIndices.remove(nextReleaseSlot).orEmpty()
                    if (readyDone != null) {
                        readyDone.values
                            .sortedBy { it.paragraphIndex }
                            .forEach { ev ->
                                if (ev.paragraphIndex !in alreadyEmitted) {
                                    emittedDoneIndices.add(ev.paragraphIndex)
                                    doneToEmit.add(ev)
                                }
                            }
                    }
                    bufferedPreview.remove(nextReleaseSlot)
                    nextReleaseSlot++
                }

                // 队头推进到新的在途分块时，先把该分块已经缓冲的完成段与最新预览顺次刷出
                if (nextReleaseSlot < totalSlots) {
                    val headDone = bufferedDone.remove(nextReleaseSlot)
                    if (headDone != null) {
                        val headEmitted = emittedSlotDoneIndices.getOrPut(nextReleaseSlot) { HashSet() }
                        headDone.values
                            .sortedBy { it.paragraphIndex }
                            .forEach { ev ->
                                if (headEmitted.add(ev.paragraphIndex)) {
                                    emittedDoneIndices.add(ev.paragraphIndex)
                                    doneToEmit.add(ev)
                                }
                            }
                    }
                    val headPreviews = bufferedPreview.remove(nextReleaseSlot)
                    if (headPreviews != null) {
                        headPreviews.entries
                            .sortedBy { it.key }
                            .forEach { (idx, previewText) ->
                                if (idx !in emittedDoneIndices) {
                                    previewsToEmit.add(idx to previewText)
                                }
                            }
                    }
                }
            }

            for (ev in doneToEmit) {
                onParagraphDone(ev)
            }
            for ((idx, previewText) in previewsToEmit) {
                onPreview(idx, previewText)
            }
        }
    }

    /** 兜底冲刷：所有分块协程结束后保证任何残余已缓冲完成事件按槽位与段号顺序全部发出 */
    suspend fun drainAllRemaining() {
        emitMutex.withLock {
            val remaining = ArrayList<TranslationEvent.ParagraphDone>()
            synchronized(stateLock) {
                val sortedSlots = bufferedDone.keys.sorted()
                for (slot in sortedSlots) {
                    val map = bufferedDone.remove(slot) ?: continue
                    val alreadyEmitted = emittedSlotDoneIndices.remove(slot).orEmpty()
                    map.values
                        .sortedBy { it.paragraphIndex }
                        .forEach { ev ->
                            if (ev.paragraphIndex !in alreadyEmitted) {
                                emittedDoneIndices.add(ev.paragraphIndex)
                                remaining.add(ev)
                            }
                        }
                }
                bufferedPreview.clear()
            }
            for (ev in remaining) {
                onParagraphDone(ev)
            }
        }
    }
}
