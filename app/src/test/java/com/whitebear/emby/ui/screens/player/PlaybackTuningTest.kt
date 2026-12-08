package com.whitebear.emby.ui.screens.player

import com.whitebear.emby.core.data.DECODE_MODE_AUTO
import com.whitebear.emby.core.data.DECODE_MODE_HW
import com.whitebear.emby.core.data.DECODE_MODE_SW
import com.whitebear.emby.core.data.PlaybackPrefs
import com.whitebear.emby.core.data.SCALE_MODE_CROP
import com.whitebear.emby.core.data.SCALE_MODE_FIT
import com.whitebear.emby.core.data.SCALE_MODE_STRETCH
import com.whitebear.emby.core.data.TRANSCODE_QUALITY_ORIGINAL
import com.whitebear.emby.core.model.MediaStreamDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A5 / A2 / B2 / A1 的纯策略：这些值真机上看不出对错（画面糊了、倍速错了、地址 404 了才知道），
 * 所以"偏好值 → 引擎参数"的映射必须在这里被钉住。
 */
class PlaybackTuningTest {

    // ---------------------------------------------------------------- A5 解码方式

    @Test
    fun `decode mode only overrides mpv hwdec where it has an opinion`() {
        // 自动：一个字都不改，让方案表自己决定（这是默认值，改坏了等于每个用户的 VO 方案都被动过）。
        assertNull(DecodeMode.mpvHwdec(DECODE_MODE_AUTO, "mediacodec-copy"))
        assertNull(DecodeMode.mpvHwdec(null, "no"))
        // 软解优先：无论方案原来是什么，一律 hwdec=no。
        assertEquals("no", DecodeMode.mpvHwdec(DECODE_MODE_SW, "mediacodec"))
        assertEquals("no", DecodeMode.mpvHwdec(DECODE_MODE_SW, "mediacodec_embed"))
        // 硬解优先：方案已经是硬解就不动它（mediacodec_embed 掰成 mediacodec 会出不了画面）。
        assertNull(DecodeMode.mpvHwdec(DECODE_MODE_HW, "mediacodec"))
        assertNull(DecodeMode.mpvHwdec(DECODE_MODE_HW, "mediacodec-copy"))
        // 只有方案本来就是软解时才改成硬解。
        assertEquals("mediacodec", DecodeMode.mpvHwdec(DECODE_MODE_HW, "no"))
    }

    @Test
    fun `decode mode keeps its exoplayer limitation explicit`() {
        // 软解优先在 Exo 侧只能关掉解码器降级；这条限制必须能被读出来（界面/日志照实说）。
        assertTrue(!DecodeMode.exoDecoderFallback(DECODE_MODE_SW))
        assertTrue(DecodeMode.exoDecoderFallback(DECODE_MODE_HW))
        assertTrue(DecodeMode.exoDecoderFallback(DECODE_MODE_AUTO))
        assertTrue(DecodeMode.EXO_LIMITATION.isNotBlank())
    }

    // ---------------------------------------------------------------- A5 缩放模式

    @Test
    fun `scale modes map onto the three mpv options`() {
        assertEquals("yes", ScaleMode.mpvKeepaspect(SCALE_MODE_FIT))
        assertEquals("0.0", ScaleMode.mpvPanscan(SCALE_MODE_FIT))
        // 拉伸 = 关掉比例保持，仍然不裁剪。
        assertEquals("no", ScaleMode.mpvKeepaspect(SCALE_MODE_STRETCH))
        assertEquals("0.0", ScaleMode.mpvPanscan(SCALE_MODE_STRETCH))
        // 裁剪 = 保持比例 + panscan 拉满。
        assertEquals("yes", ScaleMode.mpvKeepaspect(SCALE_MODE_CROP))
        assertEquals("1.0", ScaleMode.mpvPanscan(SCALE_MODE_CROP))
        // video-unscaled 三种模式都关（这不是"原始尺寸"开关，打开会让小分辨率画面只占一角）。
        assertEquals("no", ScaleMode.mpvVideoUnscaled(SCALE_MODE_CROP))
        assertEquals("FIT", ScaleMode.exoResizeKind(SCALE_MODE_FIT))
        assertEquals("FILL", ScaleMode.exoResizeKind(SCALE_MODE_STRETCH))
        assertEquals("ZOOM", ScaleMode.exoResizeKind(SCALE_MODE_CROP))
    }

    // ---------------------------------------------------------------- A2 音轨编码优先级

    @Test
    fun `codec priority is normalised into a full permutation`() {
        // 用户只拖了两个：剩下的按默认顺序补在后面，绝不丢项。
        assertEquals("EAC3,AC3,AAC,DTS,TRUEHD,FLAC", AudioCodecPriority.normalize("eac3,ac3"))
        // 认不出来的项被丢掉，缺的补回来。
        assertEquals("AAC,AC3,EAC3,DTS,TRUEHD,FLAC", AudioCodecPriority.normalize("aac,opus,ac3"))
        // 空串 = 默认顺序。
        assertEquals("AAC,AC3,EAC3,DTS,TRUEHD,FLAC", AudioCodecPriority.normalize(""))
    }

    @Test
    fun `emby codec aliases collapse onto the canonical names`() {
        assertEquals("DTS", AudioCodecPriority.canonicalOf("dca"))
        assertEquals("TRUEHD", AudioCodecPriority.canonicalOf("mlp"))
        assertEquals("EAC3", AudioCodecPriority.canonicalOf("eac3"))
        assertNull(AudioCodecPriority.canonicalOf("opus"))
    }

