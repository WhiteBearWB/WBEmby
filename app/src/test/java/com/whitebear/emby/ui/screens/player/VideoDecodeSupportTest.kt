package com.whitebear.emby.ui.screens.player

import com.whitebear.emby.core.model.MediaStreamDto
import com.whitebear.emby.ui.screens.player.EngineLadder.ENGINE_EXO
import com.whitebear.emby.ui.screens.player.EngineLadder.ENGINE_MPV
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 10-bit H.264（High 10）的判定回归：**这类片源没有 Android 硬件解码器**。
 *
 * 真机片源：1080p / 7.0 Mbps / AVC / High 10 / yuv420p10le，服务器无转码权限只能直连。两个引擎都卡，
 * 但成因不同：
 *  - ExoPlayer 链路只有 FFmpeg **音频**扩展，视频只能走系统 MediaCodec，而 AVC 硬解只到 High 8-bit
 *    → 解码器建不起来 / 出画极慢 / 大量丢帧；
 *  - mpv 有 FFmpeg 视频软解，1080p10 解得动，但必须先明确 `hwdec=no`，否则它先花几秒试硬件档再回退。
 *
 * 所以判定要能从两处来源（Profile 串、BitDepth）读出来，并且**不能抢 HEVC 的判定**（那一路是硬解）。
 */
class VideoDecodeSupportTest {

    // ---------------------------------------------------------------- 判定本体

    @Test
    fun `h264 high 10 is software only`() {
        val verdict = VideoDecodeSupport.verdict(codec = "h264", profile = "High 10", bitDepth = null)
        assertTrue(verdict is VideoDecodeVerdict.SoftwareRequired)
        val required = verdict as VideoDecodeVerdict.SoftwareRequired
        assertEquals(VideoDecodeSupport.REASON_H264_10BIT, required.reason)
        assertEquals("10-bit H.264 无硬件支持", required.reason)
        // 位深从 profile 串解析出来（服务器没给 BitDepth 时的唯一来源）。
        assertEquals(10, required.bitDepth)
        assertEquals("High 10", required.profile)
    }

    @Test
    fun `h264 high 422 and high 444 are software only`() {
        for (profile in listOf("High 4:2:2", "High 4:4:4", "High 4:4:4 Predictive", "High422", "High444")) {
            val verdict = VideoDecodeSupport.verdict("h264", profile, null)
            assertTrue(profile, verdict is VideoDecodeVerdict.SoftwareRequired)
        }
    }

    @Test
    fun `bit depth ten alone is enough when the server sends no profile`() {
        val verdict = VideoDecodeSupport.verdict("h264", null, 10)
        assertTrue(verdict is VideoDecodeVerdict.SoftwareRequired)
        assertEquals(10, (verdict as VideoDecodeVerdict.SoftwareRequired).bitDepth)
        // 12-bit 同样没有硬解。
        assertTrue(VideoDecodeSupport.verdict("h264", null, 12) is VideoDecodeVerdict.SoftwareRequired)
    }

    @Test
    fun `the three h264 codec spellings are all recognised`() {
        for (codec in listOf("h264", "avc1", "AVC", "avc1.640032", "H.264")) {
            assertEquals(codec, VideoDecodeVerdict.HardwareLikely, VideoDecodeSupport.verdict(codec, "High", 8))
            assertTrue(codec, VideoDecodeSupport.verdict(codec, "High 10", null) is VideoDecodeVerdict.SoftwareRequired)
        }
        // h264 + 8-bit profile：硬件大概率可用，一个字都不改。
        assertEquals(VideoDecodeVerdict.HardwareLikely, VideoDecodeSupport.verdict("h264", "High", 8))
        assertEquals(VideoDecodeVerdict.HardwareLikely, VideoDecodeSupport.verdict("h264", "Main", null))
    }

    @Test
    fun `hevc ten bit does not steal the existing hevc decision`() {
        // 这台设备的 4K HEVC 是硬解：10-bit HEVC 的判定归既有 HEVC 逻辑，这里必须说"不归我判"。
        assertEquals(VideoDecodeVerdict.Unknown, VideoDecodeSupport.verdict("hevc", "Main 10", 10))
        assertEquals(VideoDecodeVerdict.Unknown, VideoDecodeSupport.verdict("h265", null, 10))
        for (codec in listOf("hevc", "h265", "h.265", "HEVC")) {
            assertFalse(codec, VideoDecodeSupport.verdict(codec, "Main 10", 10) is VideoDecodeVerdict.SoftwareRequired)
        }
    }

    @Test
    fun `empty fields are unknown and never guessed`() {
        assertEquals(VideoDecodeVerdict.Unknown, VideoDecodeSupport.verdict(null, null, null))
        assertEquals(VideoDecodeVerdict.Unknown, VideoDecodeSupport.verdict("", " ", null))
        // 只给编码名、profile/位深都缺：判不了位深就不下结论（运行期兜底去反推）。
        assertEquals(VideoDecodeVerdict.Unknown, VideoDecodeSupport.verdict("h264", null, null))
        // 认不出的编码（av1/vp9）同样不在这里判。
        assertEquals(VideoDecodeVerdict.Unknown, VideoDecodeSupport.verdict("av1", "Main", 10))
    }

