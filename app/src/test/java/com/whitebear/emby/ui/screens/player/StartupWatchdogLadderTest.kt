package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 起播看门狗的降级阶梯回归。
 *
 * 真机症状是"点了播放停在加载圈里"：探测只在自己的采样预算里跑，而真正卡住的那几步（VO 没配置、
 * Surface 尺寸没到、解码器一帧不出）会让采样要读的属性永远不成立。看门狗是最后一道兜底，这里钉住
 * 的是它的顺序：重设尺寸 → 升 plan → 回退 ExoPlayer，一级一级走，不跳级也不回头；以及它的预算：
 * 按 plan 的 hwdec 取（软解 8s / 硬解 4s）。
 */
class StartupWatchdogLadderTest {

    @Test
    fun `first timeout only rewrites the surface size`() {
        assertEquals(StartupWatchdogLadder.ACTION_RESIZE, StartupWatchdogLadder.action(fired = 0, plansLeft = true))
    }

    @Test
    fun `the resize step comes first even when no plan is left`() {
        // 最后一次机会也要先试"尺寸晚到"这一刀：跳过它等于把一个能救回来的场景直接判死。
        assertEquals(StartupWatchdogLadder.ACTION_RESIZE, StartupWatchdogLadder.action(fired = 0, plansLeft = false))
    }

    @Test
    fun `a second timeout promotes the next plan while one is left`() {
        assertEquals(StartupWatchdogLadder.ACTION_NEXT_PLAN, StartupWatchdogLadder.action(fired = 1, plansLeft = true))
    }

    @Test
    fun `a second timeout with no plan left falls back to exo`() {
        assertEquals(StartupWatchdogLadder.ACTION_FALLBACK, StartupWatchdogLadder.action(fired = 1, plansLeft = false))
    }

    @Test
    fun `later timeouts stay on the last rung`() {
        assertEquals(StartupWatchdogLadder.ACTION_FALLBACK, StartupWatchdogLadder.action(fired = 3, plansLeft = false))
        assertEquals(StartupWatchdogLadder.ACTION_NEXT_PLAN, StartupWatchdogLadder.action(fired = 3, plansLeft = true))
    }

    // ------------------------------------------------------------ 预算表 (hwdec → 预算)

    @Test
    fun `a software plan gets the long budget`() {
        // 真机 loadfile→首帧 4707ms：4s 的硬预算会在首帧之前白触发一次重设尺寸。
        assertEquals(8_000L, StartupWatchdogLadder.budgetMs("no"))
        assertTrue(StartupWatchdogLadder.budgetMs("no") > 4_707L)
        // 大小写/空白不该让预算掉回硬解那一档。
        assertEquals(8_000L, StartupWatchdogLadder.budgetMs(" NO "))
    }

    @Test
    fun `every hardware plan keeps the short budget`() {
        assertEquals(4_000L, StartupWatchdogLadder.budgetMs("mediacodec"))
        assertEquals(4_000L, StartupWatchdogLadder.budgetMs("mediacodec-copy"))
        assertEquals(4_000L, StartupWatchdogLadder.budgetMs("auto-safe"))
        // 空/未知值保持改动之前的 4s 行为，不被静默放宽。
        assertEquals(4_000L, StartupWatchdogLadder.budgetMs(""))
    }

    @Test
    fun `every plan in the probe order maps to the expected budget`() {
        for (plan in VO_PROBE_ORDER) {
            val expected = if (plan.hwdec == "no") 8_000L else 4_000L
            assertEquals(plan.id, expected, StartupWatchdogLadder.budgetMs(plan.hwdec))
        }
    }

    @Test
    fun `only the software value counts as software decode`() {
        assertTrue(StartupWatchdogLadder.isSoftware("no"))
        assertTrue(!StartupWatchdogLadder.isSoftware("mediacodec-copy"))
        assertTrue(!StartupWatchdogLadder.isSoftware("auto-safe"))
    }

    // ------------------------------------------------------------ 日志

    @Test
    fun `the log line carries budget hwdec stage and action`() {
        // logcat 上是靠这一行判"卡在哪一级、预算是按哪一种解码给的"，格式固定：
        // 超时 / 预算(hwdec) / 阶段 / 动作。
        assertEquals(
            "起播看门狗：超时=4000ms 预算=4000ms（hwdec=mediacodec） 阶段=装载中无首帧 动作=重设尺寸",
            StartupWatchdogLadder.logLine(
                elapsedMs = 4_000L,
                fired = 0,
                plansLeft = true,
                budgetMs = 4_000L,
                hwdec = "mediacodec",
            ),
        )
        assertEquals(
            "起播看门狗：超时=8123ms 预算=8000ms（hwdec=no） 阶段=重设尺寸后仍无首帧 动作=升plan",
            StartupWatchdogLadder.logLine(
                elapsedMs = 8_123L,
                fired = 1,
                plansLeft = true,
                budgetMs = 8_000L,
                hwdec = "no",
            ),
        )
        assertEquals(
            "起播看门狗：超时=8123ms 预算=8000ms（hwdec=no） 阶段=重设尺寸后仍无首帧，plan 用尽 动作=回退Exo",
            StartupWatchdogLadder.logLine(
                elapsedMs = 8_123L,
                fired = 1,
                plansLeft = false,
                budgetMs = 8_000L,
                hwdec = "no",
            ),
        )
    }
}