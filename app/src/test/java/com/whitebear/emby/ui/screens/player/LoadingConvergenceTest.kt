package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「画面已经在放时加载层一定要收」这件事的守卫，以及按键路径在**未就绪**时的安全性。
 *
 * 真机现象：43 轨的片源（`loadfile` 3775ms），`vo-configured` 与 TextureView 首帧都打过日志，
 * 加载层却一直挂着；之后按几次遥控键 App 崩。这两件事的共同点是**都发生在"引擎状态还没就绪"**的
 * 时间窗里：前者依赖一条"一代一次"的就绪通知，后者依赖引擎状态被当成已经可用。
 *
 * 所以这里的每一条都钉住"不看一次性标记、只看当下状态"。
 */
class LoadingConvergenceTest {

    // ---------------------------------------------------------------- 幂等收敛

    @Test
    fun `picture plus an advancing clock clears the loading layer`() {
        assertTrue(
            LoadingConvergence.shouldClear(
                loading = true,
                pictureVisible = true,
                paused = false,
                failureVisible = false,
                positionSeconds = 1717.6,
                baselineSeconds = 1717.2,
            ),
        )
    }

    @Test
    fun `an already collapsed layer is never written twice`() {
        // 幂等：loading 已是 false 时一律返回 false —— ticker 每 200ms 调一次也不会反复写状态。
        assertFalse(
            LoadingConvergence.shouldClear(
                loading = false,
                pictureVisible = true,
                paused = false,
                failureVisible = false,
                positionSeconds = 100.0,
                baselineSeconds = 0.0,
            ),
        )
    }

    @Test
    fun `a paused engine keeps the layer up`() {
        // 暂停时画面确实"在放"是假的：位置不会前进，收掉加载层会让用户以为还在起播。
        assertFalse(
            LoadingConvergence.shouldClear(
                loading = true,
                pictureVisible = true,
                paused = true,
                failureVisible = false,
                positionSeconds = 100.0,
                baselineSeconds = 0.0,
            ),
        )
    }

    @Test
    fun `without picture evidence nothing is cleared`() {
        assertFalse(
            LoadingConvergence.shouldClear(
                loading = true,
                pictureVisible = false,
                paused = false,
                failureVisible = false,
                positionSeconds = 100.0,
                baselineSeconds = 0.0,
            ),
        )
    }

    @Test
    fun `an error outranks the convergence`() {
        assertFalse(
            LoadingConvergence.shouldClear(
                loading = true,
                pictureVisible = true,
                paused = false,
                failureVisible = true,
                positionSeconds = 100.0,
                baselineSeconds = 0.0,
            ),
        )
    }

    @Test
    fun `a clock that has not moved enough does not count as progress`() {
        // 0.1s 的差值可能只是采样抖动：只挂 1 帧的"位置前进"证据会把起播的加载层闪掉。
        assertFalse(
            LoadingConvergence.shouldClear(
                loading = true,
                pictureVisible = true,
                paused = false,
                failureVisible = false,
                positionSeconds = 1717.3,
                baselineSeconds = 1717.2,
            ),
        )
    }

    @Test
    fun `a missing or non finite baseline never clears`() {
        assertFalse(
            LoadingConvergence.shouldClear(
                loading = true,
                pictureVisible = true,
                paused = false,
                failureVisible = false,
                positionSeconds = 100.0,
                baselineSeconds = null,
            ),
        )
        assertFalse(
            LoadingConvergence.shouldClear(
                loading = true,
                pictureVisible = true,
                paused = false,
                failureVisible = false,
                positionSeconds = Double.NaN,
                baselineSeconds = 0.0,
            ),
        )
        assertFalse(
            LoadingConvergence.shouldClear(
                loading = true,
                pictureVisible = true,
                paused = false,
                failureVisible = false,
                positionSeconds = 100.0,
                baselineSeconds = Double.NaN,
            ),
        )
    }

    @Test
    fun `the evidence line names the clock movement`() {
        val line = LoadingConvergence.progressEvidence(1717.2, 1717.6)
        assertTrue(line.startsWith("位置前进"))
        assertTrue(line.contains("1717.200"))
        assertTrue(line.contains("1717.600"))
    }

    // ---------------------------------------------------------------- 日志格式

    @Test
    fun `the two transition lines have the agreed format`() {
        assertEquals("加载层：true→false 依据=首帧", LoadingLayerTrace.hideLine(LoadingLayerTrace.WHY_FIRST_FRAME))
        assertEquals("加载层：true→false 依据=失败", LoadingLayerTrace.hideLine(LoadingLayerTrace.WHY_FAILURE))
        assertEquals("加载层：false→true 依据=起播", LoadingLayerTrace.showLine(LoadingLayerTrace.WHY_START))
        assertEquals(
            "加载层：false→true 依据=换引擎",
            LoadingLayerTrace.showLine(LoadingLayerTrace.WHY_ENGINE_SWITCH),
        )
    }

    // ---------------------------------------------------------------- 未就绪时的按键

