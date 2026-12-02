package com.yiyue.reader.ui.browser

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.BookmarkAdded
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.yiyue.reader.backend.extractor.SiteRules
import com.yiyue.reader.domain.contract.AppContainer
import com.yiyue.reader.domain.contract.JsEvaluator
import com.yiyue.reader.domain.model.AppSettings
import com.yiyue.reader.domain.model.Bookmark
import com.yiyue.reader.domain.model.PageAnalysis
import com.yiyue.reader.domain.model.TranslationEvent
import com.yiyue.reader.ui.theme.LocalYiYuePalette
import java.io.ByteArrayInputStream
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

data class BlockedRedirectNotice(
    val host: String,
    val url: String,
    val id: Long = System.nanoTime(),
)

/**
 * 跨底部导航栏持久化的内置浏览器会话状态：
 * 切去「书架」或「任务与设置」再切回「逛书」时，完整保留当前 WebView、滚动位置、登录态与直译内容。
 */
class BrowserSessionState {
    var activeUrl by mutableStateOf<String?>(null)
    var urlInput by mutableStateOf("")
    var pageTitle by mutableStateOf("")
    var loadProgress by mutableFloatStateOf(0f)
    var isLoading by mutableStateOf(false)
    var canGoBack by mutableStateOf(false)
    var pageAnalysis by mutableStateOf<PageAnalysis?>(null)

    var isInlineTranslating by mutableStateOf(false)
    var isInlineActive by mutableStateOf(false)
    var inlineProgress by mutableFloatStateOf(0f)
    var inlineStatusText by mutableStateOf("")
    var isActionBusy by mutableStateOf(false)
    var isWebViewDestroyed by mutableStateOf(false)
    var renderCrashNotice by mutableStateOf<String?>(null)
    var blockedRedirect by mutableStateOf<BlockedRedirectNotice?>(null)
    var inlineJob: Job? = null
    var spaAnalyzeJob: Job? = null
    var webViewRef by mutableStateOf<WebView?>(null)
    var lastHistoryUrl: String = ""

    val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    fun cancelInline() {
        inlineJob?.cancel()
        inlineJob = null
        isInlineActive = false
        isInlineTranslating = false
        inlineProgress = 0f
        inlineStatusText = ""
    }

    fun closeToHome() {
        cancelInline()
        spaAnalyzeJob?.cancel()
        spaAnalyzeJob = null
        activeUrl = null
        urlInput = ""
        pageTitle = ""
        pageAnalysis = null
        blockedRedirect = null
        canGoBack = false
        lastHistoryUrl = ""
        val wv = webViewRef
        webViewRef = null
        isWebViewDestroyed = true
        if (wv != null) {
            (wv.parent as? ViewGroup)?.removeView(wv)
            runCatching { wv.stopLoading() }
            runCatching { wv.destroy() }
        }
    }

