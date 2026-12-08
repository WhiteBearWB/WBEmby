package com.whitebear.emby.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 网格换行的滚动量契约（用户反馈"向上滚动被往回拉几下"的修法）：
 *
 * 1. 目标行已经在舒适区间里 → 0，一像素都不滚（旧公式会算出一个反向微调量）。
 * 2. 单向：按上只可能得到 ≤ 0，按下只可能得到 ≥ 0 —— 不会出现"先往下抽一下再往上"。
 * 3. 越出区间时才补，补的量正好把目标行推回 48dp 的边界上。
 */
class GridRowScrollDeltaTest {

    private val pad = 96f
    private val viewport = 1000f
    private val height = 250f

    @Test
    fun upInsideTheComfortBandDoesNotScroll() {
        // 目标行在屏幕中部（完全可见）：按上不该产生任何位移。
        assertEquals(0f, gridRowScrollDelta(true, height, 300f, viewport, pad), 0.01f)
        // 刚好踩在 pad 上：也是 0（不会为了 0.4px 再补一段）。
        assertEquals(0f, gridRowScrollDelta(true, height, pad, viewport, pad), 0.01f)
    }

    @Test
    fun upAboveTheBandScrollsBackJustEnough() {
        // 目标行整行在视口上方 300px → 往回滚 396px，让它停在 pad。
        assertEquals(-396f, gridRowScrollDelta(true, height, -300f, viewport, pad), 0.01f)
    }

    @Test
    fun downInsideTheComfortBandDoesNotScroll() {
        // 目标行的下沿 550 远没顶到 1000 - 96 = 904：不用滚。
        assertEquals(0f, gridRowScrollDelta(false, height, 300f, viewport, pad), 0.01f)
    }

    @Test
    fun downBelowTheBandScrollsForwardJustEnough() {
        // 下沿 800 + 250 = 1050 越过 904 → 往前推 146。
        assertEquals(146f, gridRowScrollDelta(false, height, 800f, viewport, pad), 0.01f)
    }

    @Test
    fun aPressNeverMovesInTheOppositeDirection() {
        // 扫一遍所有可能的目标位置：按上永远是"往上补"，按下永远是"往下补"。
        var top = -1200f
        while (top <= 1400f) {
            val up = gridRowScrollDelta(true, height, top, viewport, pad)
            val down = gridRowScrollDelta(false, height, top, viewport, pad)
            assertTrue("top=$top up=$up", up <= 0.01f)
            assertTrue("top=$top down=$down", down >= -0.01f)
            top += 37f
        }
    }

    @Test
    fun landingOffsetMatchesThePadRule() {
        // 补完之后目标行的上沿正好停在 pad / 下沿正好停在 viewport - pad。
        val upDelta = gridRowScrollDelta(true, height, -300f, viewport, pad)
        assertEquals(pad, -300f - upDelta, 0.01f)
        val downDelta = gridRowScrollDelta(false, height, 800f, viewport, pad)
        assertEquals(viewport - pad, 800f + height - downDelta, 0.01f)
    }
}
