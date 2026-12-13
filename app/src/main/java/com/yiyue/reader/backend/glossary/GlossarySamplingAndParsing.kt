package com.yiyue.reader.backend.glossary

import com.yiyue.reader.backend.db.AppJson
import com.yiyue.reader.backend.db.asJsonArrayOrNull
import com.yiyue.reader.backend.db.asJsonObjectOrNull
import com.yiyue.reader.backend.db.asStringOrNull
import com.yiyue.reader.backend.db.optArr
import com.yiyue.reader.backend.db.optBlankableStr
import com.yiyue.reader.backend.db.optIntVal
import com.yiyue.reader.backend.db.optStr
import com.yiyue.reader.domain.model.ChapterPreReadResult
import com.yiyue.reader.domain.model.Gender
import com.yiyue.reader.domain.model.GlossaryCandidate
import com.yiyue.reader.domain.model.GlossaryCategory
import com.yiyue.reader.domain.model.GlossaryEntry
import com.yiyue.reader.domain.model.PreReadTermCandidate
import java.util.UUID
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal data class ScanParseResult(
    val worldview: String?,
    val candidates: List<GlossaryCandidate>,
)

/**
 * 词典与预读的纯算法模块：
 * 涵盖扫描章节规划、多章均衡采样、文本粘贴导入（兼容历史 `#黑话` 标签）、
 * 脱敏名词/俚语摘要以及基于 `kotlinx.serialization` 的 AI JSON 容错解析。
 */
internal object GlossarySamplingAndParsing {

    fun planScanChapterIndices(
        totalChapters: Int,
        readingChapterIndex: Int,
        chapterCount: Int,
        fetchedIndices: Set<Int>,
        isSupplemental: Boolean,
    ): List<Int> {
        val safeTotal = totalChapters.coerceAtLeast(1)
        val safeReading = readingChapterIndex.coerceIn(0, safeTotal - 1)
        val targetCount = chapterCount.coerceIn(1, 3).coerceAtMost(safeTotal)
        val planned = LinkedHashSet<Int>(targetCount)

        if (isSupplemental) {
            planned.add(safeReading)
            val nearby = listOf(safeReading + 1, safeReading - 1, safeReading + 2, safeReading - 2)
                .filter { it in 0 until safeTotal }
            for (idx in nearby) {
                if (planned.size >= targetCount) break
                if (idx in fetchedIndices) planned.add(idx)
            }
            if (planned.size < targetCount) {
                val otherFetched = fetchedIndices
                    .filter { it in 0 until safeTotal && it !in planned }
                    .sortedBy { kotlin.math.abs(it - safeReading) }
                for (idx in otherFetched) {
                    if (planned.size >= targetCount) break
                    planned.add(idx)
                }
            }
            if (planned.size < targetCount) {
                for (idx in nearby) {
                    if (planned.size >= targetCount) break
                    planned.add(idx)
                }
            }
            if (planned.size < targetCount) {
                for (i in 0 until safeTotal) {
                    if (planned.size >= targetCount) break
                    planned.add(i)
                }
            }
        } else {
            planned.add(safeReading)
            for (i in 0 until minOf(targetCount, safeTotal)) {
                if (planned.size >= targetCount) break
                if (i in fetchedIndices) planned.add(i)
            }
            for (i in 0 until safeTotal) {
                if (planned.size >= targetCount) break
                planned.add(i)
            }
        }
        return planned.toList()
    }

