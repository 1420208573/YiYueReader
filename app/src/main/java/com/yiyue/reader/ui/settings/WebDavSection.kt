package com.yiyue.reader.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yiyue.reader.domain.model.WebDavPrefs
import com.yiyue.reader.domain.model.WebDavPresets
import com.yiyue.reader.domain.model.WebDavRemoteSnapshot
import com.yiyue.reader.ui.theme.LocalYiYuePalette
import com.yiyue.reader.ui.theme.YiYueIcons
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WebDavSyncCard(
    config: WebDavPrefs,
    state: WebDavUiState,
    onSaveConfig: (WebDavPrefs) -> Unit,
    onTestConnection: (WebDavPrefs) -> Unit,
    onSmartSync: (WebDavPrefs) -> Unit,
    onPush: (WebDavPrefs) -> Unit,
    onPullLatest: (WebDavPrefs) -> Unit,
    onOpenSnapshots: (WebDavPrefs) -> Unit,
) {
    val palette = LocalYiYuePalette.current
    val matchedPreset = remember(config.serverUrl) { WebDavPresets.matchByUrl(config.serverUrl) }

    var presetId by rememberSaveable(config.serverUrl) { mutableStateOf(matchedPreset.id) }
    var serverUrl by rememberSaveable(config.serverUrl) { mutableStateOf(config.serverUrl) }
    var remoteDir by rememberSaveable(config.remoteDir) { mutableStateOf(config.remoteDir.ifBlank { "YiYueReader" }) }
    var username by rememberSaveable(config.username) { mutableStateOf(config.username) }
    var passwordInput by remember(config) { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var presetMenuExpanded by remember { mutableStateOf(false) }

    val selectedPreset = remember(presetId) {
        WebDavPresets.all.firstOrNull { it.id == presetId } ?: WebDavPresets.all.last()
    }
    val draftConfig = WebDavPrefs(
        serverUrl = serverUrl.trim(),
        username = username.trim(),
        password = passwordInput.trim().ifEmpty { config.password },
        remoteDir = remoteDir.trim().ifBlank { "YiYueReader" },
        lastSyncAt = config.lastSyncAt,
        lastSyncSummary = config.lastSyncSummary,
    )

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = palette.surface),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "跨设备同步书架、阅读进度、章节译文、世界观与专属词典（密码采用硬件级加密存储）。",
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = palette.textSecondary,
            )

            ExposedDropdownMenuBox(
                expanded = presetMenuExpanded,
                onExpandedChange = { presetMenuExpanded = !presetMenuExpanded },
            ) {
                OutlinedTextField(
                    value = selectedPreset.name,
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("网盘预设") },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = presetMenuExpanded) },
                    modifier = Modifier
                        .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                        .fillMaxWidth(),
                )
                ExposedDropdownMenu(
                    expanded = presetMenuExpanded,
                    onDismissRequest = { presetMenuExpanded = false },
                ) {
                    WebDavPresets.all.forEach { preset ->
                        DropdownMenuItem(
                            text = { Text(preset.name) },
                            onClick = {
                                presetId = preset.id
                                if (preset.serverUrl.isNotBlank()) {
                                    serverUrl = preset.serverUrl
                                }
                                presetMenuExpanded = false
                            },
                        )
                    }
                }
            }

            Text(
                text = selectedPreset.hint,
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                color = palette.textSecondary,
            )

            OutlinedTextField(
                value = serverUrl,
                onValueChange = { serverUrl = it },
                label = { Text("WebDAV 服务器地址") },
                placeholder = { Text("https://dav.jianguoyun.com/dav/") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("账号 / 邮箱") },
                    singleLine = true,
                    modifier = Modifier.weight(1.3f),
                )
                OutlinedTextField(
                    value = remoteDir,
                    onValueChange = { remoteDir = it },
                    label = { Text("云端目录") },
                    singleLine = true,
                    modifier = Modifier.weight(0.9f),
                )
            }

            OutlinedTextField(
                value = passwordInput,
                onValueChange = { passwordInput = it },
                label = { Text("应用专用密码") },
                placeholder = { Text(if (config.hasPassword) "已加密保存，留空则保持不变" else "填入 WebDAV 应用密码") },
                singleLine = true,
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showPassword = !showPassword }) {
                        Icon(
                            imageVector = if (showPassword) YiYueIcons.VisibilityOff else YiYueIcons.Visibility,
                            contentDescription = "显示/隐藏密码",
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = { onTestConnection(draftConfig) },
                    enabled = !state.isBusy,
                    modifier = Modifier.weight(1f),
                ) { Text("测试连接") }

                OutlinedButton(
                    onClick = {
                        onSaveConfig(draftConfig)
                        passwordInput = ""
                    },
                    enabled = !state.isBusy,
                    modifier = Modifier.weight(1f),
                ) { Text("保存配置") }
            }

            HorizontalDivider(color = palette.divider)

            Button(
                onClick = {
                    passwordInput = ""
                    onSmartSync(draftConfig)
                },
                enabled = !state.isBusy && draftConfig.isConfigured,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = palette.accent,
                    contentColor = palette.onAccent,
                ),
            ) {
                if (state.isBusy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = palette.onAccent,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(state.busyLabel ?: "同步中…", maxLines = 1, overflow = TextOverflow.Ellipsis)
                } else {
                    Icon(Icons.Rounded.Refresh, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("智能双向同步（先合并云端，再回传最新）")
                }
            }

            if (state.isBusy) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(999.dp)),
                    color = palette.accent,
                    trackColor = palette.surfaceVariant,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        passwordInput = ""
                        onPush(draftConfig)
                    },
                    enabled = !state.isBusy && draftConfig.isConfigured,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(YiYueIcons.Backup, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("仅上传", fontSize = 12.sp, maxLines = 1)
                }
                OutlinedButton(
                    onClick = {
                        passwordInput = ""
                        onPullLatest(draftConfig)
                    },
                    enabled = !state.isBusy && draftConfig.isConfigured,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(YiYueIcons.Restore, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("仅拉取", fontSize = 12.sp, maxLines = 1)
                }
                TextButton(
                    onClick = {
                        passwordInput = ""
                        onOpenSnapshots(draftConfig)
                    },
                    enabled = !state.isBusy && draftConfig.isConfigured,
                ) {
                    Text("历史快照", fontSize = 12.sp, maxLines = 1)
                }
            }

            val statusLine = state.statusText ?: if (config.lastSyncAt > 0L) {
                "上次同步（${formatSyncTime(config.lastSyncAt)}）：${config.lastSyncSummary}"
            } else if (config.isConfigured) {
                "已配置 WebDAV，点击上方按钮即可开始跨端同步"
            } else {
                "尚未配置 WebDAV 云同步"
            }
            Text(
                text = statusLine,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = palette.textSecondary,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WebDavSnapshotsBottomSheet(
    isLoading: Boolean,
    snapshots: List<WebDavRemoteSnapshot>,
    onSelectSnapshot: (WebDavRemoteSnapshot) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalYiYuePalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "云端历史备份快照",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary,
            )
            Text(
                text = "点选任意云端快照即可下载并无损合并到本地书架（不会覆盖本地独有译文）。",
                fontSize = 12.sp,
                color = palette.textSecondary,
            )
            when {
                isLoading -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = palette.accent)
                        Spacer(Modifier.width(8.dp))
                        Text("正在读取云端目录…", fontSize = 13.sp, color = palette.textSecondary)
                    }
                }
                snapshots.isEmpty() -> {
                    Text(
                        text = "云端目录中暂无备份快照，请先执行一次上传或双向同步。",
                        fontSize = 13.sp,
                        color = palette.textSecondary,
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(320.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(snapshots, key = { it.fileName }) { snap ->
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { onSelectSnapshot(snap) },
                                shape = RoundedCornerShape(12.dp),
                                color = palette.surfaceVariant,
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                        Text(
                                            text = snap.fileName,
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = palette.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = buildString {
                                                if (snap.lastModifiedMillis > 0L) {
                                                    append(formatSyncTime(snap.lastModifiedMillis))
                                                } else {
                                                    append("时间未知")
                                                }
                                                if (snap.sizeBytes > 0L) {
                                                    append(" · ")
                                                    append(formatSnapshotSize(snap.sizeBytes))
                                                }
                                            },
                                            fontSize = 11.5.sp,
                                            color = palette.textSecondary,
                                        )
                                    }
                                    Text(
                                        text = "恢复合并",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = palette.accent,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatSyncTime(millis: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(millis))

private fun formatSnapshotSize(bytes: Long): String = when {
    bytes < 1024L -> "${bytes} B"
    bytes < 1024L * 1024L -> "${bytes / 1024L} KB"
    else -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
}
