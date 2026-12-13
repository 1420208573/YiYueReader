package com.yiyue.reader.ui.settings

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yiyue.reader.domain.contract.AppContainer
import com.yiyue.reader.domain.model.ApiConfig
import com.yiyue.reader.domain.model.AppSettings
import com.yiyue.reader.domain.model.WebDavPrefs
import com.yiyue.reader.domain.model.WebDavRemoteSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class ApiSlot {
    PRIMARY,
    BACKUP,
}

data class ApiSlotState(
    val models: List<String> = emptyList(),
    val statusText: String? = null,
    val isBusy: Boolean = false,
)

data class WebDavUiState(
    val isBusy: Boolean = false,
    val busyLabel: String? = null,
    val statusText: String? = null,
    val showSnapshotsSheet: Boolean = false,
    val isLoadingSnapshots: Boolean = false,
    val snapshots: List<WebDavRemoteSnapshot> = emptyList(),
)

data class SettingsUiState(
    val isBusyBackup: Boolean = false,
    val backupBusyLabel: String? = null,
    val isClearingCache: Boolean = false,
    val statusMessage: String? = null,
    val primaryApi: ApiSlotState = ApiSlotState(),
    val backupApi: ApiSlotState = ApiSlotState(),
    val webDav: WebDavUiState = WebDavUiState(),
) {
    fun slotState(slot: ApiSlot): ApiSlotState = when (slot) {
        ApiSlot.PRIMARY -> primaryApi
        ApiSlot.BACKUP -> backupApi
    }
}

/**
 * 设置页 ViewModel：
 * 托管脱敏分享、完整备份导出/恢复、清理未入书架缓存、拉取模型列表与连通性测速等长周期后台动作，
 * 避免打开系统文件选择器（SAF）或旋转屏幕导致备份导入/导出中途被取消。
 */
