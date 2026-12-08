package com.whitebear.emby.ui.screens.player

import com.whitebear.emby.ui.screens.player.AudioCapability.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 开播前音频能力判定的回归（需求 A）：**全部不可解 → mpv；部分可解 → 默认轨避开不可解编码**。
 *
 * 判定是纯函数，所以这里用"假的本机解码器集合"当探针：[isDecodable] 走的是产品里同一张
 * [AudioCapability.mimeCandidates] 表 —— 表外的编码在真实探针上同样落到"不可解"（需求：未知编码
 * 按不可解处理），这一点也在下面钉住。
 *
 * 真机症状是这一段的全部理由：默认轨是 AC3/DTS 时 ExoPlayer 只静音播下去，界面还提示"音频格式设备
 * 不支持"，用户看到的是"没声音"。
 */
class AudioCapabilityTest {

    /** 假设备：只登记了 AAC 的解码器（AC3/DTS/TrueHD 这一族是"设备解不了"的典型）。 */
    private val aacOnly = setOf("audio/mp4a-latm")

    /** 同一张表 + 假设备 = 产品里真实探针的判定口径。 */
    private fun probe(supported: Set<String>): (String?) -> Boolean = { codec ->
        AudioCapability.mimeCandidates(codec).any { it in supported }
    }

    /** 产品里的真探针：本机硬解 **或** FFmpeg 扩展软解（[FfmpegAudioExtension.supports]）。 */
    private fun probeWithFfmpeg(supported: Set<String>, ffmpeg: Boolean): (String?) -> Boolean = { codec ->
        AudioCapability.mimeCandidates(codec).any { it in supported } ||
            FfmpegAudioExtension.supports(codec, ffmpeg)
    }

    /** "这一条只有扩展能解"（日志与 usesFfmpeg 的输入）。 */
    private fun ffmpegOnly(supported: Set<String>, ffmpeg: Boolean): (String?) -> Boolean = { codec ->
        FfmpegAudioExtension.supports(codec, ffmpeg) &&
            !AudioCapability.mimeCandidates(codec).any { it in supported }
    }

    @Test
    fun `no audio track at all keeps exoplayer`() {
        // 空列表不等于"都不能解"：没有音轨信息就没有依据切 mpv（默认引擎仍然是 ExoPlayer）。
        val decision = AudioCapability.decide(emptyList(), probe(aacOnly))
        assertEquals(AudioCapability.Decision.NONE, decision)
        assertFalse(decision.useMpv)
        assertNull(decision.log)
    }

    @Test
    fun `nothing decodable hands the whole item to mpv`() {
        val decision = AudioCapability.decide(
            listOf(Track("ac3", isDefault = true), Track("dts")),
            probe(aacOnly),
        )
        assertTrue(decision.useMpv)
        assertNull(decision.defaultIndex)
        assertEquals("音频能力：mpv 兜底（无可用音轨编码=ac3,dts 本机可解=无）", decision.log)
    }

    @Test
    fun `a single undecodable track is enough for the mpv fallback`() {
        // F1 这类单音轨片源：一条都解不了就是一条都不剩，不能因为"只有一条"就留在 ExoPlayer 静音。
        val decision = AudioCapability.decide(listOf(Track("eac3", isDefault = true)), probe(emptySet()))
        assertTrue(decision.useMpv)
        assertEquals("音频能力：mpv 兜底（无可用音轨编码=eac3 本机可解=无）", decision.log)
    }

    @Test
    fun `a single decodable track changes nothing`() {
        val decision = AudioCapability.decide(listOf(Track("aac", isDefault = true)), probe(aacOnly))
        assertFalse(decision.useMpv)
        assertNull(decision.defaultIndex)
        assertNull(decision.log)
    }

    @Test
    fun `a partially decodable item skips the undecodable default track`() {
        // 默认轨（AC3）解不了、后面有条 AAC：ExoPlayer 照旧，但默认音轨挪到能解的那一条。
        val decision = AudioCapability.decide(
            listOf(Track("ac3", isDefault = true), Track("aac"), Track("dts")),
            probe(aacOnly),
        )
        assertFalse(decision.useMpv)
        assertEquals(1, decision.defaultIndex)
        // 日志点名这一场所有解不了的编码（默认那条 AC3 也在里面），"改用="是真正会出声的那一条。
        assertEquals("音频能力：默认音轨避开不可解编码=ac3,dts（改用=index1/aac）", decision.log)
    }

