package com.whitebear.emby.ui.screens.favorites

import androidx.compose.ui.unit.dp
import com.whitebear.emby.core.model.ItemDto
import com.whitebear.emby.core.model.ItemsResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 收藏页三件纯逻辑的回归测试。
 *
 * 起因：收藏页出过一次「标题写着共 68 项，网格里一张卡都没有」。数据层没问题（同一请求
 * 直接 curl 回 60/68），所以能出问题的只剩三处纯算术/判定：
 *  1. 网格几何：列数、间距、卡宽 —— 任何一项算成 0 或负数，格子就不画；
 *  2. 分支判定：68 项被判成「空态」；
 *  3. 分页合并：只读第一页（60 条）就收口，或把第二页拼丢。
 * 这三处现在都在 FavoriteGrid.kt 里，是纯函数，能脱离设备验证。
 */
class FavoriteGridTest {

    // ------------------------------------------------------------ 网格几何

    /** 10 张假条目（几何与条目数无关，这里只是让用例读起来像真的）。 */
    private fun items(count: Int): List<ItemDto> = List(count) { i ->
        ItemDto(id = "id-" + i, name = "片子 " + i, type = "Movie", productionYear = 2000 + i)
    }

    /**
     * 1080p（960×540dp）+ 中号海报（120dp / 间距 12dp，真机实测的设置组合）。
     *
     * 可用宽 848dp（= 960 − 2×56dp 屏边距）→ 7 列。
     */
    @Test
    fun `1080p 可用宽 848dp 出 7 列、卡宽 105dp、视觉间距仍是 12dp`() {
        val g = favoriteGridGeometry(
            availableWidth = 848.dp,
            posterWidth = 120.dp,
            posterGap = 12.dp,
            inset = 20.dp,
        )
        assertEquals(7, g.columns)
        assertEquals(-28f, g.spacing.value, 0.001f)
        assertEquals(145.142f, g.cellWidth.value, 0.01f)
        assertEquals(105.142f, g.cardWidth.value, 0.01f)
        assertEquals(117.142f, g.pitch.value, 0.01f)
        assertEquals(12f, g.visualGap.value, 0.001f)
    }

    /**
     * 4K（1920×1080dp，全部尺寸 ×2）：列数与 1080p 一致、卡宽翻倍 —— 一屏张数不变，
     * 每张卡占屏百分比也不变。
     */
    @Test
    fun `4K 可用宽 1808dp 出 7 列、卡宽 232dp、视觉间距 24dp`() {
        val g = favoriteGridGeometry(
            availableWidth = 1808.dp,
            posterWidth = 240.dp,
            posterGap = 24.dp,
            inset = 20.dp,
        )
        assertEquals(7, g.columns)
        assertEquals(-16f, g.spacing.value, 0.001f)
        assertEquals(272f, g.cellWidth.value, 0.01f)
        assertEquals(232f, g.cardWidth.value, 0.01f)
        assertEquals(24f, g.visualGap.value, 0.001f)
    }

    /** 铺满校验：列数×格宽 + 间距×(列数−1) 必须正好等于可用宽（多一像素就横向溢出、少一像素右边空一条）。 */
    @Test
    fun `网格总宽正好铺满可用宽`() {
        val cases = listOf(
            848.dp to (120.dp to 12.dp),
            1808.dp to (240.dp to 24.dp),
            664.dp to (104.dp to 12.dp),
            1808.dp to (104.dp to 12.dp),
        )
        for ((available, spec) in cases) {
            val (card, gap) = spec
            val g = favoriteGridGeometry(available, card, gap, 20.dp)
            val total = g.cellWidth * g.columns + g.spacing * (g.columns - 1)
            assertEquals("available=" + available + " spec=" + spec, available.value, total.value, 0.01f)
        }
    }

    /**
     * 任何屏幕 / 任何海报档位下都不许出现「0 列、0 宽、负宽、负间距」——那就是一页空白的直接来源。
     */
    @Test
    fun `列数与尺寸在极端宽度下也不会退化`() {
        val widths = listOf(200.dp, 320.dp, 480.dp, 664.dp, 848.dp, 1000.dp, 1808.dp, 3840.dp)
        val posters = listOf(88.dp, 104.dp, 120.dp, 136.dp, 152.dp, 304.dp)
        val gaps = listOf(8.dp, 12.dp, 16.dp, 24.dp, 32.dp)
        for (width in widths) {
            for (poster in posters) {
                for (gap in gaps) {
                    val g = favoriteGridGeometry(width, poster, gap, 20.dp)
                    val what = "width=" + width + " poster=" + poster + " gap=" + gap + " → " + g
                    assertTrue(what, g.columns in FavoriteGridGeometry.minColumns..FavoriteGridGeometry.maxColumns)
                    assertTrue(what, g.cellWidth.value > 0f)
                    assertTrue(what, g.cardWidth.value >= 0f)
                    assertTrue(what, g.pitch.value > 0f)
                    // 卡与卡的视觉间距永远等于设置里的间距（内边距靠负间距抵回去，不能抵过头）。
                    assertEquals(what, gap.value, g.visualGap.value, 0.001f)
                }
            }
        }
    }