    fun sampleMultiChapterParagraphs(
        chapterParagraphs: List<Pair<Int, List<String>>>,
        maxTotalChars: Int,
        priorityChapterIndex: Int,
    ): Pair<List<String>, List<Int>> {
        val nonEmpty = chapterParagraphs.filter { (_, paras) -> paras.isNotEmpty() }
        if (nonEmpty.isEmpty() || maxTotalChars <= 0) return emptyList<String>() to emptyList()

        val chapterLens = nonEmpty.map { (_, paras) -> paras.sumOf { it.length + 1 } }
        val totalRaw = chapterLens.sum()
        if (totalRaw <= maxTotalChars) {
            val merged = nonEmpty.flatMap { it.second }
            return merged to nonEmpty.map { it.first }
        }

        val budgets = IntArray(nonEmpty.size)
        val remainingIdx = nonEmpty.indices.toMutableList()
        var remainingBudget = maxTotalChars
        while (remainingIdx.isNotEmpty()) {
            val weights = remainingIdx.map { idx ->
                if (nonEmpty[idx].first == priorityChapterIndex) 1.25 else 1.0
            }
            val totalWeight = weights.sum().coerceAtLeast(1.0)
            var settledAny = false
            val nextRemaining = mutableListOf<Int>()
            for ((pos, idx) in remainingIdx.withIndex()) {
                val share = ((remainingBudget * (weights[pos] / totalWeight)).toInt()).coerceAtLeast(240)
                if (chapterLens[idx] <= share) {
                    budgets[idx] = chapterLens[idx]
                    remainingBudget = (remainingBudget - chapterLens[idx]).coerceAtLeast(0)
                    settledAny = true
                } else {
                    nextRemaining.add(idx)
                }
            }
            if (!settledAny) {
                for ((pos, idx) in remainingIdx.withIndex()) {
                    budgets[idx] = ((remainingBudget * (weights[pos] / totalWeight)).toInt()).coerceAtLeast(240)
                }
                break
            }
            remainingIdx.clear()
            remainingIdx.addAll(nextRemaining)
        }

        val sampled = mutableListOf<String>()
        val scannedIndices = mutableListOf<Int>()
        for ((i, pair) in nonEmpty.withIndex()) {
            val (chIdx, paras) = pair
            val picked = sampleSingleChapter(paras, budgets[i].coerceAtLeast(240))
            if (picked.isNotEmpty()) {
                sampled.addAll(picked)
                scannedIndices.add(chIdx)
            }
        }
        return sampled to scannedIndices
    }

    private fun sampleSingleChapter(paragraphs: List<String>, budgetChars: Int): List<String> {
        val totalLen = paragraphs.sumOf { it.length + 1 }
        if (totalLen <= budgetChars || paragraphs.size <= 3) {
            val out = mutableListOf<String>()
            var acc = 0
            for (p in paragraphs) {
                if (out.isNotEmpty() && acc + p.length > budgetChars) break
                out.add(if (p.length > budgetChars && out.isEmpty()) p.take(budgetChars) else p)
                acc += p.length + 1
            }
            return out
        }

        val headBudget = (budgetChars * 0.55).toInt().coerceAtLeast(160)
        val midBudget = (budgetChars * 0.25).toInt().coerceAtLeast(100)
        val tailBudget = (budgetChars - headBudget - midBudget).coerceAtLeast(100)

        val pickedIndices = LinkedHashSet<Int>()
        var acc = 0
        for (i in paragraphs.indices) {
            val len = paragraphs[i].length + 1
            if (pickedIndices.isNotEmpty() && acc + len > headBudget) break
            pickedIndices.add(i)
            acc += len
        }

        val midStart = (paragraphs.size / 2 - 1).coerceAtLeast(0)
        acc = 0
        for (i in midStart until paragraphs.size) {
            if (i in pickedIndices) continue
            val len = paragraphs[i].length + 1
            if (acc > 0 && acc + len > midBudget) break
            pickedIndices.add(i)
            acc += len
        }

        val tailPicked = mutableListOf<Int>()
        acc = 0
        for (i in paragraphs.lastIndex downTo 0) {
            if (i in pickedIndices) continue
            val len = paragraphs[i].length + 1
            if (tailPicked.isNotEmpty() && acc + len > tailBudget) break
            tailPicked.add(i)
            acc += len
        }
        tailPicked.asReversed().forEach { pickedIndices.add(it) }

        return pickedIndices.sorted().map { paragraphs[it] }
    }

