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
        if (event.action == KeyEvent.ACTION_DOWN) {
            val handled = when (event.keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP -> volumeKeyDispatcher.handler?.invoke(-1) == true
                KeyEvent.KEYCODE_VOLUME_DOWN -> volumeKeyDispatcher.handler?.invoke(1) == true
                else -> false
            }
            if (handled) return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        val extracted = when (intent.action) {
            Intent.ACTION_VIEW -> intent.dataString
            Intent.ACTION_SEND -> {
                val raw = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
                Regex("""https?://\S+""").find(raw)?.value
            }
            else -> null
        }
        if (!extracted.isNullOrBlank()) {
            sharedUrl = extracted
        }
    }
}
