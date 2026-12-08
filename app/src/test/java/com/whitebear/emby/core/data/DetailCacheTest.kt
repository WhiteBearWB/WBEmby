package com.whitebear.emby.core.data

import com.whitebear.emby.core.model.ItemDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test

/**
 * [DetailCache] 是"第二次进详情页不闪骨架"的全部依据：命中就是首帧直出，未命中才允许画骨架。
 * 所以这两件事必须钉死 —— 存进去的东西原样拿回来，容量到了淘汰的是最久没看的那条。
 */
class DetailCacheTest {

    @Before
    fun clearCache() {
        DetailCache.clear()
    }

    private fun movie(id: String, name: String = id): ItemDto = ItemDto(id = id, name = name, type = "Movie")

    @Test
    fun `a stored snapshot comes back unchanged`() {
        val snapshot = DetailSnapshot(item = movie("a"), played = true, favorite = true, playTarget = movie("a"))
        DetailCache.put("a", snapshot)

        assertSame(snapshot, DetailCache.get("a"))
        assertEquals(1, DetailCache.size())
    }

    @Test
    fun `an item never stored is a miss`() {
        assertNull(DetailCache.get("nope"))
    }

    @Test
    fun `the cache keeps at most its capacity and evicts the eldest`() {
        repeat(DETAIL_CACHE_CAPACITY + 1) { index ->
            DetailCache.put("id-" + index, DetailSnapshot(item = movie("id-" + index)))
        }

        assertEquals(DETAIL_CACHE_CAPACITY, DetailCache.size())
        assertNull(DetailCache.get("id-0"))
        // 最新写进去的那条一定还在。
        assertEquals("id-" + DETAIL_CACHE_CAPACITY, DetailCache.get("id-" + DETAIL_CACHE_CAPACITY)?.item?.id)
    }

    @Test
    fun `reading an entry keeps it out of the eviction order`() {
        repeat(DETAIL_CACHE_CAPACITY) { index ->
            DetailCache.put("id-" + index, DetailSnapshot(item = movie("id-" + index)))
        }
        // 把最老的那条再看一眼：它就成了"最近用过"，下一个被淘汰的应该是 id-1。
        DetailCache.get("id-0")
        DetailCache.put("new", DetailSnapshot(item = movie("new")))

        assertNull(DetailCache.get("id-1"))
        assertEquals("id-0", DetailCache.get("id-0")?.item?.id)
    }

    @Test
    fun `identical content compares equal so a silent refresh writes nothing`() {
        // 刷新结果"与缓存相等就不写状态"靠的就是这条：DetailSnapshot 逐字段比较。
        val cached = DetailSnapshot(
            item = movie("a", "第一集"),
            playTarget = movie("a", "第一集"),
            played = false,
            seasons = listOf(movie("s1")),
            seasonId = "s1",
            episodes = listOf(movie("a", "第一集")),
        )
        val sameContent = DetailSnapshot(
            item = movie("a", "第一集"),
            playTarget = movie("a", "第一集"),
            played = false,
            seasons = listOf(movie("s1")),
            seasonId = "s1",
            episodes = listOf(movie("a", "第一集")),
        )

        assertEquals(cached, sameContent)
        // 任何一项变了（这里是最常见的"已看"状态）都必须不相等，否则新内容会被静默丢掉。
        assertNotEquals(cached, sameContent.copy(played = true))
        assertNotEquals(cached, sameContent.copy(episodes = emptyList()))
    }
}
