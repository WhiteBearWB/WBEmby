package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B4：片头片尾打点的校验、章节名兜底与跳过判定。
 *
 * 校验那三条都是"防止用户点错就毁掉整片"的闸门：间隔太短会让整片被跳过，越过半片说明位置本身是错的。
 */
class IntroOutroSkipTest {

    private val duration = 45L * 60L * 1000L // 45 分钟
    private val intro = 90_000L              // 1:30
    private val outro = 2_500_000L            // ~41:40

    @Test
    fun `a sane pair of markers validates`() {
        assertNull(IntroOutroSkip.validate(intro, outro, duration))
    }

    @Test
    fun `the two markers must be at least ten seconds apart`() {
        assertEquals(
            "两个标记间隔不足 10s",
            IntroOutroSkip.validate(1_000_000L, 1_005_000L, duration),
        )
    }

    @Test
    fun `a marker may not cross the middle of the film`() {
        assertEquals("片头标记超过半片", IntroOutroSkip.validate(duration / 2L + 1L, outro, duration))
        assertEquals("片尾标记早于半片", IntroOutroSkip.validate(intro, duration / 2L - 1L, duration))
    }

    @Test
    fun `unknown duration or missing marker rejects the pair`() {
        assertNotNull(IntroOutroSkip.validate(intro, outro, 0L))
        assertNotNull(IntroOutroSkip.validate(-1L, outro, duration))
        assertNotNull(IntroOutroSkip.validate(intro, -1L, duration))
        assertNotNull(IntroOutroSkip.validate(intro, duration + 1L, duration))
    }

    @Test
    fun `single markers are validated against their own half`() {
        assertNull(IntroOutroSkip.validateOne(intro, duration, isIntro = true))
        assertEquals("片头标记超过半片", IntroOutroSkip.validateOne(duration / 2L + 5_000L, duration, isIntro = true))
        assertNull(IntroOutroSkip.validateOne(outro, duration, isIntro = false))
        assertEquals("片尾标记早于半片", IntroOutroSkip.validateOne(intro, duration, isIntro = false))
    }

    @Test
    fun `chapters named zhengpian and pianwei feed the same validation`() {
        val chapters = listOf(
            "片头" to 10_000L,
            "正片" to intro,
            "片尾" to outro,
        )
        assertEquals(intro, IntroOutroSkip.introEndFromChapters(chapters))
        assertEquals(outro, IntroOutroSkip.outroStartFromChapters(chapters))
        assertEquals(SkipMarkers(intro, outro), IntroOutroSkip.markersFromChapters(chapters, duration))
    }

    @Test
    fun `a chapter fallback that fails validation contributes nothing`() {
        // 章节"正片"出现在 40 分钟处：过不了单点校验（越过半片），于是这颗标记被丢掉。
        val bad = listOf("正片" to 40L * 60L * 1000L)
        val markers = IntroOutroSkip.markersFromChapters(bad, duration)
        assertTrue(!markers.hasIntro)
        assertTrue(markers.isEmpty)
    }

    @Test
    fun `skip intro seeks to the marker and never fires twice`() {
        val markers = SkipMarkers(intro, outro)
        val first = IntroOutroSkip.decide(
            positionMs = 5_000L,
            durationMs = duration,
            markers = markers,
            skipIntro = true,
            skipOutro = false,
            progress = IntroOutroSkip.Progress(),
        )
        assertEquals(IntroOutroSkip.Action.SeekTo(intro, IntroOutroSkip.HINT_INTRO), first)
        // 已经跳过一次：同一个位置不再重复 seek（否则画面会被钉死）。
        val second = IntroOutroSkip.decide(
            positionMs = 5_000L,
            durationMs = duration,
            markers = markers,
            skipIntro = true,
            skipOutro = false,
            progress = IntroOutroSkip.Progress(introSkipped = true),
        )
        assertEquals(IntroOutroSkip.Action.None, second)
    }

    @Test
    fun `skip outro finishes playback at the marker`() {
        val action = IntroOutroSkip.decide(
            positionMs = outro,
            durationMs = duration,
            markers = SkipMarkers(intro, outro),
            skipIntro = true,
            skipOutro = true,
            progress = IntroOutroSkip.Progress(introSkipped = true),
        )
        assertEquals(IntroOutroSkip.Action.Finish(IntroOutroSkip.HINT_OUTRO), action)
    }

    @Test
    fun `the outro gate also fires once and then stays quiet`() {
        val markers = SkipMarkers(intro, outro)
        // 片头闸门已落闸，位置到了片尾开始点：进 Finish。
        assertEquals(
            IntroOutroSkip.Action.Finish(IntroOutroSkip.HINT_OUTRO),
            IntroOutroSkip.decide(
                positionMs = outro + 5_000L,
                durationMs = duration,
                markers = markers,
                skipIntro = true,
                skipOutro = true,
                progress = IntroOutroSkip.Progress(introSkipped = true),
            ),
        )
        // 片尾闸门落闸之后，同一个位置（甚至更靠后）不再重复 finish —— 否则每 300ms 一拍都会再走一次
        // "结束/下一集"通道。
        assertEquals(
            IntroOutroSkip.Action.None,
            IntroOutroSkip.decide(
                positionMs = outro + 60_000L,
                durationMs = duration,
                markers = markers,
                skipIntro = true,
                skipOutro = true,
                progress = IntroOutroSkip.Progress(introSkipped = true, outroReached = true),
            ),
        )
    }

    @Test
    fun `the two gates are independent`() {
        val markers = SkipMarkers(intro, outro)
        // 片尾闸门落闸不影响片头那一侧：两个独立的布尔值，不是"跳过一次就整场静默"。
        assertEquals(
            IntroOutroSkip.Action.SeekTo(intro, IntroOutroSkip.HINT_INTRO),
            IntroOutroSkip.decide(
                positionMs = 5_000L,
                durationMs = duration,
                markers = markers,
                skipIntro = true,
                skipOutro = true,
                progress = IntroOutroSkip.Progress(introSkipped = false, outroReached = true),
            ),
        )
    }

    @Test
    fun `switches off mean nothing happens`() {
        val action = IntroOutroSkip.decide(
            positionMs = 5_000L,
            durationMs = duration,
            markers = SkipMarkers(intro, outro),
            skipIntro = false,
            skipOutro = false,
            progress = IntroOutroSkip.Progress(),
        )
        assertEquals(IntroOutroSkip.Action.None, action)
        // 片长未知时同样什么都不做（否则一次误判就会把播放打到片尾）。
        assertEquals(
            IntroOutroSkip.Action.None,
            IntroOutroSkip.decide(5_000L, 0L, SkipMarkers(intro, outro), true, true, IntroOutroSkip.Progress()),
        )
    }
}
