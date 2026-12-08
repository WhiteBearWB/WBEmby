package com.whitebear.emby.ui.screens.player

import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * 4xx 的响应体只有再问一次才拿得到：ExoPlayer / libmpv 只把状态码交给上层。
 *
 * 只在播放失败路径用一次（[PlayerViewModel] 保证 one-shot），3 秒上限，读前 200 字符 ——
 * Emby 的拒绝原因通常是 JSON（例如 MediaSourceId 找不到时的一句话），比一个裸 400 有用得多。
 * 这次请求不参与播放，失败也只是日志少一行。
 */
internal object MediaErrorProbe {

    private const val MAX_CHARS = 200
    private const val PEEK_BYTES = 512L

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .callTimeout(3, TimeUnit.SECONDS)
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .build()
    }

    /** 一行可读结果：状态码 + 响应体前 200 字符（换行压成空格，方便 grep）。 */
    fun describe(url: String): String = runCatching {
        client.newCall(Request.Builder().url(url).get().build()).execute().use { response ->
            val text = runCatching { response.peekBody(PEEK_BYTES).string() }.getOrDefault("")
            "http=" + response.code + " body=" + text.replace('\n', ' ').take(MAX_CHARS)
        }
    }.getOrElse { "探测失败：" + (it.message ?: it.javaClass.simpleName) }
}