    fun destroyAll() {
        closeToHome()
        sessionScope.cancel()
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserScreen(
    session: BrowserSessionState,
    incomingSharedUrl: String?,
    onConsumeSharedUrl: () -> Unit,
    onOpenReader: (bookId: String, chapterIndex: Int) -> Unit,
) {
    val palette = LocalYiYuePalette.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val snackbarHostState = remember { SnackbarHostState() }

    val settings by AppContainer.settings.settings.collectAsState(initial = AppSettings())
    val bookmarks by AppContainer.bookmarks.observeBookmarks().collectAsState(initial = emptyList())

    var showAddBookmarkDialog by remember { mutableStateOf(false) }
    var showAiRepairDialog by remember { mutableStateOf(false) }
    var isRepairingSite by remember { mutableStateOf(false) }
    var repairResultMsg by remember { mutableStateOf<String?>(null) }

    val jsEvaluator = remember(session.webViewRef, session.isWebViewDestroyed) {
        JsEvaluator { script ->
            if (session.isWebViewDestroyed) return@JsEvaluator ""
            val wv = session.webViewRef ?: return@JsEvaluator ""
            wv.evalJs(script) { session.isWebViewDestroyed || session.webViewRef !== wv }
        }
    }

    fun navigateTo(raw: String) {
        val normalized = normalizeUserUrl(raw)
        if (normalized.isBlank()) return
        focusManager.clearFocus()
        session.cancelInline()
        session.pageAnalysis = null
        session.urlInput = normalized
        session.activeUrl = normalized
        if (session.isWebViewDestroyed) {
            session.isWebViewDestroyed = false
        } else {
            session.webViewRef?.loadUrl(normalized)
        }
    }

    // 接收从其他浏览器「系统分享」过来的网址
    LaunchedEffect(incomingSharedUrl) {
        val shared = incomingSharedUrl?.trim()
        if (!shared.isNullOrEmpty()) {
            navigateTo(shared)
            onConsumeSharedUrl()
        }
    }

    // 渲染进程异常恢复提示
    LaunchedEffect(session.renderCrashNotice) {
        val notice = session.renderCrashNotice ?: return@LaunchedEffect
        session.renderCrashNotice = null
        snackbarHostState.showSnackbar(notice)
    }

    // 拦截非手势恶意跨站广告跳转提示（支持一键放行）
    LaunchedEffect(session.blockedRedirect) {
        val blocked = session.blockedRedirect ?: return@LaunchedEffect
        session.blockedRedirect = null
        val res = snackbarHostState.showSnackbar(
            message = "已拦截自动广告跳转：${blocked.host}",
            actionLabel = "仍要打开",
            duration = SnackbarDuration.Long,
        )
        if (res == SnackbarResult.ActionPerformed) {
            navigateTo(blocked.url)
        }
    }

    // 夜间柔光模式实时注入 / 移除 CSS
    LaunchedEffect(settings.browser.nightMode, session.activeUrl, session.isWebViewDestroyed) {
        if (session.isWebViewDestroyed) return@LaunchedEffect
        val wv = session.webViewRef ?: return@LaunchedEffect
        if (session.activeUrl != null) {
            applyNightModeCss(wv, settings.browser.nightMode, AppContainer.webBridge.nightModeCss())
        }
    }

    BackHandler(enabled = session.activeUrl != null) {
        val wv = session.webViewRef
        if (wv != null && !session.isWebViewDestroyed && wv.canGoBack()) {
            session.cancelInline()
            wv.goBack()
        } else {
            session.closeToHome()
        }
    }

    val isBookmarked = remember(bookmarks, session.activeUrl) {
        val active = session.activeUrl ?: return@remember false
        val cleanActive = SiteRules.cleanUrl(active)
        bookmarks.any { SiteRules.cleanUrl(it.url) == cleanActive }
    }

    Scaffold(
        containerColor = palette.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding(),
        ) {
            // 顶部极细进度条（网页加载或原网页直译流式进度）
            val topProgress = when {
                session.isInlineTranslating -> session.inlineProgress.coerceIn(0.05f, 1f)
                session.isLoading -> session.loadProgress.coerceIn(0.05f, 1f)
                else -> 0f
            }
            if (topProgress > 0f) {
                LinearProgressIndicator(
                    progress = { topProgress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp),
                    color = palette.accent,
                    trackColor = Color.Transparent,
                )
            }

            // 主内容区：无预设敏感站的干净首页 或 跨标签持久网页 WebView
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (session.activeUrl == null) {
                    CleanBrowserHome(
                        urlInput = session.urlInput,
                        onUrlInputChange = { session.urlInput = it },
                        onSearchOrOpen = { navigateTo(session.urlInput) },
                        bookmarks = bookmarks,
                        onOpenBookmark = { navigateTo(it.url) },
                        onDeleteBookmark = { bm -> scope.launch { AppContainer.bookmarks.remove(bm.url) } },
                        onShowAddBookmark = { showAddBookmarkDialog = true },
                    )
                } else if (session.isWebViewDestroyed) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = "网页渲染进程已重置",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "刚才网页内核出现异常，已自动释放资源以保护应用稳定。",
                            fontSize = 13.sp,
                            color = palette.textSecondary,
                        )
                        Spacer(Modifier.height(16.dp))
                        Button(
                            onClick = {
                                session.cancelInline()
                                session.isWebViewDestroyed = false
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = palette.accent,
                                contentColor = palette.onAccent,
                            ),
                        ) {
                            Icon(Icons.Rounded.Refresh, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("重新加载页面")
                        }
                    }
                } else {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            val existing = session.webViewRef
                            if (existing != null && !session.isWebViewDestroyed) {
                                (existing.parent as? ViewGroup)?.removeView(existing)
                                existing
                            } else {
                                WebView(ctx).apply {
                                    val wv = this
                                    layoutParams = ViewGroup.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                    )
                                    this.settings.apply {
                                        javaScriptEnabled = true
                                        domStorageEnabled = true
                                        databaseEnabled = true
                                        allowFileAccess = false
                                        allowContentAccess = false
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                            safeBrowsingEnabled = true
                                        }
                                        useWideViewPort = true
                                        loadWithOverviewMode = true
                                        builtInZoomControls = true
                                        displayZoomControls = false
                                        setSupportMultipleWindows(false)
                                    }
                                    SiteRules.runtimeWebViewUa = this.settings.userAgentString
                                    CookieManager.getInstance().apply {
                                        setAcceptCookie(true)
                                        setAcceptThirdPartyCookies(wv, true)
                                    }
                                    webChromeClient = object : WebChromeClient() {
                                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                            session.loadProgress = newProgress / 100f
                                            session.isLoading = newProgress in 1..99
                                        }

                                        override fun onReceivedTitle(view: WebView?, title: String?) {
                                            if (!title.isNullOrBlank()) session.pageTitle = title
                                        }
                                    }
                                    webViewClient = object : WebViewClient() {
                                        override fun shouldInterceptRequest(
                                            view: WebView?,
                                            request: WebResourceRequest?,
                                        ): WebResourceResponse? {
                                            val reqUrl = request?.url?.toString() ?: return null
                                            if (AppContainer.settings.settings.value.browser.adBlock &&
                                                AppContainer.webBridge.shouldBlockRequest(reqUrl)
                                            ) {
                                                return WebResourceResponse(
                                                    "text/plain",
                                                    "utf-8",
                                                    ByteArrayInputStream(ByteArray(0)),
                                                )
                                            }
                                            return super.shouldInterceptRequest(view, request)
                                        }

                                        override fun shouldOverrideUrlLoading(
                                            view: WebView?,
                                            request: WebResourceRequest?,
                                        ): Boolean {
                                            val reqUri = request?.url ?: return true
                                            val scheme = reqUri.scheme?.lowercase() ?: return true
                                            if (scheme != "http" && scheme != "https") return true

                                            val adBlockEnabled = AppContainer.settings.settings.value.browser.adBlock
                                            if (adBlockEnabled && request.isForMainFrame && !request.hasGesture()) {
                                                val currentUrl = session.activeUrl
                                                if (!currentUrl.isNullOrBlank() && currentUrl.startsWith("http", ignoreCase = true)) {
                                                    val currentHost = runCatching { Uri.parse(currentUrl).host.orEmpty().lowercase() }.getOrDefault("")
                                                    val targetHost = reqUri.host.orEmpty().lowercase()
                                                    if (currentHost.isNotEmpty() &&
                                                        targetHost.isNotEmpty() &&
                                                        extractRootDomain(targetHost) != extractRootDomain(currentHost) &&
                                                        !isAllowedAuthOrSecurityHost(targetHost)
                                                    ) {
                                                        session.blockedRedirect = BlockedRedirectNotice(
                                                            host = targetHost,
                                                            url = reqUri.toString(),
                                                        )
                                                        return true
                                                    }
                                                }
                                            }
                                            return false
                                        }

                                        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                            session.isLoading = true
                                            if (!url.isNullOrBlank() && url != "about:blank") {
                                                session.activeUrl = url
                                                session.urlInput = url
                                                session.lastHistoryUrl = url
                                            }
                                            session.canGoBack = view?.canGoBack() == true
                                            session.cancelInline()
                                            session.pageAnalysis = null
                                        }

                                        override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                                            super.doUpdateVisitedHistory(view, url, isReload)
                                            if (isReload || url.isNullOrBlank() || url == "about:blank") return
                                            session.canGoBack = view?.canGoBack() == true
                                            // 动态 SPA 网站（如 React/Next.js/Vue/Pixiv/Kakuyomu）阶梯式识别（420ms / 1.3s / 2.7s）
                                            if (url != session.lastHistoryUrl) {
                                                session.lastHistoryUrl = url
                                                session.activeUrl = url
                                                session.urlInput = url
                                                session.cancelInline()
                                                session.spaAnalyzeJob?.cancel()
                                                if (view != null) {
                                                    session.spaAnalyzeJob = session.sessionScope.launch {
                                                        val eval = JsEvaluator { js ->
                                                            if (session.isWebViewDestroyed || session.webViewRef !== view) ""
                                                            else view.evalJs(js) { session.isWebViewDestroyed || session.webViewRef !== view }
                                                        }
                                                        for (waitMs in listOf(420L, 900L, 1400L)) {
                                                            delay(waitMs)
                                                            if (session.isWebViewDestroyed || session.webViewRef !== view) return@launch
                                                            if (session.activeUrl != url) return@launch
                                                            val res = AppContainer.webBridge.analyzePage(url, eval)
                                                            session.pageAnalysis = res
                                                            if (res.isNovelChapter) break
                                                        }
                                                    }
                                                }
                                            }
                                        }

