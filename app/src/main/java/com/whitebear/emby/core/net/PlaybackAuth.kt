package com.whitebear.emby.core.net

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.util.Locale

/**
 * 播放链路的鉴权统一（纯逻辑，可进 JVM 单测）。
 *
 * 一次播放里 token 只允许有**一个**事实来源：当前会话 token。改动前它有两条各走各的路 ——
 * [com.whitebear.emby.core.play.PlaybackResolver] 把 token 拼进查询串（`api_key=`），
 * [PlaybackHttp] 又给同一个请求加 `X-Emby-Token` 头，两边各自取一次快照。静默重登换 token 之后
 * URL 里还是旧值、头的来源也可能停在旧快照，服务器于是同时收到两份凭据；不一致时它可以直接拒绝
 * （403），而播放侧没有任何一行日志说得清"到底哪一份错了"。
 *
 * 这里把"一个媒体请求到底带什么凭据"收敛成两句话：
 *  - **同源**（媒体 URL 的 host+端口与 apiBase 一致）：URL 里已经有 `api_key`/`apikey` → **不加头**，
 *    并把这个参数刷成当前 token；URL 里没有 → 加 `X-Emby-Token` 头。任何时刻只有一份凭据；
 *  - **跨源**（CDN / 签名的第三方地址）：**一个字节都不改** —— 它自己的 api_key 可能是签名，换成会话
 *    token 只会让 CDN 校验失败；也不把本会话的 token 头发过去（凭据不外送）。
 * URL 的那一份也让"只认 URL 的引擎"（libmpv）同样拿得到，见 [ensureUrlToken]。
 */
internal object PlaybackAuth {

    /** 与 [PlaybackHttp] 同一个头名。 */
    const val TOKEN_HEADER = "X-Emby-Token"

    private const val API_KEY = "api_key"
    private const val APIKEY = "apikey"

    /** Emby 认的两种查询串写法（大小写不敏感）。 */
    private fun isTokenParam(name: String): Boolean {
        val lower = name.lowercase(Locale.US)
        return lower == API_KEY || lower == APIKEY
    }

    /** URL 查询串里 api_key 的值（第一条非空的）；没有 → null。 */
    fun urlToken(url: String): String? {
        val queryStart = url.indexOf('?')
        if (queryStart < 0) return null
        for (param in url.substring(queryStart + 1).split('&')) {
            if (!isTokenParam(param.substringBefore('='))) continue
            val value = param.substringAfter('=', "").trim()
            if (value.isNotEmpty()) return value
        }
        return null
    }

    /**
     * 一次 URL 刷新的结果。
     *
     * @param oldToken 刷新前 URL 里的 api_key（没有 → null）。
     * @param rotated 旧值非空且与新 token 不同 —— 这就是"token 轮换过"的那一场，要留一行日志。
     * @param changed URL 文本变了（轮换**或**补上了原本缺失的 api_key）。
     */
    data class Refresh(
        val url: String,
        val oldToken: String? = null,
        val rotated: Boolean = false,
        val changed: Boolean = false,
    )

    /**
     * 把 URL 里的 [API_KEY] 值换成 [token]，**其余参数原样、顺序不变**（只看这两个参数，不做重排，
     * 也不重新编码：Emby 的地址里编码过的参数被二次编码就会 400）。
     *
     * **只替换，不新增**：没有 api_key 的 URL 原样返回 —— 那条路要靠请求头鉴权（见 [rewrite]）。
     * 需要"没有就补"的是 libmpv 那条（见 [ensureUrlToken]）。
     *
     * [token] 空白 → 原文返回（没有可换的东西，绝不把 api_key 抹成空值）。
     */
    fun refreshUrl(url: String, token: String?): Refresh {
        val current = token?.trim().orEmpty()
        if (current.isEmpty()) return Refresh(url)
        val queryStart = url.indexOf('?')
        if (queryStart < 0) return Refresh(url)
        val head = url.substring(0, queryStart)
        val query = url.substring(queryStart + 1)
        val old = urlToken(url)
        var touched = false
        val rebuilt = query.split('&').joinToString("&") { param ->
            if (!isTokenParam(param.substringBefore('='))) {
                param
            } else {
                touched = true
                param.substringBefore('=') + "=" + current
            }
        }
        if (!touched) return Refresh(url)
        val next = head + "?" + rebuilt
        val rotated = !old.isNullOrBlank() && old != current
        return Refresh(next, oldToken = old, rotated = rotated, changed = next != url)
    }

