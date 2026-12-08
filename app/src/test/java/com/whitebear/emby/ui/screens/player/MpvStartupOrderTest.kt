package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 起播顺序与"有声无画"判定的回归。
 *
 * 真机症状是"起播有声音、画面一直没出来，停在加载圈"。机制只有一条：`wid` 是 init 之前的选项，
 * 没有它去 init 会照常打开音频设备，而视频输出永远等不到窗口。这里钉住的是顺序（没有 Surface 就
 * 不 init、超时就走回退、晚到的 Surface 靠重建内核接上）和判定门槛（音频真的在走 + 连续 3 采样 +
 * 时钟前进 > 1s），因为这两处一改错，日志会全绿而用户看到黑屏。
 */
class MpvStartupOrderTest {

    // ------------------------------------------------------------ A 顺序：init 等 Surface

    @Test
    fun `init is refused while the surface is missing`() {
        // 没有 wid 时 init 出来的句柄"能出声、不能出画"，所以这一步必须是否决。
        assertFalse(MpvInitOrder.mayInit(surfaceReady = false, width = 1080, height = 1920))
    }

    @Test
    fun `init is allowed once the surface is attached`() {
        assertTrue(MpvInitOrder.mayInit(surfaceReady = true, width = 1080, height = 1920))
    }

    @Test
    fun `the ordering line reports a ready surface and its geometry`() {
        assertEquals(
            "mpv 初始化顺序：surface=已就绪 size=1080x1920(来源=view) mode=surface keepaspect=yes vo=gpu",
            MpvInitOrder.line(
                surfaceReady = true,
                width = 1080,
                height = 1920,
                texture = false,
                keepaspect = "yes",
                vo = "gpu",
                sizeFromView = true,
            ),
        )
    }

    @Test
    fun `the ordering line keeps an unmeasured window visible`() {
        // 0x0 是"窗口还没量出来"的证据，不能被美化掉：它正好解释了 video-out-params=0x0。
        assertEquals(
            "mpv 初始化顺序：surface=未就绪 size=0x0(来源=fallback) mode=texture keepaspect=yes(选项) " +
                "vo=mediacodec_embed",
            MpvInitOrder.line(
                surfaceReady = false,
                width = 0,
                height = 0,
                texture = true,
                keepaspect = null,
                vo = "mediacodec_embed",
                sizeFromView = false,
            ),
        )
    }

    @Test
    fun `the keepaspect option value stands in before init can be read back`() {
        // init 之前 `keepaspect` 这个属性还不存在，读回是 null；日志里报的是 create 阶段写的选项值。
        assertTrue(
            MpvInitOrder.line(true, 1080, 1920, false, null, "gpu", true).contains("keepaspect=yes(选项)"),
        )
        assertTrue(
            MpvInitOrder.line(true, 1080, 1920, false, "  ", "gpu", true).contains("keepaspect=yes(选项)"),
        )
    }

    @Test
    fun `mode text follows the view that owns the surface`() {
        assertEquals(MpvInitOrder.MODE_TEXTURE, MpvInitOrder.modeText(texture = true))
        assertEquals(MpvInitOrder.MODE_SURFACE, MpvInitOrder.modeText(texture = false))
    }

    // ------------------------------------------------------------ A0 尺寸为 0 的窗口

    @Test
    fun `attach is refused while the window is still 0x0`() {
        // 只判 surface 非空是不够的：0 尺寸的 VO 音频照开、画面尺寸是 0，而 android-surface-size
        // 在 init 之后改不动 —— 这就是"声音出来了、画面要等十几秒"。
        assertFalse(MpvInitOrder.mayAttach(surfacePresent = true, width = 0, height = 0))
        assertFalse(MpvInitOrder.mayAttach(surfacePresent = true, width = 1080, height = 0))
        assertFalse(MpvInitOrder.mayAttach(surfacePresent = true, width = 0, height = 1920))
        // 没有 Surface 时尺寸再大也不行。
        assertFalse(MpvInitOrder.mayAttach(surfacePresent = false, width = 1080, height = 1920))
        assertTrue(MpvInitOrder.mayAttach(surfacePresent = true, width = 1080, height = 1920))
    }

