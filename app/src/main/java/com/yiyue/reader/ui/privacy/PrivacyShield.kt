package com.yiyue.reader.ui.privacy

import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.view.WindowManager
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.yiyue.reader.ui.theme.LocalYiYuePalette

tailrec fun Context.findFragmentActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext.findFragmentActivity()
    else -> null
}

/**
 * 切入手机后台 / 多任务卡片时的自动模糊防窥容器：
 * 1. Android 13+（API 33）关闭系统最近任务截图缓存；
 * 2. Android 8~12（API < 33）使用 FLAG_SECURE 兜底保护最近任务缩略图与防截屏；
 * 3. 失去焦点 / 切后台时覆盖一层不透明文艺遮罩并模糊底层内容，防止旁边人瞄到文字。
 */
@Composable
fun PrivacyShieldContainer(
    blurInRecents: Boolean,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findFragmentActivity() }
    val lifecycleOwner = LocalLifecycleOwner.current
    val palette = LocalYiYuePalette.current
    var isBackgrounded by remember { mutableStateOf(false) }

    LaunchedEffect(activity, blurInRecents) {
        val act = activity ?: return@LaunchedEffect
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            act.setRecentsScreenshotEnabled(!blurInRecents)
        } else {
            if (blurInRecents) {
                act.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            } else {
                act.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    DisposableEffect(lifecycleOwner, blurInRecents) {
        val observer = LifecycleEventObserver { _, event ->
            isBackgrounded = when (event) {
                Lifecycle.Event.ON_RESUME -> false
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> true
                else -> isBackgrounded
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val showShield = blurInRecents && isBackgrounded
    val contentModifier = if (showShield && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        Modifier.fillMaxSize().blur(20.dp)
    } else {
        Modifier.fillMaxSize()
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Box(modifier = contentModifier) {
            content()
        }

        AnimatedVisibility(
            visible = showShield,
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(palette.background),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoStories,
                        contentDescription = null,
                        tint = palette.accent,
                        modifier = Modifier.size(56.dp),
                    )
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = "译阅",
                        fontSize = 22.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "已开启后台防窥保护",
                        fontSize = 13.sp,
                        color = palette.textSecondary,
                    )
                }
            }
        }
    }
}

/**
 * 唤起系统指纹 / 面部 / 锁屏密码验证，解锁「二楼私密书架」。
 * 注意：允许 DEVICE_CREDENTIAL 时不能调用 setNegativeButtonText，否则系统会直接抛出 IllegalArgumentException。
 */
fun authenticatePrivateShelf(
    activity: FragmentActivity?,
    onUnlocked: () -> Unit,
    onMessage: (String) -> Unit,
) {
    if (activity == null) {
        onUnlocked()
        return
    }
    val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
        BiometricManager.Authenticators.BIOMETRIC_WEAK or
        BiometricManager.Authenticators.DEVICE_CREDENTIAL

    val manager = BiometricManager.from(activity)
    when (manager.canAuthenticate(authenticators)) {
        BiometricManager.BIOMETRIC_SUCCESS -> {
            val promptInfo = BiometricPrompt.PromptInfo.Builder()
                .setTitle("进入私密书架")
                .setSubtitle("请验证指纹或锁屏密码")
                .setAllowedAuthenticators(authenticators)
                .build()

            val prompt = BiometricPrompt(
                activity,
                ContextCompat.getMainExecutor(activity),
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        onUnlocked()
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        if (errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
                            errorCode != BiometricPrompt.ERROR_CANCELED
                        ) {
                            onMessage("验证未通过：$errString")
                        }
                    }
                },
            )
            prompt.authenticate(promptInfo)
        }

        BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> {
            onMessage("当前设备未设置指纹或锁屏密码，已直接进入二楼私密书架")
            onUnlocked()
        }

        else -> {
            onMessage("当前设备暂不支持生物识别，已直接进入二楼私密书架")
            onUnlocked()
        }
    }
}
