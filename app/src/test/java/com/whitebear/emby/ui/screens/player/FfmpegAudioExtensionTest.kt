package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FFmpeg 音频扩展在本机的可用性与"能软解哪几族编码"。
 *
 * 这一层的两个输入被刻意拆开：[FfmpegAudioExtension.status] 是 Android 侧的事实（`.so` 加载成功
 * 与否 + 版本），[FfmpegAudioExtension.supports] 是纯映射，所以在 JVM 上直接跑的就是产品里那一张表。
 *
 * 表错了的后果是本单的全部症状：少一族的后果是"本机没有硬解、扩展又说不支持"→ 整片踢去 mpv 软解
 * （4K 卡死）；多一族的后果是"说有声音、实际 4003"。
 */
class FfmpegAudioExtensionTest {

    @Test
    fun `every codec the ffmpeg library maps to a decoder counts as supported`() {
        // 与 FfmpegLibrary.getCodecName 的 mime → decoder 表一一对应（Emby 编码名与 media3 MIME 两种写法）。
        for (codec in listOf(
            "ac3", "eac3", "eac3_joc", "dts", "dca", "audio/vnd.dts.hd", "truehd", "mlp", "flac",
            "aac", "aac_latm", "audio/mp4a-latm", "opus", "vorbis", "alac", "mp3", "mpeg", "pcm_s16le",
        )) {
            assertTrue(codec, FfmpegAudioExtension.supports(codec, available = true))
        }
    }

    @Test
    fun `an unknown codec is never supported even with the extension loaded`() {
        // 认不出来的编码既不能保证出声，也不能当成"扩展兜住了"的理由（与 AudioCapability 同一条要求）。
        assertFalse(FfmpegAudioExtension.supports("x-weird-codec", available = true))
        assertFalse(FfmpegAudioExtension.supports("", available = true))
        assertFalse(FfmpegAudioExtension.supports(null, available = true))
    }

    @Test
    fun `nothing is supported while the native library is unavailable`() {
        // .so 没加载成功 = 退回只按 MediaCodecList 判定：这里必须一律 false，否则会"假可解"再 4003。
        assertFalse(FfmpegAudioExtension.supports("eac3", available = false))
        assertFalse(FfmpegAudioExtension.supports("ac3", available = false))
        assertTrue(FfmpegAudioExtension.CODECS.isNotEmpty())
    }

    @Test
    fun `the renderer log line names availability, version and mode`() {
        assertEquals(
            "音频扩展：FFmpeg 可用=是 版本=Lavc60.31.102 模式=ON",
            FfmpegAudioExtension.logLine(
                FfmpegAudioExtension.Status(available = true, version = "Lavc60.31.102"),
                mode = "ON",
            ),
        )
        assertEquals(
            "音频扩展：FFmpeg 可用=否 版本=无 模式=ON",
            FfmpegAudioExtension.logLine(FfmpegAudioExtension.Status.UNAVAILABLE, mode = "ON"),
        )
    }

    @Test
    fun `the unavailable log says the fallback is the media codec list`() {
        assertEquals(
            "音频能力：FFmpeg 扩展不可用（libffmpegJNI 未加载）→ 仅按 MediaCodecList 判定",
            FfmpegAudioExtension.unavailableLog(),
        )
        assertFalse(FfmpegAudioExtension.Status.UNAVAILABLE.available)
        assertNull(FfmpegAudioExtension.Status.UNAVAILABLE.version)
    }
}
