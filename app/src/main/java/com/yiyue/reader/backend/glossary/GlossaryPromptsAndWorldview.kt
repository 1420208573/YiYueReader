package com.yiyue.reader.backend.glossary

/**
 * 词典扫描、开翻前预读与世界观设定集的提示词构建与离线控长合并策略。
 */
internal object GlossaryPromptsAndWorldview {

    fun buildScanPrompt(
        existingOriginals: Set<String>,
        textBody: String,
        includeWorldview: Boolean,
        isSupplemental: Boolean = false,
        bookTitle: String = "",
    ): String {
        val existingList = existingOriginals.take(160).joinToString(", ").ifBlank { "无" }
        val maxTermsHint = if (isSupplemental) "0~10" else "0~15"
        return if (includeWorldview) {
            """
            请仔细阅读以下小说${if (bookTitle.isNotBlank()) "《$bookTitle》" else ""}的章节样本，在同一次回复中完成两项译前准备任务，并严格输出为一个 JSON 对象（不要 Markdown 代码块，不要解释文字）：

            【任务 A：建立本书全书通用《世界观与人物口吻设定集》（填入 worldview 字段）】
            请提炼用于辅助全书后续 AI 翻译的精炼设定集，总字数严格控制在 350~580 个中文字以内，固定按以下三段组织（使用 \n 分段）：
            1. 世界观背景：故事发生的时代、核心背景、社会结构或特殊力量/科技规则。
            2. 人物口吻：主要出场人物的名字（与下方 terms 译名保持一致）、性格特征与说话腔调。
            3. 行文基调：整体叙事氛围与推荐译文文风（如冷峻疏离、压抑悬疑、轻松幽默或细腻古典）。

            【任务 B：提取重要角色译名、专有名词、专业术语与特色用语（填入 terms 数组）】
            1. 提取重要人物名字、关键地名、特殊技能、组织势力、关键物品；
            2. 同时提取文中如果按字面直译会翻错或产生机翻感的非字面俚语/双关语（category 填 IDIOM）或特定世界观专业术语/设定词（category 填 WORLDVIEW）；
            3. 精选最关键的 $maxTermsHint 项即可，evidence 控制在 20 字以内；普通日常单词不要提取；已有词典请勿重复：$existingList。若未发现新词条则 terms 填 []。

            严格只输出如下结构的 JSON 对象：
            {
              "worldview": "1. 世界观背景：...\n2. 人物口吻：...\n3. 行文基调：...",
              "terms": [
                {
                  "original": "外文原名或术语短语",
                  "suggestedTranslation": "中文译名或语境准确译意",
                  "category": "CHARACTER|PLACE|SKILL|ORGANIZATION|ITEM|IDIOM|WORLDVIEW|OTHER",
                  "gender": "MALE|FEMALE|UNKNOWN",
                  "occurrences": 5,
                  "evidence": "简短身份、口吻或语境说明（易误译词可注明勿直译）"
                }
              ]
            }

            待分析内容：
            $textBody
            """.trimIndent()
        } else {
            """
            请从下面的小说文本或专有名词上下文摘要中，提取尚未入库的重要人物名字、关键地名、特殊技能、组织势力、关键物品，以及如果按字面直译会翻错的非字面俚语/双关语（IDIOM）或特定世界观专业术语/设定词（WORLDVIEW），给出推荐的简体中文译名与性别判断。
            请精选最关键的 $maxTermsHint 项，evidence 简洁控制在 20 字以内。要求只输出 JSON 数组，不要 Markdown 代码块，不要解释文字。若未发现新词条则返回 []。
            每个元素的格式：
            {"original":"外文原名或术语短语","suggestedTranslation":"中文译名或语境译意","category":"CHARACTER|PLACE|SKILL|ORGANIZATION|ITEM|IDIOM|WORLDVIEW|OTHER","gender":"MALE|FEMALE|UNKNOWN","occurrences":5,"evidence":"简短身份、性格口吻或语境说明"}
            已有词典请勿重复：$existingList

            待分析内容：
            $textBody
            """.trimIndent()
        }
    }

