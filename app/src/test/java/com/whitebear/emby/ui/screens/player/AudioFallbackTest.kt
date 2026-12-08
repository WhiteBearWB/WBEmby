package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 运行期音频回退的回归（需求 B）：**4003 音频解码失败 → 保位置切 mpv，只自动重试一次**。
 *
 * 音频与否的判据是 Tracks 里被选中音轨的 sampleMimeType（玩家侧在 onTracksChanged 里记下来），
 * 这里只钉"拿到那个 MIME 之后怎么判"：视频 MIME、非 4003、已是 mpv、重试已用掉，四种情况都不许
 * 再切一次 —— 那会在两个引擎之间来回跳，或者把两条音轨叠在一起。
 */
class AudioFallbackTest {

    @Test
    fun `a 4003 on a selected ac3 track switches to mpv once`() {
        val plan = AudioFallback.plan(
            errorCode = AudioFallback.AUDIO_DECODE_ERROR_CODE,
            selectedAudioMime = "audio/ac3",
            mpvMode = false,
            retryUsed = false,
        )
        assertEquals(AudioFallback.Plan("ac3", retry = true), plan)
    }

    @Test
    fun `the plan names the same codec the log line will print`() {
        // MIME 与 Emby 的编码名要归一到同一个名字，否则日志里的"编码="和片源对不上。
        assertEquals(
            "dts",
            AudioFallback.plan(4003, "audio/vnd.dts.hd", mpvMode = false, retryUsed = false)?.codec,
        )
        assertEquals(
            "truehd",
            AudioFallback.plan(4003, "audio/true-hd", mpvMode = false, retryUsed = false)?.codec,
        )
    }

    @Test
    fun `already on mpv means no retry`() {
        // 已经是 mpv 还失败：mpv 也解不了，再"切 mpv"就是自己切自己。走现有诊断提示。
        val plan = AudioFallback.plan(4003, "audio/eac3", mpvMode = true, retryUsed = false)
        assertEquals(false, plan?.retry)
        assertEquals("已是 mpv 引擎", plan?.skipReason)
        assertEquals("eac3", plan?.codec)
    }

    @Test
    fun `the automatic retry is spent after one use`() {
        val plan = AudioFallback.plan(4003, "audio/ac3", mpvMode = false, retryUsed = true)
        assertEquals(false, plan?.retry)
        assertEquals("本场已自动重试过一次", plan?.skipReason)
    }

    @Test
    fun `other decoding codes are not the audio fallback path`() {
        // 4002 / 2003 之类仍然交给原有的 DECODING 族判断，不能套上"音频回退"这个名字。
        assertNull(AudioFallback.plan(4002, "audio/ac3", mpvMode = false, retryUsed = false))
        assertNull(AudioFallback.plan(2003, "audio/ac3", mpvMode = false, retryUsed = false))
        assertNull(AudioFallback.plan(4003, "video/avc", mpvMode = false, retryUsed = false))
    }

    @Test
    fun `an unknown or missing selected track is not audio`() {
        // 没有选中音轨（或那条轨的 MIME 认不出来）时不能凭错误码断言"这是音频失败"：
        // 归还给原有解码族判断，走既有的那次 mpv 重试。
        assertNull(AudioFallback.plan(4003, null, mpvMode = false, retryUsed = false))
        assertNull(AudioFallback.plan(4003, "", mpvMode = false, retryUsed = false))
        assertNull(AudioFallback.plan(4003, "audio/x-unknown", mpvMode = false, retryUsed = false))
    }

    @Test
    fun `the log line is the one the requirement asks for`() {
        assertEquals(
            "音频回退：4003 → mpv 位置=12345ms 编码=ac3",
            AudioFallback.logLine(4003, 12_345L, "ac3"),
        )
        // 负位置（引擎还没起来）当 0；没有编码写"未知"，两处都不许出现空串。
        assertEquals("音频回退：4003 → mpv 位置=0ms 编码=未知", AudioFallback.logLine(4003, -5L, null))
    }

    @Test
    fun `the audio decode code is the media3 constant the requirement names`() {
        // 需求把它写成 4003；媒体3 1.11.1 里那就是 ERROR_CODE_DECODING_FAILED（注意同族里
        // EXCEEDS_CAPABILITIES=4004、FORMAT_UNSUPPORTED=4005，别按名字猜数）。两者必须是同一个数，
        // 否则"音频解码失败"这条回退会悄悄挪到别的错误码上（升级媒体3 时第一个红的就是这一行）。
        assertEquals(
            androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED,
            AudioFallback.AUDIO_DECODE_ERROR_CODE,
        )
    }

    @Test
    fun `a 4003 on a decodable-looking codec still counts as audio`() {
        // 判据是"这条是音频轨且解不出来"，不是"这条属于某个已知的不可解族"：
        // AAC 也能在 4003 上失败（设备只支持到 LC、片源是 HE-AAC v2 之类）。
        val plan = AudioFallback.plan(4003, "audio/mp4a-latm", mpvMode = false, retryUsed = false)
        assertTrue(plan?.retry == true)
        assertEquals("aac", plan?.codec)
        assertFalse(plan?.retry == false)
    }
}