    @Test
    fun `the dto is read through the same parse`() {
        val stream = MediaStreamDto(
            type = "Video",
            codec = "h264",
            profile = "High 10",
            bitDepth = null,
            width = 1920,
            height = 1080,
        )
        assertTrue(VideoDecodeSupport.verdictOf(stream) is VideoDecodeVerdict.SoftwareRequired)
        // 8-bit 的 1080p 原样走既有阶梯。
        val plain = MediaStreamDto(type = "Video", codec = "h264", profile = "High", bitDepth = 8)
        assertEquals(VideoDecodeVerdict.HardwareLikely, VideoDecodeSupport.verdictOf(plain))
    }

    // ---------------------------------------------------------------- 日志逐字

    @Test
    fun `the decode strategy line is exactly the agreed sentence`() {
        val verdict = VideoDecodeSupport.verdict("h264", "High 10", 10) as VideoDecodeVerdict.SoftwareRequired
        assertEquals(
            "解码策略：profile=High 10 bitDepth=10 → 软件解码（引擎=mpv，跳过硬件探测）",
            verdict.log,
        )
        assertEquals(
            "解码策略：profile=High 10 bitDepth=10 → 软件解码（引擎=mpv，跳过硬件探测）",
            VideoDecodeSupport.line("High 10", 10),
        )
        assertTrue(verdict.log.startsWith(DecodeStrategy.LOG_PREFIX))
    }

    @Test
    fun `the mpv unavailable hint is the agreed sentence`() {
        assertEquals("该片源为 10-bit H.264，本机无硬件解码器且 mpv 不可用", VideoDecodeSupport.MPV_UNAVAILABLE_HINT)
    }
}

/** 按判定选引擎：SoftwareRequired → mpv 软解，并且**跳过**硬件档探测阶梯。 */
class SoftwareVideoEngineTest {

    @Test
    fun `software required video goes to mpv even when the user forced exoplayer`() {
        val decision = EngineLadder.decide(
            assRouted = false,
            forcedEngine = ENGINE_EXO,
            mpvFallbackUsed = false,
            mpvSupportedNow = null,
            supportStamp = "stamp",
            mpvHardwareUsable = null,
            highLoadVideo = false,
            exoVideoDecodable = true,
            softwareRequiredVideo = true,
        )
        assertEquals(ENGINE_MPV, decision.first)
        assertEquals(EngineLadder.REASON_SOFTWARE_VIDEO, decision.second)
        // 默认路径一个字都不能变。
        val untouched = EngineLadder.decide(
            assRouted = false,
            forcedEngine = null,
            mpvFallbackUsed = false,
            mpvSupportedNow = null,
            supportStamp = "stamp",
        )
        assertEquals(ENGINE_EXO to EngineLadder.REASON_DEFAULT_EXO, untouched)
    }

    @Test
    fun `the forced software probe order contains no hardware plan at all`() {
        // 这就是"跳过 2 秒硬件档探测"的机器证据：表里没有任何一档会试硬件解码。
        assertTrue(VO_PROBE_ORDER_FORCED_SOFTWARE.isNotEmpty())
        assertTrue(
            VO_PROBE_ORDER_FORCED_SOFTWARE.map { it.id }.toString(),
            VO_PROBE_ORDER_FORCED_SOFTWARE.none { it.hardwareDecode() },
        )
        // auto-safe 会先试硬件再回退，所以它也不在这张表里。
        assertFalse(VO_PROBE_ORDER_FORCED_SOFTWARE.any { it.id == "gpu-auto-safe" })
        assertEquals("gpu-soft", VO_PROBE_ORDER_FORCED_SOFTWARE.first().id)
        // 第一档就是 hwdec=no：需求写死的"明确软解"。
        assertEquals("no", VO_PROBE_ORDER_FORCED_SOFTWARE.first().hwdec)
        // 首次探测预算（= 档数 × 每档 2s）在这张表上是 0：硬件档一档都没有。
        assertEquals(0, MpvHardwareProbe.firstPass(VO_PROBE_ORDER_FORCED_SOFTWARE).size)
        assertEquals(0L, MpvHardwareProbe.firstPassBudgetMs(VO_PROBE_ORDER_FORCED_SOFTWARE))
    }

