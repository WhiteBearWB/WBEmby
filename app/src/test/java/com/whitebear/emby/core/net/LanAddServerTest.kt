package com.whitebear.emby.core.net

import java.io.ByteArrayInputStream
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 局域网地址挑选：只有它会被写进二维码，挑错了手机就连不上。 */
class LanAddressesTest {

    @Test
    fun homeSubnetWinsOverCarrierNatAndDockerBridges() {
        val chosen = LanAddresses.select(
            listOf(
                LanEndpoint("rmnet_data0", "100.71.2.3"),
                LanEndpoint("docker0", "172.17.0.1"),
                LanEndpoint("wlan0", "192.168.1.23"),
            ),
        )
        assertEquals("192.168.1.23", chosen?.ip)
    }

    @Test
    fun tenDotSubnetBeatsADockerBridge() {
        val chosen = LanAddresses.select(
            listOf(LanEndpoint("docker0", "172.17.0.1"), LanEndpoint("eth0", "10.0.0.7")),
        )
        assertEquals("10.0.0.7", chosen?.ip)
    }

    @Test
    fun loopbackAnyAndLinkLocalAddressesAreNeverOffered() {
        assertNull(LanAddresses.select(listOf(LanEndpoint("lo", "127.0.0.1"))))
        assertNull(LanAddresses.select(listOf(LanEndpoint("any", "0.0.0.0"))))
        assertNull(LanAddresses.select(listOf(LanEndpoint("wlan0", "169.254.10.20"))))
        assertNull(LanAddresses.select(emptyList()))
        assertNull(LanAddresses.select(listOf(LanEndpoint("bad", "192.168.1"))))
    }

    @Test
    fun publicAddressIsStillUsableWhenNothingBetterExists() {
        val chosen = LanAddresses.select(listOf(LanEndpoint("eth0", "203.0.113.9")))
        assertEquals("203.0.113.9", chosen?.ip)
    }
}

/** token 是唯一门槛，格式必须固定。 */
class LanAddTokenTest {

    @Test
    fun tokenIsThirtyTwoLowercaseHexCharacters() {
        val token = LanAddServer.newToken()
        assertEquals(32, token.length)
        assertTrue(token.all { it in "0123456789abcdef" })
        assertEquals(token, token.lowercase())
    }

    @Test
    fun everyTokenIsNew() {
        val tokens = (1..64).map { LanAddServer.newToken() }.toSet()
        assertEquals(64, tokens.size)
    }

    @Test
    fun defaultPortIsInTheDynamicRange() {
        repeat(200) {
            val port = LanAddServer.randomLanPort()
            assertTrue("port " + port, port in LanAddServer.PORT_MIN..LanAddServer.PORT_MAX)
        }
    }
}

/** 表单解码：手机浏览器发的是 application/x-www-form-urlencoded。 */
class FormUrlEncodedTest {

    @Test
    fun plusIsASpaceAndPercentEscapesAreUtf8() {
        assertEquals("p@ss word", FormUrlEncoded.percentDecode("p%40ss+word"))
        assertEquals("小明", FormUrlEncoded.percentDecode("%E5%B0%8F%E6%98%8E"))
        assertEquals("a b", FormUrlEncoded.percentDecode("a+b"))
        assertEquals("plain", FormUrlEncoded.percentDecode("plain"))
    }

    @Test
    fun brokenPercentEscapesAreKeptAsTheyAre() {
        assertEquals("%zz", FormUrlEncoded.percentDecode("%zz"))
        assertEquals("100%", FormUrlEncoded.percentDecode("100%"))
    }

    @Test
    fun decodingPairsKeepsTheFirstOfDuplicateNames() {
        val fields = FormUrlEncoded.decode("url=a&user=x&url=b")
        assertEquals("a", fields["url"])
        assertEquals("x", fields["user"])
    }

