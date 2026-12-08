package com.whitebear.emby.core.net

import com.whitebear.emby.core.data.EmbyException
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/**
 * D2 的传输层闭环：401 → 静默重登 → **用新 token 重放一次**；重登失败 → 401 原样抛出并触发登出。
 *
 * 用一个本地 HttpServer 而不是 mock Emby：这里要断言的是"到底发了几个请求、每个请求带的是哪个
 * token"，而不是 Emby 的语义。
 */
class TransportReloginTest {

    private lateinit var server: HttpServer
    private var port = 0
    private val tokens = Collections.synchronizedList(mutableListOf<String>())
    private val requests = AtomicInteger()

    @Volatile
    private var token: String = "old-token"

    @Before
    fun setUp() {
        tokens.clear()
        requests.set(0)
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            requests.incrementAndGet()
            val seen = exchange.requestHeaders.getFirst("X-Emby-Token").orEmpty()
            tokens.add(seen)
            val ok = seen == "new-token"
            val body = if (ok) "{}" else ""
            val bytes = body.toByteArray()
            exchange.sendResponseHeaders(if (ok) 200 else 401, if (ok) bytes.size.toLong() else -1L)
            if (ok) exchange.responseBody.use { it.write(bytes) } else exchange.close()
        }
        server.start()
        port = server.address.port
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    private fun base(): String = "http://127.0.0.1:" + port + "/emby"

    private fun transport(relogin: SilentRelogin?) = EmbyTransport(
        client = { EmbyHttp.client(null) },
        deviceName = "jvm-test",
        clientVersion = "1.0",
        deviceIdProvider = { "device-1" },
        tokenProvider = { token },
        relogin = relogin,
    )

    @Test
    fun a401ReLogsInAndReplaysTheRequestOnceWithTheFreshToken() = runTest {
        var relogins = 0
        val relogin = SilentRelogin(
            perform = {
                relogins++
                token = "new-token"
                true
            },
            log = {},
        )

        val body = transport(relogin).get(base(), "/Users")

        assertEquals("{}", body)
        assertEquals("只重登一次", 1, relogins)
        assertEquals("原请求 + 重放", 2, requests.get())
        assertEquals(listOf("old-token", "new-token"), tokens.toList())
    }

    @Test
    fun aFailedReLoginThrowsTheOriginal401AndHandsOverToLogout() = runTest {
        var relogins = 0
        var giveUps = 0
        val relogin = SilentRelogin(
            perform = { relogins++; false },
            log = {},
            onGiveUp = { giveUps++ },
        )

        val error = runCatching { transport(relogin).get(base(), "/Users") }.exceptionOrNull()

        assertTrue(error is EmbyException)
        assertEquals(401, (error as EmbyException).statusCode)
        assertEquals(1, relogins)
        assertEquals("失败要交给上层登出", 1, giveUps)
        assertEquals("失败不重放", 1, requests.get())
    }

    @Test
    fun theCooldownRefusesASecondReLoginWithin30Seconds() = runTest {
        var relogins = 0
        var giveUps = 0
        val relogin = SilentRelogin(
            perform = { relogins++; false },
            log = {},
            onGiveUp = { giveUps++ },
        )
        val client = transport(relogin)

        runCatching { client.get(base(), "/Users") }
        runCatching { client.get(base(), "/Users") }

        assertEquals("30s 内最多一次重登", 1, relogins)
        assertEquals(2, giveUps)
    }

    @Test
    fun aTokenFreeRequestNeverTriggersAReLogin() = runTest {
        var relogins = 0
        val relogin = SilentRelogin(perform = { relogins++; true }, log = {})

        // 登录/探测本来就是无 token 的：401 在这里是"口令错了"，不是"会话过期"
        val error = runCatching {
            transport(relogin).post(base(), "/Users/AuthenticateByName", body = "{}", withToken = false)
        }.exceptionOrNull()

        assertEquals(401, (error as EmbyException).statusCode)
        assertEquals(0, relogins)
    }
}