    fun buildPreReadPrompt(
        existingOriginals: Set<String>,
        currentWorldview: String,
        body: String,
    ): String {
        val worldviewInstruction = if (currentWorldview.isEmpty()) {
            """
            【任务 A：初始化本书《世界观与人物口吻设定集》（填入 worldviewDelta 字段）】
            本书目前尚未建立世界观设定。请根据本章内容，用精炼中文（控制在 180~350 字以内）总结出用于辅助翻译的设定集，按以下三行组织：
            1. 世界观背景：（时代、社会规则或核心奇幻/科幻/现实设定）
            2. 人物口吻：（主要出场人物的性格特征与说话腔调，如简短冷酷、带反讽、温柔礼貌等）
            3. 行文基调：（如冷峻疏离、轻松幽默、压抑悬疑、细腻唯美等）
            """.trimIndent()
        } else {
            """
            【任务 A：检测世界观或新角色口吻“生长增量”（填入 worldviewDelta 字段）】
            本书当前已有的《世界观与人物口吻设定集》如下：
            ---
            $currentWorldview
            ---
            请判断本章是否出现了**上面尚未记录**的【全新重要设定/规则/核心地点】或【新登场重要角色及其鲜明说话口吻】：
            - 若有重要新增：在 worldviewDelta 中用 40~130 字精炼写出新增条目（例如："新角色 Raven：地下诊所医生，说话夹杂医学冷笑话；新增设定 Greyzone：无监管义体黑市。"）。
            - 若本章没有重大新设定或新核心角色：worldviewDelta **必须输出空字符串 ""**，切勿重复已有设定！
            """.trimIndent()
        }

        return """
            请仔细阅读以下小说章节文本，在正式翻译前完成两项上下文预审任务，并严格输出为一个 JSON 对象：

            $worldviewInstruction

            【任务 B：提取本章非字面含义的俚语/双关语、专业术语或设定词（填入 terms 数组）】
            1. 只提取“如果按字面直译会翻错、费解或产生明显机翻感”的词或短语（例如小说中用 "too blue" 表示“精神枯竭/筋疲力竭”，而非字面的“太蓝/忧郁”；用 "deck" 指“神经接入舱”而非“甲板”）。
            2. 普通日常单词、直白对话不要提取；精选本章最关键的 0~8 项即可。若本章语言直白无特殊用语/双关，terms 直接填 []。
            3. 已在词典中的词请勿重复：${existingOriginals.take(160).joinToString(", ").ifBlank { "无" }}

            严格只输出如下格式的 JSON 对象（不要 ```json 代码块）：
            {
              "worldviewDelta": "按任务A要求填写的字符串或空串",
              "terms": [
                {
                  "original": "原文词或短语",
                  "contextualMeaning": "结合本章上下文的准确中文译意",
                  "literalTrap": "字面直译误区",
                  "explanation": "结合上下文推断的简短说明或角色口吻提示",
                  "category": "IDIOM|WORLDVIEW|CHARACTER|SKILL|ITEM|OTHER",
                  "sampleQuote": "包含该词的简短原句"
                }
              ]
            }

            待预读章节内容：
            $body
        """.trimIndent()
    }

    fun buildWorldviewPrompt(
        bookTitle: String,
        glossaryHint: String,
        existingWorldview: String?,
        sample: String,
    ): String = """
        请仔细阅读以下小说《$bookTitle》的章节样本，提取并总结出用于辅助全书所有章节 AI 翻译的《世界观与人物口吻设定集》。
        已知译名参考（请保持人名译名一致）：$glossaryHint
        ${if (!existingWorldview.isNullOrBlank()) "原设定集（请在此基础上结合最新章节刷新完善）：\n$existingWorldview\n" else ""}
        要求总结精炼、准确，**总字数严格控制在 400~620 个中文字以内**（避免过长喧宾夺主），固定按以下三个维度分段输出：
        1. 世界观背景：故事发生的时代、核心背景、社会结构或特殊力量/科技规则。
        2. 人物口吻：主要出场人物的名字、性格特征与说话腔调（如：主角说话简短冷酷接地气；某配角用词精确冰冷或喜欢带反讽）。
        3. 行文基调：整体叙事氛围与推荐译文文风（如冷峻疏离、压抑悬疑、轻松幽默或细腻古典）。

        小说文本样本：
        $sample
    """.trimIndent()