    @Test
    fun absentValueIsAnEmptyString() {
        assertEquals("", FormUrlEncoded.decode("url").getValue("url"))
        assertTrue(FormUrlEncoded.decode("").isEmpty())
    }
}

/** 表单字段与回填规则。 */
class LanAddFormTest {

    @Test
    fun canonicalFieldsFillTheSubmission() {
        val submission = LanAddForm.parse(
            "url=http%3A%2F%2F192.168.1.10%3A8096&username=kid&password=p%40ss",
        )
        assertEquals("http://192.168.1.10:8096", submission?.address)
        assertEquals("kid", submission?.username)
        assertEquals("p@ss", submission?.password)
    }

    @Test
    fun aliasesAreAccepted() {
        val submission = LanAddForm.parse("server=nas.lan%3A8096&user=me&pass=secret")
        assertEquals("nas.lan:8096", submission?.address)
        assertEquals("me", submission?.username)
        assertEquals("secret", submission?.password)
    }

    @Test
    fun addressIsRequired() {
        assertNull(LanAddForm.parse("username=kid&password=p"))
        assertNull(LanAddForm.parse("url=%20%20&username=kid"))
        assertNull(LanAddForm.parse(""))
    }

    @Test
    fun credentialsMayBeEmpty() {
        val submission = LanAddForm.parse("url=https%3A%2F%2Fmedia.example.com")
        assertEquals("https://media.example.com", submission?.address)
        assertEquals("", submission?.username)
        assertEquals("", submission?.password)
    }

    @Test
    fun oversizedFieldsAreRefusedInsteadOfStored() {
        val longAddress = "u".repeat(LanAddForm.MAX_ADDRESS + 1)
        assertNull(LanAddForm.parse("url=" + longAddress))
        val longUser = "u".repeat(LanAddForm.MAX_CREDENTIAL + 1)
        assertNull(LanAddForm.parse("url=nas.lan&username=" + longUser))
    }
}

/** 最小 HTTP 解析。 */
class LanHttpParserTest {

    @Test
    fun readsMethodPathQueryAndBody() {
        val raw = "POST /add?t=abc HTTP/1.1\r\nHost: tv\r\nContent-Length: 7\r\n\r\nname=hi"
        val request = LanHttpParser.read(ByteArrayInputStream(raw.toByteArray(Charsets.UTF_8)))
        assertEquals("POST", request?.method)
        assertEquals("/add", request?.path)
        assertEquals("abc", request?.query?.get("t"))
        assertEquals("name=hi", request?.body)
    }

    @Test
    fun acceptsBareLineFeeds() {
        val raw = "GET /add?t=abc HTTP/1.1\nHost: tv\n\n"
        val request = LanHttpParser.read(ByteArrayInputStream(raw.toByteArray(Charsets.UTF_8)))
        assertEquals("GET", request?.method)
        assertEquals("abc", request?.query?.get("t"))
        assertEquals("", request?.body)
    }

    @Test
    fun rejectsLinesThatAreNotAPathRequest() {
        assertNull(LanHttpParser.read(ByteArrayInputStream("garbage\r\n\r\n".toByteArray())))
        assertNull(LanHttpParser.read(ByteArrayInputStream("GET * HTTP/1.1\r\n\r\n".toByteArray())))
        assertNull(LanHttpParser.read(ByteArrayInputStream(ByteArray(0))))
    }
}

/**
 * 真的开一个 socket 跑一遍：只绑回环（测试机就是本机），端口交给系统分配。
 */
class LanAddServerTest {

    private fun ready(server: LanAddServer): Int {
        val started = server.start()
        assertTrue("start failed: " + started, started is LanAddServer.Start.Ready)
        val url = (started as LanAddServer.Start.Ready).url
        // 码里必须是真实绑定的端口，否则手机扫了也连不上。
        return url.removePrefix("http://127.0.0.1:").substringBefore('/').toInt()
    }

