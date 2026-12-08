package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 播放页控制条的数值契约：4dp 细条、白 30% 缓冲、白 100% 已播、中央图标 200ms 一起淡出、
 * 暂停时才铺模糊画面。
 *
 * 这些都是"改一个数字就当场变味"的量，所以钉在这里；位图与动画本身交给真机。
 */
class PlaybackChromeTest {

    // ------------------------------------------------------------------ 进度条

    @Test
    fun progressBarIsAFourDipRailWithoutAThumb() {
        assertEquals("细进度条 4dp", 4f, PROGRESS_BAR_HEIGHT_DP, 0f)
        // 没有拇指：这个文件里除了轨道 / 缓冲段 / 播放段之外没有第四个几何常量。
        assertEquals("已缓冲段白 30%", 0.30f, PROGRESS_BUFFERED_ALPHA, 0f)
        assertEquals("播放段白 100%", 1f, PROGRESS_PLAYED_ALPHA, 0f)
        // 缓冲段必须比播放段暗、比空轨道亮：三段之间要能一眼分出层次。
        assertTrue(PROGRESS_BUFFERED_ALPHA < PROGRESS_PLAYED_ALPHA)
        assertTrue(PROGRESS_BUFFERED_ALPHA > PROGRESS_TRACK_ALPHA_FOCUSED)
    }

    @Test
    fun segmentsAreClampedAndBufferedNeverFallsBehindPlayed() {
        val normal = progressSegments(0.25f, 0.70f)
        assertEquals(0.25f, normal.played, 0f)
        assertEquals(0.70f, normal.buffered, 0f)

        // 服务器回读顺序错乱（已播比已缓冲还多）：缓冲段抬到已播，绝不出现"已播超出缓冲"。
        val inverted = progressSegments(0.80f, 0.10f)
        assertEquals(0.80f, inverted.played, 0f)
        assertEquals(0.80f, inverted.buffered, 0f)

        // 越界值两端都夹住：片长未知（0）时整条是空的，不会画出负宽度。
        val negative = progressSegments(-1f, -2f)
        assertEquals(0f, negative.played, 0f)
        assertEquals(0f, negative.buffered, 0f)
        val overflow = progressSegments(2f, 5f)
        assertEquals(1f, overflow.played, 0f)
        assertEquals(1f, overflow.buffered, 0f)

        // 边界：正好播完 / 正好缓冲完。
        val done = progressSegments(1f, 1f)
        assertEquals(ProgressSegments(1f, 1f), done)
    }

    // ------------------------------------------------------------------ 中央图标

    @Test
    fun centreGlyphFadesWithTheBarsInTwoHundredMillis() {
        assertEquals("与控制条一起淡出 200ms", 200, CHROME_GLYPH_FADE_MS)
        // 比控制条自己的面板过渡（WbMotion.panelMillis = 420ms）短：图标是内容，不是家具。
        assertTrue("图标必须收得比控制条快", CHROME_GLYPH_FADE_MS < 420)
        // 图案尺寸/不透明度也在这里钉住：64dp、90%、背后那圈黑 28%。
        assertEquals(64f, CHROME_GLYPH_SIZE_DP, 0f)
        assertEquals(0.90f, CHROME_GLYPH_ALPHA, 0f)
        assertEquals(0.28f, CHROME_GLYPH_DISC_ALPHA, 0f)
    }

    @Test
    fun centreGlyphAppearsOnlyWithTheBarsAndNeverUnderAModalOrTheLoadingRing() {
        // 控制条可见 + 没有模态层 + 中间没有加载圈 → 出现。
        assertTrue(chromeGlyphVisible(controlsVisible = true, modalOpen = false, busy = false))
        // 控制条收起 → 一起消失（这是"仅控制条显示时出现"的唯一判据）。
        assertFalse(chromeGlyphVisible(controlsVisible = false, modalOpen = false, busy = false))
        // 模态层（音轨面板 / 错误 / 播完）→ 不出现。
        assertFalse(chromeGlyphVisible(controlsVisible = true, modalOpen = true, busy = false))
        // 起播 / 重新缓冲：正中是加载圈，大图标不许压上去。
        assertFalse(chromeGlyphVisible(controlsVisible = true, modalOpen = false, busy = true))
    }

    // ------------------------------------------------------------------ 暂停模糊画面

    @Test
    fun ambienceOnlyShowsWhilePausedAndNotWhileLoading() {
        // 播放中 → 画面外侧保持纯黑。
        assertFalse(pauseAmbienceVisible(playing = true, loading = false))
        // 暂停 → 出现。
        assertTrue(pauseAmbienceVisible(playing = false, loading = false))
        // 起播阶段已经有起播背景层，不叠第二层半透明图。
        assertFalse(pauseAmbienceVisible(playing = false, loading = true))
    }

    @Test
    fun ambienceVignetteDarkensTowardsTheEdgeWithoutGoingBlack() {
        val stops = pauseAmbienceStops()
        assertEquals(3, stops.size)
        assertEquals(0f, stops.first().fraction, 0f)
        assertEquals(1f, stops.last().fraction, 0f)
        for (i in 1 until stops.size) {
            assertTrue("越往外越暗", stops[i].alpha > stops[i - 1].alpha)
        }
        // 外沿 72%：再暗就和"播放中那块纯黑"没区别了。
        assertTrue(stops.last().alpha < 1f)
        assertTrue(stops.last().alpha >= 0.6f)
        // 半径 > 1：不留可见的圆边；整体不透明度留一线给底下的黑。
        assertTrue(PAUSE_AMBIENCE_RADIUS_FRACTION > 1f)
        assertTrue(PAUSE_AMBIENCE_ALPHA in 0.5f..1f)
    }
}
