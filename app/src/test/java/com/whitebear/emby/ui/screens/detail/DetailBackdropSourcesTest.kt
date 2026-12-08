package com.whitebear.emby.ui.screens.detail

import com.whitebear.emby.core.data.Session
import com.whitebear.emby.core.data.ServiceLocator
import com.whitebear.emby.core.data.impl.EmbyRepositoryImpl
import com.whitebear.emby.core.model.ImageTags
import com.whitebear.emby.core.model.ItemDto
import com.whitebear.emby.support.InMemorySessionStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 详情背景的请求顺序：**先原图、后缩略图**，两档内部仍是同一条回退链。
 *
 * 这里断言的是 URL 本身（有没有 maxWidth 参数、指向哪个条目），不涉及 Compose：
 * [detailBackdropSources] 是纯函数，改坏了就是 4K 上又拿缩略图放大。
 */
class DetailBackdropSourcesTest {

    private val session = Session(
        serverUrl = "https://media.example.com",
        apiBase = "https://media.example.com",
        token = "tok-123",
        userId = "u1",
        userName = "whitebear",
        deviceId = "dev-1",
    )

    @Before
    fun installRepository() {
        ServiceLocator.repository = EmbyRepositoryImpl(null, InMemorySessionStore(), initialSession = session)
    }

    private fun movie() = ItemDto(
        id = "m-1",
        name = "原图背景",
        type = "Movie",
        imageTags = ImageTags(primary = "P-1", backdrop = "B-1"),
        backdropImageTags = listOf("B-1"),
    )

    @Test
    fun originalTierComesFirstAndCarriesNoSizeLimit() {
        val sources = detailBackdropSources(movie())

        assertTrue("至少要有原图这一档", sources.isNotEmpty())
        val first = sources.first()
        assertTrue("首张必须是原图", first.original)
        assertTrue(first.url.contains("/Images/Backdrop?"))
        assertFalse("原图不能带 maxWidth", first.url.contains("maxWidth="))
        assertFalse("原图不能带 maxHeight", first.url.contains("maxHeight="))

        val thumbs = sources.filter { !it.original }
        assertTrue("缩略档要留在后面兜底", thumbs.isNotEmpty())
        thumbs.forEach {
            assertTrue(
                "缩略档必须带 maxWidth=$DETAIL_BACKDROP_THUMB_WIDTH：${it.url}",
                it.url.contains("maxWidth=$DETAIL_BACKDROP_THUMB_WIDTH"),
            )
        }
    }

    @Test
    fun everyOriginalPrecedesEveryThumbnail() {
        val sources = detailBackdropSources(movie())

        val lastOriginal = sources.indexOfLast { it.original }
        val firstThumb = sources.indexOfFirst { !it.original }
        assertTrue("原图档整条排在缩略档之前", firstThumb > lastOriginal)
    }

    @Test
    fun sameUrlIsNotRequestedTwice() {
        val urls = detailBackdropSources(movie()).map { it.url }

        assertEquals("同一个地址只能出现一次", urls.size, urls.toSet().size)
    }

    @Test
    fun episodeWithoutItsOwnArtworkAsksTheSeriesForBothTiers() {
        val episode = ItemDto(
            id = "ep-1",
            name = "第一集",
            type = "Episode",
            seriesId = "S1",
            imageTags = null,
            backdropImageTags = emptyList(),
        )

        val originals = detailBackdropSources(episode).filter { it.original }

        assertTrue("没有自己的图时原图档要指向所属剧集", originals.isNotEmpty())
        assertTrue(originals.first().url.contains("/Items/S1/Images/"))
        originals.forEach { assertFalse(it.url.contains("maxWidth=")) }
    }
}
