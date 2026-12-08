package com.whitebear.emby.core.data.impl

import com.whitebear.emby.core.data.DECODE_MODE_SW
import com.whitebear.emby.core.data.PlaybackPrefs
import com.whitebear.emby.core.data.SCALE_MODE_CROP
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A5 / A2 / B2 / B4 / A1 新增的偏好字段必须真的落盘、真的读回。
 *
 * 这一条漏了不会崩：默认值会把界面显示成"没设置过"，用户改完下次启动又变回去 —— 那种 bug 只能靠
 * 这里的往返断言拦住。最后一条还钉住 [StoreCodec.encodePrefsDiff] 的"只写变了的键"：
 * 新字段如果没进 encodePrefs，diff 就永远看不见它，于是永远不落盘。
 */
class StoreCodecTuningTest {

    private val tuned = PlaybackPrefs(
        decodeMode = DECODE_MODE_SW,
        forceFfmpegAudio = true,
        audioDelayMs = -150,
        scaleMode = SCALE_MODE_CROP,
        preferPassthroughAudio = false,
        audioCodecPriority = "DTS,AAC,AC3,EAC3,TRUEHD,FLAC",
        trackMemory = "series:s1|a=1|s=2|o=0",
        maxVideoBitrateMbps = 8,
        transcodeQuality = "MEDIUM",
        playbackSpeedPermille = 1250,
        seekStepSeconds = 30,
        skipIntro = true,
        skipOutro = true,
        mpvPlayingMark = true,
    )

    @Test
    fun `every new pref survives a write and a read`() {
        val encoded = StoreCodec.encodePrefs(tuned)
        @Suppress("UNCHECKED_CAST")
        val decoded = StoreCodec.decodePrefs(encoded as Map<String, Any?>)
        assertEquals(tuned, decoded)
    }

    @Test
    fun `a file written by an older build still opens with the new defaults`() {
        val old = StoreCodec.encodePrefs(PlaybackPrefs())
            .filterKeys { key -> !key.startsWith("prefs.decode_") && key != StoreCodec.SEEK_STEP_SECONDS }
        @Suppress("UNCHECKED_CAST")
        val decoded = StoreCodec.decodePrefs(old as Map<String, Any?>)
        // 缺键 = 老版本写的：读成默认值（自动 / 10s），不是 0。
        assertEquals(PlaybackPrefs().decodeMode, decoded.decodeMode)
        assertEquals(PlaybackPrefs().seekStepSeconds, decoded.seekStepSeconds)
        assertEquals(40, decoded.maxVideoBitrateMbps)
    }

    @Test
    fun `a changed new field shows up in the diff`() {
        val diff = StoreCodec.encodePrefsDiff(PlaybackPrefs(), tuned)
        assertEquals(DECODE_MODE_SW, diff[StoreCodec.DECODE_MODE])
        assertEquals(30, diff[StoreCodec.SEEK_STEP_SECONDS])
        assertEquals(true, diff[StoreCodec.SKIP_INTRO])
        assertEquals(1250, diff[StoreCodec.PLAYBACK_SPEED_PERMILLE])
    }
}
