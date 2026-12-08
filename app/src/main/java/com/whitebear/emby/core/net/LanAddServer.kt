package com.whitebear.emby.core.net

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.concurrent.thread

/** 手机提交回来的服务器信息；[address] 保持用户原始输入，交给数据层自己归一化。 */
data class LanAddSubmission(
    val address: String,
    val username: String,
    val password: String,
)

/** 本机的一个局域网 IPv4：只有它才可能被手机访问到。 */
data class LanEndpoint(val interfaceName: String, val ip: String)

/**
 * 挑一个手机能访问到的本机 IPv4。
 *
 * 私有网段（含运营商 NAT 的 100.64/10）优先：电视上通常同时有 wlan0/eth0 与各种虚拟网卡，
 * 只有私有地址既不是回环也不是 docker 那种桥；一个都拿不到就返回 null，页面显示"未连接局域网"。
 */
object LanAddresses {

    /**
     * 从候选里选一个：家庭网段优先（192.168 -> 10 -> 172.16），运营商 NAT 与其它地址垫底。
     *
     * 按网段排序而不是"第一个私有地址"：电视上常同时挂着 wlan0（192.168.x）、
     * rmnet（100.64.x 移动数据）和 docker0（172.17.x），只按"私有"挑会挑到后两个。
     */
    fun select(candidates: List<LanEndpoint>): LanEndpoint? =
        candidates.filter { isUsableIpv4(it.ip) }.minByOrNull { rank(it.ip) }

    /** 越小越优先；同一档按枚举顺序取第一个。 */
    private fun rank(ip: String): Int {
        val parts = ipv4Octets(ip) ?: return RANK_OTHER
        return when {
            parts[0] == 192 && parts[1] == 168 -> 0
            parts[0] == 10 -> 1
            parts[0] == 172 && parts[1] in 16..31 -> 2
            parts[0] == 100 && parts[1] in 64..127 -> 3
            else -> RANK_OTHER
        }
    }

    private const val RANK_OTHER = 4

    /** 枚举本机网卡；任何异常都当作"没有局域网"。 */
    fun discover(): LanEndpoint? = select(enumerate())

    fun enumerate(): List<LanEndpoint> {
        val out = ArrayList<LanEndpoint>()
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces() }.getOrNull() ?: return out
        for (nic in interfaces) {
            val up = runCatching { nic.isUp && !nic.isLoopback }.getOrDefault(false)
            if (!up) continue
            val name = runCatching { nic.name }.getOrDefault("")
            for (address in nic.inetAddresses) {
                val ipv4 = address as? Inet4Address ?: continue
                out += LanEndpoint(name, ipv4.hostAddress.orEmpty())
            }
        }
        return out
    }

    fun isUsableIpv4(ip: String): Boolean {
        val parts = ipv4Octets(ip) ?: return false
        if (parts[0] == 0 || parts[0] == 127) return false
        if (parts[0] == 169 && parts[1] == 254) return false
        return true
    }

    fun isPrivateIpv4(ip: String): Boolean {
        val parts = ipv4Octets(ip) ?: return false
        return parts[0] == 10 ||
            (parts[0] == 172 && parts[1] in 16..31) ||
            (parts[0] == 192 && parts[1] == 168) ||
            (parts[0] == 100 && parts[1] in 64..127)
    }

    private fun ipv4Octets(ip: String): List<Int>? {
        val parts = ip.split('.')
        if (parts.size != 4) return null
        val octets = ArrayList<Int>(4)
        for (part in parts) {
            val value = part.toIntOrNull() ?: return null
            if (value !in 0..255) return null
            octets += value
        }
        return octets
    }
}

/**
 * 手机上那张表单的内容。
 *
 * 字段名就是表单里的 [FIELD_ADDRESS] / [FIELD_USERNAME] / [FIELD_PASSWORD]，
 * 另外认几个常见别名，方便别的客户端（或手抄的 curl）也能发进来。
 */
object LanAddForm {
    const val FIELD_ADDRESS = "url"
    const val FIELD_USERNAME = "username"
    const val FIELD_PASSWORD = "password"

    private val ADDRESS_KEYS = listOf(FIELD_ADDRESS, "server", "address")
    private val USER_KEYS = listOf(FIELD_USERNAME, "user")
    private val PASS_KEYS = listOf(FIELD_PASSWORD, "pass", "pwd")

