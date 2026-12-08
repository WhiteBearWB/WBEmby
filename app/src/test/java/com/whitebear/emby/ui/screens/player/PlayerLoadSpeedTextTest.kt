package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 加载圈下面那行字的三态，逐条钉死（用户明确要求"没有样本时不要出现加载中…"）。
 *
 * 这三种状态来自 [PlayerUi.loadSpeedPhase] + [PlayerUi.loadSpeedBytesPerSec]：
 *  - CONNECTING（还没有第 2 个采样点）-> "连接中…"
 *  - MEASURED（有速率）-> "2.4 MB/s" / "512 KB/s"
 *  - UNAVAILABLE（引擎报不出计数器，或字节不再增长）-> "—"
 */
class PlayerLoadSpeedTextTest {

    @Test
    fun connecting_state_shows_connecting_not_loading() {
        assertEquals(LOAD_SPEED_CONNECTING, formatLoadingSpeed(null, LoadSpeedPhase.CONNECTING))
        assertEquals("连接中…", formatLoadingSpeed(null, LoadSpeedPhase.CONNECTING))
    }

    @Test
    fun measured_state_shows_real_rate() {
        assertEquals("2.4 MB/s", formatLoadingSpeed(2.4 * 1024 * 1024, LoadSpeedPhase.MEASURED))
        assertEquals("512 KB/s", formatLoadingSpeed(512.0 * 1024.0, LoadSpeedPhase.MEASURED))
    }

    @Test
    fun unavailable_state_shows_dash() {
        assertEquals(LOAD_SPEED_NONE, formatLoadingSpeed(null, LoadSpeedPhase.UNAVAILABLE))
        assertEquals("—", formatLoadSpeed(null))
        assertEquals("—", formatLoadSpeedOrDash(null))
    }

    /** 推算出来的速率必须带 ≈：同样是 2.4 MB/s，实测和估算不能长得一样。 */
    @Test
    fun estimated_rate_is_marked_with_the_approximation_prefix() {
        val measured = 2.4 * 1024 * 1024
        assertEquals("≈2.4 MB/s", formatLoadSpeed(measured, estimated = true))
        assertEquals("2.4 MB/s", formatLoadSpeed(measured, estimated = false))
        assertEquals("≈512 KB/s", formatLoadSpeed(512.0 * 1024.0, estimated = true))
        assertEquals("≈2.4 MB/s", formatLoadingSpeed(measured, LoadSpeedPhase.UNAVAILABLE, estimated = true))
        assertEquals("≈2.4 MB/s", formatLoadSpeedOrDash(measured, estimated = true))
        // 估算也不改变"没有样本"的判定：0 / null 依旧是 —，不会变成 "≈—"。
        assertEquals(LOAD_SPEED_NONE, formatLoadSpeed(null, estimated = true))
        assertEquals(LOAD_SPEED_NONE, formatLoadSpeed(0.0, estimated = true))
    }

    @Test
    fun rate_wins_over_phase() {
        // 速率已经有值就直接显示，不被 phase 覆盖（避免出现"连接中…"和"2.4 MB/s"打架）。
        assertEquals("2.4 MB/s", formatLoadingSpeed(2.4 * 1024 * 1024, LoadSpeedPhase.CONNECTING))
        // 0 / 负数 / 非有限值都算"没有样本"。
        assertEquals("—", formatLoadingSpeed(0.0, LoadSpeedPhase.UNAVAILABLE))
        assertEquals("—", formatLoadingSpeed(Double.NaN, LoadSpeedPhase.UNAVAILABLE))
        assertEquals("连接中…", formatLoadingSpeed(0.0, LoadSpeedPhase.CONNECTING))
    }
}