    @Test
    fun `nothing is actionable before the engine exists`() {
        val notReady = PlayerKeyGuards.readiness(
            released = false,
            mpvMode = true,
            mpvHandlePresent = false,
            exoPresent = false,
            mediaResolved = false,
            loading = true,
        )
        assertFalse(notReady.canSeek)
        assertFalse(notReady.canOpenPanels)
        assertFalse(notReady.canSwitchTracks)
        assertTrue(notReady.loading)
    }

    @Test
    fun `a released view model never acts on a key`() {
        val released = PlayerKeyGuards.readiness(
            released = true,
            mpvMode = true,
            mpvHandlePresent = true,
            exoPresent = true,
            mediaResolved = true,
            loading = false,
        )
        assertFalse(released.canSeek)
        assertFalse(released.canOpenPanels)
        assertFalse(released.canSwitchTracks)
    }

    @Test
    fun `the mpv branch asks for the handle and the exo branch for its player`() {
        val mpvReady = PlayerKeyGuards.readiness(
            released = false,
            mpvMode = true,
            mpvHandlePresent = true,
            exoPresent = false,
            mediaResolved = true,
            loading = true,
        )
        assertTrue(mpvReady.canSeek)
        assertTrue(mpvReady.canOpenPanels)

        val exoReady = PlayerKeyGuards.readiness(
            released = false,
            mpvMode = false,
            mpvHandlePresent = false,
            exoPresent = true,
            mediaResolved = true,
            loading = false,
        )
        assertTrue(exoReady.canSeek)
    }

    @Test
    fun `panels stay shut until the playback is resolved`() {
        val engineOnly = PlayerKeyGuards.readiness(
            released = false,
            mpvMode = false,
            mpvHandlePresent = false,
            exoPresent = true,
            mediaResolved = false,
            loading = true,
        )
        assertTrue(engineOnly.canSeek)
        assertFalse(engineOnly.canOpenPanels)
        assertFalse(engineOnly.canSwitchTracks)
    }

    @Test
    fun `seek arithmetic is total for a zero duration and extreme presses`() {
        // 片长还没到（0）：只走下界 clamp，不设上界 —— 旧代码里这条判断散在屏幕侧，现在只有一处。
        assertEquals(10_000L, PlayerKeyGuards.seekPreview(positionMs = 0L, deltaMs = 10_000L, durationMs = 0L))
        assertEquals(0L, PlayerKeyGuards.seekPreview(positionMs = 0L, deltaMs = -10_000L, durationMs = 0L))
        // 片长已知：上界 clamp。
        assertEquals(1_000L, PlayerKeyGuards.seekPreview(positionMs = 900L, deltaMs = 10_000L, durationMs = 1_000L))
        // 连按到溢出：饱和而不是翻成负数。
        assertEquals(
            Long.MAX_VALUE,
            PlayerKeyGuards.seekPreview(positionMs = Long.MAX_VALUE - 1L, deltaMs = 10_000L, durationMs = 0L),
        )
        assertEquals(0L, PlayerKeyGuards.seekTarget(targetMs = -5L, durationMs = 0L))
        assertEquals(1_000L, PlayerKeyGuards.seekTarget(targetMs = 9_000L, durationMs = 1_000L))
        assertEquals(9_000L, PlayerKeyGuards.seekTarget(targetMs = 9_000L, durationMs = 0L))
    }

    @Test
    fun `an out of range track position is refused instead of indexed`() {
        assertNull(PlayerKeyGuards.trackPosition(position = 5, size = 0))
        assertNull(PlayerKeyGuards.trackPosition(position = -1, size = 3))
        assertNull(PlayerKeyGuards.trackPosition(position = 3, size = 3))
        assertEquals(0, PlayerKeyGuards.trackPosition(position = 0, size = 3))
        assertEquals(2, PlayerKeyGuards.trackPosition(position = 2, size = 43))
    }

    @Test
    fun `every key entry point survives a completely not ready player`() {
        // 这一条就是"未就绪时这些入口不抛异常"：把每条入口都用退化的输入跑一遍，任何一条抛出来都算失败。
        val readiness = PlayerKeyGuards.readiness(
            released = false,
            mpvMode = true,
            mpvHandlePresent = false,
            exoPresent = false,
            mediaResolved = false,
            loading = true,
        )
        // seek 预览 / 提交（片长 0、位置 0、左右各一次、极端值）
        listOf(Long.MIN_VALUE, -1L, 0L, 1L, Long.MAX_VALUE).forEach { delta ->
            PlayerKeyGuards.seekPreview(positionMs = 0L, deltaMs = delta, durationMs = 0L)
        }
        PlayerKeyGuards.seekTarget(targetMs = Long.MIN_VALUE, durationMs = 0L)
        PlayerKeyGuards.seekTarget(targetMs = Long.MAX_VALUE, durationMs = 0L)
        // 打开面板 / 切轨：空列表、越界下标
        assertFalse(readiness.canOpenPanels)
        assertNull(PlayerKeyGuards.trackPosition(position = 0, size = 0))
        assertNull(PlayerKeyGuards.trackPosition(position = 42, size = 0))
        // 收敛判据在同样的退化状态下也不写状态。
        assertFalse(
            LoadingConvergence.shouldClear(
                loading = true,
                pictureVisible = false,
                paused = true,
                failureVisible = false,
                positionSeconds = 0.0,
                baselineSeconds = null,
            ),
        )
    }
}