    @Test
    fun `the default audio track follows the priority order`() {
        val order = AudioCodecPriority.order("AAC,AC3,EAC3,DTS,TRUEHD,FLAC")
        val streams = listOf(
            MediaStreamDto(index = 0, type = "Audio", codec = "flac", isDefault = true),
            MediaStreamDto(index = 1, type = "Audio", codec = "ac3"),
            MediaStreamDto(index = 2, type = "Audio", codec = "aac"),
        )
        // AAC 权重最高（默认顺序第一），即便 Emby 的 default 落在 FLAC 上。
        assertEquals(2, AudioCodecPriority.pickDefault(streams, order))
        // 用户把 AC3 拖到最前：选择跟着用户走。
        assertEquals(1, AudioCodecPriority.pickDefault(streams, AudioCodecPriority.order("AC3")))
        // 空列表没有默认轨可挑。
        assertNull(AudioCodecPriority.pickDefault(emptyList(), order))
    }

    @Test
    fun `equal rank falls back to the server default flag then to the lowest index`() {
        val order = AudioCodecPriority.order("AAC,AC3")
        val streams = listOf(
            MediaStreamDto(index = 0, type = "Audio", codec = "ac3"),
            MediaStreamDto(index = 1, type = "Audio", codec = "ac3", isDefault = true),
        )
        assertEquals(1, AudioCodecPriority.pickDefault(streams, order))
    }

    // ---------------------------------------------------------------- B2 倍速 / 步长

    @Test
    fun `speed is clamped into the supported range and labelled once`() {
        assertEquals(500, PlaybackSpeed.normalizePermille(100))
        assertEquals(3000, PlaybackSpeed.normalizePermille(9000))
        assertEquals(1000, PlaybackSpeed.normalizePermille(1000))
        assertEquals(1.5f, PlaybackSpeed.rate(1500), 0.0001f)
        assertEquals("1.0x", PlaybackSpeed.label(1000))
        assertEquals("2.0x", PlaybackSpeed.label(2000))
        assertEquals("1.25x", PlaybackSpeed.label(1250))
        assertEquals(1250, PlaybackSpeed.permilleOf(1.25f))
        // 长按临时倍速必须是一个真实存在的档位（1.0 之外的 2.0x）。
        assertEquals(2000, PlaybackSpeed.TEMPORARY_PERMILLE)
    }

    @Test
    fun `seek step snaps to five second steps inside the range`() {
        assertEquals(5, SeekStep.normalize(1))
        assertEquals(60, SeekStep.normalize(999))
        assertEquals(10, SeekStep.normalize(10))
        // 12s 落到最近的格（10 比 15 更近），13s 落到 15 —— 取整不是"向下截断"。
        assertEquals(10, SeekStep.normalize(12))
        assertEquals(15, SeekStep.normalize(13))
        assertEquals(10_000L, SeekStep.millis(10))
        assertEquals("10 s", SeekStep.label(10))
    }

    // ---------------------------------------------------------------- A1 码率档 / 转码质量

    @Test
    fun `bitrate tiers translate into the resolver kbps cap`() {
        assertEquals(40_000, BitrateTier.kbpsOfMbps(40))
        assertEquals(20_000, BitrateTier.kbpsOfMbps(20))
        assertEquals(8_000, BitrateTier.kbpsOfMbps(8))
        // 表外的值一律回到默认档（三档只有这三个）。
        assertEquals(40, BitrateTier.normalizeMbps(33))
    }

    @Test
    fun `transcode quality forces transcoding and caps below the device tier`() {
        val original = BitrateTier.resolvePrefs(PlaybackPrefs(maxVideoBitrateMbps = 20))
        // 原画：不主动转码，上限就是设备码率档。
        assertEquals(20_000, original.maxBitrateKbps)
        assertTrue(!original.forceTranscode)

        val low = BitrateTier.resolvePrefs(PlaybackPrefs(maxVideoBitrateMbps = 40, transcodeQuality = "LOW"))
        // 低质量：一定转码，且目标是更小的那一个（1.5Mbps 而不是 40Mbps）。
        assertTrue(low.forceTranscode)
        assertEquals(1_500, low.maxBitrateKbps)
        assertEquals("原画", BitrateTier.labelQuality(TRANSCODE_QUALITY_ORIGINAL))
        assertEquals("中", BitrateTier.labelQuality("medium"))
    }

    // ---------------------------------------------------------------- A1 baseUrl 前缀重写

    @Test
    fun `a direct url that lost the server sub path gets it back`() {
        val base = "https://emby.example.com/emby"
        assertEquals(
            "https://emby.example.com/emby/videos/1/stream?Static=true",
            PlaybackUrlRewrite.rewrite("https://emby.example.com/videos/1/stream?Static=true", base),
        )
    }

    @Test
    fun `rewrite leaves correct urls and non absolute urls alone`() {
        val base = "https://emby.example.com/emby"
        // 已经带前缀：一个字符都不动。
        val ok = "https://emby.example.com/emby/videos/1/stream"
        assertEquals(ok, PlaybackUrlRewrite.rewrite(ok, base))
        // 相对地址由解析器负责，这里不掺和。
        assertEquals("/videos/1/stream", PlaybackUrlRewrite.rewrite("/videos/1/stream", base))
        // apiBase 没有子路径：没有可补的东西。
        assertEquals("https://h/videos/1", PlaybackUrlRewrite.rewrite("https://h/videos/1", "https://h"))
        // 跨 host（CDN）：只补前缀，不换 origin。
        assertEquals(
            "https://cdn.example.com/emby/videos/1",
            PlaybackUrlRewrite.rewrite("https://cdn.example.com/videos/1", base),
        )
        // 同一 host 但 scheme 被代理换过：跟着 apiBase 走（否则明文请求会被拒）。
        assertEquals(
            "https://emby.example.com/emby/videos/1",
            PlaybackUrlRewrite.rewrite("http://emby.example.com/videos/1", base),
        )
    }
}
