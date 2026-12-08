package com.whitebear.emby.ui.screens.player

import com.whitebear.emby.ui.screens.player.EngineLadder.ENGINE_EXO
import com.whitebear.emby.ui.screens.player.EngineLadder.ENGINE_MPV
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 4K/HDR 的解码策略回归：**音轨解不了时，优先保证视频走硬件**。
 *
 * 起因是真机症状（F1 狂飙飞车，3840x1604 HDR10 + 单条 EAC3，本机没有 EAC3 解码器）：老规则"一条音轨
 * 都解不了 → 整片交给 mpv"把这台设备推进 mpv **软件视频解码**，4K 软解跑不动 —— 用户看到的是
 * "有声音、画面一直卡"。而 ExoPlayer 本来能用 OMX.qcom.video.decoder.hevc 硬解 4K HEVC。
 *
 * 所以这里钉死两条：
 *  - mpv 硬件档还有可能（可用/未探测）→ 用 mpv（硬件视频 + 软件音频），声音画面都有；
 *  - mpv 硬件档确实失败过 + 这是 4K/HDR → ExoPlayer 硬件视频 + 静音，并且必须有一句界面提示。
 * 默认引擎仍是 ExoPlayer：音轨可解时结论就是 EXO，行为一个字节都没变。
 */
class DecodeStrategyTest {

    @Test
    fun `a playable audio track keeps the default ExoPlayer engine`() {
        val decision = DecodeStrategy.decide(highLoadVideo = true, audioPlayable = true, mpvHardwareUsable = null)
        assertEquals(ENGINE_EXO, decision.engine)
        assertEquals(DecodeStrategy.AUDIO_HARDWARE, decision.audio)
        assertFalse(decision.muted)
        assertNull(decision.hint)
    }

    @Test
    fun `4K HDR with eac3 decoded by the ffmpeg extension stays on ExoPlayer with sound`() {
        // F1 的最终结论：本机没有 EAC3 硬解，但 FFmpeg 扩展能软解 → 引擎仍然是 EXO（硬件视频），
        // 音频=FFmpeg软解，**不静音**，也不进 mpv 硬件阶梯。
        val decision = DecodeStrategy.decide(
            highLoadVideo = true,
            audioPlayable = true,
            mpvHardwareUsable = false,
            ffmpegAudio = true,
        )
        assertEquals(ENGINE_EXO, decision.engine)
        assertEquals(DecodeStrategy.AUDIO_FFMPEG, decision.audio)
        assertEquals("FFmpeg软解", decision.audio)
        assertFalse(decision.muted)
        assertNull(decision.hint)
        assertEquals(
            "解码策略：4K/HDR=是 音轨可解=是 mpv硬件档=曾失败 → 引擎=EXO 音频=FFmpeg软解",
            decision.log,
        )
    }

    @Test
    fun `without the ffmpeg extension the unplayable 4K item keeps the muted hardware video`() {
        // 兜底：扩展加载失败 + 音轨确实解不了 → 原有阶梯原样生效（4K/HDR + mpv 硬件档失败 = 静音）。
        val decision = DecodeStrategy.decide(
            highLoadVideo = true,
            audioPlayable = false,
            mpvHardwareUsable = false,
            ffmpegAudio = false,
        )
        assertEquals(ENGINE_EXO, decision.engine)
        assertEquals(DecodeStrategy.AUDIO_MUTED, decision.audio)
        assertTrue(decision.muted)
        assertEquals(DecodeStrategy.MUTED_HINT, decision.hint)
    }

    @Test
    fun `unplayable audio with a usable mpv hardware tier uses mpv for both`() {
        // 硬件视频 + 软件音频：这是这一版对 4K HDR + EAC3 的首选路径。
        val decision = DecodeStrategy.decide(highLoadVideo = true, audioPlayable = false, mpvHardwareUsable = true)
        assertEquals(ENGINE_MPV, decision.engine)
        assertEquals(DecodeStrategy.AUDIO_SOFTWARE, decision.audio)
        assertFalse(decision.muted)
        assertNull(decision.hint)
    }

