package com.yiyue.reader.backend.glossary

import com.yiyue.reader.backend.db.YiYueDatabase
import com.yiyue.reader.backend.db.optNullableString
import com.yiyue.reader.backend.extractor.NovelExtractorService
import com.yiyue.reader.backend.translator.LlmHttpClient
import com.yiyue.reader.backend.translator.LlmRefusalException
import com.yiyue.reader.domain.contract.GlossaryRepository
import com.yiyue.reader.domain.contract.SettingsRepository
import com.yiyue.reader.domain.model.ContentBlock
import com.yiyue.reader.domain.model.Gender
import com.yiyue.reader.domain.model.GlossaryCandidate
import com.yiyue.reader.domain.model.GlossaryCategory
import com.yiyue.reader.domain.model.GlossaryEntry
import com.yiyue.reader.domain.model.TextKind
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

class RealGlossaryRepository(
    private val db: YiYueDatabase,
    private val settingsRepo: SettingsRepository,
    private val llmClient: LlmHttpClient,
    private val extractorProvider: () -> NovelExtractorService,
) : GlossaryRepository {

    override fun observeEntries(bookId: String): Flow<List<GlossaryEntry>> =
        db.observe(YiYueDatabase.T_GLOSSARY) { it.listGlossary(bookId) }

    override suspend fun upsert(entry: GlossaryEntry) = withContext(Dispatchers.IO) {
        db.upsertGlossary(entry)
    }

    override suspend fun delete(entryId: String) = withContext(Dispatchers.IO) {
        db.deleteGlossary(entryId)
    }

    override suspend fun scanCandidates(bookId: String, chapterCount: Int): List<GlossaryCandidate> =
        withContext(Dispatchers.IO) {
            val prefs = settingsRepo.settings.value.translation
            if (!prefs.primary.hasKey && !(prefs.backupEnabled && prefs.backup.hasKey)) {
                throw IllegalStateException("请先在「任务与设置」填写主力接口 API Key")
            }

            val book = db.getBook(bookId) ?: return@withContext emptyList()
            val chapters = db.listChapters(bookId)
            val totalAvailable = chapters.size.coerceAtLeast(book.totalChapters).coerceAtLeast(1)
            // 优先从第 0 章扫前几章；若前几章没抓下来且当前正在读后面的章节，也把当前已抓章节纳入样本
            val indicesToTry = linkedSetOf<Int>().apply {
                for (i in 0 until minOf(chapterCount.coerceAtLeast(1), totalAvailable)) add(i)
                add(book.readingChapterIndex.coerceIn(0, totalAvailable - 1))
            }

            val allParagraphs = mutableListOf<String>()
            for (idx in indicesToTry) {
                val meta = db.getChapterFetchMeta(bookId, idx)
                if (meta != null && !meta.fetched && meta.url.startsWith("http")) {
                    runCatching { extractorProvider().fetchAndSaveChapter(bookId, idx, meta.url) }
                }
                val ch = db.loadChapterContent(bookId, idx) ?: continue
                for (b in ch.blocks) {
                    if (b is ContentBlock.Text && b.kind != TextKind.DIVIDER && b.original.isNotBlank()) {
                        allParagraphs.add(b.original)
                    }
                }
                if (allParagraphs.sumOf { it.length } >= 7000) break
            }

            if (allParagraphs.isEmpty()) {
                throw IllegalStateException("未读取到正文章节内容，请先打开任意一章加载正文后再试")
            }

            val existingOriginals = db.listGlossary(bookId).map { it.original.lowercase() }.toSet()
            val sampleSb = StringBuilder()
            for (p in allParagraphs) {
                sampleSb.appendLine(p)
                if (sampleSb.length >= 5500) break
            }

            val sysPrompt = "你是一个精准的小说专有名词与人名提取助手。只输出合法的 JSON 数组，不要输出任何代码块标记或多余文字。"
            val fullPrompt = buildScanPrompt(existingOriginals, sampleSb.toString().trim())

            val raw = try {
                llmClient.completeJsonWithFailover(
                    prefs = prefs,
                    systemPrompt = sysPrompt,
                    userPrompt = fullPrompt,
                )
            } catch (refusal: LlmRefusalException) {
                // 二次防拒翻兜底：若原文含成人/敏感描写导致模型拒答或返回空串，本地提取高频专有名词与安全短上下文再交由 AI 识别译名！
                val sanitizedDigest = buildSanitizedProperNounDigest(allParagraphs, existingOriginals)
                if (sanitizedDigest.isBlank()) throw refusal
                llmClient.completeJsonWithFailover(
                    prefs = prefs,
                    systemPrompt = sysPrompt,
                    userPrompt = buildScanPrompt(existingOriginals, sanitizedDigest),
                )
            }

            parseCandidatesJson(raw, existingOriginals)
        }

    private fun buildScanPrompt(existingOriginals: Set<String>, textBody: String): String = """
        请从下面的小说文本或专有名词上下文摘要中，提取重要的人物名字、关键地名、特殊技能或组织名称，并给出推荐的简体中文译名与性别判断。
        要求只输出 JSON 数组，不要 Markdown 代码块，不要解释文字。若未发现则返回 []。
        每个元素的格式：
        {"original":"外文原名","suggestedTranslation":"中文译名","category":"CHARACTER|PLACE|SKILL|ORGANIZATION|ITEM|OTHER","gender":"MALE|FEMALE|UNKNOWN","occurrences":5,"evidence":"简短身份或上下文说明"}
        已有词典请勿重复：${existingOriginals.joinToString(", ").ifBlank { "无" }}

        待分析内容：
        $textBody
    """.trimIndent()

    /**
     * 本地脱敏名词摘要：统计句中大写专有名词及日文常见片假名/人名候选，仅截取词汇与中性统计信息，彻底规避成人段落触发审查导致的空回复。
     */
    private fun buildSanitizedProperNounDigest(paragraphs: List<String>, existing: Set<String>): String {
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
                    // 只记录代词共现线索（he/she/friend/sister/city 等），不含任何露骨词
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

    private fun parseCandidatesJson(raw: String, existingOriginals: Set<String>): List<GlossaryCandidate> {
        val cleaned = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val start = cleaned.indexOf('[')
        val end = cleaned.lastIndexOf(']')
        if (start < 0 || end <= start) return emptyList()

        val arr = runCatching { JSONArray(cleaned.substring(start, end + 1)) }.getOrNull()
            ?: return emptyList()

        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val orig = obj.optString("original", "").trim()
                val trans = obj.optString("suggestedTranslation", "").trim()
                if (orig.isEmpty() || trans.isEmpty() || orig.lowercase() in existingOriginals) continue
                val cat = runCatching {
                    GlossaryCategory.valueOf(obj.optString("category", "CHARACTER").uppercase())
                }.getOrDefault(GlossaryCategory.CHARACTER)
                val gender = obj.optNullableString("gender")?.let { g ->
                    runCatching { Gender.valueOf(g.uppercase()) }.getOrNull()
                }
                add(
                    GlossaryCandidate(
                        original = orig,
                        suggestedTranslation = trans,
                        category = cat,
                        gender = gender,
                        occurrences = obj.optInt("occurrences", 1).coerceAtLeast(1),
                        evidence = obj.optString("evidence", ""),
                    ),
                )
            }
        }
    }

    override suspend fun acceptCandidates(bookId: String, candidates: List<GlossaryCandidate>) =
        withContext(Dispatchers.IO) {
            for (c in candidates) {
                db.upsertGlossary(
                    GlossaryEntry(
                        id = UUID.randomUUID().toString(),
                        bookId = bookId,
                        original = c.original,
                        translation = c.suggestedTranslation,
                        category = c.category,
                        gender = c.gender,
                        note = if (c.evidence.isNotBlank()) "示例：${c.evidence.take(40)}" else "",
                        autoAdded = false,
                    ),
                )
            }
        }

    override suspend fun importFromText(bookId: String, text: String): Int = withContext(Dispatchers.IO) {
        var count = 0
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
            val trans = rhs.replace("#女", "").replace("#男", "").trim()
            if (orig.isNotEmpty() && trans.isNotEmpty()) {
                db.upsertGlossary(
                    GlossaryEntry(
                        id = UUID.randomUUID().toString(),
                        bookId = bookId,
                        original = orig,
                        translation = trans,
                        category = GlossaryCategory.CHARACTER,
                        gender = gender,
                        note = note,
                        autoAdded = false,
                    ),
                )
                count++
            }
        }
        count
    }

    override suspend fun exportAsText(bookId: String): String = withContext(Dispatchers.IO) {
        db.listGlossary(bookId).joinToString("\n") { e ->
            val g = when (e.gender) {
                Gender.MALE -> " #男"
                Gender.FEMALE -> " #女"
                else -> ""
            }
            val n = if (e.note.isNotBlank()) " // ${e.note}" else ""
            "${e.original} = ${e.translation}$g$n"
        }
    }

    override suspend fun renameAcrossBook(bookId: String, original: String, newTranslation: String): Int =
        withContext(Dispatchers.IO) {
            val cleanNew = newTranslation.trim()
            val cleanOrig = original.trim()
            if (cleanNew.isEmpty() || cleanOrig.isEmpty()) return@withContext 0

            val existing = db.findGlossaryEntry(bookId, cleanOrig)
            val oldTranslation = existing?.translation
            db.upsertGlossary(
                existing?.copy(translation = cleanNew) ?: GlossaryEntry(
                    id = UUID.randomUUID().toString(),
                    bookId = bookId,
                    original = cleanOrig,
                    translation = cleanNew,
                    category = GlossaryCategory.CHARACTER,
                ),
            )
            if (oldTranslation.isNullOrBlank() || oldTranslation == cleanNew) return@withContext 0
            db.replaceTranslationTextInBook(bookId, oldTranslation, cleanNew)
        }
}
