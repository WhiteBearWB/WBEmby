package com.whitebear.emby.core.net

import com.whitebear.emby.core.data.PROXY_NONE
import com.whitebear.emby.core.data.ProxyConfig
import kotlinx.serialization.json.Json
import okhttp3.Cache
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * The single HTTP stack shared by the whole app plus the JSON contract used for every Emby payload.
 *
 * One [OkHttpClient] per cache location: the app always resolves `context.cacheDir` so it keeps the
 * 50 MB disk cache, while JVM unit tests run without a cache directory.
 *
 * The proxy ([ProxyConfig]) is *not* baked in for good: [setProxy] drops the cached clients, and
 * [EmbyTransport] resolves its client per request through [client], so a change in the settings takes
 * effect on the next request instead of on the next launch.
 */
internal object EmbyHttp {
    private const val CONNECT_TIMEOUT_SECONDS = 15L
    private const val READ_TIMEOUT_SECONDS = 30L
    private const val CACHE_BYTES = 50L * 1024 * 1024

    /** Tolerant on purpose: Emby 4.x sends far more fields than the DTOs model. */
    val json: Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        explicitNulls = false
    }

    private val clients = ConcurrentHashMap<String, OkHttpClient>()

    /** Config in force for every client built from now on; [ProxyConfig.OFF] until the store says otherwise. */
    @Volatile
    private var proxy: ProxyConfig = ProxyConfig()

    fun client(cacheDir: File?): OkHttpClient =
        clients.getOrPut(cacheDir?.absolutePath ?: NO_CACHE_KEY) { build(cacheDir, proxy) }

    private const val NO_CACHE_KEY = "no-cache"

    /** The proxy the stack is currently built with (diagnostics only). */
    fun proxyConfig(): ProxyConfig = proxy

    /**
     * Installs [config] as the proxy for every request from now on.
     *
     * Cached clients are dropped so the next request rebuilds with the new proxy; [EmbyTransport] asks
     * [client] again on every call, which is what makes "改动后下一次请求生效" true rather than
     * "next launch". An unchanged (or still empty) configuration is a no-op — an install that never
     * configured a proxy keeps the exact client it built before this setting existed.
     */
    fun setProxy(config: ProxyConfig) {
        val normalized = config.copy(type = config.normalizedType(), host = config.host.trim())
        if (normalized == proxy) return
        proxy = normalized
        clients.clear()
        if (normalized.normalizedType() != PROXY_NONE) {
            WbLog.warn(PROXY_LOG_TAG, proxyApplyLog(normalized))
        } else {
            WbLog.warn(PROXY_LOG_TAG, "代理配置：type=NONE 直连")
        }
    }

    /**
     * A throwaway client that talks to [config] no matter what the URL is — loopback and RFC1918
     * included, and independent of the 仅直连 registry. That is what the 连通测试 needs: a proxy that is
     * only ever bypassed proves nothing.
     */
    fun probeClient(config: ProxyConfig, timeoutMs: Long): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
        javaProxyFor(config)?.let { builder.proxy(it) }
        proxyAuthenticatorFor(config)?.let { builder.proxyAuthenticator(it) }
        return builder.build()
    }

    private fun build(cacheDir: File?, config: ProxyConfig): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .addInterceptor(RetryOnceInterceptor())
        // No proxy configured → neither selector nor authenticator is installed, so the client is the
        // same object graph it has always been.
        proxySelectorFor(config)?.let { builder.proxySelector(it) }
        proxyAuthenticatorFor(config)?.let { builder.proxyAuthenticator(it) }
        if (cacheDir != null) {
            runCatching { cacheDir.mkdirs() }
            builder.cache(Cache(cacheDir, CACHE_BYTES))
        }
        return builder.build()
    }
}

/** Retries exactly once, and only for transport failures or 5xx responses. */
internal class RetryOnceInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        var attempt = 0
        while (true) {
            try {
                val response = chain.proceed(request)
                if (attempt == 0 && response.code >= 500) {
                    response.close()
                    attempt++
                    continue
                }
                return response
            } catch (e: IOException) {
                if (attempt >= MAX_RETRIES) throw e
                attempt++
            }
        }
    }

    private companion object {
        const val MAX_RETRIES = 1
    }
}