    @Test
    fun `an unprobed mpv hardware tier still gets its one attempt`() {
        // null = 本版本还没有可信测量：必须允许本轮重探，不能凭"未知"就判成失败。
        val decision = DecodeStrategy.decide(highLoadVideo = true, audioPlayable = false, mpvHardwareUsable = null)
        assertEquals(ENGINE_MPV, decision.engine)
        assertFalse(decision.muted)
    }

    @Test
    fun `a failed hardware tier on 4K HDR keeps the hardware video and goes silent`() {
        // 这一条就是"绝不退回 4K 软件解码"：ExoPlayer 的硬件视频 + 关掉音轨 + 一句界面提示。
        val decision = DecodeStrategy.decide(highLoadVideo = true, audioPlayable = false, mpvHardwareUsable = false)
        assertEquals(ENGINE_EXO, decision.engine)
        assertEquals(DecodeStrategy.AUDIO_MUTED, decision.audio)
        assertTrue(decision.muted)
        assertEquals(DecodeStrategy.MUTED_HINT, decision.hint)
        assertEquals("此片音轨本机不支持，已用硬件解视频（无声）", decision.hint)
    }

    @Test
    fun `a failed hardware tier off 4K HDR keeps the old mpv software path`() {
        // 1080p 软解来得及，而且还出声：普通片源的行为不变（老规则原样保留）。
        val decision = DecodeStrategy.decide(highLoadVideo = false, audioPlayable = false, mpvHardwareUsable = false)
        assertEquals(ENGINE_MPV, decision.engine)
        assertEquals(DecodeStrategy.AUDIO_SOFTWARE, decision.audio)
        assertFalse(decision.muted)
    }

    @Test
    fun `the log line carries every input and both outputs`() {
        val muted = DecodeStrategy.decide(highLoadVideo = true, audioPlayable = false, mpvHardwareUsable = false)
        assertEquals(
            "解码策略：4K/HDR=是 音轨可解=否 mpv硬件档=曾失败 → 引擎=EXO 音频=静音",
            muted.log,
        )
        assertEquals(
            "解码策略：4K/HDR=否 音轨可解=是 mpv硬件档=未探测 → 引擎=EXO 音频=硬解",
            DecodeStrategy.decide(highLoadVideo = false, audioPlayable = true, mpvHardwareUsable = null).log,
        )
        assertEquals(
            "解码策略：4K/HDR=是 音轨可解=否 mpv硬件档=可用 → 引擎=MPV 音频=软解",
            DecodeStrategy.decide(highLoadVideo = true, audioPlayable = false, mpvHardwareUsable = true).log,
        )
    }
}

/** 4K/HDR 判据本身：需求给的三条（宽度 / 高度 / videoRange）逐条钉住。 */
class HighLoadVideoTest {

    @Test
    fun `the real 3840x1604 HDR10 source is high load by height alone`() {
        // 本单的片源：3840x1604 HDR10。宽度/HDR 读不到时，高度 1604 ≥ 1600 照样命中。
        assertTrue(HighLoadVideo.isHighLoad(width = null, height = 1604, videoRange = null))
        assertTrue(HighLoadVideo.isHighLoad(width = 3840, height = 1604, videoRange = "HDR10"))
    }

    @Test
    fun `1080p is not high load unless it is HDR`() {
        assertFalse(HighLoadVideo.isHighLoad(width = 1920, height = 1080, videoRange = "SDR"))
        assertFalse(HighLoadVideo.isHighLoad(width = null, height = 800, videoRange = null))
        // 纯 HDR 的 1080p：DTO 里读不到 videoRange，这一条只能等字段补齐（见 HighLoadVideo 的注释）。
        assertTrue(HighLoadVideo.isHdr("HDR"))
        assertTrue(HighLoadVideo.isHighLoad(width = 1920, height = 1080, videoRange = "HDR"))
    }

