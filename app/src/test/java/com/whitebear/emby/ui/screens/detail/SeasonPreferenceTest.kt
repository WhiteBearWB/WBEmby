package com.whitebear.emby.ui.screens.detail

import com.whitebear.emby.core.model.ItemDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 详情页「默认季 / 播放目标」的契约（bug：首页继续观看 S1E1 → 详情页播成 S0E1）。
 *
 * 两条独立的错都在这里钉住：
 *  1. 默认季原来是 seasons.firstOrNull()，而 S0 特别篇 indexNumber=0 永远排第一 → 默认季永远是 S0；
 *  2. 入口那一集（episodeId）原来根本传不到详情页 → 只能靠默认季猜。
 * 纯函数直测，不起网络、不碰 ServiceLocator。
 */
class SeasonPreferenceTest {

    private fun season(id: String, index: Int?) =
        ItemDto(id = id, name = "S$index", type = "Season", indexNumber = index)

    private fun episode(id: String, seasonId: String, index: Int) = ItemDto(
        id = id,
        name = "E$index",
        type = "Episode",
        seriesId = "series-1",
        seasonId = seasonId,
        indexNumber = index,
    )

    private val s0 = season("season-0", 0)
    private val s1 = season("season-1", 1)
    private val s2 = season("season-2", 2)

    // ---- preferredSeason：S0 不许再当默认季 ----

    @Test
    fun `prefers the first regular season over specials`() {
        assertEquals(s1, preferredSeason(listOf(s0, s1, s2)))
    }

    @Test
    fun `season order in the input does not matter`() {
        assertEquals(s1, preferredSeason(listOf(s2, s1, s0)))
        assertEquals(s1, preferredSeason(listOf(s1, s0)))
    }

    @Test
    fun `falls back to specials when there is no regular season`() {
        assertEquals(s0, preferredSeason(listOf(s0)))
    }

    @Test
    fun `returns null for an empty list`() {
        assertNull(preferredSeason(emptyList()))
    }

    @Test
    fun `seasons without an index number sort last`() {
        val unknown = season("season-x", null)
        assertEquals(s1, preferredSeason(listOf(unknown, s0, s1)))
        // 只有"没有 indexNumber"的季时才用它兜底（不是 null，也不是崩）。
        assertEquals(unknown, preferredSeason(listOf(unknown)))
    }

    // ---- 入口那一集：定季 + 定播放目标 ----

    @Test
    fun `the episode carried in from home decides the season and the play target`() {
        val entry = episode("episode-s1e1", "season-1", 1)
        val seasons = listOf(s0, s1)
        val start = startingSeason(seasons, entry)
        assertEquals(s1, start)
        assertEquals(entry, hintedPlayTarget(entry, start))
    }

    @Test
    fun `a special episode carried in from home also selects its own season`() {
        val entry = episode("episode-s0e1", "season-0", 1)
        val start = startingSeason(listOf(s0, s1), entry)
        assertEquals(s0, start)
        assertEquals(entry, hintedPlayTarget(entry, start))
    }

    @Test
    fun `an unresolvable episode falls back to the preferred season`() {
        // 取不到那一集（hint = null）：退回正片季，仍然不是 S0。
        assertEquals(s1, startingSeason(listOf(s0, s1), null))
        // 取到了但它的季不在列表里：同样退回正片季，且这一集不能当播放目标。
        val stray = episode("episode-x", "season-deleted", 1)
        val start = startingSeason(listOf(s0, s1), stray)
        assertEquals(s1, start)
        assertNull(hintedPlayTarget(stray, start))
    }

    @Test
    fun `a non playable hint never becomes the play target`() {
        val container = ItemDto(id = "season-1", type = "Season", seasonId = "season-1")
        assertNull(hintedPlayTarget(container, s1))
        assertNull(hintedPlayTarget(null, s1))
    }
}