    @Test
    fun `init needs both the surface and a real size`() {
        assertFalse(MpvInitOrder.mayInit(surfaceReady = true, width = 0, height = 0))
        assertFalse(MpvInitOrder.mayInit(surfaceReady = false, width = 1080, height = 1920))
        assertTrue(MpvInitOrder.mayInit(surfaceReady = true, width = 1080, height = 1920))
    }

    @Test
    fun `the ordering line says where the size came from`() {
        assertTrue(MpvInitOrder.line(true, 1080, 1920, false, "yes", "gpu", true).contains("(来源=view)"))
        assertTrue(MpvInitOrder.line(true, 0, 0, false, "yes", "gpu", false).contains("(来源=fallback)"))
        assertEquals(MpvInitOrder.SIZE_SOURCE_VIEW, MpvInitOrder.sizeSourceText(true))
        assertEquals(MpvInitOrder.SIZE_SOURCE_FALLBACK, MpvInitOrder.sizeSourceText(false))
    }

    @Test
    fun `the attach line carries the window size and the valid flag`() {
        // 下一轮日志里看到 size=0x0 valid=true，就是"VO 是拿 0 尺寸建的"这一条结论本身。
        assertEquals("attachSurface：size=0x0 valid=true", SurfaceWaitPolicy.attachLine(0, 0, true))
        assertEquals(
            "attachSurface：size=1080x1920 valid=false",
            SurfaceWaitPolicy.attachLine(1080, 1920, false),
        )
    }

    @Test
    fun `the size change line shows both sides and the source`() {
        assertEquals(
            "surface 尺寸变更：old=0x0 new=1080x1920 来源=view",
            SurfaceWaitPolicy.sizeChangeLine(0, 0, 1080, 1920, MpvInitOrder.SIZE_SOURCE_VIEW),
        )
    }

    @Test
    fun `the zero-size wait line reports the current size`() {
        assertEquals("等待 surface 尺寸：当前=0x0", SurfaceWaitPolicy.sizeWaitLine(0, 0))
        assertEquals("等待 surface 尺寸：当前=1080x0", SurfaceWaitPolicy.sizeWaitLine(1080, 0))
    }

    // ------------------------------------------------------------ A1 等 Surface 超时

    @Test
    fun `without a surface the timeout can only fall back to exo`() {
        // 换 plan 需要 Surface 才能重建内核，没有它就只剩回退这一条路。
        assertEquals(
            SurfaceWaitPolicy.ACTION_FALLBACK,
            SurfaceWaitPolicy.action(plansLeft = true, surfaceReady = false),
        )
        assertEquals(
            SurfaceWaitPolicy.ACTION_FALLBACK,
            SurfaceWaitPolicy.action(plansLeft = false, surfaceReady = false),
        )
    }

    @Test
    fun `with a surface and another plan left the timeout switches plan`() {
        assertEquals(
            SurfaceWaitPolicy.ACTION_NEXT_PLAN,
            SurfaceWaitPolicy.action(plansLeft = true, surfaceReady = true),
        )
        assertEquals(
            SurfaceWaitPolicy.ACTION_FALLBACK,
            SurfaceWaitPolicy.action(plansLeft = false, surfaceReady = true),
        )
    }

    @Test
    fun `the surface wait budget is one and a half seconds`() {
        assertEquals(1_500L, SurfaceWaitPolicy.TIMEOUT_MS)
    }

    @Test
    fun `the timeout line carries the budget and the chosen action`() {
        assertEquals(
            "起播等待 surface 超时=1500ms，动作=静默回退 ExoPlayer",
            SurfaceWaitPolicy.timeoutLine(1_500L, SurfaceWaitPolicy.ACTION_FALLBACK),
        )
        assertEquals(
            "起播等待 surface 超时=1500ms，动作=切下一个 VO 方案",
            SurfaceWaitPolicy.timeoutLine(1_500L, SurfaceWaitPolicy.ACTION_NEXT_PLAN),
        )
    }

    // ------------------------------------------------------------ A2 Surface 晚到

    @Test
    fun `a late surface logs the rebuild and the position it keeps`() {
        assertEquals(
            "surface 晚到，重建内核：位置=61500ms",
            SurfaceWaitPolicy.lateSurfaceLine(61_500L),
        )
    }

    @Test
    fun `a negative position never leaks into the late-surface line`() {
        assertEquals("surface 晚到，重建内核：位置=0ms", SurfaceWaitPolicy.lateSurfaceLine(-1L))
    }

