package com.whitebear.emby.core.net

import com.whitebear.emby.core.data.LineRtt
import com.whitebear.emby.core.data.LineTarget
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** Per-line budget of the server speed test: one probe may take 3s, all lines run concurrently. */
internal const val LINE_PING_TIMEOUT_MS = 3_000L

private const val PING_PATH = "/System/Info/Public"

/**
 * The speed test behind 服务器详情 (D1 §3): one `GET /System/Info/Public` per line, all at once, 3s each.
 *
 * Concurrent on purpose — a sequential chain of 5 lines would take 15s with three of them dead, and the
 * whole point of the screen is to show *which* lines are dead. A failed probe is reported as
 * `ok = false` instead of an exception, because one unreachable backup line is normal, not an error.
 */
internal object LinePing {
    suspend fun pingAll(targets: List<LineTarget>, timeoutMs: Long = LINE_PING_TIMEOUT_MS): List<LineRtt> =
        coroutineScope {
            if (targets.isEmpty()) return@coroutineScope emptyList()
            targets.map { target -> async { ping(target, timeoutMs) } }.awaitAll()
        }

    suspend fun ping(target: LineTarget, timeoutMs: Long = LINE_PING_TIMEOUT_MS): LineRtt {
        for (apiBase in listOf(target.apiBase) + target.fallbacks) {
            val rtt = measure(apiBase, timeoutMs)
            if (rtt >= 0L) return LineRtt(target.index, ok = true, rttMs = rtt, apiBase = apiBase)
        }
        return LineRtt(target.index, ok = false)
    }

    /** RTT in ms for the public info call, or -1 when it failed, timed out or answered non-2xx. */
    private suspend fun measure(apiBase: String, timeoutMs: Long): Long {
        val request = runCatching {
            Request.Builder().url(apiBase.trimEnd('/') + PING_PATH).header("Accept", "application/json").get().build()
        }.getOrNull() ?: return -1L
        // The no-cache client on purpose: a cached body would report a "0ms" line that was never probed.
        val client = EmbyHttp.client(null)
        val startedAt = System.nanoTime()
        return suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            call.timeout().timeout(timeoutMs, TimeUnit.MILLISECONDS)
            continuation.invokeOnCancellation { runCatching { call.cancel() } }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resume(-1L)
                }

                override fun onResponse(call: Call, response: Response) {
                    val elapsed = (System.nanoTime() - startedAt) / 1_000_000L
                    response.use { r ->
                        if (continuation.isActive) continuation.resume(if (r.isSuccessful) elapsed else -1L)
                    }
                }
            })
        }
    }
}
