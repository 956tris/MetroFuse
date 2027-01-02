@file:OptIn(ExperimentalCoilApi::class)

/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.android.utils

import android.app.ActivityManager
import android.content.Context
import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.memory.MemoryCache
import coil3.network.DeDupeConcurrentRequestStrategy
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.CachePolicy
import coil3.request.allowRgb565
import coil3.request.crossfade
import coil3.size.Precision
import com.metrolist.android.local.LocalAudioArtworkFetcher
import com.metrolist.shared.network.PublicArtworkDns
import com.metrolist.shared.network.sharedOkHttpClient
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.storage.ResizableImageDiskCache
import com.metrolist.shared.utils.ArtworkSizingInterceptor
import okhttp3.Dispatcher
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.Path.Companion.toPath
import okio.buffer
import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.Interceptor as OkHttpInterceptor

private const val MAX_REMOTE_ARTWORK_BYTES = 12L * 1024 * 1024

fun createAppImageLoader(context: Context): ImageLoader {
    val appContext = context.applicationContext
    val maxImageCacheSize = Settings.shared.maxImageCacheSize
    val isLowRam = (appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice == true
    val memoryCacheRatio = if (isLowRam) 0.10 else 0.15
    val maxMemoryCacheBytes =
        minOf(
            (Runtime.getRuntime().maxMemory() * memoryCacheRatio).toLong(),
            if (isLowRam) 32L * 1024 * 1024 else 48L * 1024 * 1024,
        )
    val dispatcher =
        Dispatcher().apply {
            maxRequests = 24
            maxRequestsPerHost = 6
        }
    val okHttpClient =
        sharedOkHttpClient
            .newBuilder()
            .dispatcher(dispatcher)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .dns(PublicArtworkDns)
            .addNetworkInterceptor(ResponseSizeLimitInterceptor)
            .build()

    lateinit var imageLoader: ImageLoader
    imageLoader =
        ImageLoader
            .Builder(appContext)
            .components {
                add(LocalAudioArtworkFetcher.Factory())
                add(ArtworkSizingInterceptor { imageLoader })
                add(
                    OkHttpNetworkFetcherFactory(
                        concurrentRequestStrategy = { DeDupeConcurrentRequestStrategy() },
                        callFactory = { okHttpClient },
                    ),
                )
            }.memoryCache {
                MemoryCache
                    .Builder()
                    .maxSizeBytes(maxMemoryCacheBytes)
                    .build()
            }.diskCache {
                ResizableImageDiskCache(
                    appContext.cacheDir
                        .resolve("coil")
                        .absolutePath
                        .toPath(),
                    maxImageCacheSize * 1024 * 1024L,
                )
            }.diskCachePolicy(CachePolicy.ENABLED)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .allowRgb565(true)
            .precision(Precision.INEXACT)
            .crossfade(false)
            .build()
    return imageLoader
}

private object ResponseSizeLimitInterceptor : OkHttpInterceptor {
    override fun intercept(chain: OkHttpInterceptor.Chain): okhttp3.Response {
        val request = chain.request()
        val url = request.url
        if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty()) {
            throw IOException("Remote artwork URL is not trusted")
        }
        val response = chain.proceed(request)
        val body = response.body
        if (body.contentLength() > MAX_REMOTE_ARTWORK_BYTES) {
            response.close()
            throw IOException("Remote artwork exceeds the response size limit")
        }

        var bytesRead = 0L
        val limitedSource =
            object : ForwardingSource(body.source()) {
                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long {
                    val read = super.read(sink, minOf(byteCount, MAX_REMOTE_ARTWORK_BYTES + 1 - bytesRead))
                    if (read > 0L) bytesRead += read
                    if (bytesRead > MAX_REMOTE_ARTWORK_BYTES) {
                        response.close()
                        throw IOException("Remote artwork exceeds the response size limit")
                    }
                    return read
                }
            }.buffer()
        return response
            .newBuilder()
            .body(limitedSource.asResponseBody(body.contentType(), body.contentLength()))
            .build()
    }
}
