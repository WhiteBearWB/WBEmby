package com.whitebear.emby.core.net

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.whitebear.emby.core.data.ProxyConfig
import okhttp3.ConnectionPool
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The HTTP stack the ExoPlayer media pipeline runs on, kept apart from [EmbyHttp] on purpose:
 *
 *  - no disk cache: a cached media segment is a corrupt segment after a seek, and every range request
 *    would pay the cache lookup;
 *  - no overall call timeout (media responses stream for minutes) while connect stays at 15s, read at
 *    60s and write at 30s (see READ_TIMEOUT_SECONDS for why the media read timeout is the long one),
 *    so a dead socket still fails in bounded time instead of hanging the first frame;
 *  - one keep-alive [ConnectionPool] shared by progressive playback and HLS segments, which is what an
 *    HLS transcode session needs to stop re-handshaking for every fragment;
 *  - the app's proxy ([proxyConfig], the same one [EmbyHttp] uses) installed as a `ProxySelector`, so a
 *    configured proxy carries the media stream too instead of only the REST calls;
 *  - **一个请求只带一份凭据**：URL 有 api_key 就不加 `X-Emby-Token` 头，没有才加；URL 的那一份在发出去
 *    之前按**当前会话 token** 刷新（见 [PlaybackAuth]）。播放地址是在 load 时算好并缓存的，静默重登换
 *    token 之后它就成了旧值 —— 那正是"两个凭据不一致"和"URL 里只剩过期的 api_key"（libmpv 只认它）
 *    两种 403 的温床。刷新放在请求这一层，是因为它是唯一一个"每次请求都会经过、且能读到当前 token"
 *    的地方。
 */
internal object PlaybackHttp {
    private const val TAG = "Player"
    private const val UA_PREFIX = "WBEmby/1.0.0"

    /** 头名只在一处拼写（[PlaybackAuth]）：URL/头互斥的判定读的也是它。 */
    private const val TOKEN_HEADER = PlaybackAuth.TOKEN_HEADER

    private const val CONNECT_TIMEOUT_SECONDS = 15L

    /**
     * 媒体读超时：**60s**（原 30s）。只放宽这一条，连接/写入与接口栈（[EmbyHttp]）一个数都不动。
     *
     * 为什么放宽：4K HDR 直连的码流在反代/CDN 线路上会被中途掐断一阵子（用户现象是"播几分钟报
     * ERROR_CODE_IO_UNSPECIFIED(2000)"）。30s 无数据就判死，等于把一次"A 线路断了、反代换 B 上游
     * 还在起流"的中断直接变成用户可见的失败；60s 让这种一分钟内能自愈的断口不弹错误框。
     * 为什么不能更长：真的死掉的 socket 也不该让用户盯着缓冲圈超过一分钟 —— 超过 60s 由装载重试
     * （[PlaybackLoadErrorPolicy] 的 5 次指数退避）接手，最坏路径仍有界。
     */
    private const val READ_TIMEOUT_SECONDS = 60L
    private const val WRITE_TIMEOUT_SECONDS = 30L
    private const val POOL_MAX_IDLE = 8
    private const val POOL_KEEP_ALIVE_MINUTES = 5L

    /** 403 响应体只看开头这么多个字节：拒绝理由都是一两行 JSON。 */
    private const val FORBIDDEN_PEEK_BYTES = 512L

    private val logged = AtomicBoolean(false)

    /**
     * 播放链路的**唯一** token 来源：由建数据源的那一方（[dataSourceFactory]）注册，拦截器每次请求
     * 现读一次。播放器可能在拿到 token 之前就建好，而静默重登会换 token —— 快照在这里没有意义。
     */
    @Volatile
    private var tokenSource: () -> String? = { null }

    /** 当前会话的服务器地址：拦截器用它判"同源/跨源"（跨源的 api_key 一律不改写）。 */
    @Volatile
    private var apiBase: String? = null

    /** 当前播放场次的两个坐标，只给 403 取证行用（拦截器读不到播放器的状态）。 */
    @Volatile
    private var playSessionId: String? = null

    @Volatile
    private var mediaSourceId: String? = null

    /** 一次播放只留一行 403 取证：[beginPlayback] 复位。 */
    private val forbiddenLogged = AtomicBoolean(false)

    /** 上一次打过日志的那次轮换（旧尾4→新尾4）；同一场里 HLS 每个分段都会经过这里，不许逐个刷屏。 */
    @Volatile
    private var lastRotation: String? = null

    /**
     * 代理**跟着 [EmbyHttp] 走**，不另存一份用户设置：REST 与播放必须用同一个代理，否则就是"接口走
     * 代理、媒体流直连"那个漏洞。装配点仍是 [EmbyHttp.setProxy]（设置页改一次，两条栈一起换）。
     */
    @Volatile
    private var proxy: ProxyConfig = ProxyConfig.OFF

