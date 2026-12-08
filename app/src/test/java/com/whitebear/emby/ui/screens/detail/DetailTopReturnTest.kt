package com.whitebear.emby.ui.screens.detail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「详情回顶」的判据契约（用户反馈：从「季」按上不回顶、从「剧集」按上回顶但动画太快）。
 *
 * 两条路径必须收敛到**同一条**规则：焦点进顶部动作行 → 滚到 offset = 0。
 * 因此判据里不能出现"标题区此刻是否还在组合里"这种跟滚动深度有关的条件，
 * 位移也必须能算出来（[detailScrollOffsetPx]），不能只靠"目标项没组合就按索引跳"。
 */
class DetailTopReturnTest {

    // 4K 屏：视口 2160px 高，密度 2.0。区块 px 高度取 VerticalRevealTest 里同一套几何。
    private val headPx = 528
    private val nowPlayingPx = 0
    private val actionsPx = 108

    private fun sizes(): Map<Int, Int> = mapOf(
        0 to headPx,
        1 to nowPlayingPx,
        2 to actionsPx,
        3 to 1400,
    )

    // ---- 位移 ----

    @Test
    fun atTopMeasuresZero() {
        // 标题区就是首可见区块且在视口顶边：累计滚动量 = 0。
        assertEquals(0f, detailScrollOffsetPx(0, 0f) { null }!!, 0.01f)
    }

    @Test
    fun shallowScrollWhereTitleIsStillComposedIsMeasuredExactly() {
        // 「季」这条路：标题区还可能留在组合里，offset 直接就是 -累计滚动量。
        assertEquals(1000f, detailScrollOffsetPx(0, -1000f) { null }!!, 0.01f)
    }

    @Test
    fun deepScrollWhereTitleIsGoneIsMeasuredFromBlocksAbove() {
        // 「剧集」这条路：首可见区块已经是内容区（index 3），上方 528+0+108 = 636px，
        // 它自己被卷走 340px → 累计滚动量 976px（不是"刚好露出"的 340px）。
        val above = (headPx + nowPlayingPx + actionsPx).toFloat()
        assertEquals(above + 340f, detailScrollOffsetPx(3, -340f) { sizes()[it] }!!, 0.01f)
    }

    @Test
    fun unknownBlockHeightIsUnknownNotGuessed() {
        // 有区块从没进过视口 = 位置不可知，宁可返回 null 也不给一个看着合理的假数字。
        assertNull(detailScrollOffsetPx(3, -340f) { null })
        assertNull(detailScrollOffsetPx(2, -40f) { if (it == 0) headPx else null })
    }

    @Test
    fun bothPathsTriggerTheSameTopReturn() {
        // 路径 A（季）：累计 1000px；路径 B（剧集）：累计 976px。两条都必须判定"要回顶"。
        val fromSeason = detailScrollOffsetPx(0, -1000f) { null }
        val fromEpisodes = detailScrollOffsetPx(3, -340f) { sizes()[it] }
        assertTrue(detailTopReturnNeeded(fromSeason))
        assertTrue(detailTopReturnNeeded(fromEpisodes))
        assertEquals(detailTopReturnNeeded(fromSeason), detailTopReturnNeeded(fromEpisodes))
    }

    @Test
    fun alreadyAtTopNeverTriggers() {
        // 已经在 offset ≈ 0：不再起动画（否则每按一次上都会白演一段）。
        assertFalse(detailTopReturnNeeded(0f))
        assertFalse(detailTopReturnNeeded(DETAIL_TOP_RETURN_EPS_PX))
        assertTrue(detailTopReturnNeeded(DETAIL_TOP_RETURN_EPS_PX + 0.5f))
    }

    @Test
    fun unknownPositionStillTriggers() {
        assertTrue(detailTopReturnNeeded(null))
    }

    // ---- 日志 ----

    @Test
    fun logLineCarriesFromTargetDistanceAndDuration() {
        assertEquals(
            "详情回顶：从=内容区(季/剧集/演员) 目标=0 位移=976px 用时=288ms",
            detailTopReturnLine("内容区(季/剧集/演员)", 976f, 288L),
        )
    }

    @Test
    fun logLineKeepsTheSiteConventionForUnknownDistance() {
        // 与"详情页焦点"行里 scrollY 的记法一致：位置不可知记 -1(未知)，不编数字。
        assertEquals(
            "详情回顶：从=首帧 目标=0 位移=-1(未知) 用时=12ms",
            detailTopReturnLine("首帧", null, 12L),
        )
    }
}
