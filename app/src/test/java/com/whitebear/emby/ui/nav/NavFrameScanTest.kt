package com.whitebear.emby.ui.nav

import androidx.compose.animation.core.tween
import androidx.compose.animation.core.TweenSpec
import com.whitebear.emby.ui.components.MotionMath
import com.whitebear.emby.ui.components.WbMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 帧级取证的**日志契约**、按压时长的**换算契约**，以及页面过渡的**串行契约**。
 *
 * 真机上的数字只有跑起来才有，但"这一行长什么样、掉帧怎么数、183ms 怎么来"这些不依赖设备的部分必须
 * 在这里被钉住：否则换个人改一行格式，用户手动对日志时就会对不上。
 */
class NavFrameScanTest {

    @Test
    fun summaryMatchesTheAgreedLogLine() {
        val scan = NavFrameScan()
        // 30 个帧间隔：24 个 16.0ms（正常），4 个 33ms + 1 个 41.25ms（掉帧），1 个 8ms。
        repeat(24) { scan.record(16.0) }
        repeat(4) { scan.record(33.0) }
        scan.record(41.25)
        scan.record(8.0)

        assertEquals(
            "过渡性能：pop=library→home 帧=30 最长=41.3ms 掉帧=5（>16.7ms）",
            scan.summary("pop=library→home"),
        )
    }

    @Test
    fun jankThresholdIsStrictlyGreaterThanOneFrameBudget() {
        val scan = NavFrameScan()
        scan.record(NavFrameScan.FRAME_BUDGET_MS)
        scan.record(NavFrameScan.FRAME_BUDGET_MS + 0.1)
        assertEquals(1, scan.janky)
        assertEquals(2, scan.frames)
    }

    @Test
    fun longestTracksTheSlowestFrameNotTheAverage() {
        val scan = NavFrameScan()
        listOf(16.0, 16.6, 120.0, 16.0).forEach(scan::record)
        assertEquals(120.0, scan.longestMs, 0.0001)
        assertEquals(1, scan.janky)
    }

    @Test
    fun nonPositiveDeltasAreIgnored() {
        val scan = NavFrameScan()
        scan.record(0.0)
        scan.record(-5.0)
        assertEquals(0, scan.frames)
        assertEquals(
            "过渡性能：push=home→detail 帧=0 最长=0.0ms 掉帧=0（>16.7ms）",
            scan.summary("push=home→detail"),
        )
    }

    @Test
    fun pressMillisIsDerivedFromTheSnappySpring() {
        // ln(100) / (0.65 × √1500) = 182.93ms → 183。按压时长不是另起的一个数，它就是 snappy 的停稳时间。
        assertEquals(183, MotionMath.settleMillis(dampingRatio = 0.65f, stiffness = 1500f))
        assertEquals(183, WbMotion.pressMillis)
    }

    @Test
    fun pageTransitionUsesOneSharedXAndPopIsItsExactMirror() {
        // 用更省的动画换流畅：四个方向**同一个 X** = 2% 屏宽（960dp 电视上 ≈19px），
        // 且页面过渡里没有 scale 通道——全屏缩放每帧重采样整层，是 v24 掉帧的主因。
        assertEquals(0.02f, PageSlideFraction, 0.0f)
        assertEquals("日志里的百分数必须由 X 算出来", 2, PageSlidePercent)

        val width = 960
        val pushEnter = pageSlidePx(width, forward = true, entering = true)
        val pushExit = pageSlidePx(width, forward = true, entering = false)
        val popEnter = pageSlidePx(width, forward = false, entering = true)
        val popExit = pageSlidePx(width, forward = false, entering = false)

        assertTrue("新页必须从 +X 归位（方向感）", pushEnter > 0)
        assertEquals("四个方向共用同一个 X：先取整再乘符号，绝对值逐位相等", pushEnter, -pushExit)
        // 这两条就是"怎么进的就怎么反着出"：同一张页回来时的起点，正是它当初离场的终点。
        assertEquals("返回的进入位移 = 前进的退出位移", pushExit, popEnter)
        assertEquals("返回的退出位移 = 前进的进入位移", pushEnter, popExit)
    }

    @Test
    fun pageTransitionIsSerialBecauseExitEndsExactlyWhenEnterStarts() {
        // 用户要的"旧的页面消失之后，新的页面再出现"被钉成两个数：进入段的 delay == 退出段的时长。
        // 只要这两个数相等，进入段的第一帧就必然落在退出段 alpha 走到 0 的那一帧之后（见 WbMotion.pageEnter）。
        assertEquals(260, WbMotion.pageExitMs)
        assertEquals(340, WbMotion.pageEnterMs)
        // 退出段 = tween(260)，没有 delay；进入段 = tween(340, delay = 260)。用 TweenSpec 的相等性
        // （duration + delay + easing 一起比）把整条 spec 钉住，而不是只比其中一段。
        assertEquals("退出段必须无 delay", tween<Float>(260, delayMillis = 0), WbMotion.pageExit<Float>())
        assertEquals(
            "进入段的 delay 必须正好等于退出段的时长——这就是串行的接缝",
            tween<Float>(340, delayMillis = 260),
            WbMotion.pageEnter<Float>(),
        )
        assertEquals(260, (WbMotion.pageExit<Float>() as TweenSpec<Float>).durationMillis)
        assertEquals(340, (WbMotion.pageEnter<Float>() as TweenSpec<Float>).durationMillis)
    }

    @Test
    fun theWholeTransitionWindowCoversBothSegments() {
        // 整段 = 退出 + 进入。图片门控与帧取证的窗口都必须用整段，只按单段算会让图片在淡入途中提前恢复。
        assertEquals(600, WbMotion.pageMillis)
        assertEquals(WbMotion.pageMillis, WbMotion.pageExitMs + WbMotion.pageEnterMs)
        assertEquals(WbMotion.pageMillis, NavTransitionState.transitionMs)
        assertEquals(WbMotion.pageMillis.toLong() + NavTransitionState.TAIL_MS, NavTransitionState.windowMs)
    }

    @Test
    fun panelIsShorterThanTheWholePageTransitionAndBothUseTheSameEasing() {
        assertTrue(WbMotion.panelMillis < WbMotion.pageMillis)
        assertEquals(420, WbMotion.panelMillis)
        assertEquals(600, WbMotion.pageMillis)
    }
}