    /**
     * 保证 URL **一定带着**当前 token：先把已有的 api_key 刷成当前值，没有就补一个。
     *
     * 这是 libmpv 的入口 —— 它不认 `X-Emby-Token` 头，只靠 URL 上的 api_key，所以那条路不能"没带就
     * 交给头来兜"。ExoPlayer 那条路不走这里（它走 [rewrite]：URL 没有 api_key 就加头，两者不并存）。
     */
    fun ensureUrlToken(url: String, token: String?): Refresh {
        val current = token?.trim().orEmpty()
        if (current.isEmpty()) return Refresh(url)
        val replaced = refreshUrl(url, current)
        if (replaced.changed || urlToken(url) != null) return replaced
        return Refresh(appendParam(url, API_KEY, current), oldToken = null, rotated = false, changed = true)
    }

    /**
     * 这个请求该用哪种凭据：URL 带 api_key → **不带头**（null）；否则带当前 token（空白 → null）。
     *
     * 两者同时存在且不一致正是服务器可以判 403 的形态，所以这里从构造上排除它。
     */
    fun headerTokenFor(url: String, token: String?): String? {
        val current = token?.trim().orEmpty()
        if (current.isEmpty()) return null
        return if (urlToken(url) != null) null else current
    }

    /**
     * 一次请求的鉴权落地结果。
     *
     * @param crossOriginHost 非空 = 这一条请求是**跨源**的：URL 没改、本会话 token 头也没发，
     *   调用方据此打那一行"跨源地址不改写"的日志（每次播放每个 host 一次）。
     */
    data class Rewrite(
        val request: Request,
        val rotation: Refresh? = null,
        val crossOriginHost: String? = null,
    )

    /**
     * 把一个媒体请求按"单一凭据"改写：同源 → URL 的 api_key 刷成当前 token 并去掉头，或只加头；
     * 跨源 → 请求原样出去（只摘掉**我们自己的** token 头）。
     *
     * token 空白时原样返回（这时播放本来就该失败在 401 上，不该由这一层改写地址）；
     * URL 非法（OkHttp 解析失败）也原样返回 —— 播放侧的兜底不该吞掉请求。
     */
    fun rewrite(request: Request, token: String?, apiBase: String?): Rewrite {
        val current = token?.trim().orEmpty()
        if (current.isEmpty()) return Rewrite(request)
        val url = request.url.toString()
        if (!sameOrigin(url, apiBase)) {
            // 跨源：URL 一个字节都不动（api_key 可能是签名），只把本会话 token 头摘掉（凭据不外送）。
            val owner = request.header(TOKEN_HEADER)
            val cleaned = if (owner != null && owner.trim() == current) {
                request.newBuilder().removeHeader(TOKEN_HEADER).build()
            } else {
                request
            }
            return Rewrite(cleaned, rotation = null, crossOriginHost = hostOf(url) ?: url)
        }
        val refresh = refreshUrl(url, current)
        val header = headerTokenFor(refresh.url, current)
        val builder = request.newBuilder()
        if (refresh.changed) {
            val applied = runCatching { builder.url(refresh.url) }.isSuccess
            if (!applied) return Rewrite(request)
        }
        if (header == null) builder.removeHeader(TOKEN_HEADER) else builder.header(TOKEN_HEADER, header)
        return Rewrite(builder.build(), refresh.takeIf { it.rotated })
    }

    /** URL 的 host+端口（含默认端口归一）；解析不了 → null。 */
    fun hostOf(url: String): String? {
        val parsed = url.trim().toHttpUrlOrNull() ?: return null
        return parsed.host + ":" + parsed.port
    }