    fun parseGlossaryImportText(bookId: String, text: String): List<GlossaryEntry> {
        val seen = mutableSetOf<String>()
        return buildList {
            text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.forEach { line ->
                val sep = when {
                    "=" in line -> "="
                    "：" in line -> "："
                    ":" in line -> ":"
                    "\t" in line -> "\t"
                    else -> null
                } ?: return@forEach
                val parts = line.split(sep, limit = 2)
                if (parts.size < 2) return@forEach
                val orig = parts[0].trim()
                var rhs = parts[1].trim()
                var note = ""
                if ("//" in rhs) {
                    val splitNote = rhs.split("//", limit = 2)
                    rhs = splitNote[0].trim()
                    note = splitNote[1].trim()
                }
                val gender = when {
                    rhs.contains("#女") -> Gender.FEMALE
                    rhs.contains("#男") -> Gender.MALE
                    else -> null
                }
                val category = when {
                    rhs.contains("#俚语") || rhs.contains("#双关") -> GlossaryCategory.IDIOM
                    rhs.contains("#专业术语") || rhs.contains("#术语") || rhs.contains("#设定") || rhs.contains("#黑话") -> GlossaryCategory.WORLDVIEW
                    rhs.contains("#地名") -> GlossaryCategory.PLACE
                    rhs.contains("#技能") -> GlossaryCategory.SKILL
                    rhs.contains("#组织") || rhs.contains("#势力") -> GlossaryCategory.ORGANIZATION
                    rhs.contains("#物品") -> GlossaryCategory.ITEM
                    else -> GlossaryCategory.CHARACTER
                }
                val trans = rhs
                    .replace("#女", "").replace("#男", "")
                    .replace("#俚语", "").replace("#双关", "")
                    .replace("#专业术语", "").replace("#术语", "")
                    .replace("#设定", "").replace("#黑话", "")
                    .replace("#地名", "").replace("#技能", "")
                    .replace("#组织", "").replace("#势力", "")
                    .replace("#物品", "")
                    .trim()
                if (orig.isNotEmpty() && trans.isNotEmpty() && seen.add(orig.lowercase())) {
                    add(
                        GlossaryEntry(
                            id = UUID.randomUUID().toString(),
                            bookId = bookId,
                            original = orig,
                            translation = trans,
                            category = category,
                            gender = gender,
                            note = note,
                            autoAdded = false,
                        ),
                    )
                }
            }
        }
    }

    fun buildSanitizedProperNounDigest(paragraphs: List<String>, existing: Set<String>): String {
        val stopWords = setOf(
            "the", "and", "but", "for", "with", "that", "this", "from", "have", "what", "when", "where",
            "which", "while", "there", "their", "they", "them", "then", "than", "into", "onto", "upon",
            "just", "only", "even", "still", "also", "very", "much", "more", "most", "some", "such",
            "like", "well", "back", "down", "over", "after", "before", "about", "around", "through",
            "chapter", "part", "book", "yes", "yeah", "okay", "sure", "maybe", "perhaps", "never",
            "always", "every", "something", "nothing", "anything", "everything", "someone", "anyone",
            "everyone", "nobody", "she", "her", "hers", "herself", "him", "his", "himself", "you", "your",
        )
        val counts = linkedMapOf<String, Int>()
        val snippets = mutableMapOf<String, String>()
        val properRegex = Regex("""\b([A-Z][a-z]{2,18}(?:\s+[A-Z][a-z]{2,18})?)\b""")
        val katakanaRegex = Regex("""[\u30A0-\u30FFー]{2,14}""")

        for (p in paragraphs) {
            for (m in properRegex.findAll(p)) {
                val word = m.groupValues[1].trim()
                if (word.lowercase() in stopWords || word.lowercase() in existing) continue
                counts[word] = (counts[word] ?: 0) + 1
                if (word !in snippets) {
                    val genderHint = when {
                        Regex("""\b(?:she|her|girl|woman|sister|mother|lady|queen|princess)\b""", RegexOption.IGNORE_CASE).containsMatchIn(p) -> "常见于女性代词附近"
                        Regex("""\b(?:he|him|his|boy|man|brother|father|lord|king|prince)\b""", RegexOption.IGNORE_CASE).containsMatchIn(p) -> "常见于男性代词附近"
                        else -> "专有名词候选"
                    }
                    snippets[word] = genderHint
                }
            }
            for (km in katakanaRegex.findAll(p)) {
                val kw = km.value
                if (kw.lowercase() in existing) continue
                counts[kw] = (counts[kw] ?: 0) + 1
                snippets.putIfAbsent(kw, "日文片假名名词候选")
            }
        }

        val top = counts.entries
            .filter { it.value >= 2 || counts.size <= 15 }
            .sortedByDescending { it.value }
            .take(30)
        if (top.isEmpty()) return ""
        return top.joinToString("\n") { (name, cnt) ->
            "- 候选词: $name | 出现次数: $cnt | 线索: ${snippets[name] ?: "无"}"
        }
    }