    /** 按 [proxy] 建好的 client。代理一改就作废（见 [setProxy]），下一次 [dataSourceFactory] 重建。 */
    @Volatile
    private var clientCache: OkHttpClient? = null

    /** 播放侧正在用的代理（诊断用；mpv 侧也读这一份，两条栈口径一致）。 */
    fun proxyConfig(): ProxyConfig {
        syncProxy()
        return proxy
    }

    /**
     * 装上 [config] 作为播放代理：**清缓存 client**，所以改动在下一次取 client 时生效，不用重启 App。
     *
     * 未变（或仍为空）的配置是 no-op：从没配过代理的安装，播放 client 与有这个设置之前完全一样 ——
     * 直连时既不装 proxySelector 也不装 proxyAuthenticator。
     */
    fun setProxy(config: ProxyConfig) {
        val normalized = config.copy(type = config.normalizedType(), host = config.host.trim())
        if (normalized == proxy) return
        proxy = normalized
        clientCache = null
    }

    private fun syncProxy() {
        setProxy(EmbyHttp.proxyConfig())
    }

    val client: OkHttpClient
        get() {
            syncProxy()
            clientCache?.let { return it }
            return synchronized(this) {
                clientCache ?: build(proxy).also { clientCache = it }
            }
        }

    private fun build(config: ProxyConfig): OkHttpClient {
        val builder = OkHttpClient.Builder()
            // 0 = no overall deadline: a media body is supposed to stay open for the whole title.
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .connectionPool(ConnectionPool(POOL_MAX_IDLE, POOL_KEEP_ALIVE_MINUTES, TimeUnit.MINUTES))
        // 凭据统一：任何一个媒体请求在发出去之前都经过这里（见 [PlaybackAuth]）。
        builder.addInterceptor(::authenticate)
        // 每个请求按 no_proxy 规则选路（局域网/回环/仅直连仍直连）；直连时两者都不装。
        val selector = proxySelectorFor(config)
        if (selector != null) builder.proxySelector(selector)
        proxyAuthenticatorFor(config)?.let { builder.proxyAuthenticator(it) }
        // 一行定论：这一次建出来的播放 client 到底有没有装代理（凭据不在这一行里）。
        WbLog.warn(TAG, playbackProxyLog(config, selector != null))
        return builder.build()
    }

    /** One UA for the player, so a server-side log can tell playback from API traffic. */
    fun userAgent(): String {
        val release = try {
            android.os.Build.VERSION.RELEASE?.trim()
        } catch (t: Throwable) {
            null
        }
        return if (release.isNullOrEmpty()) UA_PREFIX + " (Android)" else UA_PREFIX + " (Android " + release + ")"
    }

    /**
     * 这一场播放的坐标 + 取证复位：403 行里的 playSessionId/mediaSourceId 由播放器在开播时登记，
     * 拦截器自己看不到播放器的状态。
     */
    fun beginPlayback(playSessionId: String?, mediaSourceId: String?, apiBase: String? = null) {
        this.playSessionId = playSessionId
        this.mediaSourceId = mediaSourceId
        this.apiBase = apiBase
        forbiddenLogged.set(false)
        lastRotation = null
        crossOriginLogged.clear()
    }

    /** 已经打过"跨源地址不改写"日志的 host（每次播放每个 host 只打一行）。 */
    private val crossOriginLogged = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /**
     * 跨源地址那一行日志的唯一出口：拦截器与 libmpv 那条路都走这里，所以同一次播放里同一个 host
     * 只会出现一次（HLS 的每个分段都会经过拦截器，逐段打就是刷屏）。
     */
    fun noteCrossOrigin(host: String?, hasApiKey: Boolean) {
        val key = host?.takeIf { it.isNotBlank() } ?: "未知"
        if (!crossOriginLogged.add(key)) return
        WbLog.warn(TAG, PlaybackAuth.crossOriginLine(host, hasApiKey))
    }

    /** 播放链路现在认的 token（诊断/单测用；播放侧读的是同一份）。 */
    fun currentToken(): String? = tokenSource()