    @Test
    fun `a decodable default track is not moved even when other tracks are undecodable`() {
        // 默认轨本来就能解：不切轨（null），但日志照旧点名被避开的编码。
        val decision = AudioCapability.decide(
            listOf(Track("aac", isDefault = true), Track("ac3")),
            probe(aacOnly),
        )
        assertFalse(decision.useMpv)
        assertNull(decision.defaultIndex)
        assertEquals("音频能力：默认音轨避开不可解编码=ac3（改用=index0/aac）", decision.log)
    }

    @Test
    fun `without an Emby default flag the first track is the default one`() {
        // Emby 没标默认轨时，媒体3 默认选第一条：它就解不了，所以要挪到第二条。
        val decision = AudioCapability.decide(listOf(Track("dts"), Track("aac")), probe(aacOnly))
        assertEquals(1, decision.defaultIndex)
    }

    @Test
    fun `an unknown codec counts as undecodable`() {
        // 认不出来的编码不在 MIME 表里 → 探针 false → 一条轨道都解不了 → mpv。
        val decision = AudioCapability.decide(listOf(Track("x-weird-codec")), probe(aacOnly))
        assertTrue(decision.useMpv)
        assertEquals("音频能力：mpv 兜底（无可用音轨编码=x-weird-codec 本机可解=无）", decision.log)
    }

    @Test
    fun `an unknown codec next to a decodable one only skips the unknown one`() {
        val decision = AudioCapability.decide(
            listOf(Track("aac", isDefault = true), Track("who_knows")),
            probe(aacOnly),
        )
        assertFalse(decision.useMpv)
        assertNull(decision.defaultIndex)
        assertEquals("音频能力：默认音轨避开不可解编码=who_knows（改用=index0/aac）", decision.log)
    }

    @Test
    fun `the mpv log can name what the device does decode`() {
        // "本机可解=" 在真机日志里是取证位：判定不该把能解的编码也说成解不了。
        assertEquals(
            "音频能力：mpv 兜底（无可用音轨编码=truehd,aac 本机可解=aac）",
            AudioCapability.mpvFallbackLog(
                listOf(Track("truehd", isDefault = true), Track("aac")),
                listOf(Track("aac")),
            ),
        )
    }

    @Test
    fun `eac3 without a hardware decoder is playable through the ffmpeg extension`() {
        // F1 的现场：4K HDR + 单条 E-AC3，本机 media_codecs.xml 里没有 eac3。扩展可用时它**可解**，
        // 所以不能再用"一条都解不了"把整片交给 mpv 软解（4K 软视频卡死）。
        val decision = AudioCapability.decide(
            listOf(Track("eac3", isDefault = true)),
            probeWithFfmpeg(aacOnly, ffmpeg = true),
            ffmpegOnly(aacOnly, ffmpeg = true),
        )
        assertFalse(decision.useMpv)
        assertNull(decision.defaultIndex)
        assertTrue(decision.usesFfmpeg)
        assertEquals("音频能力：eac3 本机无硬解 → FFmpeg 扩展软解可用（不走 mpv）", decision.log)
    }

    @Test
    fun `ac3 dts truehd and mlp are all playable through the ffmpeg extension`() {
        for (codec in listOf("ac3", "eac3", "dca", "truehd", "mlp")) {
            val decision = AudioCapability.decide(
                listOf(Track(codec, isDefault = true)),
                probeWithFfmpeg(aacOnly, ffmpeg = true),
                ffmpegOnly(aacOnly, ffmpeg = true),
            )
            assertFalse(codec, decision.useMpv)
            assertTrue(codec, decision.usesFfmpeg)
        }
    }