    fun buildWorldviewEvolvePrompt(
        existing: String,
        cleanDelta: String,
        maxWorldviewChars: Int,
    ): String = """
        请将【本章新发现的设定/角色口吻增量】自然合并进【原有世界观与人物口吻设定集】中：
        1. 保留核心世界观、主要角色性格口吻与整体行文基调，补充新登场重要角色或新规则。
        2. **严格控制合并后的总长度在 620 个中文字以内（上限 $maxWorldviewChars 字）**！如果合并后超长，请自动精简次要修饰词，防止提示词膨胀喧宾夺主。
        3. 保持“1. 世界观背景 / 2. 人物口吻 / 3. 行文基调”的清晰三段结构。

        【原有世界观与人物口吻设定集】：
        $existing

        【本章新发现的设定/角色口吻增量】：
        $cleanDelta
    """.trimIndent()

    /**
     * 离线兜底合并设定集：严格保留开头核心世界观和主要人物段，把 delta 追加在末尾；
     * 超出 maxWorldviewChars 时优先精简旧的重复/早期“补充：”行，仍超长时仅裁剪增量尾部。
     */
    fun mergeWorldviewOfflineSafe(existing: String, delta: String, maxWorldviewChars: Int): String {
        val cleanExisting = existing.trim()
        val cleanDelta = delta.trim()
        if (cleanExisting.isEmpty()) return cleanDelta.take(maxWorldviewChars).trim()
        if (cleanDelta.isEmpty() || cleanExisting.contains(cleanDelta)) {
            return cleanExisting.take(maxWorldviewChars).trim()
        }

        val deltaLine = if (cleanDelta.startsWith("补充：") || cleanDelta.startsWith("补充:")) {
            cleanDelta
        } else {
            "补充：$cleanDelta"
        }

        val direct = "$cleanExisting\n$deltaLine"
        if (direct.length <= maxWorldviewChars) return direct

        val allLines = cleanExisting.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
        val coreLines = mutableListOf<String>()
        val supplementLines = LinkedHashSet<String>()
        for (line in allLines) {
            val trimmed = line.trim()
            if (trimmed.startsWith("补充：") || trimmed.startsWith("补充:")) {
                if (trimmed != deltaLine) supplementLines.add(trimmed)
            } else {
                coreLines.add(line)
            }
        }
        if (coreLines.isEmpty() && supplementLines.isNotEmpty()) {
            val first = supplementLines.first()
            supplementLines.remove(first)
            coreLines.add(first)
        }

        val coreText = coreLines.joinToString("\n").trim()
        val remainingSupplements = supplementLines.toMutableList()

        fun compose(core: String, sups: List<String>, tail: String): String =
            buildList {
                if (core.isNotEmpty()) add(core)
                addAll(sups)
                if (tail.isNotEmpty()) add(tail)
            }.joinToString("\n")

        while (remainingSupplements.isNotEmpty() &&
            compose(coreText, remainingSupplements, deltaLine).length > maxWorldviewChars
        ) {
            remainingSupplements.removeAt(0)
        }

        val afterTrimSupplements = compose(coreText, remainingSupplements, deltaLine)
        if (afterTrimSupplements.length <= maxWorldviewChars) {
            return afterTrimSupplements
        }

        if (coreText.length >= maxWorldviewChars) {
            return coreText.take(maxWorldviewChars).trimEnd()
        }
        val remainingBudget = maxWorldviewChars - coreText.length - 1
        return if (remainingBudget >= 12) {
            "$coreText\n${deltaLine.take(remainingBudget).trimEnd()}"
        } else {
            coreText.take(maxWorldviewChars).trimEnd()
        }
    }
}
