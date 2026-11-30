package com.yiyue.reader

import android.app.Application
import android.webkit.CookieManager
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.yiyue.reader.domain.contract.AppContainer
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient

class YiYueApp : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        AppContainer.init(this)
    }

    override fun newImageLoader(): ImageLoader {
        val imageHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val orig = chain.request()
                val urlStr = orig.url.toString()
                val host = orig.url.host.lowercase()
                val referer = when {
                    host.endsWith("pximg.net") || host.endsWith("pixiv.net") -> "https://www.pixiv.net/"
                    else -> "${orig.url.scheme}://${orig.url.host}/"
                }
                val cookie = runCatching {
                    val cm = CookieManager.getInstance()
                    cm.getCookie(urlStr) ?: cm.getCookie(referer)
                }.getOrNull()
                val reqBuilder = orig.newBuilder()
                    .header(
                        "User-Agent",
                        "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
                    )
                    .header("Referer", referer)
                if (!cookie.isNullOrBlank()) {
                    reqBuilder.header("Cookie", cookie)
                }
                chain.proceed(reqBuilder.build())
            }
            .build()

        return ImageLoader.Builder(this)
            .okHttpClient(imageHttpClient)
            .crossfade(true)
            .build()
    }
}
