package com.whitebear.emby.core.data.impl

import com.whitebear.emby.core.data.Session
import com.whitebear.emby.core.model.ImageTags
import com.whitebear.emby.core.model.ItemDto
import com.whitebear.emby.support.InMemorySessionStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Artwork resolution against the shapes a real 4.8 server actually returns: Episodes own no image,
 * and a missing `tag` is a missing cache key, not a missing image.
 */
class ImageUrlTest {

    private val session = Session(
        serverUrl = "https://media.example.com",
        apiBase = "https://media.example.com",
        token = "tok-123",
        userId = "u1",
        userName = "whitebear",
        deviceId = "dev-1",
    )

    private fun repository() = EmbyRepositoryImpl(null, InMemorySessionStore(), initialSession = session)

    @Test
    fun episodeWithoutOwnArtworkUsesTheSeriesImage() {
        val episode = ItemDto(id = "ep-1", name = "第一集", type = "Episode", seriesId = "S1", imageTags = null)

        val url = repository().imageUrlFor(episode, "Primary", maxWidth = 320, maxHeight = 480)

        assertNotNull(url)
        assertTrue(url!!.contains("/Items/S1/Images/Primary?"))
        assertTrue(url.contains("maxWidth=320"))
        assertTrue(url.contains("api_key=tok-123"))
        assertFalse("没有 tag 时不能带 tag 参数", url.contains("tag="))
    }

    @Test
    fun movieWithoutTagStillGetsAnImageUrl() {
        val movie = ItemDto(id = "m-1", name = "无图标签电影", type = "Movie", imageTags = ImageTags(primary = null))

        val url = repository().imageUrlFor(movie)

        assertNotNull(url)
        assertTrue(url!!.contains("/Items/m-1/Images/Primary?"))
        assertFalse(url.contains("tag="))
        assertTrue(url.contains("quality=90"))
    }

    @Test
    fun tagIsUsedWhenTheItemHasOne() {
        val movie = ItemDto(id = "m-2", name = "有图电影", type = "Movie", imageTags = ImageTags(primary = "T-primary"))

        val url = repository().imageUrlFor(movie)

        assertNotNull(url)
        assertTrue(url!!.contains("/Items/m-2/Images/Primary?"))
        assertTrue(url.contains("tag=T-primary"))
    }

    @Test
    fun seriesBackdropUsesTheBackdropImageType() {
        val series = ItemDto(
            id = "s-1",
            name = "剧集",
            type = "Series",
            imageTags = ImageTags(primary = "P", backdrop = "B"),
            backdropImageTags = listOf("B"),
        )

        val url = repository().imageUrlFor(series, "Backdrop")

        assertNotNull(url)
        assertTrue(url!!.contains("/Items/s-1/Images/Backdrop?"))
        assertTrue(url.contains("tag=B"))
    }

    @Test
    fun episodeBackdropFallsBackToTheSeriesBackdrop() {
        val episode = ItemDto(
            id = "ep-2",
            name = "第二集",
            type = "Episode",
            seriesId = "S1",
            imageTags = null,
            backdropImageTags = emptyList(),
        )

        val url = repository().imageUrlFor(episode, "Backdrop")

        assertNotNull(url)
        assertTrue(url!!.contains("/Items/S1/Images/Backdrop?"))
        assertFalse(url.contains("tag="))
    }

    @Test
    fun episodeWithItsOwnTagKeepsItsOwnId() {
        val episode = ItemDto(
            id = "ep-3",
            name = "第三集",
            type = "Episode",
            seriesId = "S1",
            imageTags = ImageTags(primary = "EP-TAG"),
        )

        val url = repository().imageUrlFor(episode)

        assertNotNull(url)
        assertTrue(url!!.contains("/Items/ep-3/Images/Primary?"))
        assertTrue(url.contains("tag=EP-TAG"))
    }

    @Test
    fun episodeWithoutSeriesIdHasNoFallback() {
        val orphan = ItemDto(id = "ep-4", name = "孤立剧集", type = "Episode", seriesId = null, imageTags = null)

        assertNull(repository().imageUrlFor(orphan))
    }

    @Test
    fun logoUsesTheLogoTag() {
        val series = ItemDto(
            id = "s-2",
            name = "带 Logo 的剧",
            type = "Series",
            imageTags = ImageTags(primary = "P", logo = "L-1"),
        )

        val url = repository().imageUrlFor(series, "Logo", maxWidth = 400)

        assertNotNull(url)
        assertTrue(url!!.contains("/Items/s-2/Images/Logo?"))
        assertTrue(url.contains("tag=L-1"))
        assertTrue(url.contains("maxWidth=400"))
    }

    @Test
    fun logoWithoutTagIsNullInsteadOfFallingBackToPrimary() {
        val series = ItemDto(
            id = "s-3",
            name = "没 Logo 的剧",
            type = "Series",
            imageTags = ImageTags(primary = "P", backdrop = "B"),
            backdropImageTags = listOf("B"),
        )

        assertNull("没有 Logo tag 时必须返回 null，不能回退 Primary", repository().imageUrlFor(series, "Logo"))
    }

    @Test
    fun episodeLogoDoesNotFallBackToTheSeries() {
        val episode = ItemDto(id = "ep-5", name = "第五集", type = "Episode", seriesId = "S1", imageTags = null)

        assertNull(repository().imageUrlFor(episode, "Logo"))
    }

    @Test
    fun withoutASessionNoUrlIsBuilt() {
        val repository = EmbyRepositoryImpl(null, InMemorySessionStore())
        val movie = ItemDto(id = "m-3", name = "未登录", type = "Movie", imageTags = ImageTags(primary = "T"))

        assertNull(repository.imageUrlFor(movie))
        assertNull(repository.imageUrl("m-3", "Primary", "T"))
    }

    @Test
    fun defaultImageTypeIsPrimary() {
        val movie = ItemDto(id = "m-4", name = "默认类型", type = "Movie", imageTags = ImageTags(primary = "T4"))

        assertEquals(
            repository().imageUrlFor(movie, "Primary"),
            repository().imageUrlFor(movie),
        )
    }
}
