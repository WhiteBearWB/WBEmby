package com.whitebear.emby.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [verticalRevealDelta] 的纵向贴合契约（用户反馈：4K 屏上详情页横向换按钮会让画面上下滑）：
 * 目标项**已完整可见 → 恒为 0**，不可见时只走最小必要量（px），不做锚点式跳转。
 */
class VerticalRevealTest {

    // 4K 屏：3840x2160px 视口（1920x1080dp，密度 2.0），contentPadding 12dp = 24px。
    private val viewportStart4k = -24f
    private val viewportEnd4k = 2136f

    // 1080P 屏：1920x1080px 视口（960x540dp，同密度 2.0）。
    private val viewportStart1080 = -24f
    private val viewportEnd1080 = 1056f

    @Test
    fun fullyVisibleRowNeverScrollsOn4k() {
        // 动作行 geometry：head ~528px 高，行高 108px，4K 视口里完全可见。
        assertEquals(0f, verticalRevealDelta(528f, 108f, viewportStart4k, viewportEnd4k), 0.01f)
    }

    @Test
    fun fullyVisibleRowNeverScrollsOn1080p() {
        // 同一行在 1080P 上也完整可见（400..508），两屏都必须判 0 —— 判据不含视口比例。
        assertEquals(0f, verticalRevealDelta(400f, 108f, viewportStart1080, viewportEnd1080), 0.01f)
    }

    @Test
    fun rowJustInsideTopEdgeStillDoesNotScroll() {
        assertEquals(0f, verticalRevealDelta(-24f, 108f, viewportStart4k, viewportEnd4k), 0.01f)
    }

    @Test
    fun rowClippedAtBottomScrollsByOverflowOnly() {
        // 行下缘 2170 超出视口 2136 共 34px：只补 34px，不是"整块塞进视口"。
        assertEquals(34f, verticalRevealDelta(2062f, 108f, viewportStart4k, viewportEnd4k), 0.01f)
    }

    @Test
    fun rowClippedAtTopScrollsBackByOverflowOnly() {
        // 行上缘 -124 比前缘 -24 还高 100px：只往回滚 100px。
        assertEquals(-100f, verticalRevealDelta(-124f, 108f, viewportStart4k, viewportEnd4k), 0.01f)
    }

    @Test
    fun rowTallerThanViewportAlignsTopInsteadOfJumping() {
        // 整块比视口还高：上缘已经对齐就不再滚（居中会让每帧目标都变）；被裁掉多少就补多少。
        assertEquals(0f, verticalRevealDelta(0f, 3000f, viewportStart4k, viewportEnd4k), 0.01f)
        assertEquals(-16f, verticalRevealDelta(-40f, 3000f, viewportStart4k, viewportEnd4k), 0.01f)
    }

    @Test
    fun paddingOnlyTightensTheRangeItNeverMovesAVisibleRow() {
        // 行在原始视口内(2000..2108 ≤ 2136)但落进留白：只补到留白边(2040)为止，共 68px。
        assertEquals(68f, verticalRevealDelta(2000f, 108f, viewportStart4k, viewportEnd4k, padPx = 96f), 0.01f)
        // 行完整落在留白区间内：仍然是 0。
        assertEquals(0f, verticalRevealDelta(600f, 108f, viewportStart4k, viewportEnd4k, padPx = 96f), 0.01f)
    }

    @Test
    fun judgeSaysVisibleMeansZero() {
        val judge = verticalRevealJudge(true, 528f, 108f, viewportStart4k, viewportEnd4k, 0f)
        assertTrue(judge, judge.startsWith("已完整可见→0"))
        assertTrue(judge, judge.contains("528..636"))
    }

    @Test
    fun logLineCarriesBothDpAndPxAndTheScrollVerdict() {
        val line = detailFocusLogLine(
            target = "播放选项",
            viewportDpWidth = 1920,
            viewportDpHeight = 1080,
            viewportPxWidth = 3840,
            viewportPxHeight = 2160,
            density = 2f,
            scrollYPx = 0f,
            targetScrollYPx = 0f,
            judge = "同一行内横向移动→不参与纵向贴合",
            scrolled = false,
        )
        assertTrue(line, line.contains("target=播放选项"))
        // 视口同时给 dp 与 px：4K 屏上 px = dp × 密度，混用量纲一眼可见。
        assertTrue(line, line.contains("视口dp=1920x1080(px=3840x2160)"))
        assertTrue(line, line.contains("密度=2.00"))
        assertTrue(line, line.contains("scrollY(px)=0(0.0dp)"))
        assertTrue(line, line.contains("目标scrollY(px)=0(0.0dp)"))
        assertTrue(line, line.contains("判据=同一行内横向移动→不参与纵向贴合"))
        assertTrue(line, line.endsWith("是否发生滚动=false"))
    }
}
