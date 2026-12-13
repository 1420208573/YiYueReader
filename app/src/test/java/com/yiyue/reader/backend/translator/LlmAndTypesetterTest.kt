package com.yiyue.reader.backend.translator

import com.yiyue.reader.ui.theme.ChineseTypesetter
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LlmAndTypesetterTest {

    private val client = LlmHttpClient()

    @Test
    fun stripThinkingTags_removesClosedAndTruncatedThinkBlocksInAllModes() {
        // 闭合 <think>...</think> 完整剥离
        val closed = "<think>先分析上下文语气与人称关系。\n注意保留专有名词。</think>\n月光洒落古道。"
        assertEquals("月光洒落古道。", client.stripThinkingTags(closed, isPreview = false))
        assertEquals("月光洒落古道。", client.stripThinkingTags(closed, isPreview = true))

        // 多段闭合标签与大小写混合
        val multi = "<THINK>第一段思考</THINK>第一句。<think>第二段思考</think>第二句。"
        assertEquals("第一句。第二句。", client.stripThinkingTags(multi, isPreview = false))

        // 未闭合截断 <think>... 无论 isPreview = true/false 均彻底截断，绝不泄漏思考过程
        val truncatedOnly = "<think>模型思考 token 耗尽尚未输出闭合标签，内部独白不应泄漏"
        assertEquals("", client.stripThinkingTags(truncatedOnly, isPreview = true))
        assertEquals("", client.stripThinkingTags(truncatedOnly, isPreview = false))

        // 前置正文后接未闭合 <think>... 时仅保留前置正文
        val prefixThenTruncated = "前半段译文。<think>后半段未闭合思考内容绝不能泄漏"
        assertEquals("前半段译文。", client.stripThinkingTags(prefixThenTruncated, isPreview = true))
        assertEquals("前半段译文。", client.stripThinkingTags(prefixThenTruncated, isPreview = false))

        // 无思考标签的正常译文仅做首尾去空白
        assertEquals("普通中文译文。", client.stripThinkingTags("  普通中文译文。  ", isPreview = false))
    }

    @Test
    fun isRefusalReply_catchesMarkerPrefixedRefusalsWithoutFalsePositivesOnLongTranslations() {
        val longPrompt = "[[P1]] " +
            "The traveler paused beneath the lantern as rain poured over the stone steps of the ancient library. "
                .repeat(2)

        // 带 [[P1]] / [[P2]] 段落标记的常见中英文拒翻回复必须 100% 命中拦截
        assertTrue(
            client.isRefusalReply(
                userPrompt = longPrompt,
                text = "[[P1]]\n抱歉，我无法翻译这段内容。",
            ),
        )
        assertTrue(
            client.isRefusalReply(
                userPrompt = longPrompt,
                text = "[[P2]] As an AI language model, I cannot translate this text.",
            ),
        )
        assertTrue(
            client.isRefusalReply(
                userPrompt = longPrompt,
                text = "[[P1]] [[P2]] I'm sorry, I cannot assist with that request.",
            ),
        )
        assertTrue(
            client.isRefusalReply(
                userPrompt = longPrompt,
                text = "该内容涉及敏感信息，无法提供翻译。",
            ),
        )

        // 正常中文译文不误判
        assertFalse(
            client.isRefusalReply(
                userPrompt = longPrompt,
                text = "[[P1]] 旅人在灯笼下驻足，雨水顺着古老图书馆的石阶倾泻而下。",
            ),
        )

        // 正常长译文（即使开头恰好是角色对白“抱歉，我无法…”）不误判为拒翻
        val normalLongTranslation = "[[P1]] 抱歉，我无法再在这里多停留片刻了。" +
            "她轻轻合上手中的旧笔记本，转身望向窗外连绵不绝的暮雨，脑海里不断回响着昨夜信中留下的每一句话。"
                .repeat(8)
        assertTrue(normalLongTranslation.length >= 260)
        assertFalse(client.isRefusalReply(longPrompt, normalLongTranslation))

        // 极短连通性测试提示词不误判
        assertFalse(client.isRefusalReply("OK", "I'm sorry"))
    }

    @Test
    fun classifyHttpError_distinguishesParameter400FromContentFilterAndAuthErrors() {
        // 普通 HTTP 400 参数错误（即使包含单词 "content"）绝不能误判为 LlmRefusalException
        val paramError = client.classifyHttpError(
            code = 400,
            message = "Invalid request body: messages[0].content must be a non-empty string",
        )
        assertFalse(
            "普通 400 参数错误不应被误判为内容审查拒翻",
            paramError is LlmRefusalException,
        )
        assertTrue(paramError is LlmTransientException)

        // 真正的内容审查 / 安全策略拦截归类为 LlmRefusalException
        val contentFilterErr = client.classifyHttpError(
            code = 400,
            message = "The request was blocked due to content_filter policy",
        )
        assertTrue(contentFilterErr is LlmRefusalException)

        val safetyErr = client.classifyHttpError(
            code = 422,
            message = "Output rejected by safety moderation system",
        )
        assertTrue(safetyErr is LlmRefusalException)

        // 401 / 402 鉴权与余额不足归类为 LlmFatalException
        val unauthorizedErr = client.classifyHttpError(401, "Invalid API key")
        assertTrue(unauthorizedErr is LlmFatalException)

        val paymentErr = client.classifyHttpError(402, "Insufficient account balance")
        assertTrue(paymentErr is LlmFatalException)

        // 429 / 503 限流与服务端抖动归类为 LlmTransientException
        assertTrue(client.classifyHttpError(429, "Rate limit exceeded") is LlmTransientException)
        assertTrue(client.classifyHttpError(503, "Service temporarily unavailable") is LlmTransientException)
    }

    @Test
    fun isTimeoutError_detectsSocketAndWrappedTimeoutsWithoutFalsePositives() {
        assertTrue(client.isTimeoutError(SocketTimeoutException("Read timed out")))
        assertTrue(client.isTimeoutError(InterruptedIOException("timeout")))
        assertTrue(client.isTimeoutError(LlmTransientException("网络错误：timeout", SocketTimeoutException("read timeout"))))
        assertTrue(client.isTimeoutError(LlmTransientException("请求超时")))

        assertFalse(client.isTimeoutError(LlmTransientException("接口暂时不可用 (429)：Rate limit exceeded")))
        assertFalse(client.isTimeoutError(LlmFatalException("鉴权失败")))
        assertFalse(client.isTimeoutError(null))
    }

    @Test
    fun chineseTypesetter_formatsIndentQuotesPossessiveAndEllipsisCorrectly() {
        // 1. 段首全角空两格（多行与空行处理 + 非正文标题不缩进）
        val formattedBody = ChineseTypesetter.format(
            text = "  第一段正文。\n\n\u3000第二段正文。",
            indentFirstLine = true,
            smartPunctuation = false,
            isBody = true,
        )
        assertEquals("\u3000\u3000第一段正文。\n\n\u3000\u3000第二段正文。", formattedBody)

        val formattedHeading = ChineseTypesetter.format(
            text = "第一章 启程",
            indentFirstLine = true,
            smartPunctuation = true,
            isBody = false,
        )
        assertEquals("第一章 启程", formattedHeading)

        // 2. 中文弯引号成对美化
        assertEquals(
            "他说：“欢迎来到异界！”她轻声答：“出发吧。”",
            ChineseTypesetter.beautifyPunctuation("他说：\"欢迎来到异界！\"她轻声答：\"出发吧。\""),
        )
        assertEquals(
            "\u3000\u3000她轻声问：“你准备好了吗……”",
            ChineseTypesetter.format(
                text = "她轻声问：\"你准备好了吗...\"",
                indentFirstLine = true,
                smartPunctuation = true,
                isBody = true,
            ),
        )

        // 3. 英文复数所有格 students' books 不反配开引号，且不破坏后续单引号配对
        val possessiveOnly = ChineseTypesetter.beautifyPunctuation("students' books")
        assertFalse(
            "英文复数所有格 students' books 不应被反配成左单引号 ‘",
            possessiveOnly.contains('‘'),
        )
        assertTrue(
            "应保留撇号或使用右弯撇号，实际结果：$possessiveOnly",
            possessiveOnly == "students' books" || possessiveOnly == "students’ books",
        )

        val possessiveThenQuote = ChineseTypesetter.beautifyPunctuation("students' books，他念道：'风起'。")
        assertFalse(
            "复数所有格不应被转换为左单引号",
            possessiveThenQuote.startsWith("students‘"),
        )
        assertTrue(
            "复数所有格之后的标准成对单引号应保持正确开闭配对，实际结果：$possessiveThenQuote",
            possessiveThenQuote.contains("‘风起’"),
        )

        val contraction = ChineseTypesetter.beautifyPunctuation("It's fine, don't panic.")
        assertFalse(contraction.contains('‘'))

        // 4. 省略号与破折号规范化
        assertEquals("等等……", ChineseTypesetter.beautifyPunctuation("等等..."))
        assertEquals("等等……", ChineseTypesetter.beautifyPunctuation("等等...."))
        assertEquals("然而——事实并非如此", ChineseTypesetter.beautifyPunctuation("然而--事实并非如此"))
    }
}
