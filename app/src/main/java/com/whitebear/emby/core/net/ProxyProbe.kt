package com.whitebear.emby.core.net

import com.whitebear.emby.core.data.ProxyConfig
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.coroutines.resume

/** 连通测试的整体预算：连不上就是连不上，不该让设置页等 30 秒。 */
internal const val PROXY_PROBE_TIMEOUT_MS = 5_000L

/**
 * 代理连通测试 (D4).
 *
 * With a connected session the test is a real proxied request to that server's `/System/Info/Public`
 * — a LAN address included, because [EmbyHttp.probeClient] forces the proxy and does not consult
 * no_proxy. Any HTTP answer counts as success: proving the proxy carried the request is the goal, not
 * proving the server likes it. Without a session the test degrades to a TCP handshake with the proxy
 * itself, which is the only thing that can be checked without a target.
 */
internal object ProxyProbe {
    suspend fun test(config: ProxyConfig, targetApiBase: String?, timeoutMs: Long = PROXY_PROBE_TIMEOUT_MS): Boolean {
        if (!config.enabled) return false
        val target = targetApiBase?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
            ?: return tcpReachable(config, timeoutMs)
        val request = runCatching {
            Request.Builder().url(target + "/System/Info/Public").header("Accept", "application/json").get().build()
        }.getOrNull() ?: return false
        val client = EmbyHttp.probeClient(config, timeoutMs)
        return suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { runCatching { call.cancel() } }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resume(false)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        if (continuation.isActive) continuation.resume(true)
                    }
                }
            })
        }
    }

    private fun tcpReachable(config: ProxyConfig, timeoutMs: Long): Boolean = runCatching {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(config.host.trim(), config.port), timeoutMs.toInt())
            true
        }
    }.getOrDefault(false)
}
