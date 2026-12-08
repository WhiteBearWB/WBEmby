package com.whitebear.emby.core.data

/** [SavedServer.activeLine] value meaning "the main line", i.e. the address the user typed when connecting. */
const val MAIN_LINE = -1

/** Default Emby port, used when a line leaves the port blank and the scheme is http. */
private const val DEFAULT_HTTP_PORT = 8096

/**
 * One alternative endpoint of a remembered server (`备用线路`).
 *
 * A server keeps its main line in [SavedServer.address]/[SavedServer.apiBase]; every entry here is an
 * optional extra route to the same Emby instance (a second NIC, a reverse proxy, a LAN address next to
 * a public one). Only one line is in use at a time -- the session still talks to a single endpoint.
 */
data class ServerLine(
    /** Shown in the picker and the log; may be blank, in which case the endpoint is shown instead. */
    val alias: String = "",
    /** http | https. */
    val scheme: String = "http",
    val host: String = "",
    /** 1..65535; 0 means "no port written", i.e. the scheme default. */
    val port: Int = DEFAULT_HTTP_PORT,
    /** Emby's path prefix, usually `emby` or blank (server at the root). */
    val path: String = "",
    /**
     * 仅直连：never routed through the proxy in [PlaybackPrefs.proxy], even when the address is not one
     * of the no-proxy ranges. Set this for a box that is only reachable from the same LAN.
     */
    val directOnly: Boolean = false,
    /**
     * The API base that actually answered `/System/Info/Public` for this line, filled in the moment the
     * user connects through it (a blank path may resolve to `/` or `/emby`). Empty = never measured, so
     * [endpoint] is used as is.
     */
    val settledApiBase: String = "",
) {
    /** `scheme://host[:port][/path]` -- the API base this line asks for, ignoring [settledApiBase]. */
    fun endpoint(): String {
        val scheme = if (this.scheme.trim().equals("https", ignoreCase = true)) "https" else "http"
        val host = host.trim().trimEnd('/')
        val portPart = if (port in 1..65535) ":" + port else ""
        val path = this.path.trim().trim('/')
        return scheme + "://" + host + portPart + (if (path.isEmpty()) "" else "/" + path)
    }

    /** The API base to talk to: what answered last time, else the endpoint as configured. */
    fun apiBase(): String = settledApiBase.trim().ifEmpty { endpoint() }

    /** `家里备用 · http://192.168.1.13:8096` -- alias first (when set), endpoint always. */
    fun describe(): String = if (alias.isBlank()) apiBase() else alias.trim() + " · " + apiBase()

    /** True when this line can be used at all; the picker refuses to save an empty host. */
    fun usable(): Boolean = host.isNotBlank()
}

/**
 * One line of one server, flattened for the speed test and for the "use this line" action.
 *
 * [index] is [MAIN_LINE] for the main line or the 0-based position in [SavedServer.lines], which is
 * also what [com.whitebear.emby.core.data.SessionStore.switchToLine] takes.
 */
data class LineTarget(
    val index: Int,
    val label: String,
    val apiBase: String,
    val directOnly: Boolean = false,
    /** Secondary prefixes worth probing when the primary answers nothing (blank path → `/emby`). */
    val fallbacks: List<String> = emptyList(),
)

/**
 * One measured line: [ok] false means the probe timed out or failed, and [rttMs] is then meaningless.
 *
 * [apiBase] is the endpoint that actually answered (a line without a path may resolve to `/emby`), so
 * "用这条线路连接" can persist a prefix that is known to work instead of the one that was typed.
 */
data class LineRtt(
    val index: Int,
    val ok: Boolean,
    val rttMs: Long = 0L,
    val apiBase: String = "",
)

/** `主` / `备用#1`: the label used by every log line and by the picker. */
fun lineLabel(index: Int): String = if (index == MAIN_LINE) "主" else "备用#" + (index + 1)

/** `主` / `备1`: the same thing in the compact form the speed-test log asks for. */
private fun compactLabel(index: Int): String = if (index == MAIN_LINE) "主" else "备" + (index + 1)

/**
 * Every line of [server], main first. The main line has no secondary prefix: the login already resolved
 * its API base, so probing it differently would measure a different endpoint.
 */
fun SavedServer.lineTargets(): List<LineTarget> {
    val main = LineTarget(index = MAIN_LINE, label = lineLabel(MAIN_LINE), apiBase = apiBase)
    val backups = lines.mapIndexed { position, line ->
        val base = line.apiBase()
        LineTarget(
            index = position,
            label = lineLabel(position),
            apiBase = base,
            directOnly = line.directOnly,
            // A line without an explicit path is ambiguous (root vs the classic /emby prefix); probe both
            // so the RTT on screen belongs to an endpoint that can really answer.
            fallbacks = if (line.path.isBlank() && !base.endsWith("/emby", ignoreCase = true)) {
                listOf(base.trimEnd('/') + "/emby")
            } else {
                emptyList()
            },
        )
    }
    return listOf(main) + backups
}

/** Every endpoint this server may currently be reached on, used to mark the actual active record. */
fun SavedServer.endpoints(): List<String> =
    (listOf(apiBase) + lines.map { it.apiBase() }).map { it.trimEnd('/') }.distinct()

/** True when [sessionApiBase] belongs to this server, on any of its lines. */
fun SavedServer.usesEndpoint(sessionApiBase: String?): Boolean {
    val wanted = sessionApiBase?.trimEnd('/')?.takeIf { it.isNotBlank() } ?: return false
    return endpoints().any { it == wanted }
}

/** `仅主线路` / `主线路 + 2 条备用`: the one-line summary the server list shows. */
fun SavedServer.lineSummary(): String =
    if (lines.isEmpty()) "仅主线路" else "主线路 + " + lines.size + " 条备用"

/** The fastest answering line, or null when every probe failed. Ties keep the earlier (higher) line. */
fun fastestLine(rtvs: List<LineRtt>): LineRtt? =
    rtvs.filter { it.ok }.minByOrNull { it.rttMs }

/**
 * `服务器测速：name=… 主=12ms 备1=45ms 最优=备用#1(45ms)` -- one line, no credentials, greppable.
 *
 * A failed probe is written as `超时` rather than a fake 0ms: "192.168.1.13 不在家" must be readable from
 * the log alone.
 */
fun speedLog(name: String, rtvs: List<LineRtt>): String {
    val parts = rtvs.joinToString(" ") { rtt ->
        compactLabel(rtt.index) + "=" + (if (rtt.ok) rtt.rttMs.toString() + "ms" else "超时")
    }
    val best = fastestLine(rtvs)
    val bestText = if (best == null) "无" else lineLabel(best.index) + "(" + best.rttMs + "ms)"
    return "服务器测速：name=" + name.ifBlank { "(未命名)" } + " " + parts + " 最优=" + bestText
}

/** `切换：切换到服务器 … 线路=主|备用#1` -- written whenever the active endpoint really changes. */
fun lineSwitchLog(name: String, line: Int): String =
    "切换：切换到服务器 " + name.ifBlank { "(未命名)" } + " 线路=" + lineLabel(line)

/** Host:port pairs of every line flagged 仅直连, handed to the proxy layer so those never go through it. */
fun directEndpoints(servers: List<SavedServer>): List<String> =
    servers.flatMap { server -> server.lines.filter { it.directOnly }.map { it.endpoint() } }