    @Test
    fun `the numeric thresholds are the ones the requirement names`() {
        assertEquals(3000, HighLoadVideo.MIN_WIDTH)
        assertEquals(1600, HighLoadVideo.MIN_HEIGHT)
        assertTrue(HighLoadVideo.isHighLoad(width = 3000, height = 1080, videoRange = null))
        assertFalse(HighLoadVideo.isHighLoad(width = 2999, height = 1599, videoRange = null))
        assertTrue(HighLoadVideo.isHighLoad(width = null, height = 2160, videoRange = null))
        assertTrue(HighLoadVideo.isHighLoad(width = 4096, height = null, videoRange = null))
    }

    @Test
    fun `every HDR spelling Emby uses is recognised`() {
        for (range in listOf("HDR", "hdr10", "HDR10+", "HLG", "DV", "DOVI", "DolbyVision", "HDR/HLG")) {
            assertTrue(range, HighLoadVideo.isHdr(range))
        }
        for (range in listOf(null, "", "SDR", "BT.709")) {
            assertFalse(range.toString(), HighLoadVideo.isHdr(range))
        }
    }
}

/** 硬件档的既有结论：只读两份已有事实，未知必须保持未知。 */
class VoPlansHardwareVerdictTest {

    @Test
    fun `a recorded picture failure means the hardware tier failed`() {
        assertEquals(false, VoPlans.hardwareVerdict(pinnedPlanId = null, mpvPictureSupported = false))
    }

    @Test
    fun `a pinned software plan means every hardware plan lost`() {
        // 探测时硬件档排在软件档之前（VoPlanFallback.hardwareFirst），能固化到软件档就说明硬件档全失败。
        assertEquals(false, VoPlans.hardwareVerdict("gpu-soft", mpvPictureSupported = true))
        assertEquals(false, VoPlans.hardwareVerdict("gpu-auto-safe", mpvPictureSupported = true))
        assertEquals(false, VoPlans.hardwareVerdict("embed-no", mpvPictureSupported = true))
    }

    @Test
    fun `a pinned hardware plan including the new zero-copy one is a working tier`() {
        assertEquals(true, VoPlans.hardwareVerdict("gpu-mc", mpvPictureSupported = true))
        assertEquals(true, VoPlans.hardwareVerdict("gpu-mc-copy", mpvPictureSupported = true))
        assertEquals(true, VoPlans.hardwareVerdict("embed-mc", mpvPictureSupported = true))
    }

    @Test
    fun `nothing recorded stays unknown so this build gets its own probe`() {
        assertNull(VoPlans.hardwareVerdict(pinnedPlanId = null, mpvPictureSupported = null))
        assertNull(VoPlans.hardwareVerdict(pinnedPlanId = "", mpvPictureSupported = true))
        assertNull(VoPlans.hardwareVerdict(pinnedPlanId = "plan-from-another-build", mpvPictureSupported = null))
    }

    @Test
    fun `the verdict texts are the ones the log line prints`() {
        assertEquals("可用", VoPlans.hardwareText(true))
        assertEquals("曾失败", VoPlans.hardwareText(false))
        assertEquals("未探测", VoPlans.hardwareText(null))
    }
}

/** 4K/HDR 的探测阶梯：只留硬件档、零拷贝打头。 */
class HighLoadPlanOrderTest {

    @Test
    fun `the zero copy plan exists and uses hwdec mediacodec without the copy suffix`() {
        val plan = voPlanById("gpu-mc")
        assertEquals("gpu", plan?.vo)
        assertEquals("android", plan?.gpuContext)
        assertEquals("opengl", plan?.gpuApi)
        assertEquals("mediacodec", plan?.hwdec)
        // 与回拷档区分：mediacodec-copy 出不了画面的历史结论不适用于这一档。
        assertEquals("mediacodec-copy", voPlanById("gpu-mc-copy")?.hwdec)
    }

