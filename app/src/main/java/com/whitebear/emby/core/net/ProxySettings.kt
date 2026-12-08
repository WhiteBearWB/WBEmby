package com.whitebear.emby.core.net

import com.whitebear.emby.core.data.PROXY_HTTP
import com.whitebear.emby.core.data.PROXY_SOCKS5
import com.whitebear.emby.core.data.ProxyConfig
import okhttp3.Authenticator
import okhttp3.Credentials
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI

/** Every proxy log line shares one tag, so "这个请求到底走没走代理" is one grep away. */
internal const val PROXY_LOG_TAG = "WbNet"

/** Default ports used when a URL or an endpoint leaves the port out. */
private const val HTTP_PORT = 8096
private const val HTTPS_PORT = 443

/**
 * Endpoints that must never be proxied, as `host:port`, fed from lines flagged 仅直连
 * ([com.whitebear.emby.core.data.ServerLine.directOnly]).
 *
 * The no-proxy *ranges* below cover the common LAN box already; this registry is for the rest — a public
 * host that is only reachable directly, or a host the user explicitly declared direct-only.
 */
internal object DirectHosts {
    @Volatile
    private var pinned: Set<String> = emptySet()

    fun set(endpoints: Collection<String>) {
        pinned = endpoints.mapNotNull { normalizeEndpointKey(it) }.toSet()
    }

    fun snapshot(): Set<String> = pinned

    fun matches(host: String?, port: Int): Boolean {
        if (host.isNullOrBlank()) return false
        return pinned.contains(host.lowercase() + ":" + port)
    }
}

/** `http://192.168.1.13:8096/emby` → `192.168.1.13:8096`; null when the string is not a URL. */
internal fun normalizeEndpointKey(raw: String): String? {
    val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return null
    val host = uri.host?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
    return host + ":" + effectivePort(uri.port, uri.scheme)
}

private fun effectivePort(port: Int, scheme: String?): Int = when {
    port > 0 -> port
    scheme?.equals("https", ignoreCase = true) == true -> HTTPS_PORT
    else -> HTTP_PORT
}

/**
 * `no_proxy`: the addresses that never go through the configured proxy.
 *
 *  - `127.0.0.1` and `localhost`: the box talking to itself (the mock server in tests lives there);
 *  - `10/8`, `172.16/12`, `192.168/16`: RFC1918 LAN, where an Emby box usually is.
 *
 * A hostname outside those rules stays proxied even when it resolves to a private address: resolution
 * through the proxy is exactly what a proxy is for, and guessing here would break split-horizon DNS.
 */
internal fun isNoProxyHost(host: String?): Boolean {
    val text = host?.trim()?.lowercase()?.removeSurrounding("[", "]") ?: return true
    if (text.isEmpty()) return true
    if (text == "localhost" || text == "127.0.0.1" || text == "::1") return true
    val v4 = parseIpv4(text) ?: return false
    return when {
        v4[0] == 127 -> true
        v4[0] == 10 -> true
        v4[0] == 172 && v4[1] in 16..31 -> true
        v4[0] == 192 && v4[1] == 168 -> true
        else -> false
    }
}

/** Four dotted octets, or null when [text] is not a plain IPv4 literal. */
private fun parseIpv4(text: String): IntArray? {
    val parts = text.split('.')
    if (parts.size != 4) return null
    val out = IntArray(4)
    for ((i, part) in parts.withIndex()) {
        val value = part.toIntOrNull() ?: return null
        if (value !in 0..255) return null
        out[i] = value
    }
    return out
}

/**
 * The [Proxy] a configured client should use, or null for "no proxy" — the null path is what keeps an
 * unconfigured install byte-for-byte identical to a build without this setting.
 *
 * The address is left **unresolved** ([InetSocketAddress.createUnresolved]): resolving the proxy host here
 * would both talk to DNS before the request is even built and block on a dead resolver.
 */
internal fun javaProxyFor(config: ProxyConfig): Proxy? {
    if (!config.enabled) return null
    val type = if (config.normalizedType() == PROXY_SOCKS5) Proxy.Type.SOCKS else Proxy.Type.HTTP
    return Proxy(type, InetSocketAddress.createUnresolved(config.host.trim(), config.port))
}