                                        override fun onPageFinished(view: WebView?, url: String?) {
                                            session.isLoading = false
                                            runCatching { CookieManager.getInstance().flush() }
                                            if (!url.isNullOrBlank() && url != "about:blank") {
                                                session.activeUrl = url
                                                session.urlInput = url
                                                session.lastHistoryUrl = url
                                            }
                                            session.canGoBack = view?.canGoBack() == true
                                            if (view != null && !session.isWebViewDestroyed && !url.isNullOrBlank() && url != "about:blank") {
                                                applyNightModeCss(
                                                    view,
                                                    AppContainer.settings.settings.value.browser.nightMode,
                                                    AppContainer.webBridge.nightModeCss(),
                                                )
                                                session.spaAnalyzeJob?.cancel()
                                                session.spaAnalyzeJob = session.sessionScope.launch {
                                                    val eval = JsEvaluator { js ->
                                                        if (session.isWebViewDestroyed || session.webViewRef !== view) ""
                                                        else view.evalJs(js) { session.isWebViewDestroyed || session.webViewRef !== view }
                                                    }
                                                    for (waitMs in listOf(0L, 900L, 1400L)) {
                                                        if (waitMs > 0L) delay(waitMs)
                                                        if (session.isWebViewDestroyed || session.webViewRef !== view) return@launch
                                                        if (session.activeUrl != url) return@launch
                                                        val res = AppContainer.webBridge.analyzePage(url, eval)
                                                        session.pageAnalysis = res
                                                        if (res.isNovelChapter) break
                                                    }
                                                }
                                            }
                                        }