    fun buildSanitizedIdiomDigest(paragraphs: List<String>, existing: Set<String>): String {
        val candidates = linkedSetOf<String>()
        val quoteRegex = Regex("""["“'‘]([^"”'’\n]{3,36})["”'’]""")
        val dashOrHyphen = Regex("""\b([a-zA-Z]{2,14}-[a-zA-Z]{2,14})\b""")
        val sensitiveRe = Regex("""\b(?:sex|fuck|cock|dick|pussy|cum|rape|slut|whore|bitch|naked|orgasm|blowjob)\w*\b""", RegexOption.IGNORE_CASE)

        for (p in paragraphs) {
            if (sensitiveRe.containsMatchIn(p)) continue
            for (m in quoteRegex.findAll(p)) {
                val phrase = m.groupValues[1].trim()
                if (phrase.split(Regex("""\s+""")).size in 1..4 && phrase.lowercase() !in existing) {
                    candidates.add("原句片段: ${p.take(140)}")
                    if (candidates.size >= 18) break
                }
            }
            for (m in dashOrHyphen.findAll(p)) {
                val term = m.groupValues[1]
                if (term.lowercase() !in existing) {
                    candidates.add("复合词候选 [$term] 上下文: ${p.take(120)}")
                }
            }
            if (candidates.size >= 20) break
        }
        return candidates.joinToString("\n")
    }

    fun stripCodeFence(raw: String): String =
        raw.trim()
            .replace(Regex("""<think>[\s\S]*?</think>""", RegexOption.IGNORE_CASE), "")
            .trim()
            .removePrefix("```json")
            .removePrefix("```text")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()

    fun parseScanResponse(raw: String, existingOriginals: Set<String>, maxWorldviewChars: Int): ScanParseResult {
        val cleaned = stripCodeFence(raw)
        val objStart = cleaned.indexOf('{')
        val arrStart = cleaned.indexOf('[')

        if (objStart >= 0 && (arrStart < 0 || objStart < arrStart)) {
            val objEnd = cleaned.lastIndexOf('}')
            if (objEnd > objStart) {
                val root = runCatching {
                    AppJson.lenient.parseToJsonElement(cleaned.substring(objStart, objEnd + 1)).asJsonObjectOrNull()
                }.getOrNull()
                if (root != null) {
                    val wv = extractWorldviewField(root, maxWorldviewChars)
                    val arr = root.optArr("terms")
                        ?: root.optArr("candidates")
                        ?: root.optArr("glossary")
                        ?: root.optArr("entries")
                    val candidates = if (arr != null) parseCandidatesArray(arr, existingOriginals) else emptyList()
                    return ScanParseResult(worldview = wv, candidates = candidates)
                }
            }
        }

        return ScanParseResult(
            worldview = null,
            candidates = parseCandidatesJson(cleaned, existingOriginals),
        )
    }