/**
 * Per-request proxy choice: the configured proxy, except for loopback / RFC1918 / 仅直连 endpoints.
 * Returns null when no proxy is configured, in which case the client is built exactly as before.
 */
internal fun proxySelectorFor(config: ProxyConfig): ProxySelector? {
    val proxy = javaProxyFor(config) ?: return null
    return object : ProxySelector() {
        override fun select(uri: URI?): List<Proxy> {
            if (uri == null) return listOf(Proxy.NO_PROXY)
            val host = uri.host?.lowercase()
            val port = effectivePort(uri.port, uri.scheme)
            if (host == null || isNoProxyHost(host) || DirectHosts.matches(host, port)) {
                return listOf(Proxy.NO_PROXY)
            }
            return listOf(proxy)
        }

        override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) {
            WbLog.warn(
                PROXY_LOG_TAG,
                "代理连接失败：uri=" + uri + " 原因=" + (ioe?.javaClass?.simpleName ?: "未知"),
            )
        }
    }
}

/**
 * `Proxy-Authorization` for a proxy that asks for credentials. One retry only: a second 407 means the
 * credentials themselves are wrong, and replaying them forever would just lock the session up.
 */
internal fun proxyAuthenticatorFor(config: ProxyConfig): Authenticator? {
    if (!config.enabled) return null
    val user = config.username.trim()
    if (user.isEmpty()) return null
    val password = config.password
    return object : Authenticator {
        override fun authenticate(route: Route?, response: Response): Request? {
            if (response.request.header("Proxy-Authorization") != null) return null
            return response.request.newBuilder()
                .header("Proxy-Authorization", Credentials.basic(user, password))
                .build()
        }
    }
}

/**
 * The `http-proxy` value mpv should use for [rawUrl], or null when that URL stays direct.
 *
 * Exactly the rules of [proxySelectorFor], for the one client that has no `ProxySelector` of its own:
 * an unconfigured (or half-filled) proxy and every loopback / RFC1918 / 仅直连 endpoint stay direct, and
 * everything else goes through the configured proxy. mpv cannot take a bypass list, so the per-URL
 * decision has to be made here and handed over as one concrete value.
 *
 * The result carries **no credentials** — mpv takes those as two separate options — so this string is
 * safe to put in a log line.
 */
internal fun proxyUrlFor(config: ProxyConfig, rawUrl: String?): String? {
    if (!config.enabled) return null
    val text = rawUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val uri = runCatching { URI(text) }.getOrNull() ?: return null
    val host = uri.host?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
    if (isNoProxyHost(host) || DirectHosts.matches(host, effectivePort(uri.port, uri.scheme))) return null
    val scheme = if (config.normalizedType() == PROXY_SOCKS5) "socks5" else "http"
    return scheme + "://" + config.host.trim() + ":" + config.port
}

/**
 * `播放代理：类型=HTTP host=1.2.3.4:8080 生效=是` — the playback stack's own conclusion.
 *
 * 类型 NONE reads as `直连`. `生效` means "a `ProxySelector` really went into this client", so a
 * half-filled configuration shows up as `类型=HTTP … 生效=否` instead of claiming the proxy is in use.
 * Credentials are never part of this line (they ride [proxyAuthenticatorFor]).
 */
internal fun playbackProxyLog(config: ProxyConfig, installed: Boolean): String {
    val type = when (config.normalizedType()) {
        PROXY_HTTP -> PROXY_HTTP
        PROXY_SOCKS5 -> PROXY_SOCKS5
        else -> "直连"
    }
    val host = config.host.trim().ifEmpty { "-" }
    return "播放代理：类型=" + type + " host=" + host + " port=" + config.port +
        " 生效=" + (if (installed) "是" else "否")
}

/** `代理配置：type=HTTP host=1.2.3.4:8080 生效=下一次请求` — written when the config actually changed. */
internal fun proxyApplyLog(config: ProxyConfig): String =
    "代理配置：" + config.describe() + " 生效=下一次请求"

/** `代理配置：type=HTTP host=1.2.3.4:8080 测试=成功` — the connectivity-test result, as specified. */
internal fun proxyTestLog(config: ProxyConfig, ok: Boolean): String =
    "代理配置：" + config.describe() + " 测试=" + (if (ok) "成功" else "失败")
