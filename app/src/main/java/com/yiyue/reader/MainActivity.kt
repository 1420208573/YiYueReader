package com.yiyue.reader

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.fragment.app.FragmentActivity
import com.yiyue.reader.ui.YiYueRoot
import com.yiyue.reader.ui.reader.VolumeKeyDispatcher

class MainActivity : FragmentActivity() {

    private var sharedUrl by mutableStateOf<String?>(null)
    private val volumeKeyDispatcher = VolumeKeyDispatcher()
    private var volumeKeyConsumed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIntent(intent)

        setContent {
            YiYueRoot(
                incomingSharedUrl = sharedUrl,
                onConsumeSharedUrl = { sharedUrl = null },
                volumeKeyDispatcher = volumeKeyDispatcher,
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val isVolumeKey = event.keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
            event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
        if (isVolumeKey) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                val handled = when (event.keyCode) {
                    KeyEvent.KEYCODE_VOLUME_UP -> volumeKeyDispatcher.handler?.invoke(-1) == true
                    KeyEvent.KEYCODE_VOLUME_DOWN -> volumeKeyDispatcher.handler?.invoke(1) == true
                    else -> false
                }
                if (handled) {
                    volumeKeyConsumed = true
                    return true
                }
            } else if (event.action == KeyEvent.ACTION_UP && volumeKeyConsumed) {
                volumeKeyConsumed = false
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun isHttpOrHttpsUrl(raw: String?): Boolean {
        val trimmed = raw?.trim().orEmpty()
        return trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        val extracted = when (intent.action) {
            Intent.ACTION_VIEW -> intent.dataString?.trim()
            Intent.ACTION_SEND -> {
                val raw = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
                Regex("""https?://\S+""", RegexOption.IGNORE_CASE).find(raw)?.value?.trim()
            }
            else -> null
        }
        if (isHttpOrHttpsUrl(extracted)) {
            sharedUrl = extracted
        }
    }
}
