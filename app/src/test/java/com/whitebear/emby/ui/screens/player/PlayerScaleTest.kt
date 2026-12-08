package com.whitebear.emby.ui.screens.player

import com.whitebear.emby.ui.theme.UiScale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 播放页尺寸契约（用户要求：4K 电视上播放页**完全不吃**屏宽倍率）。
 *
 * 参照点：
 *  - 1080p：960dp 逻辑宽 -> 全站倍率 1.0 -> 播放页倍率 1.0；
 *  - 4K   ：1920dp 逻辑宽 -> 全站倍率 2.0 -> 播放页倍率**仍是 1.0**（控件与 1080p 逐像素一致）；
 *  - 字幕例外：跟画幅走（4K = 2.0），否则 4K 字幕会反而比 1080p 小 25%。
 */
class PlayerScaleTest {

    private fun ratioFor(widthDp: Float): Float = UiScale.ratioFor(widthDp)

    @Test
    fun hd1080pKeepsScaleExactlyOne() {
        assertEquals(1f, ratioFor(960f), 0f)
        assertEquals(1f, PlayerScale.playerScale(ratioFor(960f)), 0f)
        assertEquals(1f, PlayerScale.playerScale(ratioFor(640f)), 0f)
        assertEquals(1f, PlayerScale.playerScale(ratioFor(411f)), 0f)
    }

    /** 任何屏宽都落在 1.0：播放页不再随屏幕变大。 */
    @Test
    fun everyScreenWidthLandsOnOne() {
        assertEquals(1f, PlayerScale.playerScale(1f), 0f)
        assertEquals(1f, PlayerScale.playerScale(1.5f), 0f)
        assertEquals(1f, PlayerScale.playerScale(2f), 0f)
        assertEquals(1f, PlayerScale.playerScale(3f), 0f)
        assertEquals(PlayerScale.MaxRatio, PlayerScale.playerScale(4f), 0f)
    }

    @Test
    fun uhd4kIsIdenticalToHd() {
        assertEquals(2f, ratioFor(1920f), 0f)
        assertEquals(1f, PlayerScale.playerScale(ratioFor(1920f)), 0f)
        assertEquals(PlayerScale.MaxRatio, PlayerScale.playerScale(ratioFor(1920f)), 0f)
    }

    /** 4K 控制条高度 == 1080p 控制条高度（44dp + 20dp×2 = 84dp），涨幅必须为 0。 */
    @Test
    fun fourKControlBarDoesNotGrowAtAll() {
        val barHd = 44f + 20f * 2f
        val barUhd = barHd * PlayerScale.playerScale(ratioFor(1920f))
        assertEquals(84f, barUhd, 1e-4f)
        assertEquals(0f, barUhd / barHd - 1f, 1e-4f)
    }

    /** 字幕不吃这个封顶：4K 仍是全站倍率 2.0，与画面同比例。 */
    @Test
    fun subtitlesStillFollowTheFrameOnFourK() {
        assertEquals(2f, PlayerScale.overlayRatio(1920, 1080), 0f)
        assertEquals(1f, PlayerScale.overlayRatio(960, 540), 0f)
        assertEquals(52f, PlayerScale.overlaySp(26f, 1920, 1080), 0f)
        assertEquals(26f, PlayerScale.overlaySp(26f, 960, 540), 0f)
    }

    @Test
    fun badInputFallsBackToCalibration() {
        assertEquals(1f, PlayerScale.playerScale(Float.NaN), 0f)
        assertEquals(1f, PlayerScale.playerScale(Float.POSITIVE_INFINITY), 0f)
        assertEquals(1f, PlayerScale.playerScale(0f), 0f)
        assertEquals(1f, PlayerScale.playerScale(-3f), 0f)
    }

    @Test
    fun scanNeverLeavesOne() {
        var w = 320f
        while (w <= 3840f) {
            assertEquals(1f, PlayerScale.playerScale(ratioFor(w)), 0f)
            w += 160f
        }
        assertTrue(PlayerScale.MaxRatio == 1f)
    }
}
