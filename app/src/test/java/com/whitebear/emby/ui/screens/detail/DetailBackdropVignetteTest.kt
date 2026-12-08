package com.whitebear.emby.ui.screens.detail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 详情页头部模糊海报背景的**参数契约**：暗角与视差。
 *
 * 模糊本身（录制 + 1/4 降采样盒滤）在 ui/components，单测碰不了位图；但"暗角压多黑""视差挪多少"
 * 是纯数值，而且正是最容易被人顺手改坏的两处：
 *  - 暗角一旦中心就压到 40% 以上，海报就糊成一块灰板；
 *  - 视差一旦没有上限，滚到深处背景整张被推出画布、底部露底。
 */
class DetailBackdropVignetteTest {

    // ------------------------------------------------------------------ 暗角参数

    @Test
    fun vignetteKeepsTheCentreOpenAndTheCornerDark() {
        val stops = detailVignetteRadialStops()

        assertEquals("三档：中心 / 中段 / 外沿", 3, stops.size)
        assertEquals("中心必须完全透明", 0f, stops.first().alpha, 0f)
        assertEquals("第一档必须在圆心", 0f, stops.first().fraction, 0f)
        assertEquals("最后一档落在半径 1.0", 1f, stops.last().fraction, 0f)

        // 越往外越暗，且单调：中间任何一档都不许比它的前一档更亮。
        for (i in 1 until stops.size) {
            assertTrue(
                "第 i=$i 档必须比前一档更暗：${stops[i - 1].alpha} -> ${stops[i].alpha}",
                stops[i].alpha > stops[i - 1].alpha,
            )
            assertTrue("半径必须递增", stops[i].fraction > stops[i - 1].fraction)
        }
    }

    @Test
    fun vignetteNeverGoesFullyBlack() {
        // 外沿 72% 近黑：留 28% 的海报可见，否则"模糊海报背景"就变成"黑底"了。
        val edge = detailVignetteRadialStops().last().alpha
        assertTrue("外沿暗度必须 < 1：实际 $edge", edge < 1f)
        assertTrue("外沿必须够暗（≥ 0.6）才不会露出画布边缘：实际 $edge", edge >= 0.6f)
        // 每一档的不透明度都必须能落在 [0,1] 上。
        detailVignetteRadialStops().forEach {
            assertTrue(it.alpha in 0f..1f)
            assertTrue(it.fraction in 0f..1f)
        }
    }

    @Test
    fun vignetteCentreSitsSlightlyAboveTheMiddle() {
        // 略高于正中：画面中线以下是内容区，暗角压在那里会顶到文字。
        assertEquals(0.5f, DETAIL_VIGNETTE_CENTER_X, 0f)
        assertTrue("中心必须偏上", DETAIL_VIGNETTE_CENTER_Y < 0.5f)
        assertTrue("中心不能贴顶（否则上半屏全是暗的）", DETAIL_VIGNETTE_CENTER_Y > 0.2f)
        // 半径按短边算：0.92 让最外那一档正好落在长边方向的画面之内，四角不会被"夹平"成一块
        // 恒定暗块（Brush.radialGradient 超出半径后就取最后一档的颜色）。
        assertTrue(
            "半径必须落在 (0.6, 1.2)：实际 $DETAIL_VIGNETTE_RADIUS_FRACTION",
            DETAIL_VIGNETTE_RADIUS_FRACTION > 0.6f && DETAIL_VIGNETTE_RADIUS_FRACTION < 1.2f,
        )
    }

    // ------------------------------------------------------------------ 视差

    @Test
    fun parallaxMovesUpWithThePageAndStopsAtTheCap() {
        val max = 48f // 1080p @ density 2：24dp = 48px

        // 页面往下滚 → 背景往上挪（负值），比例是 DETAIL_BACKDROP_PARALLAX_FACTOR（0.12）。
        assertEquals(-12f, detailBackdropParallaxPx(scrollPx = 100f, maxOffsetPx = max), 0.001f)
        // 一帧不滚 → 一个像素都不挪。
        assertEquals(0f, detailBackdropParallaxPx(scrollPx = 0f, maxOffsetPx = max), 0f)
        // 滚得再深也夹在 -max：背景停在终点，不会把整张图推出画布。
        assertEquals(-max, detailBackdropParallaxPx(scrollPx = 10_000f, maxOffsetPx = max), 0.001f)
    }

