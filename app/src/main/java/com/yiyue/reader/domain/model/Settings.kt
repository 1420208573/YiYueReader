package com.yiyue.reader.domain.model

/** 阅读主题（同时作为整个 App 的配色） */
enum class ReaderThemeMode(val label: String) {
    AUTO("跟随系统"), LIGHT("清爽浅色"), SEPIA("羊皮纸护眼"), DARK("柔和深灰"), OLED("纯黑 OLED")
}

enum class ReaderFont(val label: String) {
    SANS("清晰黑体"), SERIF("书卷宋体"), CUSTOM("导入字体（如楷体）")
}

enum class PageMode(val label: String) { SCROLL("上下滚动"), PAGED("左右翻页") }

enum class DisplayMode(val label: String) {
    /** 默认：只显示干净中文，轻点某段展开外文原句 */
    TRANSLATED("纯净中文"),
    BILINGUAL("上下双语"),
    ORIGINAL("仅原文"),
}

enum class TranslationStyle(val label: String, val description: String) {
    LITERARY("细腻文学风", "保留文学性与修辞，语言典雅细腻"),
    LIGHT_NOVEL("日系轻小说风", "保留日式语感与称谓，吐槽轻快"),
    WEB_NOVEL("通俗网文风", "通俗流畅、节奏明快，读起来最省力"),
}

data class ReadingPrefs(
    val theme: ReaderThemeMode = ReaderThemeMode.AUTO,
    val font: ReaderFont = ReaderFont.SERIF,
    /** 导入后复制到 App 私有目录的字体文件绝对路径 */
    val customFontPath: String? = null,
    val customFontName: String? = null,
    val fontSizeSp: Float = 19f,
    val lineHeight: Float = 1.8f,
    val paragraphSpacingDp: Int = 14,
    /** 中文译文段首空两格 */
    val indentFirstLine: Boolean = true,
    /** 英文直引号自动转中文弯引号、省略号规范 */
    val smartPunctuation: Boolean = true,
    val pageMode: PageMode = PageMode.SCROLL,
    val volumeKeyPaging: Boolean = true,
    val displayMode: DisplayMode = DisplayMode.TRANSLATED,
    val keepScreenOn: Boolean = true,
    /** Android 12+ 启用 Material You 动态主题色（界面强调色随壁纸，阅读画布保持纸感） */
    val dynamicColor: Boolean = false,
    /** 书架视图：false 为信息卡片列表，true 为双列封面宫格 */
    val bookshelfGrid: Boolean = false,
)

data class ApiConfig(
    val providerId: String = "deepseek",
    val baseUrl: String = "https://api.deepseek.com/v1",
    val model: String = "deepseek-chat",
    /** 第二阶段后端负责用 Android Keystore 加密保存，界面永不回显明文 */
    val apiKey: String = "",
) {
    val hasKey: Boolean get() = apiKey.isNotBlank()

    override fun toString(): String {
        val maskedKey = if (apiKey.isBlank()) "" else "***"
        return "ApiConfig(providerId=$providerId, baseUrl=$baseUrl, model=$model, apiKey=$maskedKey)"
    }
}

data class TranslationPrefs(
    val primary: ApiConfig = ApiConfig(),
    val backup: ApiConfig = ApiConfig(
        providerId = "openrouter",
        baseUrl = "https://openrouter.ai/api/v1",
        model = "google/gemini-2.5-flash",
    ),
    /** 主力接口拒翻 / 截断 / 超时时自动改用备用接口补译 */
    val backupEnabled: Boolean = true,
    val style: TranslationStyle = TranslationStyle.LITERARY,
    val concurrency: Int = 2,
    val chunkSize: Int = 2000,
    val stream: Boolean = true,
    /** 读到本章约 70% 时后台预翻下一章 */
    val preloadNextChapter: Boolean = true,
    /** 下拉刷新发现连载更新后，自动把新章节翻成熟肉 */
    val autoTranslateUpdates: Boolean = true,
    /** 书名与章节标题也汉化 */
    val translateTitles: Boolean = true,
    /** 新章节正式翻译前，先由 AI 通读全章提取非字面俚语/双关/设定词供确认 */
    val preReadIdiomsBeforeTranslate: Boolean = true,
)

data class BrowserPrefs(
    val adBlock: Boolean = true,
    val nightMode: Boolean = false,
)

data class PrivacyPrefs(
    /** 切到后台 / 多任务卡片时模糊画面 */
    val blurInRecents: Boolean = true,
)

data class AppSettings(
    val reading: ReadingPrefs = ReadingPrefs(),
    val translation: TranslationPrefs = TranslationPrefs(),
    val browser: BrowserPrefs = BrowserPrefs(),
    val privacy: PrivacyPrefs = PrivacyPrefs(),
)

data class ApiProvider(val id: String, val name: String, val baseUrl: String, val defaultModel: String)

/** 服务商预设（沿用原脚本） */
object ApiProviders {
    val all: List<ApiProvider> = listOf(
        ApiProvider("deepseek", "DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat"),
        ApiProvider("siliconflow", "硅基流动 SiliconFlow", "https://api.siliconflow.cn/v1", "deepseek-ai/DeepSeek-V3"),
        ApiProvider("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", "deepseek/deepseek-chat"),
        ApiProvider("gemini", "Google Gemini（兼容）", "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-2.5-flash"),
        ApiProvider("openai", "OpenAI", "https://api.openai.com/v1", "gpt-4o-mini"),
        ApiProvider("moonshot", "Kimi（月之暗面）", "https://api.moonshot.cn/v1", "moonshot-v1-8k"),
        ApiProvider("zhipu", "智谱 GLM", "https://open.bigmodel.cn/api/paas/v4", "glm-4-flash"),
        ApiProvider("custom", "自定义（OpenAI 兼容）", "", ""),
    )

    fun byId(id: String): ApiProvider = all.firstOrNull { it.id == id } ?: all.last()
}
