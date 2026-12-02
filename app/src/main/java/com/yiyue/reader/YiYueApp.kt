package com.yiyue.reader

import android.app.Application
import android.webkit.CookieManager
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.yiyue.reader.backend.extractor.SiteRules
import com.yiyue.reader.backend.net.SharedHttpClient
import com.yiyue.reader.backend.net.YiYueCrashLogger
import com.yiyue.reader.domain.contract.AppContainer
import java.util.concurrent.TimeUnit

class YiYueApp : Application(), ImageLoaderFactory {

    companion object {
        private const val DEFAULT_MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    }

    override fun onCreate() {
        super.onCreate()
        YiYueCrashLogger.install(this)
        AppContainer.init(this)
    }

    override fun newImageLoader(): ImageLoader {
        val imageHttpClient = SharedHttpClient.derived {
            connectTimeout(15, TimeUnit.SECONDS)
            readTimeout(25, TimeUnit.SECONDS)
            addInterceptor { chain ->
                val orig = chain.request()
                val urlStr = orig.url.toString()
                val host = orig.url.host.lowercase()
                val referer = when {
                    host.endsWith("pximg.net") || host.endsWith("pixiv.net") -> "https://www.pixiv.net/"
                    else -> "${orig.url.scheme}://${orig.url.host}/"
                }
                // 严格防止跨站 Cookie 泄露：仅附带目标图片域 Cookie；仅当同主域时才允许回退 Referer Cookie
                val cookie = runCatching {
                    val cm = CookieManager.getInstance()
                    cm.getCookie(urlStr)?.takeIf { it.isNotBlank() }
                        ?: if (SharedHttpClient.isSameRootDomain(urlStr, referer)) {
                            cm.getCookie(referer)?.takeIf { it.isNotBlank() }
                        } else {
                            null
                        }
                }.getOrNull()
                val ua = SiteRules.runtimeWebViewUa?.takeIf { it.isNotBlank() } ?: DEFAULT_MOBILE_UA
                val reqBuilder = orig.newBuilder()
                    .header("User-Agent", ua)
                    .header("Referer", referer)
                if (!cookie.isNullOrBlank()) {
                    reqBuilder.header("Cookie", cookie)
                }
                chain.proceed(reqBuilder.build())
            }
        }

        return ImageLoader.Builder(this)
            .okHttpClient(imageHttpClient)
            .crossfade(true)
            .build()
    }
}