                                        override fun onRenderProcessGone(
                                            view: WebView?,
                                            detail: RenderProcessGoneDetail?,
                                        ): Boolean {
                                            session.cancelInline()
                                            session.spaAnalyzeJob?.cancel()
                                            session.spaAnalyzeJob = null
                                            session.isLoading = false
                                            session.pageAnalysis = null
                                            session.isWebViewDestroyed = true
                                            session.webViewRef = null
                                            if (view != null) {
                                                (view.parent as? ViewGroup)?.removeView(view)
                                                runCatching { view.destroy() }
                                            }
                                            session.renderCrashNotice = "网页渲染进程异常，已自动重置，请点击重新加载"
                                            return true
                                        }
                                    }
                                    session.isWebViewDestroyed = false
                                    session.webViewRef = this
                                    session.activeUrl?.let { loadUrl(it) }
                                }
                            }
                        },
                        update = { wv ->
                            if (!session.isWebViewDestroyed && wv === session.webViewRef) {
                                runCatching { wv.onResume() }
                                session.canGoBack = wv.canGoBack()
                            }
                        },
                        onRelease = { wv ->
                            // 切换底部标签时仅从旧容器卸下并暂停省电，保留 WebView 实例不销毁
                            (wv.parent as? ViewGroup)?.removeView(wv)
                            if (!session.isWebViewDestroyed && wv === session.webViewRef) {
                                runCatching { wv.onPause() }
                            }
                        },
                    )
                }
            }

            // 全部整合在屏幕最底部的单手操作栏（无悬浮球遮挡）
            Surface(
                color = palette.surface,
                shadowElevation = 6.dp,
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(color = palette.divider, thickness = 0.5.dp)

                    if (session.activeUrl != null) {
                        val isChapter = session.pageAnalysis?.isNovelChapter == true
                        val readChipBg by animateColorAsState(
                            targetValue = if (isChapter) palette.accent else palette.surfaceVariant,
                            label = "readChipBg",
                        )
                        val readChipFg by animateColorAsState(
                            targetValue = if (isChapter) palette.onAccent else palette.textPrimary,
                            label = "readChipFg",
                        )

                        // 核心动作行：精读 / 直译 / 收书架 / 柔光 / 书签
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            BottomActionPill(
                                icon = Icons.Rounded.MenuBook,
                                label = "精读",
                                containerColor = readChipBg,
                                contentColor = readChipFg,
                                modifier = Modifier.weight(1.1f),
                                onClick = {
                                    val url = session.activeUrl ?: return@BottomActionPill
                                    scope.launch {
                                        if (session.isActionBusy) return@launch
                                        val result = try {
                                            session.isActionBusy = true
                                            runCatching {
                                                AppContainer.webBridge.openForReading(url, jsEvaluator)
                                            }
                                        } finally {
                                            session.isActionBusy = false
                                        }
                                        result.onSuccess { target ->
                                            onOpenReader(target.bookId, target.chapterIndex)
                                        }.onFailure { err ->
                                            snackbarHostState.showSnackbar("打开精读失败：${err.message ?: "请刷新页面后重试"}")
                                        }
                                    }
                                },
                            )

                            BottomActionPill(
                                icon = Icons.Rounded.Translate,
                                label = if (session.isInlineActive) "收起直译" else "直译",
                                containerColor = if (session.isInlineActive) palette.accent.copy(alpha = 0.16f) else palette.surfaceVariant,
                                contentColor = if (session.isInlineActive) palette.accent else palette.textPrimary,
                                modifier = Modifier.weight(1.1f),
                                onClick = {
                                    val url = session.activeUrl ?: return@BottomActionPill
                                    if (session.isInlineActive) {
                                        session.cancelInline()
                                        session.sessionScope.launch { AppContainer.webBridge.stopInlineTranslation(jsEvaluator) }
                                    } else {
                                        session.cancelInline()
                                        session.isInlineActive = true
                                        session.isInlineTranslating = true
                                        session.inlineProgress = 0.1f
                                        session.inlineJob = session.sessionScope.launch {
                                            AppContainer.webBridge.startInlineTranslation(url, jsEvaluator).collect { ev ->
                                                when (ev) {
                                                    is TranslationEvent.Progress -> {
                                                        session.inlineProgress = if (ev.total > 0) ev.done.toFloat() / ev.total else 1f
                                                    }
                                                    is TranslationEvent.Finished -> {
                                                        session.isInlineTranslating = false
                                                        session.inlineStatusText = ""
                                                    }
                                                    is TranslationEvent.Failed -> {
                                                        session.isInlineTranslating = false
                                                        session.inlineStatusText = ev.message
                                                        if (session.inlineProgress <= 0.1f) {
                                                            session.isInlineActive = false
                                                            session.inlineProgress = 0f
                                                        }
                                                        scope.launch { snackbarHostState.showSnackbar(ev.message) }
                                                    }
                                                    else -> Unit
                                                }
                                            }
                                        }
                                    }
                                },
                            )

                            BottomActionPill(
                                icon = Icons.Rounded.Add,
                                label = "收书架",
                                containerColor = palette.surfaceVariant,
                                contentColor = palette.textPrimary,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    val url = session.activeUrl ?: return@BottomActionPill
                                    scope.launch {
                                        if (session.isActionBusy) return@launch
                                        val result = try {
                                            session.isActionBusy = true
                                            runCatching {
                                                AppContainer.webBridge.addToBookshelf(url, jsEvaluator)
                                            }
                                        } finally {
                                            session.isActionBusy = false
                                        }
                                        result.onSuccess { book ->
                                            snackbarHostState.showSnackbar("已将《${book.displayTitle}》收入书架")
                                        }.onFailure { err ->
                                            snackbarHostState.showSnackbar("收书架失败：${err.message ?: "请检查网页加载状态"}")
                                        }
                                    }
                                },
                            )

                            IconButton(
                                onClick = {
                                    repairResultMsg = null
                                    showAiRepairDialog = true
                                },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.AutoAwesome,
                                    contentDescription = "AI 修复提取",
                                    tint = if (session.pageAnalysis?.hasCustomPatch == true || !isChapter) palette.accent else palette.textSecondary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }

                            IconButton(
                                onClick = {
                                    scope.launch {
                                        AppContainer.settings.update {
                                            it.copy(browser = it.browser.copy(nightMode = !it.browser.nightMode))
                                        }
                                    }
                                },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DarkMode,
                                    contentDescription = "网页柔光暗色",
                                    tint = if (settings.browser.nightMode) palette.accent else palette.textSecondary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }

                            IconButton(
                                onClick = {
                                    val url = session.activeUrl ?: return@IconButton
                                    val cleanActive = SiteRules.cleanUrl(url)
                                    val matched = bookmarks.firstOrNull { SiteRules.cleanUrl(it.url) == cleanActive }
                                    scope.launch {
                                        if (matched != null) {
                                            AppContainer.bookmarks.remove(matched.url)
                                            snackbarHostState.showSnackbar("已移除书签")
                                        } else {
                                            AppContainer.bookmarks.add(session.pageTitle.ifBlank { url }, url)
                                            snackbarHostState.showSnackbar("已添加到我的书签")
                                        }
                                    }
                                },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    imageVector = if (isBookmarked) Icons.Rounded.BookmarkAdded else Icons.Rounded.BookmarkAdd,
                                    contentDescription = "书签",
                                    tint = if (isBookmarked) palette.accent else palette.textSecondary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }

                    // 底部网址栏 + 后退 + 首页 + 刷新（大拇指舒适区）
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        IconButton(
                            onClick = {
                                val wv = session.webViewRef
                                if (wv != null && !session.isWebViewDestroyed && wv.canGoBack()) {
                                    session.cancelInline()
                                    wv.goBack()
                                } else {
                                    session.closeToHome()
                                }
                            },
                            enabled = session.activeUrl != null || session.canGoBack,
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "后退",
                                tint = if (session.activeUrl != null) palette.textPrimary else palette.textSecondary.copy(alpha = 0.4f),
                            )
                        }

                        IconButton(
                            onClick = { session.closeToHome() },
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Home,
                                contentDescription = "逛书首页",
                                tint = palette.textPrimary,
                            )
                        }

                        // 底部网址/搜索输入框
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp),
                            shape = RoundedCornerShape(999.dp),
                            color = palette.surfaceVariant,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Public,
                                    contentDescription = null,
                                    tint = palette.textSecondary,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Box(modifier = Modifier.weight(1f)) {
                                    if (session.urlInput.isEmpty()) {
                                        Text(
                                            text = "输入网址或搜索小说…",
                                            fontSize = 13.5.sp,
                                            color = palette.textSecondary,
                                            maxLines = 1,
                                        )
                                    }
                                    BasicTextField(
                                        value = session.urlInput,
                                        onValueChange = { session.urlInput = it },
                                        singleLine = true,
                                        textStyle = TextStyle(
                                            color = palette.textPrimary,
                                            fontSize = 13.5.sp,
                                        ),
                                        cursorBrush = SolidColor(palette.accent),
                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                                        keyboardActions = KeyboardActions(onGo = { navigateTo(session.urlInput) }),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                                if (session.urlInput.isNotEmpty()) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "清空",
                                        tint = palette.textSecondary,
                                        modifier = Modifier
                                            .size(16.dp)
                                            .clickable { session.urlInput = "" },
                                    )
                                }
                            }
                        }

                        IconButton(
                            onClick = {
                                if (session.activeUrl != null) {
                                    if (session.isWebViewDestroyed) {
                                        session.cancelInline()
                                        session.isWebViewDestroyed = false
                                    } else if (session.isLoading) {
                                        session.webViewRef?.stopLoading()
                                    } else {
                                        session.cancelInline()
                                        session.webViewRef?.reload()
                                    }
                                } else if (session.urlInput.isNotBlank()) {
                                    navigateTo(session.urlInput)
                                }
                            },
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(
                                imageVector = if (session.activeUrl != null) {
                                    if (session.isLoading) Icons.Rounded.Close else Icons.Rounded.Refresh
                                } else {
                                    Icons.Rounded.Search
                                },
                                contentDescription = if (session.activeUrl != null) "刷新" else "前往",
                                tint = palette.textPrimary,
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAddBookmarkDialog) {
        AddBookmarkDialog(
            onConfirm = { title, url ->
                scope.launch {
                    AppContainer.bookmarks.add(title, normalizeUserUrl(url))
                }
                showAddBookmarkDialog = false
            },
            onDismiss = { showAddBookmarkDialog = false },
        )
    }

    if (showAiRepairDialog && session.activeUrl != null) {
        val curUrl = session.activeUrl!!
        val host = remember(curUrl) { runCatching { Uri.parse(curUrl).host.orEmpty() }.getOrDefault(curUrl) }
        AlertDialog(
            onDismissRequest = { if (!isRepairingSite) showAiRepairDialog = false },
            title = { Text("AI 自动识别与提取优化") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("当前站点：$host", fontSize = 13.sp, color = palette.textSecondary)
                    Text(
                        text = buildString {
                            val pa = session.pageAnalysis
                            if (pa == null) {
                                append("正在等待页面解析…")
                            } else if (pa.isAgeGate) {
                                append("检测到站点年龄/安全确认页（点「精读」可自动尝试穿透，或确认年龄后点下方 AI 优化）")
                            } else {
                                append("当前识别：${pa.bookTitle ?: pa.title ?: "未命名"} · 共 ${pa.paragraphCount} 段正文")
                                if (pa.hasCustomPatch) append("（已启用 AI 适配补丁）")
                            }
                        },
                        fontSize = 13.sp,
                        color = palette.textPrimary,
                        lineHeight = 19.sp,
                    )
                    repairResultMsg?.let { msg ->
                        Text(
                            text = msg,
                            fontSize = 12.5.sp,
                            color = palette.accent,
                            lineHeight = 18.sp,
                        )
                    }
                    Button(
                        onClick = {
                            scope.launch {
                                isRepairingSite = true
                                repairResultMsg = "正在请求 AI 分析网页结构并生成提取规则…"
                                runCatching {
                                    val msg = AppContainer.webBridge.repairSiteWithAi(curUrl, jsEvaluator)
                                    session.pageAnalysis = AppContainer.webBridge.analyzePage(curUrl, jsEvaluator)
                                    repairResultMsg = msg
                                }.onFailure { err ->
                                    repairResultMsg = "AI 修复失败：${err.message ?: "请检查设置中的 API Key"}"
                                }
                                isRepairingSite = false
                            }
                        },
                        enabled = !isRepairingSite,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.accent,
                            contentColor = palette.onAccent,
                        ),
                    ) {
                        if (isRepairingSite) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = palette.onAccent,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("AI 诊断分析中…")
                        } else {
                            Icon(Icons.Rounded.AutoAwesome, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("AI 自动识别并优化此站提取")
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                isRepairingSite = true
                                val msg = AppContainer.webBridge.resetSiteRule(curUrl, jsEvaluator)
                                session.pageAnalysis = AppContainer.webBridge.analyzePage(curUrl, jsEvaluator)
                                repairResultMsg = msg
                                isRepairingSite = false
                            }
                        },
                        enabled = !isRepairingSite,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("恢复此站默认提取规则")
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showAiRepairDialog = false
                        scope.launch {
                            if (session.isActionBusy) return@launch
                            val result = try {
                                session.isActionBusy = true
                                runCatching {
                                    AppContainer.webBridge.openForReading(curUrl, jsEvaluator)
                                }
                            } finally {
                                session.isActionBusy = false
                            }
                            result.onSuccess { target ->
                                onOpenReader(target.bookId, target.chapterIndex)
                            }.onFailure { err ->
                                snackbarHostState.showSnackbar("打开精读失败：${err.message ?: "请刷新重试"}")
                            }
                        }
                    },
                    enabled = !isRepairingSite,
                ) { Text("立即精读") }
            },
            dismissButton = {
                TextButton(
                    onClick = { showAiRepairDialog = false },
                    enabled = !isRepairingSite,
                ) { Text("关闭") }
            },
        )
    }
}