    private fun extractWorldviewField(root: JsonObject, maxWorldviewChars: Int): String? {
        val rawVal = root["worldview"] ?: root["worldviewNote"] ?: return null
        val text = when (rawVal) {
            is JsonNull -> ""
            is JsonPrimitive -> rawVal.asStringOrNull().orEmpty()
            is JsonObject -> rawVal.entries.mapNotNull { (k, v) ->
                val str = v.asStringOrNull()?.trim().orEmpty()
                if (str.isNotEmpty()) "$k：$str" else null
            }.joinToString("\n")
            else -> rawVal.toString()
        }
        return stripCodeFence(text)
            .trim()
            .takeIf {
                it.isNotEmpty() &&
                    !it.equals("null", ignoreCase = true) &&
                    !it.equals("none", ignoreCase = true) &&
                    it != "无"
            }
            ?.take(maxWorldviewChars)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    private fun parseCandidatesJson(raw: String, existingOriginals: Set<String>): List<GlossaryCandidate> {
        val cleaned = stripCodeFence(raw)
        val start = cleaned.indexOf('[')
        val end = cleaned.lastIndexOf(']')
        if (start < 0 || end <= start) return emptyList()
        val arr = runCatching {
            AppJson.lenient.parseToJsonElement(cleaned.substring(start, end + 1)).asJsonArrayOrNull()
        }.getOrNull() ?: return emptyList()
        return parseCandidatesArray(arr, existingOriginals)
    }

    private fun parseCandidatesArray(arr: JsonArray, existingOriginals: Set<String>): List<GlossaryCandidate> {
        val seen = mutableSetOf<String>()
        return buildList {
            for (el in arr) {
                val obj = el.asJsonObjectOrNull() ?: continue
                val orig = obj.optStr("original").trim().trim('"', '“', '”', '\'')
                val trans = obj.optStr("suggestedTranslation")
                    .ifBlank { obj.optStr("contextualMeaning") }
                    .ifBlank { obj.optStr("translation") }
                    .trim()
                val lower = orig.lowercase()
                if (orig.isEmpty() || trans.isEmpty() || lower in existingOriginals || !seen.add(lower)) continue
                val cat = runCatching {
                    GlossaryCategory.valueOf(obj.optStr("category", "CHARACTER").uppercase())
                }.getOrDefault(GlossaryCategory.CHARACTER)
                val gender = obj.optBlankableStr("gender")?.let { g ->
                    runCatching { Gender.valueOf(g.uppercase()) }.getOrNull()
                }
                val evidence = obj.optStr("evidence")
                    .ifBlank { obj.optStr("explanation") }
                    .trim()
                add(
                    GlossaryCandidate(
                        original = orig,
                        suggestedTranslation = trans,
                        category = cat,
                        gender = gender,
                        occurrences = obj.optIntVal("occurrences", 1).coerceAtLeast(1),
                        evidence = evidence,
                    ),
                )
            }
        }
    }

    fun parsePreReadResult(raw: String, existingOriginals: Set<String>): ChapterPreReadResult {
        val cleaned = stripCodeFence(raw)
        val objStart = cleaned.indexOf('{')
        val arrStart = cleaned.indexOf('[')

        if (objStart >= 0 && (arrStart < 0 || objStart < arrStart)) {
            val objEnd = cleaned.lastIndexOf('}')
            if (objEnd > objStart) {
                val root = runCatching {
                    AppJson.lenient.parseToJsonElement(cleaned.substring(objStart, objEnd + 1)).asJsonObjectOrNull()
                }.getOrNull()
                if (root != null) {
                    val delta = root.optStr("worldviewDelta")
                        .trim()
                        .takeIf { it != "无" && it != "null" && it != "None" }
                        .orEmpty()
                        .take(500)
                    val arr = root.optArr("terms")
                    return ChapterPreReadResult(
                        terms = if (arr != null) parsePreReadTermsArray(arr, existingOriginals) else emptyList(),
                        worldviewDelta = delta,
                    )
                }
            }
        }

        if (arrStart >= 0) {
            val arrEnd = cleaned.lastIndexOf(']')
            if (arrEnd > arrStart) {
                val arr = runCatching {
                    AppJson.lenient.parseToJsonElement(cleaned.substring(arrStart, arrEnd + 1)).asJsonArrayOrNull()
                }.getOrNull()
                if (arr != null) {
                    return ChapterPreReadResult(
                        terms = parsePreReadTermsArray(arr, existingOriginals),
                        worldviewDelta = "",
                    )
                }
            }
        }
        return ChapterPreReadResult()
    }

    private fun parsePreReadTermsArray(arr: JsonArray, existingOriginals: Set<String>): List<PreReadTermCandidate> {
        val seen = mutableSetOf<String>()
        return buildList {
            for (el in arr) {
                val obj = el.asJsonObjectOrNull() ?: continue
                val orig = obj.optStr("original").trim().trim('"', '“', '”', '\'')
                val meaning = obj.optStr("contextualMeaning")
                    .ifBlank { obj.optStr("suggestedTranslation") }
                    .trim()
                val lower = orig.lowercase()
                if (orig.isEmpty() || meaning.isEmpty() || lower in existingOriginals || !seen.add(lower)) continue
                val cat = runCatching {
                    GlossaryCategory.valueOf(obj.optStr("category", "IDIOM").uppercase())
                }.getOrDefault(GlossaryCategory.IDIOM)
                add(
                    PreReadTermCandidate(
                        original = orig,
                        contextualMeaning = meaning,
                        literalTrap = obj.optStr("literalTrap").trim(),
                        explanation = obj.optStr("explanation").trim(),
                        category = cat,
                        sampleQuote = obj.optStr("sampleQuote").trim(),
                    ),
                )
            }
        }
    }
}