    @Test
    fun `software plans carry vd-lavc-fast and the thread count equals the cpu cores`() {
        val software = MpvTuning.options(
            softwareDecode = true,
            threads = MpvTuning.threadsFor(8),
        )
        val values = software.toMap()
        assertEquals("yes", values["vd-lavc-fast"])
        assertEquals("nonkey", values["vd-lavc-skiploopfilter"])
        assertEquals("8", values["vd-lavc-threads"])
        assertEquals("bilinear", values["scale"])
        assertEquals("audio", values["video-sync"])
        assertEquals("vo", values["framedrop"])
        // 硬件档：线程数保持自动（0），软解那几项一个字都不写。
        val hardware = MpvTuning.options(softwareDecode = false).toMap()
        assertEquals("0", hardware["vd-lavc-threads"])
        assertFalse(hardware.containsKey("vd-lavc-fast"))
        // 核数换算的边界：1 核是下限，16 之上封顶（写 0 会退化成"自动"甚至单线程）。
        assertEquals("1", MpvTuning.threadsFor(0))
        assertEquals("16", MpvTuning.threadsFor(64))
    }
}

/** 运行期兜底：三条判据 + 复用既有的一次性闸门（每场一次 + 熔断）。 */
class HardwareDecodeFallbackTest {

    @Test
    fun `a decoder init failure is the reason`() {
        assertEquals(
            HardwareDecodeFallback.REASON_DECODER_INIT,
            HardwareDecodeFallback.reason(decoderInitFailed = true, firstFrameElapsedMs = null),
        )
        assertEquals(
            "解码兜底：Exo 首帧超时/解码失败 → mpv 软件解码（原因=DecoderInitializationException）",
            HardwareDecodeFallback.line(HardwareDecodeFallback.REASON_DECODER_INIT),
        )
    }

    @Test
    fun `a first frame past the budget is the reason and the budget is written into it`() {
        assertEquals(
            "首帧超时(>3000ms)",
            HardwareDecodeFallback.reason(decoderInitFailed = false, firstFrameElapsedMs = 3_000L),
        )
        // 软解路径的预算放宽到 8s：3.5s 时不该再判超时。
        assertEquals(
            "",
            HardwareDecodeFallback.reason(
                decoderInitFailed = false,
                firstFrameElapsedMs = 3_500L,
                firstFrameTimeoutMs = SlowStartHint.SOFTWARE_TIMEOUT_MS,
            ) ?: "",
        )
        assertEquals(
            "首帧超时(>8000ms)",
            HardwareDecodeFallback.reason(
                decoderInitFailed = false,
                firstFrameElapsedMs = 8_000L,
                firstFrameTimeoutMs = SlowStartHint.SOFTWARE_TIMEOUT_MS,
            ),
        )
        assertNull(HardwareDecodeFallback.reason(decoderInitFailed = false, firstFrameElapsedMs = 1_000L))
    }

    @Test
    fun `high drops only count when the buffer is healthy`() {
        assertEquals(
            HardwareDecodeFallback.REASON_DROPS,
            HardwareDecodeFallback.reason(
                decoderInitFailed = false,
                firstFrameElapsedMs = null,
                dropRatePercent = 25.0,
                bufferSeconds = 4.0,
            ),
        )
        // 缓冲不足：那是网络，不是解码。
        assertNull(
            HardwareDecodeFallback.reason(
                decoderInitFailed = false,
                firstFrameElapsedMs = null,
                dropRatePercent = 25.0,
                bufferSeconds = 0.5,
            ),
        )
        // 20% 是门槛，刚好踩线不算。
        assertNull(
            HardwareDecodeFallback.reason(
                decoderInitFailed = false,
                firstFrameElapsedMs = null,
                dropRatePercent = 20.0,
                bufferSeconds = 5.0,
            ),
        )
    }

    @Test
    fun `the fallback is spent once per playback and trips on failure`() {
        val heal = StallSelfHeal()
        assertTrue(heal.shouldAttemptImmediately())
        assertEquals(1, heal.attempts)
        // 第二次一律拒绝：这就是"每场只试一次"（卡顿触发的入口已按参考实现移除）。
        assertFalse(heal.shouldAttemptImmediately())
        // 熔断：切换失败过之后本场彻底关掉。
        heal.onSwitchFailed()
        heal.reset()
        assertTrue(heal.shouldAttemptImmediately())
        heal.onSwitchFailed()
        assertFalse(heal.shouldAttemptImmediately())
        assertTrue(heal.tripped)
    }

    @Test
    fun `the software decode hint text and timeout`() {
        assertEquals("软件解码中…", SlowStartHint.hintText(softwareDecode = true))
        assertNull(SlowStartHint.hintText(softwareDecode = false))
        assertEquals(3_000L, SlowStartHint.timeoutMs(softwareDecode = false))
        assertEquals(8_000L, SlowStartHint.timeoutMs(softwareDecode = true))
        assertFalse(SlowStartHint.timedOut(3_500L, softwareDecode = true))
        assertTrue(SlowStartHint.timedOut(8_100L, softwareDecode = true))
        assertTrue(SlowStartHint.timedOut(3_100L, softwareDecode = false))
    }
}
