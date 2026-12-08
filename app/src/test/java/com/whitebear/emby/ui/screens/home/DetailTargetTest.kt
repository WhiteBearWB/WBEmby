package com.whitebear.emby.ui.screens.home

import com.whitebear.emby.core.model.ItemDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 「继续观看」点一张卡要进哪一页、带哪一集（bug：S1E1 进去播成了 S0E1）。
 *
 * [detailTargetId] 决定进**谁的**详情页（仍是剧 id，行为不变）；
 * [detailEpisodeId] 决定**带上哪一集**（改前没有这个东西，于是详情页只能按默认季猜）。
 */
class DetailTargetTest {

    private fun episode(id: String = "ep1", seriesId: String? = "s1") = ItemDto(
        id = id,
        name = "E1",
        type = "Episode",
        seriesId = seriesId,
        seasonId = "season-1",
        indexNumber = 1,
    )

    @Test
    fun `an episode still opens the series detail page`() {
        assertEquals("s1", detailTargetId(episode()))
    }

    @Test
    fun `an episode carries its own id so the detail page knows which one`() {
        assertEquals("ep1", detailEpisodeId(episode()))
    }

    @Test
    fun `a movie carries nothing`() {
        val movie = ItemDto(id = "m1", name = "M", type = "Movie")
        assertEquals("m1", detailTargetId(movie))
        assertNull(detailEpisodeId(movie))
    }

    @Test
    fun `an episode without a series id stays its own page`() {
        val stray = episode(seriesId = null)
        assertEquals("ep1", detailTargetId(stray))
        assertNull(detailEpisodeId(stray))
    }
}