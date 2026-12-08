package com.whitebear.emby.support

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.whitebear.emby.core.data.Session
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Throwaway in-process HTTP server that records the exact body of every request it answers.
 *
 * 用它而不是共享 mock Emby：这里的断言是"请求体逐字节等于改前抓下来的那一份"，需要完全掌控
 * 每一个字节，且不依赖任何外部进程。
 */
class CapturingEmbyServer : AutoCloseable {

    private val port = AtomicInteger()
    private val http: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

    /** path（去掉 /emby 前缀）-> 最后一次请求体原文。 */
    val bodies = ConcurrentHashMap<String, String>()

    /** path -> 最后一次请求的查询串原文（不含 ?），用来断言"默认档没有多出参数"。 */
    val queries = ConcurrentHashMap<String, String>()

    init {
        http.createContext("/") { exchange -> handle(exchange) }
        http.start()
        port.set(http.address.port)
    }

    fun apiBase(): String = "http://127.0.0.1:${port.get()}/emby"

    fun session(): Session = Session(
        serverUrl = "http://127.0.0.1:${port.get()}",
        apiBase = apiBase(),
        token = "test-token",
        userId = "u1",
        userName = "白熊",
    )

    fun bodyOf(path: String): String? = bodies[path]

    fun queryOf(path: String): String? = queries[path]

    private fun handle(exchange: HttpExchange) {
        val path = exchange.requestURI.path.removePrefix("/emby")
        bodies[path] = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
        queries[path] = exchange.requestURI.rawQuery.orEmpty()
        val json = if (path.endsWith("/PlaybackInfo")) {
            """{"MediaSources":[{"Id":"source-1","Container":"mkv"}],"PlaySessionId":"ps-1"}"""
        } else {
            """{}"""
        }
        val bytes = json.toByteArray(Charsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
        exchange.sendResponseHeaders(200, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    override fun close() = http.stop(0)
}
