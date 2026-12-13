package com.yiyue.reader.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yiyue.reader.backend.net.YiYueCrashLogger
import com.yiyue.reader.domain.contract.AppContainer
import com.yiyue.reader.domain.model.ApiConfig
import com.yiyue.reader.domain.model.ApiProviders
import com.yiyue.reader.domain.model.BatchJob
import com.yiyue.reader.domain.model.BatchStatus
import com.yiyue.reader.domain.model.BookUsage
import com.yiyue.reader.domain.model.CacheStats
import com.yiyue.reader.domain.model.TranslationStyle
import com.yiyue.reader.domain.model.UsageStats
import com.yiyue.reader.ui.theme.LocalYiYuePalette
import com.yiyue.reader.ui.theme.YiYueIcons
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen() {
    val vm: SettingsViewModel = viewModel()
    val uiState by vm.uiState.collectAsStateWithLifecycle()

    val palette = LocalYiYuePalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val settings by AppContainer.settings.settings.collectAsStateWithLifecycle()
    val isUsingFallbackKeyStorage by AppContainer.settings.isUsingFallbackKeyStorage.collectAsStateWithLifecycle()
    val booksFlow = remember { AppContainer.bookshelf.observeBooks() }
    val jobsFlow = remember { AppContainer.batch.observeJobs() }
    val usageFlow = remember { AppContainer.settings.observeUsage() }
    val cacheStatsFlow = remember { AppContainer.settings.observeCacheStats() }
    val allBooks by booksFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val jobs by jobsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val usage by usageFlow.collectAsStateWithLifecycle(
        initialValue = UsageStats(0, 0, 0, 0, 0.0, emptyList(), 0L),
    )
    val cacheStats by cacheStatsFlow.collectAsStateWithLifecycle(initialValue = CacheStats())

    var lastCrashLog by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(context) {
        lastCrashLog = withContext(Dispatchers.IO) {
            runCatching { YiYueCrashLogger.readLastCrashLog(context) }.getOrNull()
                ?.takeIf { it.isNotBlank() }
        }
    }

    LaunchedEffect(uiState.statusMessage) {
        val msg = uiState.statusMessage ?: return@LaunchedEffect
        try {
            snackbarHostState.showSnackbar(msg)
        } finally {
            vm.clearStatusMessage(msg)
        }
    }

    // 二楼私密书架书籍 ID 集合：用于在账单明细与批量队列中兜底脱敏，避免历史数据泄漏私密书名
    val privateBookIds = remember(allBooks) {
        allBooks.asSequence().filter { it.isPrivate }.map { it.id }.toSet()
    }
    val displayPerBook = remember(usage.perBook, privateBookIds) {
        val publicItems = mutableListOf<BookUsage>()
        var privateChars = 0L
        var privateCost = 0.0
        var hasPrivate = false
        for (item in usage.perBook) {
            if (item.bookId in privateBookIds) {
                hasPrivate = true
                privateChars += item.translatedChars
                privateCost += item.costCny
            } else {
                publicItems.add(item)
            }
        }
        if (hasPrivate) {
            publicItems.add(
                BookUsage(
                    bookId = "__private_books_masked__",
                    title = "私密书架藏书（已隐身）",
                    translatedChars = privateChars,
                    costCny = privateCost,
                ),
            )
        }
        publicItems.sortedByDescending { it.translatedChars }
    }

    val shareLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) {
            vm.exportShareable(uri)
        }
    }

    val backupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) {
            vm.exportFullBackup(uri)
        }
    }

    val restoreLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            vm.importBackup(uri)
        }
    }

    Scaffold(
        containerColor = palette.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Text(
                    text = "任务与设置",
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.textPrimary,
                )
            }

            // 1. 锁屏 / 后台批量翻译任务面板
            item {
                SectionHeader("后台批量翻译任务")
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = palette.surface),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (jobs.isEmpty()) {
                            Text(
                                text = "当前没有批量任务。打开任意书籍的「章节目录 → 批量翻译」即可启动后台任务，支持锁屏或切去聊天时在通知栏持续翻译。",
                                fontSize = 13.sp,
                                color = palette.textSecondary,
                                lineHeight = 19.sp,
                            )
                        } else {
                            jobs.forEach { job ->
                                val displayJob = if (job.bookId in privateBookIds) {
                                    job.copy(
                                        bookTitle = "私密书架任务（已隐身）",
                                        currentChapterTitle = job.currentChapterTitle?.let { "私密章节（已隐身保护）" },
                                    )
                                } else {
                                    job
                                }
                                BatchJobCard(
                                    job = displayJob,
                                    onPause = { vm.pauseBatchJob(job.id) },
                                    onResume = { vm.resumeBatchJob(job.id) },
                                    onCancel = { vm.cancelBatchJob(job.id) },
                                )
                            }
                        }
                    }
                }
            }

            // 2. 字数与预估费用小账单
            item {
                SectionHeader("字数与预估花销账单")
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = palette.surface),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column {
                                Text(
                                    text = "¥ ${String.format(Locale.US, "%.2f", usage.estimatedCostCny)}",
                                    fontSize = 24.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = palette.accent,
                                )
                                Text(
                                    text = "已译 ${formatChars(usage.translatedChars)} · 原文 ${formatChars(usage.sourceChars)}",
                                    fontSize = 12.5.sp,
                                    color = palette.textSecondary,
                                )
                            }
                            TextButton(onClick = { vm.resetUsage() }) {
                                Text("清零统计")
                            }
                        }
                        if (displayPerBook.isNotEmpty()) {
                            HorizontalDivider(color = palette.divider)
                            displayPerBook.take(4).forEach { b ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = b.title,
                                        fontSize = 12.5.sp,
                                        color = palette.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                                    )
                                    Text(
                                        text = "${formatChars(b.translatedChars)} · ¥${String.format(Locale.US, "%.2f", b.costCny)}",
                                        fontSize = 12.sp,
                                        color = palette.textSecondary,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 2.5 翻译缓存与存储管理（区分已收书架 vs 未入书架临时翻译）
            item {
                SectionHeader("翻译缓存与存储管理")
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = palette.surface),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("已入书架小说（永久保留）", fontSize = 13.5.sp, color = palette.textPrimary)
                            Text(
                                text = "${cacheStats.shelfBooks} 本 · 已译 ${cacheStats.shelfTranslatedChapters} 章",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.accent,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("未入书架网页缓存（可清理）", fontSize = 13.5.sp, color = palette.textPrimary)
                            Text(
                                text = "${cacheStats.tempWebBooks} 本(${cacheStats.tempWebParagraphs}段) + 直译${cacheStats.inlineCachedParagraphs}段 · ${formatBytes(cacheStats.estimatedTempBytes)}",
                                fontSize = 12.sp,
                                color = palette.textSecondary,
                            )
                        }
                        Text(
                            text = "已收进「书架」或「私密书架」的小说译文永久保留，重开网页自动复用；仅在逛书时临时点「精读」或「直译」产生的内容可随时一键清空。",
                            fontSize = 12.sp,
                            color = palette.textSecondary,
                            lineHeight = 17.sp,
                        )
                        OutlinedButton(
                            onClick = { vm.clearUncollectedCache() },
                            enabled = !uiState.isClearingCache,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (uiState.isClearingCache) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(6.dp))
                                Text("正在清理缓存…")
                            } else {
                                Icon(YiYueIcons.CleaningServices, null, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("一键清理未入书架的翻译缓存")
                            }
                        }
                    }
                }
            }

            // 3. 主力接口 + 备用兜底接口
            item {
                SectionHeader("AI 翻译接口（主力 + 备用防拒翻）")
                if (isUsingFallbackKeyStorage) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = palette.badgeBg,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 10.dp),
                    ) {
                        Text(
                            text = "安全提醒：当前设备系统硬件密钥库（AndroidKeyStore）暂不可用，API 密钥已降级保存于应用私有存储（仅本应用沙盒可读）。重新保存一次配置后将自动尝试恢复硬件级加密。",
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            color = palette.badgeFg,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        )
                    }
                }
                ApiConfigCard(
                    title = "主力翻译接口（日常主力）",
                    config = settings.translation.primary,
                    slotState = uiState.primaryApi,
                    onFetchModels = { draft -> vm.fetchModels(ApiSlot.PRIMARY, draft) },
                    onTestConnection = { draft -> vm.testConnection(ApiSlot.PRIMARY, draft) },
                    onSaveConfig = { updated -> vm.saveApiConfig(ApiSlot.PRIMARY, updated) },
                )
                Spacer(Modifier.height(10.dp))
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = palette.surface),
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("启用备用接口自动兜底", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = palette.textPrimary)
                                Text("主力接口遇敏感词拒翻、截断或超时时，自动切备用接口补齐该段", fontSize = 12.sp, color = palette.textSecondary)
                            }
                            Switch(
                                checked = settings.translation.backupEnabled,
                                onCheckedChange = { enabled ->
                                    vm.updateSettings {
                                        it.copy(translation = it.translation.copy(backupEnabled = enabled))
                                    }
                                },
                            )
                        }
                    }
                }
                if (settings.translation.backupEnabled) {
                    Spacer(Modifier.height(10.dp))
                    ApiConfigCard(
                        title = "备用兜底接口（建议填海外/无过滤模型）",
                        config = settings.translation.backup,
                        slotState = uiState.backupApi,
                        onFetchModels = { draft -> vm.fetchModels(ApiSlot.BACKUP, draft) },
                        onTestConnection = { draft -> vm.testConnection(ApiSlot.BACKUP, draft) },
                        onSaveConfig = { updated -> vm.saveApiConfig(ApiSlot.BACKUP, updated) },
                    )
                }
            }

            // 4. 翻译文风与自动化
            item {
                SectionHeader("翻译文风与自动化")
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = palette.surface),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("一键切换翻译文风", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = palette.textPrimary)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            TranslationStyle.entries.forEach { st ->
                                FilterChip(
                                    selected = settings.translation.style == st,
                                    onClick = {
                                        vm.updateSettings {
                                            it.copy(translation = it.translation.copy(style = st))
                                        }
                                    },
                                    label = { Text(st.label, fontSize = 11.5.sp) },
                                    modifier = Modifier.weight(1f),
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = palette.accent,
                                        selectedLabelColor = palette.onAccent,
                                    ),
                                )
                            }
                        }
                        Text(
                            text = settings.translation.style.description,
                            fontSize = 12.sp,
                            color = palette.textSecondary,
                        )
                        HorizontalDivider(color = palette.divider)

                        SettingSwitchRow(
                            title = "新章开翻前 AI 预读术语与特色用语",
                            subtitle = "先通读全章提取非字面俚语/双关/专业术语（如 too blue=筋疲力竭），默认仅本章生效，可按需存入本书词典",
                            checked = settings.translation.preReadIdiomsBeforeTranslate,
                            onCheckedChange = { v ->
                                vm.updateSettings {
                                    it.copy(translation = it.translation.copy(preReadIdiomsBeforeTranslate = v))
                                }
                            },
                        )
                        SettingSwitchRow(
                            title = "读到 70% 时后台提前预翻下一章",
                            subtitle = "点下一章直接秒看中文，不用等",
                            checked = settings.translation.preloadNextChapter,
                            onCheckedChange = { v ->
                                vm.updateSettings { it.copy(translation = it.translation.copy(preloadNextChapter = v)) }
                            },
                        )
                        SettingSwitchRow(
                            title = "下拉发现连载更新后自动翻成熟肉",
                            subtitle = "只有你手动下拉刷新书架时才检查，平时绝不偷跑流量",
                            checked = settings.translation.autoTranslateUpdates,
                            onCheckedChange = { v ->
                                vm.updateSettings { it.copy(translation = it.translation.copy(autoTranslateUpdates = v)) }
                            },
                        )
                        SettingSwitchRow(
                            title = "自动汉化书名与章节标题",
                            subtitle = "保留外文原名作为副标题备查",
                            checked = settings.translation.translateTitles,
                            onCheckedChange = { v ->
                                vm.updateSettings { it.copy(translation = it.translation.copy(translateTitles = v)) }
                            },
                        )
                        SettingSwitchRow(
                            title = "启用流式实时出字",
                            subtitle = "翻译一句显示一句，如遇代理不兼容可关闭",
                            checked = settings.translation.stream,
                            onCheckedChange = { v ->
                                vm.updateSettings { it.copy(translation = it.translation.copy(stream = v)) }
                            },
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("并发路数", fontSize = 14.sp, color = palette.textPrimary)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(1, 2, 3).forEach { n ->
                                    FilterChip(
                                        selected = settings.translation.concurrency == n,
                                        onClick = {
                                            vm.updateSettings {
                                                it.copy(translation = it.translation.copy(concurrency = n))
                                            }
                                        },
                                        label = { Text("${n}路") },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 5. 外观、隐私保护与逛书设置
            item {
                SectionHeader("外观、隐私防护与逛书体验")
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = palette.surface),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            SettingSwitchRow(
                                title = "Material You 动态主题色",
                                subtitle = "按钮与导航强调色自动跟随系统壁纸取色，阅读正文纸感画布保持纯粹护眼",
                                checked = settings.reading.dynamicColor,
                                onCheckedChange = { v ->
                                    vm.updateSettings { it.copy(reading = it.reading.copy(dynamicColor = v)) }
                                },
                            )
                        }
                        SettingSwitchRow(
                            title = "切后台 / 多任务卡片自动模糊画面",
                            subtitle = "防止别人无意瞄到手机屏幕上的小说内容",
                            checked = settings.privacy.blurInRecents,
                            onCheckedChange = { v ->
                                vm.updateSettings { it.copy(privacy = it.privacy.copy(blurInRecents = v)) }
                            },
                        )
                        SettingSwitchRow(
                            title = "内置网页广告与弹窗拦截",
                            subtitle = "屏蔽小说站常见的横幅广告和乱跳窗口",
                            checked = settings.browser.adBlock,
                            onCheckedChange = { v ->
                                vm.updateSettings { it.copy(browser = it.browser.copy(adBlock = v)) }
                            },
                        )
                        SettingSwitchRow(
                            title = "内置网页夜间柔光暗色",
                            subtitle = "晚上逛白底目录页时自动压暗背景不刺眼",
                            checked = settings.browser.nightMode,
                            onCheckedChange = { v ->
                                vm.updateSettings { it.copy(browser = it.browser.copy(nightMode = v)) }
                            },
                        )
                    }
                }
            }

            // 6. WebDAV 云同步
            item {
                SectionHeader("WebDAV 云同步")
                WebDavSyncCard(
                    config = settings.webDav,
                    state = uiState.webDav,
                    onSaveConfig = { cfg -> vm.saveWebDavConfig(cfg) },
                    onTestConnection = { cfg -> vm.testWebDavConnection(cfg) },
                    onSmartSync = { cfg -> vm.smartSyncWebDav(cfg) },
                    onPush = { cfg -> vm.pushWebDav(cfg) },
                    onPullLatest = { cfg -> vm.pullWebDav(cfg) },
                    onOpenSnapshots = { cfg -> vm.openWebDavSnapshots(cfg) },
                )
            }

            // 7. 分享、数据备份与维护
            item {
                SectionHeader("数据备份与维护")
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = palette.surface),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { shareLauncher.launch("yiyue-share-rules-glossary.json") },
                            enabled = !uiState.isBusyBackup,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Rounded.Share, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("脱敏分享网站规则与词典给书友")
                        }
                        Text(
                            text = "分享包会自动剥离你的 API 密钥、私密书架与浏览历史，放心发给朋友。",
                            fontSize = 12.sp,
                            color = palette.textSecondary,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = { backupLauncher.launch("yiyue-full-backup.json") },
                                enabled = !uiState.isBusyBackup,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(YiYueIcons.Backup, null, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("完整备份")
                            }
                            OutlinedButton(
                                onClick = { restoreLauncher.launch(arrayOf("application/json", "*/*")) },
                                enabled = !uiState.isBusyBackup,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(YiYueIcons.Restore, null, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("恢复备份")
                            }
                        }

                        if (uiState.isBusyBackup) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = uiState.backupBusyLabel ?: "正在处理数据备份…",
                                    fontSize = 12.sp,
                                    color = palette.accent,
                                )
                                LinearProgressIndicator(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(4.dp)
                                        .clip(RoundedCornerShape(999.dp)),
                                    color = palette.accent,
                                    trackColor = palette.surfaceVariant,
                                )
                            }
                        }

                        HorizontalDivider(color = palette.divider, modifier = Modifier.padding(vertical = 4.dp))

                        Text(
                            text = "本地诊断日志",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.textPrimary,
                        )
                        val crashSnapshot = lastCrashLog
                        if (crashSnapshot.isNullOrBlank()) {
                            Text(
                                text = "运行稳定，暂无异常崩溃记录",
                                fontSize = 12.sp,
                                color = palette.textSecondary,
                            )
                        } else {
                            Text(
                                text = "检测到最近一次异常退出快照（已自动脱敏处理，不含密钥与密码）。",
                                fontSize = 12.sp,
                                color = palette.textSecondary,
                                lineHeight = 17.sp,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        if (clipboard != null) {
                                            clipboard.setPrimaryClip(ClipData.newPlainText("yiyue_crash_log", crashSnapshot))
                                            vm.postStatusMessage("已复制脱敏诊断日志，不含 API Key 与密码")
                                        } else {
                                            vm.postStatusMessage("当前设备暂不支持剪贴板服务")
                                        }
                                    },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(YiYueIcons.ContentCopy, null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(5.dp))
                                    Text("复制脱敏诊断日志", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                TextButton(
                                    onClick = {
                                        scope.launch {
                                            withContext(Dispatchers.IO) {
                                                runCatching { YiYueCrashLogger.clearCrashLogs(context) }
                                            }
                                            lastCrashLog = null
                                            vm.postStatusMessage("已清除本地诊断日志")
                                        }
                                    },
                                ) {
                                    Icon(YiYueIcons.DeleteOutline, null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(3.dp))
                                    Text("清除")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (uiState.webDav.showSnapshotsSheet) {
        WebDavSnapshotsBottomSheet(
            isLoading = uiState.webDav.isLoadingSnapshots,
            snapshots = uiState.webDav.snapshots,
            onSelectSnapshot = { snap -> vm.pullWebDav(settings.webDav, snap.fileName) },
            onDismiss = { vm.dismissWebDavSnapshots() },
        )
    }
}

@Composable
private fun SectionHeader(title: String) {
    val palette = LocalYiYuePalette.current
    Text(
        text = title,
        fontSize = 13.5.sp,
        fontWeight = FontWeight.SemiBold,
        color = palette.accent,
        modifier = Modifier.padding(bottom = 6.dp, start = 2.dp),
    )
}

@Composable
private fun BatchJobCard(
    job: BatchJob,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
) {
    val palette = LocalYiYuePalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = job.bookTitle,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
            )
            Text("${job.status.label} · ${job.doneChapters}/${job.totalChapters}章", fontSize = 12.sp, color = palette.accent)
        }
        job.currentChapterTitle?.let {
            Text("当前：$it", fontSize = 12.sp, color = palette.textSecondary)
        }
        LinearProgressIndicator(
            progress = { job.fraction },
            modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(RoundedCornerShape(999.dp)),
            color = palette.accent,
            trackColor = palette.surfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (job.status == BatchStatus.RUNNING) {
                TextButton(onClick = onPause) {
                    Icon(YiYueIcons.Pause, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("暂停")
                }
            } else if (job.status == BatchStatus.PAUSED || job.status == BatchStatus.FAILED) {
                TextButton(onClick = onResume) {
                    Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("继续")
                }
            }
            TextButton(onClick = onCancel) {
                Icon(YiYueIcons.Cancel, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("移除")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ApiConfigCard(
    title: String,
    config: ApiConfig,
    slotState: ApiSlotState,
    onFetchModels: (ApiConfig) -> Unit,
    onTestConnection: (ApiConfig) -> Unit,
    onSaveConfig: (ApiConfig) -> Unit,
) {
    val palette = LocalYiYuePalette.current

    var providerId by rememberSaveable(config.providerId, config.baseUrl, config.model) { mutableStateOf(config.providerId) }
    var baseUrl by rememberSaveable(config.providerId, config.baseUrl, config.model) { mutableStateOf(config.baseUrl) }
    var model by rememberSaveable(config.providerId, config.baseUrl, config.model) { mutableStateOf(config.model) }
    var apiKey by remember(config) { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    var providerMenuExpanded by remember { mutableStateOf(false) }
    var modelMenuExpanded by remember { mutableStateOf(false) }
    val modelsList = slotState.models
    val statusText = slotState.statusText ?: if (config.hasKey) "已安全保存密钥" else "未配置密钥"

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = palette.surface),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = palette.textPrimary)

            ExposedDropdownMenuBox(
                expanded = providerMenuExpanded,
                onExpandedChange = { providerMenuExpanded = !providerMenuExpanded },
            ) {
                OutlinedTextField(
                    value = ApiProviders.byId(providerId).name,
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("服务商预设") },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = providerMenuExpanded) },
                    modifier = Modifier
                        .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                        .fillMaxWidth(),
                )
                ExposedDropdownMenu(
                    expanded = providerMenuExpanded,
                    onDismissRequest = { providerMenuExpanded = false },
                ) {
                    ApiProviders.all.forEach { p ->
                        DropdownMenuItem(
                            text = { Text(p.name) },
                            onClick = {
                                providerId = p.id
                                if (p.baseUrl.isNotBlank()) baseUrl = p.baseUrl
                                if (p.defaultModel.isNotBlank()) model = p.defaultModel
                                providerMenuExpanded = false
                            },
                        )
                    }
                }
            }

            OutlinedTextField(
                value = baseUrl,
                onValueChange = { baseUrl = it },
                label = { Text("API Base URL") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                label = { Text("API Key") },
                placeholder = { Text(if (config.hasKey) "已加密保存，留空则保持不变" else "sk-...") },
                singleLine = true,
                visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showKey = !showKey }) {
                        Icon(
                            imageVector = if (showKey) YiYueIcons.VisibilityOff else YiYueIcons.Visibility,
                            contentDescription = "显示/隐藏密钥",
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )

            ExposedDropdownMenuBox(
                expanded = modelMenuExpanded && modelsList.isNotEmpty(),
                onExpandedChange = { if (modelsList.isNotEmpty()) modelMenuExpanded = !modelMenuExpanded },
            ) {
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it },
                    label = { Text("模型名称") },
                    singleLine = true,
                    trailingIcon = {
                        if (modelsList.isNotEmpty()) {
                            ExposedDropdownMenuDefaults.TrailingIcon(expanded = modelMenuExpanded)
                        }
                    },
                    modifier = Modifier
                        .menuAnchor(MenuAnchorType.PrimaryEditable)
                        .fillMaxWidth(),
                )
                ExposedDropdownMenu(
                    expanded = modelMenuExpanded && modelsList.isNotEmpty(),
                    onDismissRequest = { modelMenuExpanded = false },
                ) {
                    modelsList.forEach { m ->
                        DropdownMenuItem(
                            text = { Text(m) },
                            onClick = { model = m; modelMenuExpanded = false },
                        )
                    }
                }
            }

            val draftConfig = ApiConfig(
                providerId = providerId,
                baseUrl = baseUrl.trim(),
                model = model.trim(),
                apiKey = apiKey.trim().ifEmpty { config.apiKey },
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = { onFetchModels(draftConfig) },
                    enabled = !slotState.isBusy,
                    modifier = Modifier.weight(1f),
                ) { Text("拉取模型") }

                OutlinedButton(
                    onClick = { onTestConnection(draftConfig) },
                    enabled = !slotState.isBusy,
                    modifier = Modifier.weight(1f),
                ) { Text("测速连通") }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(statusText, fontSize = 12.sp, color = palette.textSecondary, modifier = Modifier.weight(1f))
                TextButton(onClick = {
                    onSaveConfig(draftConfig)
                    apiKey = ""
                }) {
                    Icon(YiYueIcons.AutoAwesome, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("保存配置")
                }
            }
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val palette = LocalYiYuePalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, fontSize = 14.sp, color = palette.textPrimary)
            Text(subtitle, fontSize = 12.sp, color = palette.textSecondary, lineHeight = 16.sp)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private fun formatChars(chars: Long): String = when {
    chars >= 10_000 -> "${String.format(Locale.US, "%.1f", chars / 10_000.0)} 万字"
    else -> "$chars 字"
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> "${String.format(Locale.US, "%.1f", bytes / (1024.0 * 1024.0))} MB"
    bytes >= 1024 -> "${(bytes / 1024)} KB"
    else -> "$bytes B"
}
