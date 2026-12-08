package com.whitebear.emby.core.data.impl

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.whitebear.emby.core.data.EVENT_TIME_UPDATE
import com.whitebear.emby.core.data.Session
import com.whitebear.emby.support.InMemorySessionStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * The wiring of [ResponseCache] into [EmbyRepositoryImpl], proven by counting what actually reaches the
 * server: a second identical read must not produce a second request, and a play-state write must.
 *
 * A throwaway in-process HTTP server is used instead of the shared mock Emby so the request counts are
 * exact and the test owns every byte it gets back.
 */
class RepositoryCacheTest {

    private lateinit var server: HttpServer
    private lateinit var repository: EmbyRepositoryImpl
    private val requests = ConcurrentHashMap<String, AtomicInteger>()
    private val port = AtomicInteger()

    private fun countOf(key: String): Int = requests[key]?.get() ?: 0

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange -> handle(exchange) }
        server.start()
        port.set(server.address.port)
        repository = EmbyRepositoryImpl(null, InMemorySessionStore(), session())
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    private fun apiBase(): String = "http://127.0.0.1:${port.get()}/emby"

    private fun session(): Session = Session(
        serverUrl = "http://127.0.0.1:${port.get()}",
        apiBase = apiBase(),
        token = "test-token",
        userId = "u1",
        userName = "白熊",
    )

    private fun handle(exchange: HttpExchange) {
        val method = exchange.requestMethod
        // A stored session keeps the /emby prefix while probing hits the origin root: accept both.
        val path = exchange.requestURI.path.removePrefix("/emby")
        requests.computeIfAbsent("$method $path") { AtomicInteger() }.incrementAndGet()
        runCatching { exchange.requestBody.readBytes() }

        val body = when {
            path == "/System/Info/Public" -> """{"ServerName":"Hermetic","Version":"4.8.0.0"}"""
            path == "/Users/AuthenticateByName" && method == "POST" ->
                """{"AccessToken":"test-token","User":{"Id":"u1","Name":"白熊"}}"""
            path == "/Users/u1/Views" ->
                """{"Items":[{"Id":"lib-movies","Name":"电影","CollectionType":"movies"}],"TotalRecordCount":1}"""
            path == "/Users/u1/Items/Resume" ->
                """{"Items":[{"Id":"m1","Name":"星际穿越","UserData":{"PlaybackPositionTicks":500}}],"TotalRecordCount":1}"""
            path == "/Users/u1/Items/Latest" -> """[{"Id":"m2","Name":"教父","Type":"Movie"}]"""
            path == "/Users/u1/Items" ->
                """{"Items":[{"Id":"m3","Name":"白夜追凶","Type":"Series"}],"TotalRecordCount":1}"""
            path.startsWith("/Users/u1/Items/") -> """{"Id":"detail","Name":"详情","Type":"Movie"}"""
            path.endsWith("/Seasons") -> """{"Items":[{"Id":"season-1","Name":"第一季","Type":"Season"}],"TotalRecordCount":1}"""
            path.endsWith("/Episodes") -> """{"Items":[{"Id":"ep-1","Name":"第一集","Type":"Episode"}],"TotalRecordCount":1}"""
            path.endsWith("/NextUp") -> """{"Items":[{"Id":"ep-2","Name":"下一集","Type":"Episode"}],"TotalRecordCount":1}"""
            path.startsWith("/Items/") && path.endsWith("/PlaybackInfo") ->
                """{"MediaSources":[{"Id":"source-1","Container":"mkv"}],"PlaySessionId":"ps-1"}"""
            path.startsWith("/Users/u1/PlayedItems/") -> """{"Played":true}"""
            path.startsWith("/Users/u1/FavoriteItems/") -> """{"IsFavorite":true}"""
            path.startsWith("/Sessions/Playing") -> """{}"""
            else -> """{}"""
        }
        val bytes = body.toByteArray(Charsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
        exchange.sendResponseHeaders(200, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    @Test
    fun homeRowsAndLibrariesAreEachReadOnce() = runBlocking {
        repeat(3) {
            assertEquals(1, repository.views().size)
            assertEquals(1, repository.resume(limit = 12).size)
            assertEquals(1, repository.latest(limit = 16).size)
            assertEquals(1, repository.items(parentId = "lib-movies", limit = 30).items.size)
        }

        assertEquals("views 只请求一次", 1, countOf("GET /Users/u1/Views"))
        assertEquals("resume 只请求一次", 1, countOf("GET /Users/u1/Items/Resume"))
        assertEquals("latest 只请求一次", 1, countOf("GET /Users/u1/Items/Latest"))
        assertEquals("items 只请求一次", 1, countOf("GET /Users/u1/Items"))
    }

    @Test
    fun detailAndSeriesReadsAreCachedToo() = runBlocking {
        repeat(2) {
            assertEquals("detail", repository.item("abc123").id)
            assertEquals(1, repository.seasons("series-1").size)
            assertEquals(1, repository.episodes("series-1", "season-1").size)
        }

        assertEquals(1, countOf("GET /Users/u1/Items/abc123"))
        assertEquals(1, countOf("GET /Shows/series-1/Seasons"))
        assertEquals(1, countOf("GET /Shows/series-1/Episodes"))
    }

    @Test
    fun playbackCallsAreNeverCached() = runBlocking {
        repository.playbackInfo("m1")
        repository.playbackInfo("m1")
        repository.reportPlaying("m1", "ps-1", 0L, "DirectPlay", null, 1.0, 0L)
        repository.reportPlaying("m1", "ps-1", 0L, "DirectPlay", null, 1.0, 0L)
        repository.reportProgress("m1", "ps-1", 10L, false, "DirectPlay", null, 1.0, 0L, emptyList(), EVENT_TIME_UPDATE)
        repository.reportProgress("m1", "ps-1", 20L, false, "DirectPlay", null, 1.0, 0L, emptyList(), EVENT_TIME_UPDATE)
        repository.setFavorite("m1", true)
        repository.setFavorite("m1", true)

        assertEquals("PlaybackInfo 每次都问服务器", 2, countOf("POST /Items/m1/PlaybackInfo"))
        assertEquals("Sessions/Playing 每次都问服务器", 2, countOf("POST /Sessions/Playing"))
        assertEquals("Progress 每次都问服务器", 2, countOf("POST /Sessions/Playing/Progress"))
        assertEquals("收藏写操作不走缓存", 2, countOf("POST /Users/u1/FavoriteItems/m1"))
    }

    @Test
    fun markingWatchedInvalidatesEveryHomeRow() = runBlocking {
        repository.items(parentId = "lib-movies").items
        repository.resume()
        repository.latest()
        assertEquals(1, countOf("GET /Users/u1/Items"))
        assertEquals(1, countOf("GET /Users/u1/Items/Resume"))

        repository.setPlayed("m1", true)

        repository.items(parentId = "lib-movies").items
        repository.resume()
        repository.latest()

        assertEquals("已看后 items 必须重取", 2, countOf("GET /Users/u1/Items"))
        assertEquals("已看后 resume 必须重取", 2, countOf("GET /Users/u1/Items/Resume"))
        assertEquals("已看后 latest 必须重取", 2, countOf("GET /Users/u1/Items/Latest"))
    }

    @Test
    fun favoritingAlsoInvalidatesTheCachedRows() = runBlocking {
        repository.item("m1")
        repository.latest()
        assertEquals(1, countOf("GET /Users/u1/Items/m1"))

        repository.setFavorite("m1", true)

        repository.item("m1")
        repository.latest()
        assertEquals("收藏后详情必须重取", 2, countOf("GET /Users/u1/Items/m1"))
        assertEquals("收藏后 latest 必须重取", 2, countOf("GET /Users/u1/Items/Latest"))
    }

    @Test
    fun clearCacheForcesTheNextReadOutOfNetwork() = runBlocking {
        repository.views()
        repository.views()
        assertEquals(1, countOf("GET /Users/u1/Views"))

        repository.clearCache()

        repository.views()
        assertEquals(2, countOf("GET /Users/u1/Views"))
    }

    @Test
    fun logoutDropsTheCachedRowsOfThePreviousSession() = runBlocking {
        repository.views()
        assertEquals(1, countOf("GET /Users/u1/Views"))

        repository.logout()
        repository.login("127.0.0.1:${port.get()}", "u1", "p")
        repository.views()

        assertEquals("重新登录后不能复用旧缓存", 2, countOf("GET /Users/u1/Views"))
        assertTrue("探测与登录本身不走缓存", countOf("GET /System/Info/Public") >= 1)
    }
}
