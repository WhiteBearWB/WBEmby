package com.whitebear.emby.core.net

import com.whitebear.emby.core.data.EmbyException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

private const val CLIENT_NAME = "WhiteBear Emby"

private const val STATUS_UNAUTHORIZED = 401

/**
 * Thin Emby REST transport: builds the device headers, runs the call off the calling thread and maps
 * every failure into an [EmbyException] whose message is already user-presentable Chinese.
 *
 * Two things are deliberately *not* the caller's business:
 *  - [client] is a provider, not an instance, so a proxy change ([EmbyHttp.setProxy]) reaches the very
 *    next request without rebuilding this transport;
 *  - a 401 on a token-carrying request goes through [SilentRelogin] first and the request is replayed
 *    **once**. Login and discovery pass `withToken = false`, so they can never recurse into it.
 */
internal class EmbyTransport(
    private val client: () -> OkHttpClient,
    private val deviceName: String,
    private val clientVersion: String,
    private val deviceIdProvider: suspend () -> String,
    private val tokenProvider: () -> String?,
    private val relogin: SilentRelogin? = null,
) {
    /**
     * [timeoutMs] caps the *whole* call (connect + read) for this request only; null keeps the client
     * defaults (15s connect / 30s read). Probing uses it so one dead candidate cannot stall the chain.
     */
    suspend fun get(
        base: String,
        path: String,
        query: List<Pair<String, String?>> = emptyList(),
        withToken: Boolean = true,
        timeoutMs: Long? = null,
    ): String = send("GET", base, path, query, null, withToken, timeoutMs)

    suspend fun post(
        base: String,
        path: String,
        query: List<Pair<String, String?>> = emptyList(),
        body: String? = null,
        withToken: Boolean = true,
        timeoutMs: Long? = null,
    ): String = send("POST", base, path, query, body, withToken, timeoutMs)

    suspend fun delete(
        base: String,
        path: String,
        query: List<Pair<String, String?>> = emptyList(),
        withToken: Boolean = true,
        timeoutMs: Long? = null,
    ): String = send("DELETE", base, path, query, null, withToken, timeoutMs)

    /**
     * The exact URL [get] would request for [path] plus [query]. The response cache keys on it, so it has
     * to come from the same builder the request itself uses -- never from a second, hand-rolled formatter.
     */
    fun requestUrl(
        base: String,
        path: String,
        query: List<Pair<String, String?>> = emptyList(),
    ): String = buildUrl(base, path, query).toString()

    private suspend fun send(
        method: String,
        base: String,
        path: String,
        query: List<Pair<String, String?>>,
        body: String?,
        withToken: Boolean,
        timeoutMs: Long?,
    ): String {
        val first = buildRequest(method, base, path, query, body, withToken)
        return try {
            execute(first, timeoutMs)
        } catch (e: EmbyException) {
            // Only a token-carrying request can be "logged out"; discovery and AuthenticateByName itself
            // are token-free by construction, which is also what keeps this from recursing.
            if (e.statusCode != STATUS_UNAUTHORIZED || !withToken || relogin == null) throw e
            if (relogin.attempt() != ReloginOutcome.RETRY) throw e
            // Exactly one replay, rebuilt from scratch: the token header must come from the *new* session.
            execute(buildRequest(method, base, path, query, body, withToken), timeoutMs)
        }
    }

    private suspend fun buildRequest(
        method: String,
        base: String,
        path: String,
        query: List<Pair<String, String?>>,
        body: String?,
        withToken: Boolean,
    ): Request {
        val builder = Request.Builder()
            .url(buildUrl(base, path, query))
            .header("X-Emby-Authorization", authorizationHeader())
            .header("Accept", "application/json")
        if (withToken) tokenProvider()?.takeIf { it.isNotBlank() }?.let { builder.header("X-Emby-Token", it) }
        when (method) {
            "GET" -> builder.get()
            "POST" -> builder.post((body ?: "{}").toRequestBody(JSON_MEDIA_TYPE))
            "DELETE" -> builder.delete()
            else -> throw EmbyException("不支持的请求方式：$method")
        }
        return builder.build()
    }

    private suspend fun authorizationHeader(): String {
        val deviceId = deviceIdProvider().replace("\"", "'")
        val device = deviceName.replace("\"", "'")
        return "MediaBrowser Client=\"$CLIENT_NAME\", Device=\"$device\", DeviceId=\"$deviceId\", Version=\"$clientVersion\""
    }

    private fun buildUrl(base: String, path: String, query: List<Pair<String, String?>>): HttpUrl {
        val root = base.trimEnd('/')
        val suffix = if (path.startsWith("/")) path else "/$path"
        val parsed = (root + suffix).toHttpUrlOrNull()
            ?: throw EmbyException("服务器地址无效，请重新连接服务器")
        val builder = parsed.newBuilder()
        for ((key, value) in query) {
            if (value != null && value.isNotEmpty()) builder.addQueryParameter(key, value)
        }
        return builder.build()
    }

    private suspend fun execute(request: Request, timeoutMs: Long?): String =
        suspendCancellableCoroutine { continuation ->
        // Resolved per call: a proxy change drops EmbyHttp's cached client, and this picks the new one up.
        val call = client().newCall(request)
        if (timeoutMs != null && timeoutMs > 0L) call.timeout().timeout(timeoutMs, TimeUnit.MILLISECONDS)
        continuation.invokeOnCancellation { runCatching { call.cancel() } }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(transportError(e))
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { r ->
                    val text = runCatching { r.body.string() }.getOrDefault("")
                    when {
                        !r.isSuccessful -> if (continuation.isActive) {
                            continuation.resumeWithException(httpError(r.code, request, text))
                        }

                        continuation.isActive -> continuation.resume(text)
                    }
                }
            }
        })
    }

    private fun httpError(code: Int, request: Request, body: String): EmbyException {
        // The server body is the only clue for a 404/500, so keep it in the log (never in the UI text).
        WbLog.warn(TAG, "HTTP $code ${request.method} ${request.url} :: ${body.take(300)}")
        val message = when (code) {
            401, 403 -> "用户名或密码错误 / 登录已过期"
            404 -> "服务器上找不到这个内容"
            else -> "服务器返回错误（HTTP $code）"
        }
        return EmbyException(message, code)
    }

    private fun transportError(e: IOException): EmbyException = when (e) {
        is SocketTimeoutException -> EmbyException("连接服务器超时", 0, e)
        is UnknownHostException, is ConnectException -> EmbyException("无法连接服务器，请检查地址与网络", 0, e)
        else -> EmbyException("网络请求失败，请检查网络后重试", 0, e)
    }

    private companion object {
        const val TAG = "EmbyTransport"
    }
}
