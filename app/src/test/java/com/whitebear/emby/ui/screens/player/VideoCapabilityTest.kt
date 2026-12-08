package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ExoPlayer 视频能力的回归（引擎粘性见 [EngineStickiness]）。
 *
 * 判据必须**保守**：只有"认得出编码 + 本机清单里确实没有对应 MIME"才算解不了。反过来的错误（把
 * "不知道"当成解不了）会把用户按在一个已知会卡死的 mpv 软解里 —— 那正是本次要修的症状。
 */
class VideoCapabilityTest {

    private val hevcOnly = setOf("video/hevc", "video/avc")

    @Test
    fun `the common emby spellings map onto the same mime`() {
        assertEquals(listOf("video/avc"), VideoCapability.mimeCandidates("h264"))
        assertEquals(listOf("video/avc"), VideoCapability.mimeCandidates(" AVC "))
        assertEquals(listOf("video/hevc"), VideoCapability.mimeCandidates("hevc"))
        assertEquals(listOf("video/hevc"), VideoCapability.mimeCandidates("h265"))
        assertEquals(listOf("video/hevc"), VideoCapability.mimeCandidates("H.265"))
        assertEquals(listOf("video/av01"), VideoCapability.mimeCandidates("av1"))
        assertEquals(listOf("video/x-vnd.on2.vp9"), VideoCapability.mimeCandidates("vp9"))
        assertEquals(listOf("video/wvc1"), VideoCapability.mimeCandidates("vc1"))
    }

    @Test
    fun `a decodable codec stays with exoplayer`() {
        assertTrue(VideoCapability.exoCanDecode("hevc", hevcOnly))
        assertTrue(VideoCapability.exoCanDecode("h264", hevcOnly))
    }

    @Test
    fun `a known codec without a device decoder means exoplayer cannot play it`() {
        assertFalse(VideoCapability.exoCanDecode("av1", hevcOnly))
        assertFalse(VideoCapability.exoCanDecode("vc1", hevcOnly))
        assertFalse(VideoCapability.exoCanDecode("mpeg2video", hevcOnly))
    }

    @Test
    fun `an unknown codec is treated as decodable`() {
        // 认不出的名字不能把用户推进软解。
        assertTrue(VideoCapability.exoCanDecode("theora", hevcOnly))
        assertTrue(VideoCapability.exoCanDecode("", hevcOnly))
        assertTrue(VideoCapability.exoCanDecode(null, hevcOnly))
    }

    @Test
    fun `an unreadable codec list is treated as decodable`() {
        // 厂商 ROM 的 MediaCodecList 偶尔读不到：那是"不知道"，不是"解不了"。
        assertTrue(VideoCapability.exoCanDecode("av1", null))
        assertTrue(VideoCapability.exoCanDecode("hevc", null))
    }

    @Test
    fun `the key normalization is stable`() {
        assertEquals("hevc", VideoCapability.codecKey("HEVC"))
        // 归一只负责"去空白 + 小写 + 认得出"，别名到 MIME 的映射在 mimeCandidates 里做。
        assertEquals("h265", VideoCapability.codecKey(" H265 "))
        assertEquals(
            VideoCapability.mimeCandidates("hevc"),
            VideoCapability.mimeCandidates(" h265 "),
        )
        assertEquals(null, VideoCapability.codecKey("   "))
        assertEquals(null, VideoCapability.codecKey(null))
        assertTrue(VideoCapability.mimeCandidates("theora").isEmpty())
        assertTrue(!VideoCapability.known("theora"))
    }
}
