package com.whitebear.emby.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

/** The response cache on its own: freshness, TTL, LRU bound, disk round-trip and clearing. */
class ResponseCacheTest {

    @get:Rule
    val folder = TemporaryFolder()

    /** Writable clock, so a TTL can be crossed without sleeping. */
    private var now = 1_000_000L
    private val clock: () -> Long = { now }

    private fun cache(dir: File?, ttlMs: Long = ResponseCache.DEFAULT_TTL_MS, maxEntries: Int = 8) =
        ResponseCache(dir, maxEntries = maxEntries, ttlMs = ttlMs, clock = clock)

    private fun urlsEncoded(dir: File): List<File> = dir.listFiles()?.toList().orEmpty()

    @Test
    fun defaultsMatchTheDocumentedBudget() {
        assertEquals("默认 TTL 5 分钟", 5 * 60 * 1000L, ResponseCache.DEFAULT_TTL_MS)
        assertEquals("默认内存 64 条", 64, ResponseCache.DEFAULT_MAX_ENTRIES)
        assertEquals("emby-http", ResponseCache.DIR_NAME)
        assertEquals(File(folder.root, "emby-http"), ResponseCache.directoryFor(folder.root))
        assertNull("没有缓存目录时内存-only", ResponseCache.directoryFor(null))
    }

    @Test
    fun storedBodyComesBackFromMemory() {
        val cache = cache(dir = null)
        cache.put("http://h/emby/Users/u1/Views?Fields=Overview", "{\"Items\":[]}")

        assertEquals("{\"Items\":[]}", cache.get("http://h/emby/Users/u1/Views?Fields=Overview"))
        assertEquals(1, cache.size())
        assertNull("别的 URL 不能命中", cache.get("http://h/emby/Users/u1/Views?Fields=Genres"))
    }

    @Test
    fun entryStopsBeingServedOnceTheTtlIsCrossed() {
        val cache = cache(dir = null, ttlMs = 5 * 60 * 1000L)
        cache.put("http://h/list", "body")
        now += 5 * 60 * 1000L - 1
        assertEquals("TTL 内仍命中", "body", cache.get("http://h/list"))

        now += 2
        assertNull("过期即未命中（先返回过期数据被明确放弃）", cache.get("http://h/list"))
        assertEquals("过期条目已从内存移除", 0, cache.size())
        assertNull(cache.get("http://h/list"))
    }

    @Test
    fun bodySurvivesARestartThroughDisk() {
        val dir = folder.newFolder("emby-http")
        cache(dir).put("http://h/emby/Users/u1/Items/Latest?Limit=16", "[{\"Id\":\"m1\"}]")
        assertEquals(1, urlsEncoded(dir).size)

        val restarted = cache(dir)
        assertEquals("冷启动从磁盘读回", "[{\"Id\":\"m1\"}]", restarted.get("http://h/emby/Users/u1/Items/Latest?Limit=16"))
        assertEquals("磁盘命中后回填内存", 1, restarted.size())
    }

    @Test
    fun diskEntryAlsoRespectsTheTtl() {
        val dir = folder.newFolder("emby-http")
        cache(dir).put("http://h/list", "body")

        now += ResponseCache.DEFAULT_TTL_MS
        assertNull("过期条目即使还在磁盘上也不返回", cache(dir).get("http://h/list"))
        assertEquals("过期条目被顺手删掉", 0, urlsEncoded(dir).size)
    }

    @Test
    fun chineseBodyWithNewlinesRoundTrips() {
        val dir = folder.newFolder("emby-http")
        val body = "{\"Items\":[{\"Name\":\"白夜追凶\"}]}\n第二行\n第三行"
        cache(dir).put("http://h/剧集", body)

        assertEquals(body, cache(dir).get("http://h/剧集"))
    }

    @Test
    fun memoryTierEvictsPastItsLimit() {
        val cache = cache(dir = null, maxEntries = 2)
        cache.put("a", "1")
        cache.put("b", "2")
        cache.put("c", "3")

        assertEquals(2, cache.size())
        assertNull("最久未用的条目被淘汰", cache.get("a"))
        assertEquals("2", cache.get("b"))
        assertEquals("3", cache.get("c"))
    }

    @Test
    fun clearDropsMemoryAndDisk() {
        val dir = folder.newFolder("emby-http")
        val cache = cache(dir)
        cache.put("http://h/a", "a")
        cache.put("http://h/b", "b")
        assertEquals(2, urlsEncoded(dir).size)

        cache.clear()

        assertEquals(0, cache.size())
        assertTrue(urlsEncoded(dir).isEmpty())
        assertNull(cache.get("http://h/a"))
        assertNull(cache(dir).get("http://h/b"))
    }

    @Test
    fun unreadableDiskEntryIsJustAMiss() {
        val dir = folder.newFolder("emby-http")
        val url = "http://h/broken"
        val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))
            .joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
        File(dir, "$digest.resp").writeText("12345\n(被截断的文件)", Charsets.UTF_8)

        assertNull("损坏的磁盘条目当作未命中", cache(dir).get(url))
    }
}
