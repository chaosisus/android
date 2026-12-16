package us.chaosis.music

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class ChaosApp : Application(), ImageLoaderFactory {
    // Remote art hosts send short or missing cache headers; keep images on disk regardless.
    override fun newImageLoader() = ImageLoader.Builder(this)
        .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.25).build() }
        .diskCache { DiskCache.Builder().directory(cacheDir.resolve("images")).maxSizeBytes(400L * 1024 * 1024).build() }
        .respectCacheHeaders(false)
        .okHttpClient { OkHttpClient.Builder()
            .addInterceptor { chain -> chain.proceed(chain.request().newBuilder().header("User-Agent", "chaos-is-us-android (https://chaosis.us)").build()) }.connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build() }
        .crossfade(180)
        .build()
}

object Images {
    /** Requests a host-side resized copy close to [px] so lists do not download full-size scans. */
    fun sized(url: String, px: Int): String = when {
        url.contains("bcbits.com/img/") -> url.replace(Regex("_\\d+\\.jpg$"), if (px <= 400) "_4.jpg" else "_16.jpg")
        url.startsWith("https://upload.wikimedia.org/wikipedia/commons/thumb/") ->
            url.replaceAfterLast("/", url.substringAfterLast("/").replaceFirst(Regex("^\\d+px-"), "${if (px <= 400) 330 else 960}px-"))
        // Wikimedia only serves fixed thumbnail steps; originals can be tens of megabytes.
        Regex("^https://upload\\.wikimedia\\.org/wikipedia/commons/(\\w/\\w\\w)/([^/]+)$").matches(url) ->
            url.replace(Regex("commons/(\\w/\\w\\w)/([^/]+)$")) { m -> "commons/thumb/${m.groupValues[1]}/${m.groupValues[2]}/${if (px <= 400) 330 else 960}px-${m.groupValues[2]}" }
        url.contains("lastfm") && url.contains("/i/u/") -> url.replace(Regex("/i/u/[^/]+/"), if (px <= 300) "/i/u/300x300/" else "/i/u/ar0/")
        url.contains("i.ytimg.com/vi/") && px <= 300 -> url.replace(Regex("/[a-z]*default\\.jpg$"), "/hqdefault.jpg")
        else -> url
    }
}
