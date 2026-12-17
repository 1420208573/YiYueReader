package com.yiyue.reader.backend.translator

import com.yiyue.reader.backend.glossary.RealGlossaryRepository
import com.yiyue.reader.domain.model.GlossaryCategory
import com.yiyue.reader.domain.model.GlossaryEntry
import com.yiyue.reader.domain.model.TranslationStyle
import java.util.concurrent.ConcurrentHashMap

/**
 * 翻译 Prompt 构建与词典术语边界匹配助手（纯 JVM 逻辑，供翻译引擎与单元测试直接复用）。
 */
internal object TranslationPromptsAndGlossary {

    private const val MAX_GLOSSARY_REGEX_CACHE_SIZE = 512
    private const val MAX_MATCHED_GLOSSARY_TERMS = 32
    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val VOWELS = setOf('a', 'e', 'i', 'o', 'u')
    private val glossaryRegexCache = ConcurrentHashMap<String, Regex>()

    /** 合并仅当前章节生效的临时术语与全书词典：同名词条以当前章生效项优先，且不修改全书词典 */
    fun mergeGlossaryWithChapterScope(
        chapterTerms: List<GlossaryEntry>,
        bookGlossary: List<GlossaryEntry>,
    ): List<GlossaryEntry> = (chapterTerms + bookGlossary).distinctBy { it.original.lowercase() }

    fun buildTitleSystemPrompt(
        worldviewNote: String,
        glossary: List<GlossaryEntry>,
        title: String,
    ): String = buildString {
        append("你是一名小说译者。请把用户提供的小说书名或章节标题翻译成简洁传神的简体中文，只输出译文，不要引号或解释。")
        if (worldviewNote.isNotBlank()) {
            append("\n\n本书全书世界观与行文基调参考（请保持译名与风格一致）：\n")
            append(worldviewNote.take(RealGlossaryRepository.MAX_WORLDVIEW_CHARS))
        }
        val matched = matchRelevantGlossary(title, glossary)
        if (matched.isNotEmpty()) {
            append("\n\n必须遵守的词条译名：")
            append(matched.joinToString("；") { "${it.original} -> ${it.translation}" })
        }
    }

    fun buildChoicesSystemPrompt(
        worldviewNote: String,
        glossary: List<GlossaryEntry>,
        choicesPrompt: String,
    ): String = buildString {
        append("你是一名互动小说译者。请将每个 [[Pn]] 后的分支选项翻译成简洁自然的简体中文，严格保留 [[P1]]、[[P2]] 编号，只输出译文。")
        if (worldviewNote.isNotBlank()) {
            append("\n\n请遵循本书全书通用的《世界观与人物口吻设定集》：\n")
            append(worldviewNote.take(RealGlossaryRepository.MAX_WORLDVIEW_CHARS))
        }
        val matched = matchRelevantGlossary(choicesPrompt, glossary)
        if (matched.isNotEmpty()) {
            append("\n\n必须遵守的词条对照：")
            append(matched.joinToString("；") { "${it.original} -> ${it.translation}" })
        }
    }

    fun buildSystemPrompt(
        style: TranslationStyle,
        worldviewNote: String,
        glossary: List<GlossaryEntry>,
        chunkText: String,
        numbered: Boolean,
    ): String = buildString {
        appendLine("【小说翻译专家系统】")
        appendLine("你是一位屡获殊荣的资深小说翻译家。请识别原文语言，将用户输入的小说段落翻译为自然流畅、符合中文阅读习惯的简体中文译文。")

        val styleHint = when (style) {
            TranslationStyle.LITERARY -> "细腻文学风——保留原作的文学意象、修辞张力与人物情感细节，行文雅致自然。"
            TranslationStyle.LIGHT_NOVEL -> "日系轻小说风——保留对话节奏、语气助词与角色鲜活感，吐槽与心理描写自然灵动。"
            TranslationStyle.WEB_NOVEL -> "通俗网文风——用词地道流畅、节奏明快，符合中文长篇小说阅读习惯。"
        }

        if (worldviewNote.isNotBlank()) {
            appendLine("\n请严格遵循以下本书全书通用的《世界观与人物口吻设定集》（适用于本书所有章节与片段）：")
            appendLine(worldviewNote.take(RealGlossaryRepository.MAX_WORLDVIEW_CHARS))
            appendLine("全局文风偏好：$styleHint")
        } else {
            appendLine("文风要求：$styleHint")
        }

        val matchedTerms = matchRelevantGlossary(chunkText, glossary)
        val (idiomTerms, properTerms) = matchedTerms.partition {
            it.category == GlossaryCategory.IDIOM || it.category == GlossaryCategory.WORLDVIEW
        }
        if (properTerms.isNotEmpty()) {
            appendLine("\n专属人名、专有名词与角色口吻对照表（绝对遵守）：")
            properTerms.forEach { t ->
                val extra = buildList {
                    t.gender?.let { add("性别:${it.label}") }
                    if (t.note.isNotBlank()) add(t.note)
                }.joinToString("，")
                appendLine("- ${t.original} -> ${t.translation}${if (extra.isNotEmpty()) "（$extra）" else ""}")
            }
        }
        if (idiomTerms.isNotEmpty()) {
            appendLine("\n本章专属专业术语、特色用语与双关语对照表（绝对遵守，切勿按字面死译）：")
            idiomTerms.forEach { t ->
                val notePart = if (t.note.isNotBlank()) "（${t.note}）" else ""
                appendLine("- \"${t.original}\" -> 本章真实意思：${t.translation}$notePart")
            }
        }

        appendLine("\n翻译原则：")
        appendLine("1. 拒绝机翻味，不要逐字死译，允许在不改变原意的情况下调整语序，使人物对话贴合其性格与说话口吻。")
        appendLine("2. 若遇到未在术语表中列出、但明显属于特定专业术语/特色用语/双关的词汇，请结合世界观背景与上下文自然意译。")
        appendLine("3. 忠实原文剧情，不擅自删减，绝不输出任何解释、注释或免责声明，只输出译文。")

        if (numbered) {
            appendLine("\n输入使用独立编号 [[P1]]、[[P2]] 等标记原文段落。请严格按顺序原样输出每个编号并紧接对应译文，所有编号准确且各出现一次，不要用代码块包裹。")
        } else {
            appendLine("\n本次只提供单个片段，直接输出完整中文译文，不添加任何编号或代码块。")
        }
    }