    /** 列数上限压得住：1920dp 宽 + 1080p 卡宽只允许 8 列，不许算成 16 列。 */
    @Test
    fun `超宽屏也不会超过 8 列`() {
        val g = favoriteGridGeometry(1808.dp, 104.dp, 12.dp, 20.dp)
        assertEquals(8, g.columns)
        assertTrue(g.cardWidth.value > 0f)
    }

    // ------------------------------------------------------------ 空态 / 有数据

    /**
     * 「68 项」必须走网格，绝不进空态；只有真的 0 项才是空态。
     */
    @Test
    fun `68 项走网格、0 项才是空态`() {
        assertEquals(FavoritesBranch.GRID, favoritesBranch(loadingFirst = false, hasError = false, itemCount = 68))
        assertEquals(FavoritesBranch.GRID, favoritesBranch(loadingFirst = false, hasError = false, itemCount = 1))
        assertEquals(FavoritesBranch.EMPTY, favoritesBranch(loadingFirst = false, hasError = false, itemCount = 0))
    }

    /** 骨架优先于一切；出错优先于空态（请求失败时 items 也是空的，不能显示「你没有收藏」）。 */
    @Test
    fun `骨架与出错的优先级高于空态`() {
        assertEquals(FavoritesBranch.SKELETON, favoritesBranch(loadingFirst = true, hasError = false, itemCount = 0))
        assertEquals(FavoritesBranch.SKELETON, favoritesBranch(loadingFirst = true, hasError = true, itemCount = 0))
        assertEquals(FavoritesBranch.SKELETON, favoritesBranch(loadingFirst = true, hasError = false, itemCount = 68))
        assertEquals(FavoritesBranch.ERROR, favoritesBranch(loadingFirst = false, hasError = true, itemCount = 0))
        assertEquals(FavoritesBranch.ERROR, favoritesBranch(loadingFirst = false, hasError = true, itemCount = 68))
    }

    // ------------------------------------------------------------ 分页合并

    private val pageSize = 60

    /** 第一页 60 / 总数 68：列表 60 条、显示总数 68、**还没到底**（第二页还没取）。 */
    @Test
    fun `第一页 60 条总数 68 时不算到底`() {
        val page = firstFavoritesPage(ItemsResult(items(60), totalRecordCount = 68), pageSize)
        assertEquals(60, page.items.size)
        assertEquals(68, page.total)
        assertFalse(page.endReached)
    }

    /** 第二页 8 条：累计 68、到底、且是**顺序拼接**（第一页的首项还在第一位）。 */
    @Test
    fun `第二页 8 条拼成 68 条并收口`() {
        val first = firstFavoritesPage(ItemsResult(items(60), totalRecordCount = 68), pageSize)
        val second = items(8).map { it.copy(id = "more-" + it.id) }
        val page = moreFavoritesPage(first.items, ItemsResult(second, totalRecordCount = 68), pageSize)
        assertEquals(68, page.items.size)
        assertEquals(68, page.total)
        assertTrue(page.endReached)
        assertEquals("id-0", page.items.first().id)
        assertEquals("more-id-0", page.items[60].id)
        // 输入列表本身不许被改（state 里那份是快照）。
        assertEquals(60, first.items.size)
        assertNotSame(first.items, page.items)
    }

    /** 恰好整页（60/60）时还要再来一次：那条请求回空页，才收口。 */
    @Test
    fun `整页 60 条时不收口、空页才收口`() {
        val first = firstFavoritesPage(ItemsResult(items(60), totalRecordCount = 60), pageSize)
        assertFalse(first.endReached)
        val empty = moreFavoritesPage(first.items, ItemsResult(emptyList(), totalRecordCount = 60), pageSize)
        assertEquals(60, empty.items.size)
        assertTrue(empty.endReached)
    }

    /** 空页永远是「到底」，不管 pageSize 是多少。 */
    @Test
    fun `空页即到底`() {
        assertTrue(firstFavoritesPage(ItemsResult(emptyList(), 0), pageSize).endReached)
        assertTrue(moreFavoritesPage(items(60), ItemsResult(emptyList(), 60), pageSize).endReached)
        assertTrue(moreFavoritesPage(items(3), ItemsResult(emptyList(), 3), 1).endReached)
    }

    /** 短页（少于 pageSize）即到底：总数 27 的「电影」分类一页就完。 */
    @Test
    fun `短页即到底`() {
        val page = firstFavoritesPage(ItemsResult(items(27), totalRecordCount = 27), pageSize)
        assertEquals(27, page.items.size)
        assertTrue(page.endReached)
    }
}
