package com.whitebear.emby.core.net

/**
 * 403 取证行的**唯一**产出点（纯函数，逐字可断言）。
 *
 * 现场日志抓不到的时候，一行必须同时回答五个问题：请求的是哪个地址（路径与参数，token 打码，
 * 但尾 4 位留着）、头里的 token 与 URL 里的 api_key 是不是同一份、这一场是哪个
 * playSessionId / mediaSourceId、以及服务器在响应体里说了什么。
 *
 * 字段顺序固定（grep 与阅读都按它）：
 * `播放403：url=<脱敏> 头token尾4=<4位> URLtoken尾4=<4位> 一致=是|否 playSessionId=<…> mediaSourceId=<…> 响应体=<前120字符，脱敏>`
 *
 * 打点规矩（由 [PlaybackHttp] 的拦截器执行）：只在 403 时打，且**每次播放最多一行** ——
 * 一个失败的分段请求会连发几十个 403，录像式刷屏反而把有用的那行挤掉。
 */
internal object Playback403Probe {

    const val PREFIX = "播放403："

    /** 响应体保留的字符数（脱敏后）。 */
    const val BODY_CHARS = 120

    /** 取证行读的就是这个状态码。 */
    const val FORBIDDEN = 403

    /**
     * 两条凭据是否"一致"：只有**两份都在且不相等**才算不一致。
     *
     * 只剩一份凭据时不存在冲突（头为 `无` 说明这条请求是 URL 鉴权，本来就是我们要的形态），
     * 判成"否"会把每一次正常播放都写成可疑。
     */
    fun consistent(headerToken: String?, urlToken: String?): Boolean {
        if (headerToken.isNullOrBlank() || urlToken.isNullOrBlank()) return true
        return headerToken == urlToken
    }

    /**
     * 一行 403 取证。
     *
     * @param url 实际发出去的请求地址（已按当前 token 刷新过的那一份）。
     * @param headerToken 这个请求真正带的 `X-Emby-Token`；null = 没带头（URL 鉴权）。
     * @param urlToken URL 查询串里的 api_key；null = 没有。
     * @param body 服务器响应体（这里负责打码与截断）。
     */
    fun line(
        url: String,
        headerToken: String?,
        urlToken: String?,
        playSessionId: String?,
        mediaSourceId: String?,
        body: String?,
    ): String = PREFIX +
        "url=" + PlaybackAuth.redact(url).ifBlank { "(空)" } +
        " 头token尾4=" + PlaybackAuth.tail4(headerToken) +
        " URLtoken尾4=" + PlaybackAuth.tail4(urlToken) +
        " 一致=" + (if (consistent(headerToken, urlToken)) "是" else "否") +
        " playSessionId=" + present(playSessionId) +
        " mediaSourceId=" + present(mediaSourceId) +
        " 响应体=" + PlaybackAuth.redactBody(body.orEmpty(), BODY_CHARS).ifBlank { "(空)" }

    /**
     * 403 时值得看的那几个响应头。Server/Via/X-Cache/CF-Ray 一起出现基本就说明拒绝来自 CDN/反代，而不是
     * Emby 自己；X-Powered-By 用来认反向代理软件。**只记存在的**，不补空字段。
     */
    val KEY_HEADERS = listOf("Server", "Via", "X-Cache", "CF-Ray", "X-Powered-By")

    /** CDN/反代自己会打的那几个头：命中任意一个就把"来源"判成 CDN/反代（并把命中的名字写进日志）。 */
    private val EDGE_HEADERS = listOf("Via", "X-Cache", "CF-Ray")

    const val SOURCE_EDGE = "CDN/反代"
    const val SOURCE_DIRECT = "非CDN特征（更像 Emby 自己拒绝）"

    /**
     * 403 响应头那一行：把"谁拒绝的"从猜测变成证据。
     *
     * 真机现场（1.0.6）里 403 只有状态码和一行响应体，而同一份内容换条线路就通了 —— CDN/中转线路拒绝
     * 与 Emby 权限拒绝在客户端看起来一模一样，能分开它们的只有这些头。所以这一行与 [line] 并列输出
     * （各自独立一行：既有那一行是逐字断言的对象，不往里塞字段）。
     *
     * 一个关键头都没有时返回 null（不写一行"响应头=无"的空话）。
     *
     * 格式：`播放403：响应头 Server=… Via=… 来源=CDN/反代（命中 Via）`
     */
    fun headersLine(headers: Map<String, String>): String? {
        val shown = KEY_HEADERS.mapNotNull { name ->
            val value = headerValue(headers, name) ?: return@mapNotNull null
            name + "=" + value
        }
        if (shown.isEmpty()) return null
        val edge = EDGE_HEADERS.filter { headerValue(headers, it) != null }
        val source = if (edge.isEmpty()) SOURCE_DIRECT else SOURCE_EDGE + "（命中 " + edge.joinToString("/") + "）"
        return toLine(shown.joinToString(" ") + " 来源=" + source)
    }

    /** 行前缀与 [line] 共用（`播放403：`），便于一次 grep 拿到全部 403 证据。 */
    private fun toLine(body: String): String = PREFIX + "响应头 " + body

    private fun headerValue(headers: Map<String, String>, name: String): String? = headers.entries
        .firstOrNull { it.key.equals(name, ignoreCase = true) }
        ?.value
        ?.replace(Regex("[\r\n\t]+"), " ")
        ?.trim()
        ?.takeIf { it.isNotEmpty() }

    private fun present(value: String?): String = value?.trim()?.takeIf { it.isNotEmpty() } ?: "无"
}