    private fun newServer(
        onSubmission: (LanAddSubmission) -> Unit = {},
        maxAttempts: Int = LanAddServer.DEFAULT_MAX_ATTEMPTS,
    ): LanAddServer = LanAddServer(
        endpoint = LanEndpoint("lo", "127.0.0.1"),
        onSubmission = onSubmission,
        maxAttempts = maxAttempts,
        portSource = { 0 },
    )

    private fun exchange(port: Int, raw: String): String {
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 3000
            val out = socket.getOutputStream()
            out.write(raw.toByteArray(Charsets.UTF_8))
            out.flush()
            return socket.getInputStream().readBytes().toString(Charsets.UTF_8)
        }
    }

    private fun get(target: String): String =
        "GET " + target + " HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n"

    private fun post(target: String, body: String): String =
        "POST " + target + " HTTP/1.1\r\nHost: 127.0.0.1\r\n" +
            "Content-Type: application/x-www-form-urlencoded\r\n" +
            "Content-Length: " + body.toByteArray(Charsets.UTF_8).size + "\r\n\r\n" + body

    /** 从表单页里取 token：action 的查询串与隐藏字段必须都在，且是同一个值。 */
    private fun tokenFromForm(response: String): String {
        val fromAction = Regex("action=\"/add\\?t=([0-9a-f]{32})\"")
            .find(response)?.groupValues?.get(1)
        val fromHidden = Regex("name=\"t\" value=\"([0-9a-f]{32})\"")
            .find(response)?.groupValues?.get(1)
        assertTrue("action 里没有 token：" + response, fromAction != null)
        assertEquals("隐藏字段与 action 里的 token 必须一致", fromAction, fromHidden)
        return fromAction!!
    }

    /** 收到的字节数必须与 Content-Length 一致：少一个字节手机就卡在"网页无法打开"。 */
    private fun assertWholeBody(response: String) {
        val head = response.substringBefore("\r\n\r\n")
        val body = response.substringAfter("\r\n\r\n")
        val declared = Regex("Content-Length: (\\d+)")
            .find(head)?.groupValues?.get(1)?.toInt()
        assertTrue("响应没有 Content-Length：" + head, declared != null)
        assertEquals(
            "声明的长度必须等于实际收到的字节数",
            declared,
            body.toByteArray(Charsets.UTF_8).size,
        )
        assertTrue("回执页必须是完整的 HTML", body.trimEnd().endsWith("</html>"))
    }

    @Test
    fun qrUrlPointsAtTheAddPathWithTheToken() {
        val server = newServer()
        try {
            val started = server.start() as LanAddServer.Start.Ready
            val port = started.url.removePrefix("http://127.0.0.1:").substringBefore('/')
            assertEquals("http://127.0.0.1:" + port + "/add?t=" + server.token, started.url)
            assertTrue(server.isRunning)
        } finally {
            server.stop()
        }
    }

    @Test
    fun getWithTheTokenReturnsTheFormPage() {
        val server = newServer()
        try {
            val port = ready(server)
            val response = exchange(port, get("/add?t=" + server.token))
            assertTrue(response.startsWith("HTTP/1.1 200"))
            assertTrue(response.contains("name=\"url\""))
            assertTrue(response.contains("name=\"username\""))
            assertTrue(response.contains("name=\"password\""))
            assertTrue(response.contains("charset=utf-8"))
            assertWholeBody(response)
            assertTrue(server.isRunning)
        } finally {
            server.stop()
        }
    }

    /**
     * 真机现象的回归点：浏览器提交表单时把 `?t=` 丢了，POST 只到 `/add`。
     * token 必须同时写在 action 和隐藏字段里，才能扛住这一次丢失。
     */
    @Test
    fun theFormCarriesTheTokenInBothTheActionAndAHiddenField() {
        val server = newServer()
        try {
            val port = ready(server)
            val response = exchange(port, get("/add?t=" + server.token))
            val fromForm = tokenFromForm(response)
            assertEquals(server.token, fromForm)
            assertTrue(response.contains("method=\"post\""))
        } finally {
            server.stop()
        }
    }

    /**
     * token 不对（或压根没带）必须给一句可读的话。
     *
     * 空 body 的 4xx 会让手机浏览器只显示 "网页无法打开 / ERR_HTTP_RESPONSE_CODE_FAILURE"，
     * 用户看不出是自己该回电视重新扫码。同时这里不泄露任何东西：
     * 不区分"没带"与"错了"，不回显提交内容，也不回显 token。
     */
    @Test
    fun wrongOrMissingTokenIsAReadable403() {
        val server = newServer()
        try {
            val port = ready(server)
            val wrong = exchange(port, get("/add?t=deadbeef"))
            assertTrue(wrong.startsWith("HTTP/1.1 403"))
            assertWholeBody(wrong)
            assertTrue(wrong.contains("链接已失效"))
            assertTrue(wrong.contains("请在电视上重新打开添加服务器"))
            assertFalse("不回显 token", wrong.contains(server.token))

            val missing = exchange(port, get("/add"))
            assertEquals("没带 token 与 token 错了必须一模一样", missing, wrong)
        } finally {
            server.stop()
        }
    }

    @Test
    fun unknownPathsAre404AndDoNotSpendAttempts() {
        val server = newServer(maxAttempts = 2)
        try {
            val port = ready(server)
            repeat(5) {
                assertTrue(exchange(port, get("/favicon.ico")).startsWith("HTTP/1.1 404"))
                assertTrue(exchange(port, get("/config?t=" + server.token)).startsWith("HTTP/1.1 404"))
            }
            assertTrue(server.isRunning)
            // 尝试次数没被占掉：两次正常 GET 仍然可以。
            repeat(2) {
                assertTrue(exchange(port, get("/add?t=" + server.token)).startsWith("HTTP/1.1 200"))
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun theSixthAttemptIsRefusedAndTheServiceStops() {
        val callback = AtomicInteger()
        val server = newServer(onSubmission = { callback.incrementAndGet() })
        val port = ready(server)
        repeat(LanAddServer.DEFAULT_MAX_ATTEMPTS) {
            assertTrue(exchange(port, get("/add?t=" + server.token)).startsWith("HTTP/1.1 200"))
        }
        assertTrue(server.isRunning)
        val refused = exchange(port, get("/add?t=" + server.token))
        assertTrue(refused.startsWith("HTTP/1.1 403"))
        assertTrue(refused.contains("链接已失效"))
        assertFalse(server.isRunning)
        assertEquals(0, callback.get())
    }

    @Test
    fun postWithTheTokenHandsTheSubmissionOverAndStopsTheService() {
        val got = AtomicReference<LanAddSubmission?>()
        val latch = CountDownLatch(1)
        val server = newServer(onSubmission = {
            got.set(it)
            latch.countDown()
        })
        val port = ready(server)
        val body = "url=http%3A%2F%2F192.168.1.10%3A8096&username=%E5%B0%8F%E6%98%8E" +
            "&password=p%40ss+word"

        val response = exchange(port, post("/add?t=" + server.token, body))

        assertTrue(response.startsWith("HTTP/1.1 200"))
        assertTrue(response.contains("已发送"))
        assertFalse("收到提交后服务必须关掉", server.isRunning)
        assertTrue(latch.await(3, TimeUnit.SECONDS))
        assertEquals("http://192.168.1.10:8096", got.get()?.address)
        assertEquals("小明", got.get()?.username)
        assertEquals("p@ss word", got.get()?.password)
    }

    @Test
    fun postWithAWrongTokenChangesNothing() {
        val callback = AtomicInteger()
        val server = newServer(onSubmission = { callback.incrementAndGet() })
        try {
            val port = ready(server)
            val response = exchange(port, post("/add?t=nope", "url=nas.lan&username=kid&password=x"))
            assertTrue(response.startsWith("HTTP/1.1 403"))
            assertTrue(response.contains("链接已失效"))
            assertFalse("不回显提交内容", response.contains("nas.lan"))
            assertEquals(0, callback.get())
            assertTrue(server.isRunning)
        } finally {
            server.stop()
        }
    }

    @Test
    fun postWithoutAnAddressIsRefusedAndTheServiceStaysUp() {
        val callback = AtomicInteger()
        val server = newServer(onSubmission = { callback.incrementAndGet() })
        try {
            val port = ready(server)
            val response = exchange(port, post("/add?t=" + server.token, "username=kid&password=x"))
            assertTrue(response.startsWith("HTTP/1.1 400"))
            assertEquals(0, callback.get())
            assertTrue(server.isRunning)
        } finally {
            server.stop()
        }
    }

    /**
     * 真机那一次请求的完整复现与修复验证：从表单里取出 token，
     * 然后 POST 到一个**没有查询串**的 /add（地址栏就是 http://ip:port/add）。
     * token 只能从隐藏字段来，否则就是用户看到的"网页无法打开 + 电视没收到"。
     */
    @Test
    fun aFormSubmissionStillArrivesWhenTheQueryStringIsDropped() {
        val got = AtomicReference<LanAddSubmission?>()
        val latch = CountDownLatch(1)
        val server = newServer(onSubmission = {
            got.set(it)
            latch.countDown()
        })
        val port = ready(server)

        val token = tokenFromForm(exchange(port, get("/add?t=" + server.token)))

        val response = exchange(
            port,
            post(
                "/add",
                "t=" + token + "&url=http%3A%2F%2F192.168.1.10%3A8096" +
                    "&username=%E5%B0%8F%E6%98%8E&password=p%40ss+word",
            ),
        )

        assertTrue(response.startsWith("HTTP/1.1 200"))
        assertTrue(response.contains("已发送"))
        assertWholeBody(response)
        assertTrue("回执之后必须回调电视", latch.await(3, TimeUnit.SECONDS))
        assertEquals("http://192.168.1.10:8096", got.get()?.address)
        assertEquals("小明", got.get()?.username)
        assertEquals("p@ss word", got.get()?.password)
        assertFalse("收到提交后服务必须关掉", server.isRunning)
    }

    /** 回执整份送达之后服务才收摊：读到的字节数正好等于 Content-Length。 */
    @Test
    fun theReceiptArrivesWholeBeforeTheServiceCloses() {
        val server = newServer()
        val port = ready(server)

        val response = exchange(port, post("/add?t=" + server.token, "url=nas.lan%3A8096"))

        assertTrue(response.startsWith("HTTP/1.1 200"))
        assertWholeBody(response)
        assertTrue(response.contains("已发送，请回到电视"))
        assertFalse(server.isRunning)
        assertNull(server.url)
    }

    @Test
    fun postToAnUnknownPathIs404() {
        val server = newServer()
        try {
            val port = ready(server)
            val response = exchange(port, post("/api/add?t=" + server.token, "url=nas.lan"))
            assertTrue(response.startsWith("HTTP/1.1 404"))
            assertFalse("不透露这台电视上挂的是什么", response.contains(server.token))
            assertTrue(server.isRunning)
        } finally {
            server.stop()
        }
    }

    @Test
    fun theServiceClosesItselfOnceItsTimeToLiveIsOver() {
        var clock = 0L
        val server = LanAddServer(
            endpoint = LanEndpoint("lo", "127.0.0.1"),
            onSubmission = {},
            ttlMs = 100,
            now = { clock },
            portSource = { 0 },
        )
        ready(server)
        assertTrue(server.isRunning)
        clock = 10_000
        val deadline = System.currentTimeMillis() + 3000
        while (server.isRunning && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertFalse(server.isRunning)
    }

    @Test
    fun stoppingTwiceIsHarmless() {
        val server = newServer()
        ready(server)
        server.stop()
        server.stop()
        assertFalse(server.isRunning)
        assertNull(server.url)
    }
}