    /**
     * 凭据统一 + 403 取证。**只改凭据，不碰重试/超时/代理**。
     *
     * 401 与 403 都不在这里重试：401 归 [EmbyTransport] 的静默重登，403 归播放器的自愈状态机
     * （[com.whitebear.emby.ui.screens.player.Playback403Recovery]）。
     */
    private fun authenticate(chain: Interceptor.Chain): Response {
        // 一次请求只读一次 token：改写 URL 与判断"轮换过没有"必须基于同一个值。
        val token = tokenSource()
        val rewrite = PlaybackAuth.rewrite(chain.request(), token, apiBase)
        rewrite.crossOriginHost?.let { host ->
            noteCrossOrigin(host, PlaybackAuth.urlToken(rewrite.request.url.toString()) != null)
        }
        rewrite.rotation?.let { rotation ->
            val oldTail = PlaybackAuth.tail4(rotation.oldToken)
            val newTail = PlaybackAuth.tail4(token)
            val key = oldTail + ">" + newTail
            if (lastRotation != key) {
                lastRotation = key
                WbLog.warn(TAG, PlaybackAuth.rotationLine(oldTail, newTail))
            }
        }
        val response = chain.proceed(rewrite.request)
        if (response.code == Playback403Probe.FORBIDDEN) noteForbidden(rewrite.request, response)
        return response
    }

    /**
     * 403 取证：一次播放只打一行。响应体只 peek 不消费（peekBody 复制一份给日志用，媒体流本身
     * 照旧交给数据源）。
     */
    private fun noteForbidden(request: Request, response: Response) {
        if (!forbiddenLogged.compareAndSet(false, true)) return
        val url = request.url.toString()
        val body = runCatching { response.peekBody(FORBIDDEN_PEEK_BYTES).string() }.getOrDefault("")
        WbLog.warn(
            TAG,
            Playback403Probe.line(
                url = url,
                headerToken = request.header(TOKEN_HEADER),
                urlToken = PlaybackAuth.urlToken(url),
                playSessionId = playSessionId,
                mediaSourceId = mediaSourceId,
                body = body,
            ),
        )
        // 响应头取证：同一份内容换条线路就通了的那类 403，能把它和"账号没权限"分开的只有这些头
        // （Server/Via/X-Cache/CF-Ray/X-Powered-By）。独立一行，既有那一行的逐字格式不动。
        val keyHeaders = LinkedHashMap<String, String>()
        for (name in Playback403Probe.KEY_HEADERS) {
            response.header(name)?.trim()?.takeIf { it.isNotEmpty() }?.let { keyHeaders[name] = it }
        }
        Playback403Probe.headersLine(keyHeaders)?.let { WbLog.warn(TAG, it) }
    }

    /** Emby token plus the headers ExoPlayer's own stack sets, minus anything the caller overrides. */
    fun headers(token: String?, extraHeaders: Map<String, String> = emptyMap()): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        if (!token.isNullOrBlank()) headers[TOKEN_HEADER] = token
        headers["Accept"] = "*/*"
        headers.putAll(extraHeaders)
        return headers
    }

    @OptIn(UnstableApi::class)
    fun dataSourceFactory(token: String?, extraHeaders: Map<String, String> = emptyMap()): DataSource.Factory {
        // 拦截器按这份来源现读 token；显式传 token 的重载把它固定成那一个值。
        tokenSource = { token }
        return factoryFor(token, extraHeaders)
    }

    /**
     * Same factory, but the token is read per request. The player is built before the session token is
     * known in some flows, and a captured empty token would 401 every segment of an HLS session.
     *
     * 这份 provider 同时也是**拦截器**读 token 的来源：URL 里的 api_key 在请求那一刻被刷成当前 token，
     * 而"URL 有 api_key 就不加头"的互斥也在那里执行 —— 部署时注册一次，之后每一次分段请求都按当下的
     * 会话 token 走。
     */
    @OptIn(UnstableApi::class)
    fun dataSourceFactory(tokenProvider: () -> String?): DataSource.Factory {
        tokenSource = tokenProvider
        return object : DataSource.Factory {
            override fun createDataSource(): DataSource {
                tokenSource = tokenProvider
                return factoryFor(tokenProvider(), emptyMap()).createDataSource()
            }
        }
    }

    /** 建数据源本体（不动 [tokenSource]）：两条工厂入口共用。 */
    @OptIn(UnstableApi::class)
    private fun factoryFor(token: String?, extraHeaders: Map<String, String>): OkHttpDataSource.Factory {
        if (logged.compareAndSet(false, true)) {
            WbLog.warn(
                TAG,
                "Exo 数据源：okhttp playback client（connect=" + CONNECT_TIMEOUT_SECONDS + "s read=" +
                    READ_TIMEOUT_SECONDS + "s retry=on cache=off ua=" + userAgent() + "）",
            )
        }
        // 官方 media3 OkHttp 数据源：Range/206/重定向/InvalidResponseCodeException 都由它负责，
        // 播放侧的 HTTP 语义不再有第二份手写实现。
        return OkHttpDataSource.Factory(client)
            .setUserAgent(userAgent())
            .setDefaultRequestProperties(headers(token, extraHeaders))
    }
}
