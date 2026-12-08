package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 起播时间线：**字段顺序固定 + 读不到写"未知"**。
 *
 * 这两条都是给"前后两版对照"用的：字段顺序变了，人眼对照就失效；缺项补 0，就会把一个"没采到"读成
 * "立即就绪"，结论正好反过来。
 */
class StartupTimelineTest {

    private val labels = listOf(
        "engine=",
        "itemId=",
        "点击到PlaybackInfo=",
        "PlaybackInfo到引擎start=",
        "start到音频首帧=",
        "start到画面首帧=",
        "解码器=",
        "分辨率=",
        "码率=",
        "音频轨=",
    )

    @Test
    fun `the field order is fixed and the prefix is exact`() {
        val line = StartupTimeline.line(StartupTimeline.Marks(engine = StartupTimeline.ENGINE_EXO))
        assertEquals(true, line.startsWith("起播时间线：engine=exo "))
        val positions = labels.map { label -> line.indexOf(label) }
        assertEquals(true, positions.all { it >= 0 })
        assertEquals(positions.sorted(), positions)
    }

    @Test
    fun `every unknown field is written as the word unknown`() {
        val line = StartupTimeline.line(StartupTimeline.Marks(engine = StartupTimeline.ENGINE_MPV))
        assertEquals(
            "起播时间线：engine=mpv itemId=未知 点击到PlaybackInfo=未知 PlaybackInfo到引擎start=未知 " +
                "start到音频首帧=未知 start到画面首帧=未知 解码器=未知 分辨率=未知 码率=未知 音频轨=未知",
            line,
        )
        // 没有一项被写成 0：0ms 是真实测量值，缺证据是另一件事。
        assertEquals(false, line.contains("=0ms"))
    }

    @Test
    fun `a fully measured line reads like a real capture`() {
        val line = StartupTimeline.line(
            StartupTimeline.Marks(
                engine = "exo",
                itemId = "abc123",
                clickToPlaybackInfoMs = 812L,
                playbackInfoToEngineStartMs = 245L,
                startToAudioFirstFrameMs = 310L,
                startToPictureFirstFrameMs = 1840L,
                decoder = "c2.qti.hevc.decoder",
                resolution = "3840x1604",
                bitrateBitsPerSecond = 23_500_000L,
                audioTrack = "E-AC3 5.1(eng)",
            ),
        )
        assertEquals(
            "起播时间线：engine=exo itemId=abc123 点击到PlaybackInfo=812ms PlaybackInfo到引擎start=245ms " +
                "start到音频首帧=310ms start到画面首帧=1840ms 解码器=c2.qti.hevc.decoder 分辨率=3840x1604 " +
                "码率=23.5Mbps 音频轨=E-AC3 5.1(eng)",
            line,
        )
    }

    @Test
    fun `zero milliseconds is a real value and a negative one is not`() {
        assertEquals("0ms", StartupTimeline.msText(0L))
        assertEquals("1800ms", StartupTimeline.msText(1800L))
        assertEquals(StartupTimeline.UNKNOWN, StartupTimeline.msText(null))
        assertEquals(StartupTimeline.UNKNOWN, StartupTimeline.msText(-5L))
    }

    @Test
    fun `a delta needs two real clocks`() {
        assertEquals(812L, StartupTimeline.deltaMs(1000L, 1812L))
        // 起点是 0（还没发生）或倒序：都不是一个数，写"未知"。
        assertNull(StartupTimeline.deltaMs(0L, 1812L))
        assertNull(StartupTimeline.deltaMs(1000L, 0L))
        assertNull(StartupTimeline.deltaMs(1812L, 1000L))
    }

    @Test
    fun `an unknown bitrate is not zero`() {
        assertEquals(StartupTimeline.UNKNOWN, StartupTimeline.bitrateText(null))
        assertEquals(StartupTimeline.UNKNOWN, StartupTimeline.bitrateText(0L))
        assertEquals("10.0Mbps", StartupTimeline.bitrateText(10_000_000L))
        assertEquals("23.5Mbps", StartupTimeline.bitrateText(23_500_000L))
    }

    @Test
    fun `an engine name that is not exo or mpv is unknown`() {
        assertEquals("exo", StartupTimeline.engineText("EXO"))
        assertEquals("mpv", StartupTimeline.engineText(" mpv "))
        assertEquals(StartupTimeline.UNKNOWN, StartupTimeline.engineText(null))
        assertEquals(StartupTimeline.UNKNOWN, StartupTimeline.engineText("ExoPlayer"))
    }

    @Test
    fun `resolution needs both dimensions`() {
        assertEquals("3840x1604", StartupTimeline.resolution(3840, 1604))
        assertNull(StartupTimeline.resolution(0, 1604))
        assertNull(StartupTimeline.resolution(3840, 0))
    }

    @Test
    fun `the audio track cell names codec channels and language`() {
        // 编码名按 Emby 给的写法大写（eac3 -> EAC3），不另造一套别名表。
        assertEquals("EAC3 5.1(eng)", StartupTimeline.audioTrack("eac3", 6, "eng"))
        assertEquals("DTS 7.1", StartupTimeline.audioTrack("dts", 8, null))
        assertEquals("AAC 2.0", StartupTimeline.audioTrack("aac", 2, "  "))
        // 没有编码名：整格"未知"，而不是一个孤零零的声道数。
        assertNull(StartupTimeline.audioTrack(null, 6, "eng"))
        assertNull(StartupTimeline.channelText(0))
        assertEquals("3ch", StartupTimeline.channelText(3))
    }
}
