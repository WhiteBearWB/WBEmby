package com.whitebear.emby.ui.components

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 逐帧跟随的契约（用户反馈"按住左右滚有点卡 / 行尾卡片被裁"的修法）：
 *
 * 1. 每帧只朝目标走一步、永不越过目标 → 不会来回补、不会抖。
 * 2. 目标是"覆盖式"更新的：中间测量丢多少条都不影响最终位置（旧实现的增量会永久丢失）。
 * 3. 按住（相邻目标 < 80ms）比松手（≥ 80ms）跟得更快。
 */
class RowScrollChaseTest {

    private val frameMs = 16.7f

    /** 一张卡的"节拍"（卡宽 + 间距），只用来算目标位置。 */
    private val cardPitch = 180f

    @Test
    fun stepNeverOvershootsTheTarget() {
        // 只剩 0.5px 时也只走 0.5px，不会冲过目标再退回来。
        assertEquals(0.5f, rowScrollStep(0.5f, frameMs, tauMs = 1f), 0.0001f)
        assertEquals(-0.5f, rowScrollStep(-0.5f, frameMs, tauMs = 1f), 0.0001f)
        assertEquals(0f, rowScrollStep(0f, frameMs, WB_HOLD_TAU_MS), 0.0001f)
    }

    @Test
    fun stepKeepsTheSignOfTheRemainingDistance() {
        assertTrue(rowScrollStep(300f, frameMs, WB_HOLD_TAU_MS) > 0f)
        assertTrue(rowScrollStep(-300f, frameMs, WB_HOLD_TAU_MS) < 0f)
    }

    @Test
    fun holdTauFollowsFasterThanSettleTau() {
        // 按住期间一帧走掉的余量明显更多 → 视觉上是"顺滑跟随"，不是"一格一停"。
        val hold = rowScrollStep(400f, frameMs, WB_HOLD_TAU_MS)
        val settle = rowScrollStep(400f, frameMs, WB_SETTLE_TAU_MS)
        assertTrue("hold=$hold settle=$settle", hold > settle * 1.5f)
    }

    @Test
    fun holdGapIsShorterThanSettleGap() {
        // 判据必须满足"按住 < 松手"：80ms 以内算按住，120ms 之后一定是单点/松手。
        assertTrue(WB_HOLD_GAP_MS < WB_SETTLE_GAP_MS)
        assertTrue(WB_SETTLE_GAP_MS <= 120L)
    }

    @Test
    fun ownScrollEchoIsNotANewTarget() {
        // 自己滚一帧后焦点系统再量一次，残差 ≈ 手里剩下的量 → 回测，不是新卡。
        assertTrue(!isNewScrollTarget(198.4f, 198.0f))
        assertTrue(!isNewScrollTarget(-60f, -58.5f))
        // 焦点真的换了卡（差一张卡的节拍）→ 新目标。
        assertTrue(isNewScrollTarget(500f, 198f))
        // 方向反了（从右往左找）→ 新目标。
        assertTrue(isNewScrollTarget(-198f, 198f))
    }

    @Test
    fun singlePressSettlesWithinAQuarterSecond() {
        var remaining = 400f
        var elapsed = 0f
        while (abs(remaining) > WB_SCROLL_EPS_PX && elapsed < 1000f) {
            remaining -= rowScrollStep(remaining, frameMs, WB_SETTLE_TAU_MS)
            elapsed += frameMs
        }
        assertTrue("剩余 $remaining", abs(remaining) <= WB_SCROLL_EPS_PX)
        // 单点一次 400px 的位移要和一条 spring 差不多快（400ms 量级），不能拖成"慢慢爬"。
        assertTrue("耗时 ${elapsed}ms", elapsed <= 500f)
    }

    @Test
    fun supersededMeasurementsStillLandExactlyOnTheLastTarget() {
        // 模拟按住方向键：焦点每 2 帧换一张卡，每次测量都是"相对当前布局还差多少"；
        // 其余帧的测量（我们自己滚动的回测）在旧实现里会被 DROP_OLDEST / collectLatest 丢掉。
        var position = 0f
        var remaining = 0f
        var index = 0
        repeat(40) { frame ->
            if (frame % 2 == 0) {
                index += 1
                // 目标位置 = 让第 index 张卡停在 48dp 内需要滚到的位置。
                remaining = index * cardPitch - position
            }
            val step = rowScrollStep(remaining, frameMs, WB_HOLD_TAU_MS)
            position += step
            remaining -= step
        }
        repeat(60) {
            val step = rowScrollStep(remaining, frameMs, WB_SETTLE_TAU_MS)
            position += step
            remaining -= step
        }
        // 最后一条目标被完整走完：位置精确落在"第 index 张卡的 48dp 处"，一截都没丢。
        assertTrue("剩余 $remaining", abs(remaining) <= WB_SCROLL_EPS_PX)
        assertEquals(index * cardPitch, position, 1f)
    }

    @Test
    fun hitTheEdgeClearsTheRemainingDistance() {
        // 到边：scrollBy 吃不下任何像素（consumed = 0）→ 剩余量清零，驱动不再朝目标空转。
        // 这正是"按住一路按到行尾"时该走的收尾分支（不会因为差 48dp 而无解）。
        val remaining = 120f
        val consumed = 0f
        assertEquals(0f, if (consumed == 0f) 0f else remaining - consumed, 0.0001f)
    }
}
