package com.yiyue.reader.ui

import androidx.lifecycle.ViewModel
import com.yiyue.reader.ui.browser.BrowserSessionState

/**
 * Activity 级根 ViewModel：
 * 托管跨配置变更（旋屏、分屏、深浅色切换等）持久化的内置浏览器会话状态，
 * 仅在 Activity 真正销毁退出时于 [onCleared] 中统一释放 WebView 与协程作用域。
 */
class RootViewModel : ViewModel() {
    val browserSession = BrowserSessionState()

    override fun onCleared() {
        browserSession.destroyAll()
        super.onCleared()
    }
}