class SettingsViewModel : ViewModel() {

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    fun exportShareable(uri: Uri) {
        if (_uiState.value.isBusyBackup) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(isBusyBackup = true, backupBusyLabel = "正在生成脱敏分享包…")
            }
            try {
                val msg = AppContainer.settings.exportShareable(uri)
                _uiState.update { it.copy(statusMessage = msg) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                _uiState.update {
                    it.copy(statusMessage = "分享包导出失败：${err.message ?: "请检查写入权限"}")
                }
            } finally {
                _uiState.update { it.copy(isBusyBackup = false, backupBusyLabel = null) }
            }
        }
    }

    fun exportFullBackup(uri: Uri) {
        if (_uiState.value.isBusyBackup) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(isBusyBackup = true, backupBusyLabel = "正在导出完整备份…")
            }
            try {
                val msg = AppContainer.settings.exportFullBackup(uri)
                _uiState.update { it.copy(statusMessage = msg) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                _uiState.update {
                    it.copy(statusMessage = "完整备份导出失败：${err.message ?: "请检查存储空间"}")
                }
            } finally {
                _uiState.update { it.copy(isBusyBackup = false, backupBusyLabel = null) }
            }
        }
    }

    fun importBackup(uri: Uri) {
        if (_uiState.value.isBusyBackup) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(isBusyBackup = true, backupBusyLabel = "正在恢复备份数据…")
            }
            try {
                val msg = AppContainer.settings.importBackup(uri)
                _uiState.update { it.copy(statusMessage = msg) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                _uiState.update {
                    it.copy(statusMessage = "恢复备份失败：${err.message ?: "备份文件无效或已损坏"}")
                }
            } finally {
                _uiState.update { it.copy(isBusyBackup = false, backupBusyLabel = null) }
            }
        }
    }

    fun clearUncollectedCache() {
        if (_uiState.value.isClearingCache) return
        viewModelScope.launch {
            _uiState.update { it.copy(isClearingCache = true) }
            try {
                val msg = AppContainer.settings.clearUncollectedCache()
                _uiState.update { it.copy(statusMessage = msg) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                _uiState.update {
                    it.copy(statusMessage = "清理缓存失败：${err.message ?: "未知错误"}")
                }
            } finally {
                _uiState.update { it.copy(isClearingCache = false) }
            }
        }
    }

    fun fetchModels(slot: ApiSlot, config: ApiConfig) {
        if (_uiState.value.slotState(slot).isBusy) return
        viewModelScope.launch {
            updateSlot(slot) { it.copy(isBusy = true, statusText = "正在拉取模型列表…") }
            try {
                val fetched = AppContainer.settings.fetchModels(config)
                updateSlot(slot) {
                    it.copy(
                        models = fetched,
                        isBusy = false,
                        statusText = "已拉取 ${fetched.size} 个模型，点上方模型框可下拉选择",
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                updateSlot(slot) {
                    it.copy(
                        isBusy = false,
                        statusText = "拉取失败：${err.message ?: "请检查接口地址与密钥"}",
                    )
                }
            }
        }
    }

    fun testConnection(slot: ApiSlot, config: ApiConfig) {
        if (_uiState.value.slotState(slot).isBusy) return
        viewModelScope.launch {
            updateSlot(slot) { it.copy(isBusy = true, statusText = "正在测试连通性…") }
            try {
                val res = AppContainer.settings.testConnection(config)
                updateSlot(slot) { it.copy(isBusy = false, statusText = res.message) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                updateSlot(slot) {
                    it.copy(
                        isBusy = false,
                        statusText = "测速失败：${err.message ?: "请检查网络与接口配置"}",
                    )
                }
            }
        }
    }

    fun saveApiConfig(slot: ApiSlot, updated: ApiConfig) {
        viewModelScope.launch {
            runCatching {
                AppContainer.settings.update { current ->
                    when (slot) {
                        ApiSlot.PRIMARY -> current.copy(translation = current.translation.copy(primary = updated))
                        ApiSlot.BACKUP -> current.copy(translation = current.translation.copy(backup = updated))
                    }
                }
                val slotHint = if (updated.hasKey) "已安全保存密钥" else "配置已保存（未配置密钥）"
                val toast = if (slot == ApiSlot.PRIMARY) "主力接口配置已保存" else "备用接口配置已保存"
                updateSlot(slot) { it.copy(statusText = slotHint) }
                _uiState.update { it.copy(statusMessage = toast) }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                _uiState.update {
                    it.copy(statusMessage = "保存接口配置失败：${err.message ?: "未知错误"}")
                }
            }
        }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch {
            runCatching {
                AppContainer.settings.update(transform)
            }.onFailure { err ->
                if (err is CancellationException) throw err
                _uiState.update {
                    it.copy(statusMessage = "保存设置失败：${err.message ?: "未知错误"}")
                }
            }
        }
    }

    fun resetUsage() {
        viewModelScope.launch {
            runCatching {
                AppContainer.settings.resetUsage()
            }.onFailure { err ->
                if (err is CancellationException) throw err
                _uiState.update {
                    it.copy(statusMessage = "清零统计失败：${err.message ?: "未知错误"}")
                }
            }
        }
    }

    fun pauseBatchJob(jobId: String) {
        viewModelScope.launch {
            runCatching { AppContainer.batch.pause(jobId) }
                .onFailure { if (it is CancellationException) throw it }
        }
    }

    fun resumeBatchJob(jobId: String) {
        viewModelScope.launch {
            runCatching { AppContainer.batch.resume(jobId) }
                .onFailure { if (it is CancellationException) throw it }
        }
    }

    fun cancelBatchJob(jobId: String) {
        viewModelScope.launch {
            runCatching { AppContainer.batch.cancel(jobId) }
                .onFailure { if (it is CancellationException) throw it }
        }
    }

    // ==================== WebDAV 云同步 ====================

    private suspend fun persistWebDavQuietly(config: WebDavPrefs) {
        runCatching {
            AppContainer.settings.update { cur ->
                cur.copy(
                    webDav = cur.webDav.copy(
                        serverUrl = config.serverUrl.trim(),
                        username = config.username.trim(),
                        password = config.password,
                        remoteDir = config.remoteDir.trim().ifBlank { "YiYueReader" },
                    ),
                )
            }
        }.onFailure { err ->
            if (err is CancellationException) throw err
        }
    }

    fun saveWebDavConfig(config: WebDavPrefs) {
        viewModelScope.launch {
            runCatching {
                AppContainer.settings.update { cur ->
                    cur.copy(
                        webDav = cur.webDav.copy(
                            serverUrl = config.serverUrl.trim(),
                            username = config.username.trim(),
                            password = config.password,
                            remoteDir = config.remoteDir.trim().ifBlank { "YiYueReader" },
                        ),
                    )
                }
                val hint = if (config.isConfigured) "WebDAV 配置已安全加密保存" else "已保存（请补全地址、账号与密码后启用同步）"
                _uiState.update { it.copy(webDav = it.webDav.copy(statusText = hint), statusMessage = hint) }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                _uiState.update { it.copy(statusMessage = "保存 WebDAV 配置失败：${err.message ?: "未知错误"}") }
            }
        }
    }

    fun testWebDavConnection(config: WebDavPrefs) {
        if (_uiState.value.webDav.isBusy) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(webDav = it.webDav.copy(isBusy = true, busyLabel = "正在测试 WebDAV 连接…", statusText = "正在连接服务器…"))
            }
            try {
                if (config.isConfigured) persistWebDavQuietly(config)
                val res = AppContainer.webDav.testConnection(config)
                _uiState.update {
                    it.copy(
                        webDav = it.webDav.copy(isBusy = false, busyLabel = null, statusText = res.message),
                        statusMessage = res.message,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                val msg = "连接测试失败：${err.message ?: "请检查网络与服务器地址"}"
                _uiState.update {
                    it.copy(
                        webDav = it.webDav.copy(isBusy = false, busyLabel = null, statusText = msg),
                        statusMessage = msg,
                    )
                }
            }
        }
    }

    fun smartSyncWebDav(config: WebDavPrefs) {
        if (_uiState.value.webDav.isBusy) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    webDav = it.webDav.copy(
                        isBusy = true,
                        busyLabel = "正在执行双向同步（拉取合并 → 压缩回传）…",
                        statusText = "双向同步进行中…",
                    ),
                )
            }
            try {
                persistWebDavQuietly(config)
                val res = AppContainer.webDav.smartSync(config)
                _uiState.update {
                    it.copy(
                        webDav = it.webDav.copy(isBusy = false, busyLabel = null, statusText = res.message),
                        statusMessage = res.message,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                val msg = "同步失败：${err.message ?: "未知错误"}"
                _uiState.update {
                    it.copy(
                        webDav = it.webDav.copy(isBusy = false, busyLabel = null, statusText = msg),
                        statusMessage = msg,
                    )
                }
            }
        }
    }

    fun pushWebDav(config: WebDavPrefs) {
        if (_uiState.value.webDav.isBusy) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(webDav = it.webDav.copy(isBusy = true, busyLabel = "正在压缩并上传到 WebDAV…", statusText = "上传中…"))
            }
            try {
                persistWebDavQuietly(config)
                val res = AppContainer.webDav.pushToCloud(config)
                _uiState.update {
                    it.copy(
                        webDav = it.webDav.copy(isBusy = false, busyLabel = null, statusText = res.message),
                        statusMessage = res.message,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                val msg = "上传失败：${err.message ?: "未知错误"}"
                _uiState.update {
                    it.copy(
                        webDav = it.webDav.copy(isBusy = false, busyLabel = null, statusText = msg),
                        statusMessage = msg,
                    )
                }
            }
        }
    }

    fun pullWebDav(config: WebDavPrefs, fileName: String? = null) {
        if (_uiState.value.webDav.isBusy) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    webDav = it.webDav.copy(
                        isBusy = true,
                        busyLabel = "正在从 WebDAV 拉取并无损合并…",
                        statusText = "拉取合并中…",
                        showSnapshotsSheet = false,
                    ),
                )
            }
            try {
                persistWebDavQuietly(config)
                val res = AppContainer.webDav.pullFromCloud(config, fileName)
                _uiState.update {
                    it.copy(
                        webDav = it.webDav.copy(isBusy = false, busyLabel = null, statusText = res.message),
                        statusMessage = res.message,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                val msg = "拉取失败：${err.message ?: "未知错误"}"
                _uiState.update {
                    it.copy(
                        webDav = it.webDav.copy(isBusy = false, busyLabel = null, statusText = msg),
                        statusMessage = msg,
                    )
                }
            }
        }
    }

    fun openWebDavSnapshots(config: WebDavPrefs) {
        if (_uiState.value.webDav.isBusy || _uiState.value.webDav.isLoadingSnapshots) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(webDav = it.webDav.copy(showSnapshotsSheet = true, isLoadingSnapshots = true, snapshots = emptyList()))
            }
            try {
                persistWebDavQuietly(config)
                val list = AppContainer.webDav.listSnapshots(config)
                _uiState.update {
                    it.copy(webDav = it.webDav.copy(isLoadingSnapshots = false, snapshots = list))
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                val msg = "获取云端快照列表失败：${err.message ?: "请检查连接配置"}"
                _uiState.update {
                    it.copy(
                        webDav = it.webDav.copy(showSnapshotsSheet = false, isLoadingSnapshots = false, statusText = msg),
                        statusMessage = msg,
                    )
                }
            }
        }
    }

    fun dismissWebDavSnapshots() {
        _uiState.update { it.copy(webDav = it.webDav.copy(showSnapshotsSheet = false)) }
    }

    fun postStatusMessage(message: String) {
        _uiState.update { it.copy(statusMessage = message) }
    }

    fun clearStatusMessage(expected: String? = null) {
        _uiState.update { state ->
            if (expected == null || state.statusMessage == expected) {
                state.copy(statusMessage = null)
            } else {
                state
            }
        }
    }

    private fun updateSlot(slot: ApiSlot, transform: (ApiSlotState) -> ApiSlotState) {
        _uiState.update { state ->
            when (slot) {
                ApiSlot.PRIMARY -> state.copy(primaryApi = transform(state.primaryApi))
                ApiSlot.BACKUP -> state.copy(backupApi = transform(state.backupApi))
            }
        }
    }
}