    @Test
    fun `the zero copy plan is tried before the copy back plan`() {
        val ids = VO_PROBE_ORDER.map { it.id }
        assertTrue(ids.indexOf("gpu-mc") < ids.indexOf("gpu-mc-copy"))
        assertEquals("gpu-mc", VO_PROBE_ORDER.first().id)
    }

    @Test
    fun `a high load source only ever probes hardware plans`() {
        val order = voProbeOrder(highLoad = true)
        // 零拷贝 → 硬件直出 → 回拷：回拷档（历史上在这台机器明确失败）排最后，只在前两档都没出画面时才试。
        assertEquals(listOf("gpu-mc", "embed-mc", "gpu-mc-copy"), order.map { it.id })
        assertTrue(order.all { it.hardwareDecode() })
        // 软件档一条都不许进：留着它就是把 4K 按在加载圈上十几秒再回退。
        assertTrue(order.none { it.softwareDecode() })
    }

    @Test
    fun `a normal source keeps the full ladder with the software plans as the last resort`() {
        val order = voProbeOrder(highLoad = false)
        // 常规片源仍然是完整阶梯（一条都不少），但**硬件档全部排在软件档之前**：否则 gpu-soft 会把
        // embed-mc（唯一的硬件直出档）挡在后面，1080p 上先选中软解并被固化成 pinned。
        assertEquals(
            listOf("gpu-mc", "embed-mc", "gpu-mc-copy", "gpu-soft", "gpu-auto-safe", "embed-no"),
            order.map { it.id },
        )
        assertEquals(VO_PLANS.size, order.size)
        assertTrue(order.any { it.softwareDecode() })
        // 判据就是 hardwareDecode()：所有硬件档都必须出现在第一条非硬件档之前。
        val firstNonHardware = order.indexOfFirst { !it.hardwareDecode() }
        assertTrue(firstNonHardware >= 0)
        assertTrue(order.drop(firstNonHardware).none { it.hardwareDecode() })
        assertTrue(order.indexOfFirst { it.id == "embed-mc" } < order.indexOfFirst { it.softwareDecode() })
    }

    @Test
    fun `the decode plan line says high load hardware first in the exact required words`() {
        val line = VoPlanDecodePlan.line(highLoad = true, order = voProbeOrder(highLoad = true))
        assertTrue(line.startsWith("mpv 解码计划：4K/HDR → 硬件优先（hwdec=mediacodec）"))
        assertTrue(line.contains("gpu-mc(hwdec=mediacodec)"))
        assertFalse(VoPlanDecodePlan.line(highLoad = false, order = VO_PROBE_ORDER).contains("4K/HDR → 硬件优先"))
    }
}

/** 硬解跟不跟得上：fps / 丢帧那一行片段。 */
class DecodeObservabilityTest {

    @Test
    fun `a healthy hardware decode reports fps and zero drops`() {
        assertEquals(
            "fps=23.98 丢帧(dec/vo)=0/0",
            DecodeObservability.line(fps = 23.976, decoderDrops = 0, voDrops = 0),
        )
    }

    @Test
    fun `a decode that cannot keep up shows up as drops`() {
        assertEquals(
            "fps=8.50 丢帧(dec/vo)=120/340",
            DecodeObservability.line(fps = 8.5, decoderDrops = 120, voDrops = 340),
        )
    }

    @Test
    fun `unreadable properties say so instead of claiming zero`() {
        assertEquals(
            "fps=读回失败 丢帧(dec/vo)=读回失败/读回失败",
            DecodeObservability.line(fps = null, decoderDrops = null, voDrops = null),
        )
        assertEquals(
            "fps=读回失败 丢帧(dec/vo)=0/0",
            DecodeObservability.line(fps = 0.0, decoderDrops = 0, voDrops = 0),
        )
    }
}
