package com.whitebear.emby.core.data

/** [ProxyConfig.type]: no proxy at all -- the default, and what an install that never configured one keeps using. */
const val PROXY_NONE = "NONE"

/** [ProxyConfig.type]: an HTTP (CONNECT) proxy. */
const val PROXY_HTTP = "HTTP"

/** [ProxyConfig.type]: a SOCKS5 proxy. */
const val PROXY_SOCKS5 = "SOCKS5"

/**
 * The proxy the API traffic goes through (设置 → 网络代理), read again on every request.
 *
 * Only the Emby REST stack honours it ([com.whitebear.emby.core.net.EmbyHttp]); loopback and the private
 * ranges 10/8, 172.16/12, 192.168/16 always stay direct, so a LAN server keeps working behind a proxy
 * configured for the internet. An incomplete or unrecognised configuration counts as "no proxy", i.e.
 * byte-for-byte the behaviour of a build that had no such setting.
 */
data class ProxyConfig(
    val type: String = PROXY_NONE,
    val host: String = "",
    val port: Int = 0,
    val username: String = "",
    val password: String = "",
) {
    /** [type] folded onto one of the three known values; anything unrecognised reads as [PROXY_NONE]. */
    fun normalizedType(): String = when (type.trim().uppercase()) {
        PROXY_HTTP -> PROXY_HTTP
        PROXY_SOCKS5 -> PROXY_SOCKS5
        else -> PROXY_NONE
    }

    /** Host written and port in range; does not look at [type], an empty line is still an empty line. */
    fun complete(): Boolean = host.isNotBlank() && port in 1..65535

    /** The only condition that changes request behaviour: a known type *and* a complete endpoint. */
    val enabled: Boolean get() = normalizedType() != PROXY_NONE && complete()

    /** `type=HTTP host=1.2.3.4:8080` -- never includes credentials, so it is safe to log. */
    fun describe(): String = "type=" + normalizedType() + " host=" + host.trim() + ":" + port

    companion object {
        /** Kept as a named constant so "未配置" reads the same everywhere it is compared against. */
        val OFF = ProxyConfig()
    }
}
