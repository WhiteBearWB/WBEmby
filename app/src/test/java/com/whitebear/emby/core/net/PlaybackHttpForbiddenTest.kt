package com.whitebear.emby.core.net

import com.sun.net.httpserver.HttpServer
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * 403 取证的**端到端**证据：真的发请求打到本地假服务器、真的拿到 403、真的落下那一行日志。
 *
 * 这一组同时钉住三件事：
 *  1. 服务器实际收到几份凭据（URL 的 api_key 被刷成当前 token，头被摘掉）；
 *  2. 403 那一行的**逐字**内容（字段顺序、尾 4、脱敏、响应体）；
 *  3. 一次播放只留一行 —— 连发三次 403 也只有一行。
 */
class PlaybackHttpForbiddenTest {

    private lateinit var server: HttpServer
    private var port = 0
    private val err = ByteArrayOutputStream()
    private val originalErr: PrintStream = System.err

    /** 假服务器实际看到的东西。 */
    private val seenHeader = AtomicReference<String?>(null)
    private val seenQuery = AtomicReference<String?>(null)
    private val hits = AtomicInteger(0)

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/videos/403/stream") { exchange ->
            hits.incrementAndGet()
            seenHeader.set(exchange.requestHeaders.getFirst("X-Emby-Token"))
            seenQuery.set(exchange.requestURI.rawQuery)
            val body = """{"error":"Forbidden","api_key":"old-token-abcd"}""".toByteArray()
            // 真机现场（1.0.6）：同一份内容换条线路就通了 —— 那是 CDN/反代在拒，不是 Emby。
            // 这三个头就是唯一能在客户端分辨出来的证据。
            exchange.responseHeaders.add("Via", "1.1 varnish")
            exchange.responseHeaders.add("X-Cache", "MISS")
            exchange.sendResponseHeaders(403, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        port = server.address.port
        System.setErr(PrintStream(err, true))
        // apiBase 与请求同源（127.0.0.1:<port>）：这一条用例走的就是"同源刷新"那条路。
        PlaybackHttp.beginPlayback("ps-1", "src-1", "http://127.0.0.1:" + port)
    }

    @After
    fun tearDown() {
        System.setErr(originalErr)
        server.stop(0)
        // 全局对象：把 token 来源还给"没有 token"，不影响同 JVM 里的其它用例。
        PlaybackHttp.dataSourceFactory(token = null)
        PlaybackHttp.beginPlayback(null, null)
    }

    @Test
    fun forbiddenRequestCarriesOneCredentialAndLogsOneExactLine() {
        // 播放侧现在认的 token 与 URL 里那份不同：URL 必须被换成当前 token，头必须消失。
        PlaybackHttp.dataSourceFactory { "live-token-wxyz" }
        val url = base() + "?MediaSourceId=src-1&PlaySessionId=ps-1&api_key=old-token-abcd"

        val response = PlaybackHttp.client.newCall(
            Request.Builder().url(url).header("X-Emby-Token", "old-token-abcd").get().build(),
        ).execute()
        response.use { assertEquals(403, it.code) }

        assertEquals("一条请求只带一份凭据：URL 的 api_key", "live-token-wxyz", apiKeyOf(seenQuery.get()))
        assertNull("URL 已有 api_key 时绝不加头", seenHeader.get())
        assertEquals(1, hits.get())

        val log = err.toString(Charsets.UTF_8.name())
        // 把真正落下来的那一行存成工件：报告里引用的是日志原文，不是测试里的期望值。
        writeArtifact(forbiddenLine(log))
        assertTrue("轮换那一行：" + log, log.contains("播放 URL：token 已刷新（旧尾4=abcd 新尾4=wxyz）"))
        assertEquals(
            "播放403：url=" + base() + "?MediaSourceId=src-1&PlaySessionId=ps-1&api_key=***" +
                " 头token尾4=无 URLtoken尾4=wxyz 一致=是" +
                " playSessionId=ps-1 mediaSourceId=src-1" +
                """ 响应体={"error":"Forbidden","api_key":"***"}""",
            forbiddenLine(log),
        )
    }

    @Test
    fun forbiddenResponseHeadersAreLoggedOnTheirOwnLine() {
        // 这一行回答"谁在拒绝"：Via/X-Cache 命中时就不是 Emby 自己，重试多少遍都没用。
        PlaybackHttp.dataSourceFactory { "live-token-wxyz" }

        PlaybackHttp.client.newCall(Request.Builder().url(base() + "?api_key=old-token-abcd").get().build())
            .execute().close()

        val log = err.toString(Charsets.UTF_8.name())
        val lines = log.lineSequence().filter { it.contains("播放403：响应头") }.toList()
        assertEquals("响应头取证只许一行：" + log, 1, lines.size)
        val line = lines.first().substringAfter("] ", "").trim()
        writeArtifact(line, "playback403-headers-line.txt")
        assertEquals(
            "播放403：响应头 Via=1.1 varnish X-Cache=MISS 来源=CDN/反代（命中 Via/X-Cache）",
            line,
        )
    }

    @Test
    fun onlyTheFirstForbiddenOfAPlaybackIsLogged() {
        PlaybackHttp.dataSourceFactory { "live-token-wxyz" }

        repeat(3) {
            PlaybackHttp.client.newCall(Request.Builder().url(base() + "?api_key=old-token-abcd").get().build())
                .execute().close()
        }

        val log = err.toString(Charsets.UTF_8.name())
        assertEquals("一次播放只许一行 403 取证（分段请求会连发几十个）", 1, occurrences(log, "播放403：url="))
        assertEquals(3, hits.get())
    }

    private fun base(): String = "http://127.0.0.1:" + port + "/videos/403/stream"

    /** `build/test-artifacts/<name>`：这一场真正打出来的 403 取证行。 */
    private fun writeArtifact(line: String, name: String = "playback403-line.txt") {
        runCatching {
            val file = java.io.File(System.getProperty("user.dir"), "build/test-artifacts/" + name)
            file.parentFile?.mkdirs()
            file.writeText(line, Charsets.UTF_8)
        }
    }

    private fun forbiddenLine(log: String): String =
        log.lineSequence().firstOrNull { it.contains("播放403：") }
            ?.substringAfter("] ", "")
            ?.trim()
            .orEmpty()

    private fun apiKeyOf(query: String?): String? =
        query.orEmpty().split('&').firstOrNull { it.startsWith("api_key=") }?.substringAfter('=')

    private fun occurrences(text: String, needle: String): Int = text.split(needle).size - 1
}