    /**
     * 这个媒体地址与 [apiBase] 是不是**同源**（只比 host+端口，不比协议：Emby 常见的 http→https 跳转
     * 不该把同一台服务器判成第三方）。
     *
     * [apiBase] 为空 = 这一层还没被告知会话地址（老调用点/单测）：按同源处理，也就是维持改动前的行为
     * —— 不能因为"不知道"就悄悄放弃凭据刷新，那会把 401 变成静默失败。
     */
    fun sameOrigin(url: String, apiBase: String?): Boolean {
        val base = apiBase?.trim().orEmpty()
        if (base.isEmpty()) return true
        val media = hostOf(url) ?: return false
        val root = hostOf(base) ?: return false
        return media.equals(root, ignoreCase = true)
    }

    /** 跨源地址一行日志（每次播放每个 host 只打一次，去重在 [PlaybackHttp.noteCrossOrigin]）。 */
    fun crossOriginLine(host: String?, hasApiKey: Boolean): String =
        "播放 URL：跨源地址不改写（host=" + (host?.takeIf { it.isNotBlank() } ?: "未知") +
            " api_key=" + (if (hasApiKey) "保留" else "无") + "）"

    /** token 尾 4 位（比对用）；空 → `无`，太短就整串给出。 */
    fun tail4(token: String?): String {
        val value = token?.trim().orEmpty()
        return when {
            value.isEmpty() -> "无"
            value.length <= 4 -> value
            else -> value.substring(value.length - 4)
        }
    }

    /** `播放 URL：token 已刷新（旧尾4=… 新尾4=…）` —— token 轮换唯一的一行证据。 */
    fun rotationLine(oldTail4: String, newTail4: String): String =
        "播放 URL：token 已刷新（旧尾4=" + oldTail4 + " 新尾4=" + newTail4 + "）"

    /**
     * 去 token：`api_key` / `apikey` / `X-Emby-Token` 的值一律换成 `***`，其余参数原样保留
     * （时间戳、MediaSourceId 这些恰恰是排查时要看的）。播放链路上只有这一份实现，
     * 诊断面板、403 取证行与各处的 logcat 都是它。
     */
    fun redact(url: String): String {
        if (url.isBlank()) return url
        val queryStart = url.indexOf('?')
        if (queryStart < 0) return url
        val head = url.substring(0, queryStart)
        val params = url.substring(queryStart + 1).split('&').joinToString("&") { param ->
            val name = param.substringBefore('=').lowercase(Locale.US)
            if (isTokenParam(name) || name == "x-emby-token" || name == "token") {
                param.substringBefore('=') + "=***"
            } else {
                param
            }
        }
        return head + "?" + params
    }

    /** 服务器响应体里的凭据：`api_key=…` 与 JSON 的 `"api_key":"…"` 两种形态都要盖住。 */
    private val BODY_TOKEN = Regex(
        "(?i)(api_key|apikey|access_token|token|x-emby-token)(\"?\\s*[:=]\\s*\"?)([^&\",\\s}]+)",
    )

    /**
     * 响应体取证文本：换行/连续空白压成一个空格，凭据打码，再截前 [maxChars] 字符。
     * 只用于日志，绝不参与任何判定。
     */
    fun redactBody(text: String, maxChars: Int = 120): String {
        if (text.isEmpty()) return text
        val flat = text.replace(Regex("[\\r\\n\\t]+"), " ").replace(Regex(" {2,}"), " ").trim()
        val masked = BODY_TOKEN.replace(flat) { match ->
            match.groupValues[1] + match.groupValues[2] + "***"
        }
        return if (masked.length <= maxChars) masked else masked.substring(0, maxChars)
    }

    /** 与 [com.whitebear.emby.core.play.PlaybackResolver] 同一条拼接规矩（`?` / `&` 两种都吃）。 */
    private fun appendParam(url: String, name: String, value: String): String = when {
        url.endsWith("?") || url.endsWith("&") -> url + name + "=" + value
        url.contains('?') -> url + "&" + name + "=" + value
        else -> url + "?" + name + "=" + value
    }
}