    /** 单字段上限：够放一整个 URL，又不给超大 body 留地方。 */
    const val MAX_ADDRESS = 300
    const val MAX_CREDENTIAL = 200

    /**
     * @return 解析结果；没有可用地址、或字段超长时返回 null（回执 400，不回填）。
     */
    fun parse(body: String): LanAddSubmission? {
        val fields = FormUrlEncoded.decode(body)
        fun first(keys: List<String>): String? =
            keys.firstNotNullOfOrNull { key -> fields[key]?.takeIf { it.isNotBlank() } }

        val address = first(ADDRESS_KEYS)?.trim() ?: return null
        if (address.length > MAX_ADDRESS) return null
        val username = first(USER_KEYS)?.trim().orEmpty()
        val password = first(PASS_KEYS).orEmpty()
        if (username.length > MAX_CREDENTIAL || password.length > MAX_CREDENTIAL) return null
        return LanAddSubmission(address = address, username = username, password = password)
    }
}

/** application/x-www-form-urlencoded 的最小解码：加号是空格，百分号转义按 UTF-8 还原。 */
object FormUrlEncoded {

    fun decode(text: String): Map<String, String> {
        if (text.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in text.split('&')) {
            if (pair.isEmpty()) continue
            val name = percentDecode(pair.substringBefore('='))
            if (name.isEmpty()) continue
            // 重复字段只认第一个：后置的同名字段改不了前面的值。
            out.putIfAbsent(name, percentDecode(pair.substringAfter('=', "")))
        }
        return out
    }

    fun percentDecode(text: String): String {
        if (text.isEmpty()) return ""
        if (text.indexOf('+') < 0 && text.indexOf('%') < 0) return text
        val bytes = ByteArrayOutputStream(text.length)
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (ch == '+') {
                bytes.write(' '.code)
                i++
            } else if (ch == '%' && i + 2 < text.length) {
                val hi = Character.digit(text[i + 1], 16)
                val lo = Character.digit(text[i + 2], 16)
                if (hi >= 0 && lo >= 0) {
                    bytes.write(hi * 16 + lo)
                    i += 3
                } else {
                    bytes.write('%'.code)
                    i++
                }
            } else {
                // 非 ASCII 直接按 UTF-8 写回：手机端可能把中文原样塞进 body。
                val codePoint = text.codePointAt(i)
                bytes.write(String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8))
                i += Character.charCount(codePoint)
            }
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }
}

/** 解析出来的一行请求：方法/路径/查询/body，够用且不引第三方库。 */
internal data class LanHttpRequest(
    val method: String,
    val path: String,
    val query: Map<String, String>,
    val body: String,
)

internal object LanHttpParser {
    /** 请求头总长上限：超了就不是我们认得的浏览器请求，直接断开。 */
    private const val MAX_HEAD_BYTES = 8 * 1024
    private const val MAX_BODY_BYTES = 8 * 1024
    private const val MAX_LINE_BYTES = 1024

    fun read(input: InputStream): LanHttpRequest? {
        val head = readHead(input) ?: return null
        if (head.isEmpty()) return null
        val requestLine = head.first().split(' ')
        if (requestLine.size < 2) return null
        val method = requestLine[0].uppercase()
        val target = requestLine[1]
        if (!target.startsWith("/")) return null
        val headers = LinkedHashMap<String, String>()
        for (line in head.drop(1)) {
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
        }
        val length = headers["content-length"]?.toIntOrNull()?.coerceIn(0, MAX_BODY_BYTES) ?: 0
        val body = if (length == 0) "" else String(readBytes(input, length), Charsets.UTF_8)
        return LanHttpRequest(
            method = method,
            path = target.substringBefore('?'),
            query = FormUrlEncoded.decode(target.substringAfter('?', "")),
            body = body,
        )
    }

    /** 读到空行为止；CRLF 与 LF 都收（有的手机浏览器只发 LF）。 */
    private fun readHead(input: InputStream): List<String>? {
        val lines = ArrayList<String>()
        var total = 0
        while (true) {
            val line = readLine(input, MAX_LINE_BYTES) ?: return if (lines.isEmpty()) null else lines
            total += line.length + 2
            if (total > MAX_HEAD_BYTES) return null
            if (line.isEmpty()) return lines
            lines += line
        }
    }