    @Test
    fun `without the ffmpeg extension the same track falls back to mpv as before`() {
        // .so 没加载成功：退回只按 MediaCodecList 判定，老行为（整片交给 mpv）原样保留。
        val decision = AudioCapability.decide(
            listOf(Track("eac3", isDefault = true)),
            probeWithFfmpeg(aacOnly, ffmpeg = false),
            ffmpegOnly(aacOnly, ffmpeg = false),
        )
        assertTrue(decision.useMpv)
        assertFalse(decision.usesFfmpeg)
        assertEquals("音频能力：mpv 兜底（无可用音轨编码=eac3 本机可解=无）", decision.log)
    }

    @Test
    fun `an unknown codec stays undecodable even with the ffmpeg extension`() {
        // 扩展不是"什么都解得了"：表外编码既不能保证出声，也不能拿它当留在 ExoPlayer 的理由。
        val decision = AudioCapability.decide(
            listOf(Track("x-weird-codec", isDefault = true)),
            probeWithFfmpeg(aacOnly, ffmpeg = true),
            ffmpegOnly(aacOnly, ffmpeg = true),
        )
        assertTrue(decision.useMpv)
        assertFalse(decision.usesFfmpeg)
    }

    @Test
    fun `a hardware decodable track keeps saying hardware, not ffmpeg`() {
        val decision = AudioCapability.decide(
            listOf(Track("aac", isDefault = true)),
            probeWithFfmpeg(aacOnly, ffmpeg = true),
            ffmpegOnly(aacOnly, ffmpeg = true),
        )
        assertFalse(decision.useMpv)
        assertFalse(decision.usesFfmpeg)
        assertNull(decision.log)
    }

    @Test
    fun `emby codec names and media3 mime types normalize to the same thing`() {
        assertEquals("ac3", AudioCapability.codecOf("ac3"))
        assertEquals("ac3", AudioCapability.codecOf("audio/ac3"))
        assertEquals("eac3", AudioCapability.codecOf("audio/eac3"))
        assertEquals("dts", AudioCapability.codecOf("dca"))
        assertEquals("dts", AudioCapability.codecOf("audio/vnd.dts"))
        assertEquals("dts", AudioCapability.codecOf("audio/vnd.dts.hd"))
        assertEquals("truehd", AudioCapability.codecOf("audio/true-hd"))
        assertEquals("mlp", AudioCapability.codecOf("mlp"))
        assertEquals("flac", AudioCapability.codecOf("flac"))
        assertEquals("aac", AudioCapability.codecOf("aac_latm"))
        assertEquals("aac", AudioCapability.codecOf("audio/mp4a-latm"))
        assertEquals("opus", AudioCapability.codecOf("opus"))
        assertEquals("vorbis", AudioCapability.codecOf("vorbis"))
        assertEquals("alac", AudioCapability.codecOf("alac"))
        assertEquals("pcm", AudioCapability.codecOf("pcm_s16le"))
        assertNull(AudioCapability.codecOf("x-weird-codec"))
        assertNull(AudioCapability.codecOf(null))
        assertNull(AudioCapability.codecOf(""))
    }

    @Test
    fun `mime candidates exist for every canonical codec and none for unknown ones`() {
        // 真实探针就靠这张表把 Emby 的编码名对到 MediaCodecList 报的 MIME 上：表缺一项就等于那族永远
        // "本机解不了"（会被判成该切 mpv），所以每一族都要求至少一个候选。
        AudioCapability.CANONICAL.forEach { canonical ->
            assertTrue(canonical + " 缺候选 MIME", AudioCapability.mimeCandidates(canonical).isNotEmpty())
        }
        assertTrue(AudioCapability.mimeCandidates("x-weird-codec").isEmpty())
        // 片源给的是 MIME、表里写的是编码名：两边都要能查。
        assertTrue(AudioCapability.mimeCandidates("audio/ac3").contains("audio/ac3"))
    }

    @Test
    fun `labels fall back to the raw codec name so the log never prints a blank`() {
        assertEquals("ac3", AudioCapability.label("AC3"))
        assertEquals("dts", AudioCapability.label("audio/vnd.dts.hd"))
        assertEquals("x-weird-codec", AudioCapability.label("X-Weird-Codec"))
        assertEquals("未知", AudioCapability.label(null))
        assertEquals("未知", AudioCapability.label(""))
    }
}