    @Test
    fun parallaxNeedsARealScrollBeforeItSaturates() {
        // 0.12：位移上限（24dp）要到滚 200px 才吃满，所以首屏滚动的整段路上背景都在动，
        // 而不是滚两下就变成一张静止图。
        assertEquals(0.12f, DETAIL_BACKDROP_PARALLAX_FACTOR, 0f)
        val max = 48f
        assertEquals(-24f, detailBackdropParallaxPx(scrollPx = 200f, maxOffsetPx = max), 0.001f)
        assertEquals(-48f, detailBackdropParallaxPx(scrollPx = 400f, maxOffsetPx = max), 0.001f)
        // 单调：滚得越多挪得越多（直到上限），不会来回抖。
        var previous = 0f
        for (scroll in 0..400 step 40) {
            val shift = detailBackdropParallaxPx(scroll.toFloat(), max)
            assertTrue("位移必须单调不增：$previous -> $shift", shift <= previous)
            previous = shift
        }
    }

    @Test
    fun parallaxStaysInsideTheTwentyFourDipBudget() {
        // "≤24dp" 是硬要求：位移上限就是 DETAIL_BACKDROP_PARALLAX_MAX_DP。
        assertEquals(24f, DETAIL_BACKDROP_PARALLAX_MAX_DP, 0f)
        // 1080p（density 2）与 4K（density 2、倍率 2）上都是 24dp，只是 px 不同。
        for (density in listOf(1f, 2f, 3f)) {
            val maxPx = DETAIL_BACKDROP_PARALLAX_MAX_DP * density
            val shift = detailBackdropParallaxPx(scrollPx = 1e6f, maxOffsetPx = maxPx)
            assertEquals(-maxPx, shift, 0.001f)
            assertTrue("位移绝对值不得超过 24dp：${-shift / density}", -shift / density <= DETAIL_BACKDROP_PARALLAX_MAX_DP)
        }
    }

    @Test
    fun parallaxDegeneratesSafely() {
        // 还没量到密度（max = 0）→ 0，一个像素都不挪。
        assertEquals(0f, detailBackdropParallaxPx(scrollPx = 500f, maxOffsetPx = 0f), 0f)
        // 滚动量未知（NaN）→ 0，不猜。
        assertEquals(0f, detailBackdropParallaxPx(scrollPx = Float.NaN, maxOffsetPx = 48f), 0f)
        // 已经滚过首块 → 调用方给 +∞ → 饱和到上限（不是 NaN、也不是 0）。
        assertEquals(-48f, detailBackdropParallaxPx(scrollPx = Float.POSITIVE_INFINITY, maxOffsetPx = 48f), 0.001f)
    }

    @Test
    fun parallaxScrollIsExactWhileTheFirstBlockIsOnScreen() {
        // 首块还在视口里：滚动量就是 LazyListState 的那个偏移（精确，不累加区块高度）。
        assertEquals(0f, detailParallaxScrollPx(firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 0), 0f)
        assertEquals(37f, detailParallaxScrollPx(0, 37), 0f)
        // 首块已经滚出视口：位移早就饱和，这里给 +∞ 等价于"到顶了"。
        assertEquals(
            Float.POSITIVE_INFINITY,
            detailParallaxScrollPx(firstVisibleItemIndex = 2, firstVisibleItemScrollOffset = 120),
            0f,
        )
        // 两者接起来：滚过首块之后位移恒定停在 -max（不会跳变、也不会回弹）。
        val max = 48f
        assertEquals(-max, detailBackdropParallaxPx(detailParallaxScrollPx(0, 5_000), max), 0.001f)
        assertEquals(-max, detailBackdropParallaxPx(detailParallaxScrollPx(1, 0), max), 0.001f)
    }
}
