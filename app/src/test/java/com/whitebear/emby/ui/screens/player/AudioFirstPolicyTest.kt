package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "音频先起、画面未就绪 -> 隐藏加载层"的回归。
 *
 * 真机症状是"声音已经出来了，画面还卡在加载界面，十几秒后才正常播放"。加载层挡住的正是那块还没出
 * 画面的黑底，所以音频真的在走之后要把它收掉（只收加载层，不改 loading）。
 *
 * 这里钉住的是阈值（0.8s，严格大于）、以及两条边界：画面已经成立时不需要这层兜底；失败提示
 * （error / stalled）优先，任何情况下都不能被它吞掉。
 */
class AudioFirstPolicyTest {

    @Test
    fun `audio progress without a picture hides the loading layer`() {
        assertTrue(AudioFirstPolicy.hideLoading(1.2, picturePresent = false, failureVisible = false))
    }

    @Test
    fun `the startup window below the threshold keeps the loading layer`() {
        // 0.5s 的空窗是正常起播：这时收掉加载层会闪一下黑底。
        assertFalse(AudioFirstPolicy.hideLoading(0.5, picturePresent = false, failureVisible = false))
        // 阈值本身不算"超过"，严格大于才成立。
        assertFalse(AudioFirstPolicy.hideLoading(0.8, picturePresent = false, failureVisible = false))
        assertTrue(AudioFirstPolicy.hideLoading(0.81, picturePresent = false, failureVisible = false))
    }

    @Test
    fun `a picture that is already there is left alone`() {
        assertFalse(AudioFirstPolicy.hideLoading(9.0, picturePresent = true, failureVisible = false))
    }

    @Test
    fun `a failure keeps its loading spinner`() {
        // 失败路径（error / stalled）必须还能显示加载圈和原因，不能被"音频在走"抢先收掉。
        assertFalse(AudioFirstPolicy.hideLoading(9.0, picturePresent = false, failureVisible = true))
    }

    @Test
    fun `progress is measured from the load position and never negative`() {
        assertEquals(0.5, AudioFirstPolicy.progressSeconds(10.5, 10.0), 0.0001)
        assertEquals(0.0, AudioFirstPolicy.progressSeconds(9.0, 10.0), 0.0001)
        assertEquals(0.0, AudioFirstPolicy.progressSeconds(null, 10.0), 0.0001)
        assertEquals(0.0, AudioFirstPolicy.progressSeconds(12.0, null), 0.0001)
        assertEquals(0.0, AudioFirstPolicy.progressSeconds(Double.NaN, 10.0), 0.0001)
    }

    @Test
    fun `a non-finite progress never hides anything`() {
        assertFalse(AudioFirstPolicy.hideLoading(Double.NaN, picturePresent = false, failureVisible = false))
    }

    @Test
    fun `the line carries the playback clock`() {
        assertEquals(
            "音频先起、画面未就绪 → 隐藏加载层（time-pos=1.234）",
            AudioFirstPolicy.line(1.234),
        )
        assertEquals(
            "音频先起、画面未就绪 → 隐藏加载层（time-pos=null）",
            AudioFirstPolicy.line(null),
        )
    }
}