    private fun readLine(input: InputStream, limit: Int): String? {
        val buffer = ByteArrayOutputStream(64)
        while (true) {
            val b = input.read()
            if (b < 0) return if (buffer.size() == 0) null else buffer.toString("UTF-8")
            if (b == 10) return buffer.toString("UTF-8").removeSuffix("\r")
            if (buffer.size() >= limit) return null
            buffer.write(b)
        }
    }

    private fun readBytes(input: InputStream, length: Int): ByteArray {
        val out = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(out, read, length - read)
            if (n <= 0) break
            read += n
        }
        return if (read == length) out else out.copyOf(read)
    }
}

/**
 * 手机扫码后打开的那个小服务：只认 [ADD_PATH]，只认带对 token 的请求。
 *
 * 生命周期由调用方掌握：离开页面 / 息屏 / 收到提交 / 超过 [ttlMs] 都会 [stop]。
 * 每次 [start] 都是一个新的 token（一次性）。
 */
class LanAddServer(
    private val endpoint: LanEndpoint,
    private val onSubmission: (LanAddSubmission) -> Unit,
    /** 一次性 token：默认 32 位小写十六进制。 */
    val token: String = newToken(),
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
    private val now: () -> Long = { System.currentTimeMillis() },
    /** 端口来源；默认在 49152-65535 里随机，测试里可以传固定值。 */
    private val portSource: () -> Int = { randomLanPort() },
) {
    sealed interface Start {
        /** [url] 就是二维码的内容。 */
        data class Ready(val url: String) : Start
        data class Failed(val message: String) : Start
    }

    private var serverSocket: ServerSocket? = null
    private var startedAt = 0L

    @Volatile
    private var attempts = 0

    @Volatile
    private var closed = false

    /** 服务是否还在监听。 */
    val isRunning: Boolean get() = serverSocket != null && !closed

    /** 二维码里那一串；绑定成功后才会有（端口要等绑定才知道）。 */
    var url: String? = null
        private set

    fun start(): Start {
        url?.let { if (isRunning) return Start.Ready(it) }
        val bindAddress = runCatching { InetAddress.getByName(endpoint.ip) }.getOrNull()
            ?: return Start.Failed(NO_LAN_MESSAGE)
        repeat(PORT_ATTEMPTS) {
            val port = portSource()
            val socket = runCatching { ServerSocket() }.getOrNull() ?: return@repeat
            val bound = runCatching {
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(bindAddress, port), BACKLOG)
                socket.soTimeout = POLL_MS
                socket
            }.getOrElse {
                runCatching { socket.close() }
                null
            }
            if (bound == null) return@repeat
            serverSocket = bound
            startedAt = now()
            closed = false
            // 用实际绑定的端口：portSource 给 0 时由系统分配，码里必须写真实端口。
            val qr = "http://" + endpoint.ip + ":" + bound.localPort + ADD_PATH + "?t=" + token
            url = qr
            thread(name = "lan-add-server", isDaemon = true) { acceptLoop(bound) }
            return Start.Ready(qr)
        }
        // 端口全被占：给一句人话，不把 BindException 的原文（英文）丢到电视上。
        return Start.Failed("无法启动扫码服务，请退出本页后重试")
    }

    fun stop() {
        closed = true
        val socket = serverSocket ?: return
        serverSocket = null
        url = null
        // 不收线程：soTimeout 让它下一轮就看到 closed 并退出，主线程不为它卡一帧。
        runCatching { socket.close() }
    }

    private fun acceptLoop(server: ServerSocket) {
        while (true) {
            if (closed || serverSocket !== server || now() - startedAt > ttlMs) {
                stop()
                return
            }
            val client = try {
                server.accept()
            } catch (e: SocketTimeoutException) {
                continue
            } catch (e: Exception) {
                stop()
                return
            }
            runCatching { handle(client) }
            runCatching { client.close() }
        }
    }

    private fun handle(client: Socket) {
        client.soTimeout = IO_TIMEOUT_MS
        val input = BufferedInputStream(client.getInputStream())
        val request = LanHttpParser.read(input) ?: return
        val output = client.getOutputStream()

        // 路径不对就当没有这个页面：不透露这里还挂着别的东西。
        if (request.path != ADD_PATH) {
            send(output, htmlResponse(NOT_FOUND_PAGE, NOT_FOUND_STATUS))
            return
        }

        // 碰一次 /add 就算一次尝试，token 对错都一样：token 是唯一门槛，
        // 不能让尝试方把服务当成免费的验签预言机。
        val attempt = ++attempts
        if (attempt > maxAttempts) {
            deliverAndStop(client, output, htmlResponse(STALE_PAGE, FORBIDDEN_STATUS))
            return
        }
        // token 从查询串来（码里那条 GET），也从表单 body 来：手机点「发送」时
        // 浏览器把 ?t= 丢掉是常态（真机上就发生过），隐藏字段是第二道保险。
        if (!tokenMatches(presentedToken(request))) {
            send(output, htmlResponse(STALE_PAGE, FORBIDDEN_STATUS))
            return
        }

        when (request.method) {
            "GET" -> send(output, htmlResponse(formPage(token)))

            "POST" -> {
                val submission = LanAddForm.parse(request.body)
                if (submission == null) {
                    send(output, htmlResponse(BAD_FORM_PAGE, BAD_FORM_STATUS))
                    return
                }
                // 顺序不能反：先把状态行 + headers + body 全写完并 flush，再关服务。
                // 先 stop() 手机会看到"网页无法打开"，用户填的东西等于白填。
                deliverAndStop(client, output, htmlResponse(SENT_PAGE))
                runCatching { onSubmission(submission) }
            }

            else -> send(output, htmlResponse(NOT_FOUND_PAGE, NOT_FOUND_STATUS))
        }
    }

    /** 提交方递上来的 token：查询串优先，其次表单隐藏字段（两者同名，见 [QUERY_TOKEN]）。 */
    private fun presentedToken(request: LanHttpRequest): String? =
        request.query[QUERY_TOKEN] ?: FormUrlEncoded.decode(request.body)[QUERY_TOKEN]

    /** 表单页按本次 token 渲染：action 与隐藏字段都带上，POST 不管丢不丢查询串都认得出。 */
    private fun formPage(token: String): String = FORM_PAGE.replace(FORM_TOKEN_SLOT, token)

    /** 定长比较：不让"猜 token"从响应时间上占便宜。 */
    private fun tokenMatches(candidate: String?): Boolean {
        if (candidate == null || candidate.length != token.length) return false
        return MessageDigest.isEqual(
            candidate.toByteArray(Charsets.UTF_8),
            token.toByteArray(Charsets.UTF_8),
        )
    }

    private fun htmlResponse(body: String, status: String = OK_STATUS): String = buildString {
        append("HTTP/1.1 ").append(status).append("\r\n")
        append("Content-Type: text/html; charset=utf-8\r\n")
        // 长度按 UTF-8 字节算：中文 body 用字符数会短一截，浏览器会一直等剩下的字节。
        append("Content-Length: ").append(body.toByteArray(Charsets.UTF_8).size).append("\r\n")
        append("Cache-Control: no-store\r\n")
        append("Referrer-Policy: no-referrer\r\n")
        append("X-Content-Type-Options: nosniff\r\n")
        append("Connection: close\r\n\r\n")
        append(body)
    }

    /** 一次写完整个响应再 flush；写失败只说明对面先走了，这里不再做什么。 */
    private fun send(output: OutputStream, response: String) {
        runCatching {
            output.write(response.toByteArray(Charsets.UTF_8))
            output.flush()
        }
    }

    /**
     * 回执路径的收尾：写完整响应 → flush → [stop] → 半关输出。
     *
     * 半关（FIN）让手机立刻读到 EOF，不必等收线程走到 client.close()；
     * 无论如何都不会在响应写完之前关掉 socket。
     */
    private fun deliverAndStop(client: Socket, output: OutputStream, response: String) {
        send(output, response)
        stop()
        runCatching { client.shutdownOutput() }
    }

    companion object {
        /** 二维码指向的路径；GET 出表单，POST 收表单。 */
        const val ADD_PATH = "/add"

        /**
         * token 的名字：查询串 `<ADD_PATH>?t=...` 与表单隐藏字段 `name="t"` 是同名同值，
         * 服务端两边都认——手机浏览器在提交时把查询串丢掉也不会认不出来。
         */
        const val QUERY_TOKEN = "t"

        const val NO_LAN_MESSAGE = "未连接局域网"

        private const val OK_STATUS = "200 OK"
        private const val BAD_FORM_STATUS = "400 Bad Request"
        private const val FORBIDDEN_STATUS = "403 Forbidden"
        private const val NOT_FOUND_STATUS = "404 Not Found"

        /** 表单页里给 token 留的槽位：渲染时换成这一次的 token。 */
        private const val FORM_TOKEN_SLOT = "__LAN_ADD_TOKEN__"

        /** 页面总共活 5 分钟：超时自动关，避免忘了退出时留下一个监听端口。 */
        const val DEFAULT_TTL_MS = 5 * 60 * 1000L

        /** 最多 5 次 /add 尝试（正常的 GET 表单也算一次）。 */
        const val DEFAULT_MAX_ATTEMPTS = 5

        private const val BACKLOG = 4
        private const val POLL_MS = 500
        private const val IO_TIMEOUT_MS = 3000
        private const val PORT_ATTEMPTS = 16
        const val PORT_MIN = 49152
        const val PORT_MAX = 65535

        private const val HEX = "0123456789abcdef"

        private val random = SecureRandom()

        /** 32 位小写十六进制。 */
        fun newToken(): String {
            val bytes = ByteArray(16)
            random.nextBytes(bytes)
            val out = StringBuilder(32)
            for (b in bytes) {
                out.append(HEX[(b.toInt() shr 4) and 0xF])
                out.append(HEX[b.toInt() and 0xF])
            }
            return out.toString()
        }

        /** 49152-65535 里的随机端口（IANA 动态端口段，避开 Emby 常用的 8096/8920）。 */
        fun randomLanPort(): Int = PORT_MIN + random.nextInt(PORT_MAX - PORT_MIN + 1)

        /**
         * 表单页：地址/账号/密码 + 提交，另外把 token 带上两份（[FORM_TOKEN_SLOT]）。
         *
         * 全部内联、零外部请求（电视常在内网，引 CDN 只会白屏）；不靠 JS 拼请求，
         * 就是最朴素的原生表单 POST，手机浏览器怎么都能提交。
         *
         * token 必须同时出现在 action 的查询串和隐藏字段里：真机上出现过浏览器提交时
         * 把 `?t=` 丢掉、POST 只到 `/add` 的情况，那一次提交就整份丢了。
         */
        private val FORM_PAGE = """
<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=1">
<title>添加 Emby 服务器</title>
<style>
  * { box-sizing: border-box; -webkit-tap-highlight-color: transparent; }
  body { margin: 0; padding: 20px; background: #11151c; color: #eef2f7;
         font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "Helvetica Neue", sans-serif; }
  .card { max-width: 480px; margin: 0 auto; background: #1b222c; border-radius: 16px; padding: 22px; }
  h1 { margin: 0 0 6px; font-size: 20px; }
  p.sub { margin: 0 0 20px; font-size: 13px; color: #9fb0c4; line-height: 1.5; }
  label { display: block; margin: 0 0 6px; font-size: 13px; color: #b9c7d8; }
  input { width: 100%; padding: 13px; font-size: 16px; color: #eef2f7; background: #121821;
          border: 1px solid #2c3745; border-radius: 10px; margin-bottom: 16px; }
  input:focus { outline: none; border-color: #6ea8fe; }
  button { width: 100%; padding: 15px; font-size: 16px; font-weight: 600; color: #08111c;
           background: #6ea8fe; border: 0; border-radius: 10px; }
  button:active { background: #4f92f2; }
  .tip { margin: 14px 0 0; font-size: 12px; color: #7d8ea3; line-height: 1.5; }
</style>
</head>
<body>
<div class="card">
  <h1>添加 Emby 服务器</h1>
  <p class="sub">填好后点「发送到电视」，电视会自动填入并连接。只对当前这一页有效，电视离开该页面即失效。</p>
  <form method="post" action="/add?t=__LAN_ADD_TOKEN__">
    <!-- 查询串丢了也还有这一份：action 里的 t 与隐藏字段同值，服务端两个都认。 -->
    <input type="hidden" name="t" value="__LAN_ADD_TOKEN__">
    <label for="url">服务器地址</label>
    <input id="url" name="url" type="text" inputmode="url" autocapitalize="off" autocorrect="off"
           autocomplete="off" placeholder="http://192.168.1.10:8096" required>
    <label for="username">用户名</label>
    <input id="username" name="username" type="text" autocapitalize="off" autocorrect="off"
           autocomplete="username" placeholder="Emby 用户名">
    <label for="password">密码</label>
    <input id="password" name="password" type="password" autocomplete="current-password" placeholder="密码">
    <button type="submit">发送到电视</button>
  </form>
  <p class="tip">地址、账号、密码只会发到这台电视，不经过任何服务器。</p>
</div>
</body>
</html>
"""

        /** 回执：一句话，不回显任何字段，也不带 token。 */
        private val SENT_PAGE = """
<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>已发送</title>
<style>
  body { margin: 0; padding: 40px 20px; background: #11151c; color: #eef2f7;
         font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif; text-align: center; }
  .card { max-width: 420px; margin: 0 auto; background: #1b222c; border-radius: 16px; padding: 28px 22px; }
  h1 { margin: 0 0 10px; font-size: 20px; }
  p { margin: 0; font-size: 14px; color: #b9c7d8; line-height: 1.6; }
</style>
</head>
<body>
<div class="card">
  <h1>已发送，请回到电视</h1>
  <p>电视正在用这份信息连接服务器，结果会显示在电视屏幕上。</p>
</div>
</body>
</html>
"""

        /** 表单缺地址时的回执：只说"要回电视重新扫码"，不回显用户填了什么。 */
        private val BAD_FORM_PAGE = """
<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>内容不完整</title>
<style>
  body { margin: 0; padding: 40px 20px; background: #11151c; color: #eef2f7;
         font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif; text-align: center; }
  .card { max-width: 420px; margin: 0 auto; background: #1b222c; border-radius: 16px; padding: 28px 22px; }
  h1 { margin: 0 0 10px; font-size: 20px; }
  p { margin: 0; font-size: 14px; color: #b9c7d8; line-height: 1.6; }
</style>
</head>
<body>
<div class="card">
  <h1>内容不完整</h1>
  <p>服务器地址没填或过长，请回到电视重新扫码。</p>
</div>
</body>
</html>
"""

        /**
         * token 不对或服务已经收摊时的回执。
         *
         * 必须给一句话的回执：空 body 的 4xx/5xx 会让手机浏览器只显示
         * "网页无法打开 / ERR_HTTP_RESPONSE_CODE_FAILURE"，用户完全不知道自己该做什么。
         * 这里不区分"没带 token"和"token 错了"，也不回显任何提交内容。
         */
        private val STALE_PAGE = """
<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>链接已失效</title>
<style>
  body { margin: 0; padding: 40px 20px; background: #11151c; color: #eef2f7;
         font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif; text-align: center; }
  .card { max-width: 420px; margin: 0 auto; background: #1b222c; border-radius: 16px; padding: 28px 22px; }
  h1 { margin: 0 0 10px; font-size: 20px; }
  p { margin: 0; font-size: 14px; color: #b9c7d8; line-height: 1.6; }
</style>
</head>
<body>
<div class="card">
  <h1>链接已失效</h1>
  <p>链接已失效，请在电视上重新打开添加服务器。</p>
</div>
</body>
</html>
"""

        /** 路径不对：就是一句"没有这个页面"，不透露这台电视上还挂着什么。 */
        private val NOT_FOUND_PAGE = """
<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>页面不存在</title>
<style>
  body { margin: 0; padding: 40px 20px; background: #11151c; color: #eef2f7;
         font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif; text-align: center; }
  .card { max-width: 420px; margin: 0 auto; background: #1b222c; border-radius: 16px; padding: 28px 22px; }
  h1 { margin: 0 0 10px; font-size: 20px; }
  p { margin: 0; font-size: 14px; color: #b9c7d8; line-height: 1.6; }
</style>
</head>
<body>
<div class="card">
  <h1>页面不存在</h1>
  <p>请回到电视重新扫码。</p>
</div>
</body>
</html>
"""
    }
}
