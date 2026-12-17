package com.yiyue.reader

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.yiyue.reader.domain.contract.AppContainer
import com.yiyue.reader.domain.model.Book
import com.yiyue.reader.domain.model.BookLanguage
import com.yiyue.reader.domain.model.BookStatus
import com.yiyue.reader.domain.model.ChapterContent
import com.yiyue.reader.domain.model.ContentBlock
import com.yiyue.reader.domain.model.TextKind
import java.util.UUID
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 真机 / 模拟器 Compose 冒烟测试：
 * 覆盖冷启动 -> 底部导航切换 -> 书架进入阅读器并流畅滚动/翻页的关键用户路径。
 */
@RunWith(AndroidJUnit4::class)
class YiYueComposeSmokeTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun coldStart_rendersMainTabsAndSwitchesCleanly() {
        composeRule.onNodeWithText("书架").assertIsDisplayed()
        composeRule.onNodeWithText("逛书").assertIsDisplayed()
        composeRule.onNodeWithText("任务与设置").assertIsDisplayed()

        // 切换到「任务与设置」并验证核心配置项渲染
        composeRule.onNodeWithText("任务与设置").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("启用备用接口自动兜底").fetchSemanticsNodes().isNotEmpty()
        }

        // 切换到「逛书」再返回「书架」
        composeRule.onNodeWithText("逛书").performClick()
        composeRule.onNodeWithText("书架").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("书架").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun bookshelfToReader_opensTranslatedChapterAndScrollsSmoothly() {
        val db = AppContainer.internalDatabase()
            ?: error("AppContainer.internalDatabase() should be initialized on MainActivity launch")
        val bookId = "smoke-${UUID.randomUUID().toString().take(8)}"
        val bookTitleZh = "冒烟测试小说-$bookId"
        val firstParaZh = "晨雾轻轻拂过石桥，旅人停下脚步听着远处的钟声。"

        try {
            db.upsertBook(
                Book(
                    id = bookId,
                    titleZh = bookTitleZh,
                    titleOriginal = "Smoke Test Novel",
                    author = "SmokeTester",
                    sourceSite = "local",
                    sourceUrl = "local://$bookId",
                    language = BookLanguage.ENGLISH,
                    status = BookStatus.COMPLETED,
                    tags = listOf("测试"),
                    isPrivate = false,
                    totalChapters = 1,
                    translatedChapters = 1,
                    readingChapterIndex = 0,
                    readingParagraphIndex = 0,
                    readingChapterTitle = "第一章 晨雾",
                    inShelf = true,
                    lastReadAt = System.currentTimeMillis() + 10_000L,
                ),
            )
            val blocks = (0 until 12).map { idx ->
                ContentBlock.Text(
                    index = idx,
                    original = "Paragraph $idx original prose line for reader smoke verification.",
                    translation = if (idx == 0) firstParaZh else "第 ${idx + 1} 段中文译文，用于验证阅读器排版与滚动流畅度。",
                    kind = TextKind.BODY,
                )
            }
            db.saveChapterContent(
                ChapterContent(
                    bookId = bookId,
                    chapterIndex = 0,
                    titleOriginal = "Chapter 1",
                    titleZh = "第一章 晨雾",
                    url = "local://$bookId/1",
                    blocks = blocks,
                    hasPrev = false,
                    hasNext = false,
                ),
                preserveExistingTranslations = false,
            )

            composeRule.waitUntil(timeoutMillis = 8_000L) {
                composeRule.onAllNodesWithText(bookTitleZh).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText(bookTitleZh).performClick()

            composeRule.waitUntil(timeoutMillis = 8_000L) {
                composeRule.onAllNodesWithText(firstParaZh, substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText(firstParaZh, substring = true)
                .assertIsDisplayed()
                .performTouchInput { swipeUp() }
        } finally {
            db.deleteBook(bookId)
        }
    }
}