    /** 筛选当前分块命中的词条：超过上限时按手工编辑 > 人物/俚语/设定 > 原词长度优先排序，再取前 32 条 */
    fun matchRelevantGlossary(chunkText: String, glossary: List<GlossaryEntry>): List<GlossaryEntry> {
        if (glossary.isEmpty() || chunkText.isBlank()) return emptyList()
        val matched = glossary.filter { matchesGlossaryTerm(chunkText, it.original) }
        if (matched.size <= MAX_MATCHED_GLOSSARY_TERMS) return matched
        return matched
            .sortedWith(
                compareBy<GlossaryEntry>(
                    { if (it.autoAdded) 1 else 0 },
                    {
                        when (it.category) {
                            GlossaryCategory.CHARACTER,
                            GlossaryCategory.IDIOM,
                            GlossaryCategory.WORLDVIEW,
                            -> 0
                            else -> 1
                        }
                    },
                    { -it.original.trim().length },
                ),
            )
            .take(MAX_MATCHED_GLOSSARY_TERMS)
    }

    /** 英文词条/多词俚语按整词及常见词尾变形边界匹配（带正则缓存，支持复数/时态及辅音+y 变 ies/ied），日文/符号词条按子串匹配 */
    fun matchesGlossaryTerm(chunkText: String, rawTerm: String): Boolean {
        val term = rawTerm.trim()
        if (term.isEmpty()) return false
        val first = term.first()
        val last = term.last()
        val isAsciiWord = (first in 'A'..'Z' || first in 'a'..'z' || first in '0'..'9') &&
            (last in 'A'..'Z' || last in 'a'..'z' || last in '0'..'9')
        return if (isAsciiWord) {
            getOrCompileGlossaryRegex(term).containsMatchIn(chunkText)
        } else {
            chunkText.contains(term, ignoreCase = true)
        }
    }

    private fun getOrCompileGlossaryRegex(term: String): Regex {
        val words = term.split(WHITESPACE_REGEX)
        val cacheKey = words.joinToString(" ").lowercase()
        glossaryRegexCache[cacheKey]?.let { return it }
        if (glossaryRegexCache.size >= MAX_GLOSSARY_REGEX_CACHE_SIZE) {
            glossaryRegexCache.clear()
        }
        val lastPattern = buildInflectedWordPattern(words.last())
        val pattern = if (words.size == 1) {
            """\b$lastPattern\b"""
        } else {
            val prefix = words.dropLast(1).joinToString("""\s+""") { Regex.escape(it) }
            """\b$prefix\s+$lastPattern\b"""
        }
        val compiled = Regex(pattern, RegexOption.IGNORE_CASE)
        glossaryRegexCache[cacheKey] = compiled
        return compiled
    }

    private fun buildInflectedWordPattern(word: String): String {
        val escaped = Regex.escape(word)
        if (word.length >= 3 && word.last().lowercaseChar() == 'y') {
            val prev = word[word.length - 2].lowercaseChar()
            if (prev in 'a'..'z' && prev !in VOWELS) {
                val stem = Regex.escape(word.dropLast(1))
                return """$stem(?:y(?:'s|’s|s|ing)?|ies|ied)"""
            }
        }
        if (word.length >= 4 && word.last().lowercaseChar() == 'e') {
            val prev = word[word.length - 2].lowercaseChar()
            if (prev in 'a'..'z' && prev !in VOWELS) {
                val stem = Regex.escape(word.dropLast(1))
                return """$stem(?:e(?:'s|’s|s|d|ing)?|ing)"""
            }
        }
        return """$escaped(?:'s|’s|s|es|d|ed|ing)?"""
    }
}