    // ------------------------------------------------------------ B 有声无画

    @Test
    fun `clock progress is measured against the probe start`() {
        assertEquals(2.0, AudioNoVideoPolicy.progressSeconds(12.0, 10.0), 0.0001)
        assertEquals(0.0, AudioNoVideoPolicy.progressSeconds(9.0, 10.0), 0.0001)
        assertEquals(0.0, AudioNoVideoPolicy.progressSeconds(null, 10.0), 0.0001)
        assertEquals(0.0, AudioNoVideoPolicy.progressSeconds(12.0, null), 0.0001)
        assertEquals(0.0, AudioNoVideoPolicy.progressSeconds(Double.NaN, 10.0), 0.0001)
    }

    @Test
    fun `audio needs an output and a moving clock`() {
        // 两个条件都要：设备刚打开（输出参数已在）但时钟还没走，是正常起播的空窗，不是故障。
        assertFalse(AudioNoVideoPolicy.audioFlowing(audioOutParams = true, aoActive = false, progressSeconds = 0.5))
        assertTrue(AudioNoVideoPolicy.audioFlowing(audioOutParams = true, aoActive = false, progressSeconds = 1.1))
        assertTrue(AudioNoVideoPolicy.audioFlowing(audioOutParams = false, aoActive = true, progressSeconds = 2.0))
        // 时钟在走但没有音频输出：不是"有声无画"，别拿它去换 plan。
        assertFalse(AudioNoVideoPolicy.audioFlowing(audioOutParams = false, aoActive = false, progressSeconds = 5.0))
    }

    @Test
    fun `a normal startup window never reaches the verdict`() {
        // 三次采样都是"没画面、音频还没起来"：连续计数保持 0，不会把正常起播放进换 plan 的分支。
        var streak = 0
        repeat(6) {
            streak = AudioNoVideoPolicy.streakAfter(
                current = streak,
                audioFlowing = AudioNoVideoPolicy.audioFlowing(false, false, 0.2),
                picturePresent = false,
            )
        }
        assertEquals(0, streak)
        assertFalse(AudioNoVideoPolicy.verdict(streak))
    }

    @Test
    fun `three consecutive audio-no-picture samples pass the verdict`() {
        var streak = 0
        repeat(2) {
            streak = AudioNoVideoPolicy.streakAfter(streak, audioFlowing = true, picturePresent = false)
        }
        assertFalse(AudioNoVideoPolicy.verdict(streak))
        streak = AudioNoVideoPolicy.streakAfter(streak, audioFlowing = true, picturePresent = false)
        assertTrue(AudioNoVideoPolicy.verdict(streak))
        assertEquals(3, streak)
    }

    @Test
    fun `a picture or a stall resets the streak`() {
        assertEquals(0, AudioNoVideoPolicy.streakAfter(2, audioFlowing = true, picturePresent = true))
        assertEquals(0, AudioNoVideoPolicy.streakAfter(2, audioFlowing = false, picturePresent = false))
    }

    @Test
    fun `a picture needs a configured vo with a real size and a selected track`() {
        assertTrue(AudioNoVideoPolicy.picturePresent(true, 1920, 1080, true))
        assertFalse(AudioNoVideoPolicy.picturePresent(false, 1920, 1080, true))
        assertFalse(AudioNoVideoPolicy.picturePresent(true, 0, 0, true))
        assertFalse(AudioNoVideoPolicy.picturePresent(true, 1920, 1080, false))
    }

    @Test
    fun `the audio-no-picture line carries every property plus the next plan`() {
        assertEquals(
            "有声无画判定：time-pos=12.500 vo-configured=false video-out-params=0x0 vid=no → " +
                "换 plan（plan=hw-gpu）",
            AudioNoVideoPolicy.line(12.5, false, 0, 0, "no", "hw-gpu"),
        )
    }

    @Test
    fun `the audio-no-picture line says so when no plan is left`() {
        assertEquals(
            "有声无画判定：time-pos=null vo-configured=null video-out-params=0x0 vid=null → " +
                "换 plan（plan=无（回退 ExoPlayer））",
            AudioNoVideoPolicy.line(null, null, 0, 0, null, null),
        )
    }
}