@Composable
private fun CleanBrowserHome(
    urlInput: String,
    onUrlInputChange: (String) -> Unit,
    onSearchOrOpen: () -> Unit,
    bookmarks: List<Bookmark>,
    onOpenBookmark: (Bookmark) -> Unit,
    onDeleteBookmark: (Bookmark) -> Unit,
    onShowAddBookmark: () -> Unit,
) {
    val palette = LocalYiYuePalette.current

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Column {
                Text(
                    text = "逛书",
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.textPrimary,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "干净无预设的内置浏览器，支持记忆登录态、拦截广告与柔光夜览",
                    fontSize = 13.sp,
                    color = palette.textSecondary,
                )
            }
        }

        item {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = palette.surface),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = onUrlInputChange,
                        placeholder = { Text("粘贴小说网址，或输入关键词搜索") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { onSearchOrOpen() }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        onClick = onSearchOrOpen,
                        enabled = urlInput.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.accent,
                            contentColor = palette.onAccent,
                        ),
                    ) {
                        Icon(Icons.Rounded.Language, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("打开网页")
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "我的书签",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                )
                TextButton(onClick = onShowAddBookmark) {
                    Icon(Icons.Rounded.Add, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("添加书签")
                }
            }
        }

        if (bookmarks.isEmpty()) {
            item {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = palette.surfaceVariant.copy(alpha = 0.6f)),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoStories,
                            contentDescription = null,
                            tint = palette.textSecondary,
                            modifier = Modifier.size(32.dp),
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "暂无收藏的书签",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.textPrimary,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "默认不预置任何网站。打开常看的页面后点右下角书签图标即可收藏，或从手机浏览器点「分享 → 译阅」直接打开。",
                            fontSize = 12.5.sp,
                            color = palette.textSecondary,
                            lineHeight = 18.sp,
                        )
                    }
                }
            }
        } else {
            items(bookmarks, key = { it.id }) { bm ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onOpenBookmark(bm) },
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = palette.surface),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = bm.title,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = bm.url,
                                fontSize = 12.sp,
                                color = palette.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(onClick = { onDeleteBookmark(bm) }) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = "删除书签",
                                tint = palette.textSecondary,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BottomActionPill(
    icon: ImageVector,
    label: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        modifier = modifier
            .height(36.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = containerColor,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text(
                text = label,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                color = contentColor,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun AddBookmarkDialog(
    onConfirm: (title: String, url: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var title by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("添加书签") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("书签名称") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("网址") },
                    placeholder = { Text("https://...") },
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(title.ifBlank { url }, url) },
                enabled = url.isNotBlank(),
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

private fun normalizeUserUrl(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    if (trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true)
    ) {
        return trimmed
    }
    if ('.' in trimmed && ' ' !in trimmed) {
        return "https://$trimmed"
    }
    return "https://www.bing.com/search?q=${Uri.encode(trimmed)}"
}

private val SECOND_LEVEL_TLDS = setOf(
    "co.jp", "ne.jp", "or.jp", "ac.jp", "go.jp",
    "co.uk", "org.uk", "ac.uk", "gov.uk",
    "com.cn", "net.cn", "org.cn", "gov.cn",
    "com.tw", "org.tw", "com.hk", "com.au", "com.br", "co.kr",
)

private fun extractRootDomain(host: String): String {
    val clean = host.lowercase().trimEnd('.')
    val parts = clean.split('.').filter { it.isNotEmpty() }
    if (parts.size <= 2) return clean
    val lastTwo = "${parts[parts.size - 2]}.${parts[parts.size - 1]}"
    return if (lastTwo in SECOND_LEVEL_TLDS && parts.size >= 3) {
        "${parts[parts.size - 3]}.$lastTwo"
    } else {
        lastTwo
    }
}

private fun isAllowedAuthOrSecurityHost(host: String): Boolean {
    val lower = host.lowercase().trimEnd('.')
    if (lower == "cloudflare.com" || lower.endsWith(".cloudflare.com") ||
        lower == "challenges.cloudflare.com" ||
        lower == "accounts.google.com" ||
        lower == "appleid.apple.com" ||
        lower == "hcaptcha.com" || lower.endsWith(".hcaptcha.com") ||
        lower == "recaptcha.net" || lower.endsWith(".recaptcha.net")
    ) {
        return true
    }
    if (lower.startsWith("login.") || lower.startsWith("auth.") || lower.startsWith("oauth.")) {
        return true
    }
    val labels = lower.split('.')
    return labels.any { it == "login" || it == "auth" || it == "oauth" || it == "sso" || it == "signin" }
}

private fun applyNightModeCss(webView: WebView, enabled: Boolean, css: String) {
    val script = if (enabled) {
        val quoted = JSONObject.quote(css)
        """
        (function(){
          var s=document.getElementById('yiyue-night-style');
          if(!s){s=document.createElement('style');s.id='yiyue-night-style';(document.head||document.documentElement).appendChild(s);}
          s.textContent=$quoted;
        })();
        """.trimIndent()
    } else {
        "document.getElementById('yiyue-night-style')?.remove();"
    }
    runCatching { webView.evaluateJavascript(script, null) }
}

private suspend fun WebView.evalJs(
    script: String,
    isDestroyed: () -> Boolean = { false },
): String {
    if (isDestroyed()) return ""
    return withTimeoutOrNull(8_000L) {
        suspendCancellableCoroutine { cont ->
            if (isDestroyed()) {
                if (cont.isActive) cont.resume("")
                return@suspendCancellableCoroutine
            }
            val posted = runCatching {
                post {
                    if (!cont.isActive || isDestroyed()) {
                        if (cont.isActive) cont.resume("")
                        return@post
                    }
                    runCatching {
                        evaluateJavascript(script) { value ->
                            if (cont.isActive) cont.resume(value ?: "")
                        }
                    }.onFailure {
                        if (cont.isActive) cont.resume("")
                    }
                }
            }.getOrDefault(false)
            if (!posted && cont.isActive) {
                cont.resume("")
            }
        }
    } ?: ""
}
