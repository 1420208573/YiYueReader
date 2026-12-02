package com.yiyue.reader.ui.theme

/**
 * 中文实体书级正文排版美化工具：
 * 1. 自动把英文直引号 "" 转成中文弯引号 “”，省略号规范为 ……，双横线转为 ——
 * 2. 中文译文自动「段首空两格」（\u3000\u3000）
 */
object ChineseTypesetter {

    private const val FULL_WIDTH_INDENT = "\u3000\u3000"
    private val ellipsisRegex = Regex("""\.{3,}|。{3,}""")

    fun format(
        text: String,
        indentFirstLine: Boolean,
        smartPunctuation: Boolean,
        isBody: Boolean = true,
    ): String {
        if (text.isBlank()) return text
        var result = text
        if (smartPunctuation) {
            result = beautifyPunctuation(result)
        }
        if (indentFirstLine && isBody) {
            result = result.lines().joinToString("\n") { line ->
                val trimmed = line.trimStart(' ', '\t', '\u3000')
                if (trimmed.isEmpty()) "" else "$FULL_WIDTH_INDENT$trimmed"
            }
        }
        return result
    }

    fun beautifyPunctuation(input: String): String {
        val s = input
            .replace(ellipsisRegex, "……")
            .replace("--", "——")

        val out = StringBuilder(s.length)
        var doubleOpen = true
        var singleOpen = true

        for (i in s.indices) {
            val ch = s[i]
            when (ch) {
                '"' -> {
                    out.append(if (doubleOpen) '“' else '”')
                    doubleOpen = !doubleOpen
                }
                '\'' -> {
                    // 保留英文缩写撇号（例如 don't / it's），并识别英文复数所有格（例如 students' books），
                    // 仅对对称单引号执行开闭配对转换
                    val prev = s.getOrNull(i - 1)
                    val next = s.getOrNull(i + 1)
                    val isContraction = prev != null && next != null && prev.isLetter() && next.isLetter()
                    val isPluralPossessive = singleOpen &&
                        (prev == 's' || prev == 'S') &&
                        (next == null || next.isWhitespace() || !next.isLetterOrDigit())
                    when {
                        isContraction -> out.append('\'')
                        isPluralPossessive -> out.append('’')
                        else -> {
                            out.append(if (singleOpen) '‘' else '’')
                            singleOpen = !singleOpen
                        }
                    }
                }
                else -> out.append(ch)
            }
        }
        return out.toString()
    }
}
